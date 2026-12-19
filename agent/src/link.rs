//! The service and the tray helper talk over two one-way named pipes, a JSON message per line:
//! `{"t":"req","id":1,"op":"sound.volume","a":{...}}`, `{"t":"res","id":1,"ok":true,"v":{...}}` and
//! `{"t":"ev","op":"sound","a":{...}}`. Both sides use this one implementation over any reader and writer.

use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, Mutex};
use std::time::Duration;

pub const CALL_TIMEOUT: Duration = Duration::from_secs(8);
const MAX_LINE: usize = 4 * 1024 * 1024;

type Pending = Mutex<HashMap<u64, Sender<Result<Value, String>>>>;

pub struct Link {
    writer: Mutex<Box<dyn Write + Send>>,
    pending: Pending,
    next: AtomicU64,
}

pub trait Handler: Send + Sync + 'static {
    fn event(&self, op: &str, args: Value);
    fn request(&self, op: &str, args: Value) -> Result<Value, String>;
}

impl Link {
    pub fn new(writer: Box<dyn Write + Send>) -> Arc<Link> {
        Arc::new(Link {
            writer: Mutex::new(writer),
            pending: Mutex::new(HashMap::new()),
            next: AtomicU64::new(1),
        })
    }

    fn send(&self, msg: &Value) -> Result<(), String> {
        let mut line = serde_json::to_vec(msg).map_err(|e| e.to_string())?;
        line.push(b'\n');
        let mut w = self.writer.lock().unwrap_or_else(|e| e.into_inner());
        w.write_all(&line)
            .and_then(|_| w.flush())
            .map_err(|e| format!("the link is closed ({e})"))
    }

    pub fn call(&self, op: &str, args: Value) -> Result<Value, String> {
        let id = self.next.fetch_add(1, Ordering::SeqCst);
        let (tx, rx) = channel();
        self.pending
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(id, tx);
        let sent = self.send(&json!({"t": "req", "id": id, "op": op, "a": args}));
        let result = sent.and_then(|_| {
            rx.recv_timeout(CALL_TIMEOUT)
                .map_err(|_| format!("no answer to {op}"))?
        });
        self.pending
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(&id);
        result
    }

    pub fn notify(&self, op: &str, args: Value) {
        let _ = self.send(&json!({"t": "ev", "op": op, "a": args}));
    }

    /// Reads messages until the other side goes. Requests are answered on their own threads, so a handler may
    /// itself call across the link.
    pub fn run<R: Read>(self: &Arc<Self>, reader: R, handler: Arc<dyn Handler>) {
        let mut r = BufReader::new(reader);
        let mut line = Vec::new();
        loop {
            line.clear();
            match r
                .by_ref()
                .take(MAX_LINE as u64)
                .read_until(b'\n', &mut line)
            {
                Ok(0) | Err(_) => break,
                Ok(_) if !line.ends_with(b"\n") => break,
                Ok(_) => {}
            }
            let Ok(msg) = serde_json::from_slice::<Value>(&line) else {
                continue;
            };
            let op = msg["op"].as_str().unwrap_or_default().to_string();
            match msg["t"].as_str() {
                Some("ev") => handler.event(&op, msg["a"].clone()),
                Some("req") => {
                    let (me, h, id, args) = (
                        self.clone(),
                        handler.clone(),
                        msg["id"].clone(),
                        msg["a"].clone(),
                    );
                    std::thread::spawn(move || {
                        let reply = match h.request(&op, args) {
                            Ok(v) => json!({"t": "res", "id": id, "ok": true, "v": v}),
                            Err(e) => json!({"t": "res", "id": id, "ok": false, "e": e}),
                        };
                        let _ = me.send(&reply);
                    });
                }
                Some("res") => {
                    let Some(id) = msg["id"].as_u64() else {
                        continue;
                    };
                    if let Some(tx) = self
                        .pending
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .remove(&id)
                    {
                        let r = if msg["ok"] == true {
                            Ok(msg["v"].clone())
                        } else {
                            Err(msg["e"].as_str().unwrap_or("failed").to_string())
                        };
                        let _ = tx.send(r);
                    }
                }
                _ => {}
            }
        }
        // Wake every caller still waiting: the other side is gone.
        for (_, tx) in self
            .pending
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .drain()
        {
            let _ = tx.send(Err("the link is closed".into()));
        }
    }
}

