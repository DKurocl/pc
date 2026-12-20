//! Live PCM only. The helper does not capture unless a paired phone is listening.
use crate::agent::{Agent, HelperLink};
use crate::proto::unbase64;
use serde_json::{Value, json};
use std::io::{self, Write};
use std::sync::{
    Arc, Mutex,
    mpsc::{self, Receiver, SyncSender},
};
use std::time::Duration;

type Frame = Arc<[u8]>;

#[derive(Default)]
pub struct Hub(Mutex<Listeners>);

#[derive(Default)]
struct Listeners {
    next: u64,
    phones: Vec<(u64, bool, SyncSender<Frame>)>,
}

impl Listeners {
    fn mode(&self) -> Option<bool> {
        (!self.phones.is_empty()).then(|| self.phones.iter().any(|p| p.1))
    }

    fn change(&mut self, helper: &dyn HelperLink, f: impl FnOnce(&mut Self)) {
        let old = self.mode();
        f(self);
        if old != self.mode() {
            match self.mode() {
                Some(mute) => helper.notify("audio.start", json!({"mute":mute})),
                None => helper.notify("audio.stop", json!({})),
            }
        }
    }
}

pub struct Listener<'a> {
    hub: &'a Hub,
    id: u64,
    helper: Arc<dyn HelperLink>,
    frames: Receiver<Frame>,
}

impl Drop for Listener<'_> {
    fn drop(&mut self) {
        self.hub
            .0
            .lock()
            .unwrap()
            .change(self.helper.as_ref(), |l| {
                l.phones.retain(|p| p.0 != self.id)
            });
    }
}

impl Hub {
    pub fn listen(&self, helper: Arc<dyn HelperLink>, mute: bool) -> Listener<'_> {
        let (tx, frames) = mpsc::sync_channel(4);
        let mut listeners = self.0.lock().unwrap();
        listeners.next += 1;
        let id = listeners.next;
        listeners.change(helper.as_ref(), |l| l.phones.push((id, mute, tx)));
        Listener {
            hub: self,
            id,
            helper,
            frames,
        }
    }

    pub fn reset(&self) {
        self.0.lock().unwrap().phones.clear();
    }

    pub fn publish(&self, event: &Value) {
        let Some(frame) = frame(event) else { return };
        for (_, _, tx) in &self.0.lock().unwrap().phones {
            let _ = tx.try_send(frame.clone());
        }
    }
}

fn frame(event: &Value) -> Option<Frame> {
    let rate = u32::try_from(event["rate"].as_u64()?).ok()?;
    if !(8000..=192000).contains(&rate) {
        return None;
    }
    let pcm = unbase64(event["pcm"].as_str()?)?;
    let len = pcm.len() as u32;
    if len != rate / 50 * 4 {
        return None;
    }
    let mut bytes = Vec::with_capacity(8 + pcm.len());
    bytes.extend(rate.to_le_bytes());
    bytes.extend(len.to_le_bytes());
    bytes.extend(pcm);
    Some(bytes.into())
}

pub fn serve(agent: &Agent, phone: &str, mute: bool, w: &mut impl Write) -> io::Result<()> {
    let Some(listener) = agent.listen(mute) else {
        return Ok(());
    };
    w.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")?;
    w.flush()?;
    // During silence the helper still sends zero-filled frames. A stalled capture must not hold mute forever.
    while let Ok(frame) = listener.frames.recv_timeout(Duration::from_secs(4)) {
        if agent.stopping()
            || agent.napping()
            || !agent.paired(phone)
            || !agent
                .helper()
                .is_some_and(|current| Arc::ptr_eq(&current, &listener.helper))
        {
            break;
        }
        w.write_all(&frame)?;
        w.flush()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::tests::FakeHelper;
    use crate::proto::base64;

    #[test]
    fn bounded_fanout_and_mute_lifetime() {
        let hub = Hub::default();
        let h = Arc::new(FakeHelper::default());
        let slow = hub.listen(h.clone(), false);
        let fast = hub.listen(h.clone(), false);
        let muted = hub.listen(h.clone(), true);
        hub.publish(&json!({"rate":48000,"pcm":"AA=="}));
        for i in 0..10 {
            hub.publish(&json!({"rate":8000,"pcm":base64(&[i;640])}));
            assert_eq!(fast.frames.try_recv().unwrap()[8], i);
        }
        assert_eq!(slow.frames.try_iter().count(), 4);
        drop(muted);
        drop(slow);
        drop(fast);
        assert_eq!(
            *h.notes.lock().unwrap(),
            vec![
                ("audio.start".into(), json!({"mute":false})),
                ("audio.start".into(), json!({"mute":true})),
                ("audio.start".into(), json!({"mute":false})),
                ("audio.stop".into(), json!({})),
            ]
        );
    }
}