impl crate::agent::HelperLink for Link {
    fn call(&self, op: &str, args: Value) -> Result<Value, String> {
        Link::call(self, op, args)
    }
    fn notify(&self, op: &str, args: Value) {
        Link::notify(self, op, args)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{TcpListener, TcpStream};

    struct Echo(Mutex<Vec<(String, Value)>>, Mutex<Option<Arc<Link>>>);

    impl Handler for Echo {
        fn event(&self, op: &str, args: Value) {
            self.0.lock().unwrap().push((op.into(), args));
        }
        fn request(&self, op: &str, args: Value) -> Result<Value, String> {
            match op {
                "echo" => Ok(args),
                // Calls back across the link while answering.
                "nested" => self
                    .1
                    .lock()
                    .unwrap()
                    .as_ref()
                    .unwrap()
                    .call("echo", json!("inner")),
                _ => Err(format!("unknown {op}")),
            }
        }
    }

    fn pair() -> (TcpStream, TcpStream) {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let a = TcpStream::connect(l.local_addr().unwrap()).unwrap();
        (a, l.accept().unwrap().0)
    }

    fn two_sides() -> (Arc<Link>, Arc<Echo>, Arc<Link>, Arc<Echo>, TcpStream) {
        let (a, b) = pair();
        let (la, lb) = (
            Link::new(Box::new(a.try_clone().unwrap())),
            Link::new(Box::new(b.try_clone().unwrap())),
        );
        let (ha, hb) = (
            Arc::new(Echo(Mutex::default(), Mutex::new(Some(la.clone())))),
            Arc::new(Echo(Mutex::default(), Mutex::new(Some(lb.clone())))),
        );
        let (l, h, r) = (la.clone(), ha.clone(), a.try_clone().unwrap());
        std::thread::spawn(move || l.run(r, h));
        let (l, h, r) = (lb.clone(), hb.clone(), b);
        std::thread::spawn(move || l.run(r, h));
        (la, ha, lb, hb, a)
    }

    #[test]
    fn calls_events_and_errors_both_ways() {
        let (la, ha, lb, hb, _keep) = two_sides();
        assert_eq!(la.call("echo", json!({"x": 1})).unwrap(), json!({"x": 1}));
        assert_eq!(lb.call("echo", json!([1, 2])).unwrap(), json!([1, 2]));
        assert_eq!(la.call("nope", json!(null)).unwrap_err(), "unknown nope");
        assert_eq!(la.call("nested", json!(null)).unwrap(), json!("inner"));
        la.notify("sound", json!({"volume": 3}));
        lb.notify("timer.warn", json!(1));
        for _ in 0..200 {
            if !hb.0.lock().unwrap().is_empty() && !ha.0.lock().unwrap().is_empty() {
                break;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        assert_eq!(
            hb.0.lock().unwrap()[0],
            ("sound".to_string(), json!({"volume": 3}))
        );
        assert_eq!(
            ha.0.lock().unwrap()[0],
            ("timer.warn".to_string(), json!(1))
        );
    }

    #[test]
    fn many_calls_at_once() {
        let (la, _, _, _, _keep) = two_sides();
        let threads: Vec<_> = (0..16)
            .map(|i| {
                let l = la.clone();
                std::thread::spawn(move || assert_eq!(l.call("echo", json!(i)).unwrap(), json!(i)))
            })
            .collect();
        threads.into_iter().for_each(|t| t.join().unwrap());
    }

    #[test]
    fn a_closed_link_fails_calls_at_once() {
        let (a, b) = pair();
        let link = Link::new(Box::new(a.try_clone().unwrap()));
        let l = link.clone();
        let reader = std::thread::spawn(move || {
            l.run(a, Arc::new(Echo(Mutex::default(), Mutex::default())))
        });
        let caller = {
            let l = link.clone();
            std::thread::spawn(move || l.call("echo", json!(1)))
        };
        std::thread::sleep(Duration::from_millis(50));
        drop(b);
        assert!(caller.join().unwrap().is_err());
        reader.join().unwrap();
    }
}
