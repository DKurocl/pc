//! The HTTPS listener: one thread per connection, local and tailnet peers only.

use crate::agent::{Agent, Reply};
use crate::http::{self, HttpError, Response};
use rustls::{ServerConfig, ServerConnection, StreamOwned};
use std::io::{self, BufReader};
use std::net::{IpAddr, TcpListener, TcpStream};
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

const MAX_CONNECTIONS: usize = 32;
const IDLE: Duration = Duration::from_secs(60);
const KEEPALIVE: Duration = Duration::from_secs(25);

/// Home networks (RFC 1918, link-local), the tailnet (100.64.0.0/10, fd7a::/16 inside fc00::/7) and loopback.
pub fn allowed(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let o = v4.octets();
            v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || (o[0] == 100 && (o[1] & 0xc0) == 64)
        }
        IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                return allowed(IpAddr::V4(v4));
            }
            let s = v6.segments();
            v6.is_loopback() || (s[0] & 0xfe00) == 0xfc00 || (s[0] & 0xffc0) == 0xfe80
        }
    }
}

pub fn serve(agent: Arc<Agent>, listener: TcpListener, config: Arc<ServerConfig>) {
    let open = Arc::new(AtomicUsize::new(0));
    for stream in listener.incoming() {
        let Ok(tcp) = stream else { continue };
        let Ok(peer) = tcp.peer_addr() else { continue };
        if !allowed(peer.ip()) || open.load(Ordering::SeqCst) >= MAX_CONNECTIONS {
            continue;
        }
        open.fetch_add(1, Ordering::SeqCst);
        let (agent, config, open) = (agent.clone(), config.clone(), open.clone());
        std::thread::spawn(move || {
            let _ = connection(&agent, tcp, config);
            open.fetch_sub(1, Ordering::SeqCst);
        });
    }
}

fn connection(agent: &Agent, tcp: TcpStream, config: Arc<ServerConfig>) -> io::Result<()> {
    tcp.set_read_timeout(Some(IDLE))?;
    tcp.set_write_timeout(Some(Duration::from_secs(15)))?;
    tcp.set_nodelay(true)?;
    let conn = ServerConnection::new(config).map_err(io::Error::other)?;
    let mut r = BufReader::new(StreamOwned::new(conn, tcp));
    loop {
        let req = match http::read_request(&mut r) {
            Ok(Some(req)) => req,
            Ok(None) | Err(HttpError::Io(_)) => return Ok(()),
            Err(HttpError::TooLarge) => {
                return Response::error(413, "too_large", "Too large").write_to(r.get_mut(), false);
            }
            Err(HttpError::Unsupported) => {
                return Response::error(501, "unsupported", "Not supported")
                    .write_to(r.get_mut(), false);
            }
            Err(HttpError::Bad(why)) => {
                return Response::error(400, "bad_request", why).write_to(r.get_mut(), false);
            }
        };
        if agent.napping() {
            return Response::error(503, "sleeping", "The PC is going to sleep")
                .write_to(r.get_mut(), false);
        }
        match agent.handle(&req) {
            Reply::Http(resp) => {
                let keep = req.keep_alive();
                resp.write_to(r.get_mut(), keep)?;
                if !keep {
                    return Ok(());
                }
            }
            Reply::Events => return events(agent, r.get_mut()),
            Reply::Audio { phone, mute } => {
                r.get_ref()
                    .sock
                    .set_write_timeout(Some(Duration::from_secs(3)))?;
                return crate::audio_stream::serve(agent, &phone, mute, r.get_mut());
            }
            Reply::Input { acks } => return input(agent, &mut r, acks),
        }
    }
}

/// The input stream: frames until the phone closes it, or 60 s pass without a frame (the phone pings every few
/// seconds), or nobody is signed in any more. With `acks`, every batch read is answered with what Windows did with it.
fn input<S: io::Read + io::Write>(
    agent: &Agent,
    r: &mut BufReader<S>,
    acks: bool,
) -> io::Result<()> {
    let extra = if acks {
        format!("{}: 1\r\n", crate::input::ACKS_HEADER)
    } else {
        String::new()
    };
    write!(
        r.get_mut(),
        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: pc-input\r\nConnection: Upgrade\r\n{extra}\r\n"
    )?;
    r.get_mut().flush()?;
    let mut held = Vec::new();
    let result = input_frames(agent, r, acks, &mut held);
    if !held.is_empty() {
        agent.forward_input(&crate::input::let_go(&held));
    }
    result
}

fn input_frames<S: io::Read + io::Write>(
    agent: &Agent,
    r: &mut BufReader<S>,
    acks: bool,
    held: &mut Vec<u8>,
) -> io::Result<()> {
    use std::io::Read;
    let mut pending = Vec::with_capacity(256);
    let mut chunk = [0u8; 4096];
    loop {
        let n = r.read(&mut chunk)?;
        if n == 0 {
            return Ok(());
        }
        pending.extend_from_slice(&chunk[..n]);
        let before = pending.len();
        let Ok(frames) = crate::input::drain(&mut pending) else {
            return Ok(());
        };
        if pending.len() == before {
            // Only part of a frame so far.
            continue;
        }
        crate::input::track_held(&frames, held);
        let Some(ack) = agent.forward_input(&frames) else {
            return Ok(());
        };
        if acks {
            r.get_mut().write_all(&[ack as u8])?;
            r.get_mut().flush()?;
        }
    }
}

/// The live stream: the whole state now and after every change, a comment line when quiet so a lost phone is
/// noticed, until the phone goes or the agent stops.
fn events<W: io::Write>(agent: &Agent, w: &mut W) -> io::Result<()> {
    let _watch = agent.watch();
    http::write_event_stream_head(w)?;
    let mut seen = agent.version();
    http::write_event(w, &serde_json::to_string(&agent.state())?)?;
    loop {
        let changed = agent.wait_change(seen, KEEPALIVE);
        if agent.napping() {
            // Closing tells the phone now; it then finds the PC refusing, then gone.
            return Ok(());
        }
        match changed {
            Some(_) => {
                // Changes often come in bursts (a volume drag): send the state once they settle.
                std::thread::sleep(Duration::from_millis(40));
                seen = agent.version();
                http::write_event(w, &serde_json::to_string(&agent.state())?)?;
            }
            None if agent.stopping() => return Ok(()),
            None => {
                w.write_all(b":\n\n")?;
                w.flush()?;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::tests::FakeSystem;
    use crate::proto::*;
    use crate::tls::Identity;
    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
    use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
    use rustls::{ClientConfig, ClientConnection, DigitallySignedStruct, SignatureScheme};
    use std::io::{BufRead, Read, Write};
    use std::sync::Mutex;
    use std::sync::atomic::AtomicI64;

    /// What the phone does: trust exactly the certificate whose SHA-256 the QR code gave.
    #[derive(Debug)]
    struct Pinned(String, Arc<rustls::crypto::CryptoProvider>);

    impl ServerCertVerifier for Pinned {
        fn verify_server_cert(
            &self,
            cert: &CertificateDer<'_>,
            _: &[CertificateDer<'_>],
            _: &ServerName<'_>,
            _: &[u8],
            _: UnixTime,
        ) -> Result<ServerCertVerified, rustls::Error> {
            let fp = hex(aws_lc_rs::digest::digest(&aws_lc_rs::digest::SHA256, cert).as_ref());
            if fp == self.0 {
                Ok(ServerCertVerified::assertion())
            } else {
                Err(rustls::Error::General(
                    "certificate does not match the pairing".into(),
                ))
            }
        }
        fn verify_tls12_signature(
            &self,
            _: &[u8],
            _: &CertificateDer<'_>,
            _: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            Err(rustls::Error::General("TLS 1.2 is not used".into()))
        }
        fn verify_tls13_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls13_signature(
                message,
                cert,
                dss,
                &self.1.signature_verification_algorithms,
            )
        }
        fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
            self.1.signature_verification_algorithms.supported_schemes()
        }
    }

    fn client(port: u16, fingerprint: &str) -> StreamOwned<ClientConnection, TcpStream> {
        let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
        let config = ClientConfig::builder_with_provider(provider.clone())
            .with_safe_default_protocol_versions()
            .unwrap()
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(Pinned(fingerprint.into(), provider)))
            .with_no_client_auth();
        let conn =
            ClientConnection::new(Arc::new(config), ServerName::try_from("pc-agent").unwrap())
                .unwrap();
        let tcp = TcpStream::connect(("127.0.0.1", port)).unwrap();
        tcp.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        StreamOwned::new(conn, tcp)
    }

    fn request(s: &mut impl Write, method: &str, path: &str, token: Option<&str>, body: &str) {
        let auth = token
            .map(|t| format!("Authorization: Bearer {t}\r\n"))
            .unwrap_or_default();
        write!(
            s,
            "{method} {path} HTTP/1.1\r\nHost: pc\r\n{auth}Content-Length: {}\r\n\r\n{body}",
            body.len()
        )
        .unwrap();
        s.flush().unwrap();
    }

    fn response(r: &mut impl BufRead) -> (u16, String) {
        let mut status = String::new();
        r.read_line(&mut status).unwrap();
        let code = status[9..12].parse().unwrap();
        let mut len = 0;
        loop {
            let mut line = String::new();
            r.read_line(&mut line).unwrap();
            if line == "\r\n" {
                break;
            }
            if let Some(v) = line.to_ascii_lowercase().strip_prefix("content-length:") {
                len = v.trim().parse().unwrap();
            }
        }
        let mut body = vec![0; len];
        r.read_exact(&mut body).unwrap();
        (code, String::from_utf8(body).unwrap())
    }

    fn start() -> (Arc<Agent>, u16, String) {
        let id = Identity::generate().unwrap();
        let sys = FakeSystem {
            now: Arc::new(AtomicI64::new(1_766_000_000)),
            powered: Arc::new(Mutex::new(vec![])),
            calls: Arc::new(Mutex::new(vec![])),
        };
        let agent = Agent::new(Box::new(sys), None, id.fingerprint());
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let (a, cfg) = (agent.clone(), id.server_config().unwrap());
        std::thread::spawn(move || serve(a, listener, cfg));
        (agent, port, id.fingerprint())
    }

    #[test]
    fn pairs_and_streams_over_tls() {
        let (agent, port, fp) = start();
        let open = agent
            .on_helper_request("pair.open", &serde_json::json!({}))
            .unwrap();
        let qr = QrPayload::parse(open["uri"].as_str().unwrap()).unwrap();
        assert_eq!(qr.fingerprint, fp);

        let mut s = BufReader::new(client(port, &qr.fingerprint));
        request(
            s.get_mut(),
            "POST",
            "/v1/pair",
            None,
            &format!(r#"{{"secret":"{}","name":"Pixel"}}"#, qr.secret),
        );
        let (code, body) = response(&mut s);
        assert_eq!(code, 200, "{body}");
        let paired: PairResponse = serde_json::from_str(&body).unwrap();
        assert_eq!(paired.state.pc.name, "DESKTOP 7800X3D");
        // Same connection, kept alive.
        request(s.get_mut(), "GET", "/v1/state", Some(&paired.token), "");
        assert_eq!(response(&mut s).0, 200);
        request(s.get_mut(), "GET", "/v1/state", None, "");
        assert_eq!(response(&mut s).0, 401);

        let mut ev = BufReader::new(client(port, &fp));
        request(ev.get_mut(), "GET", "/v1/events", Some(&paired.token), "");
        let mut line = String::new();
        ev.read_line(&mut line).unwrap();
        assert_eq!(line, "HTTP/1.1 200 OK\r\n");
        let next_event = |ev: &mut BufReader<_>| -> State {
            loop {
                let mut l = String::new();
                ev.read_line(&mut l).unwrap();
                if let Some(json) = l.strip_prefix("data: ") {
                    return serde_json::from_str(json.trim()).unwrap();
                }
            }
        };
        assert!(next_event(&mut ev).timer.is_none());
        request(
            s.get_mut(),
            "PUT",
            "/v1/timer",
            Some(&paired.token),
            r#"{"action":"sleep","dueUnix":1766000600}"#,
        );
        assert_eq!(response(&mut s).0, 204);
        assert_eq!(next_event(&mut ev).timer.unwrap().due_unix, 1_766_000_600);
        agent.stop();
    }

    #[test]
    fn going_to_sleep_ends_streams_and_refuses_requests() {
        let (agent, port, fp) = start();
        let open = agent
            .on_helper_request("pair.open", &serde_json::json!({}))
            .unwrap();
        let qr = QrPayload::parse(open["uri"].as_str().unwrap()).unwrap();
        let mut s = BufReader::new(client(port, &fp));
        request(
            s.get_mut(),
            "POST",
            "/v1/pair",
            None,
            &format!(r#"{{"secret":"{}","name":"Pixel"}}"#, qr.secret),
        );
        let (code, body) = response(&mut s);
        assert_eq!(code, 200, "{body}");
        let token = serde_json::from_str::<PairResponse>(&body).unwrap().token;

        let mut ev = BufReader::new(client(port, &fp));
        request(ev.get_mut(), "GET", "/v1/events", Some(&token), "");
        let mut first = String::new();
        while !first.starts_with("data: ") {
            first.clear();
            ev.read_line(&mut first).unwrap();
        }
        let asleep = std::time::Instant::now();
        agent.suspending();
        // The stream closes at once rather than after the phone's 60 s read timeout.
        let mut rest = Vec::new();
        let _ = ev.read_to_end(&mut rest);
        assert!(
            asleep.elapsed() < Duration::from_secs(3),
            "{:?}",
            asleep.elapsed()
        );

        let mut s = BufReader::new(client(port, &fp));
        request(s.get_mut(), "GET", "/v1/state", Some(&token), "");
        assert_eq!(
            response(&mut s),
            (
                503,
                r#"{"error":"sleeping","message":"The PC is going to sleep"}"#.into()
            )
        );
        agent.resumed();
        let mut s = BufReader::new(client(port, &fp));
        request(s.get_mut(), "GET", "/v1/state", Some(&token), "");
        assert_eq!(response(&mut s).0, 200);
        agent.stop();
    }

    #[test]
    fn audio_is_paired_live_and_ends_on_suspend() {
        use crate::agent::tests::FakeHelper;
        let (agent, port, fp) = start();
        let open = agent
            .on_helper_request("pair.open", &serde_json::json!({}))
            .unwrap();
        let qr = QrPayload::parse(open["uri"].as_str().unwrap()).unwrap();
        let mut s = BufReader::new(client(port, &fp));
        request(
            s.get_mut(),
            "POST",
            "/v1/pair",
            None,
            &format!(r#"{{"secret":"{}","name":"Pixel"}}"#, qr.secret),
        );
        let token = serde_json::from_str::<PairResponse>(&response(&mut s).1)
            .unwrap()
            .token;
        request(s.get_mut(), "GET", "/v1/audio", None, "");
        assert_eq!(response(&mut s).0, 401);
        request(s.get_mut(), "GET", "/v1/audio", Some(&token), "");
        assert_eq!(response(&mut s).0, 503);
        let h = Arc::new(FakeHelper::default());
        agent.set_helper(Some(h.clone()));
        request(s.get_mut(), "GET", "/v1/audio?mute=1", Some(&token), "");
        let mut head = String::new();
        while !head.ends_with("\r\n\r\n") {
            assert_ne!(s.read_line(&mut head).unwrap(), 0);
        }
        assert!(head.starts_with("HTTP/1.1 200 ") && !head.contains("Content-Length"));
        assert_eq!(h.notes.lock().unwrap().last().unwrap().1["mute"], true);
        let expected =
            crate::nightlight::unhex_fixture(include_str!("../../protocol/fixtures/audio.hex"));
        let event = serde_json::json!({"rate":8000,"pcm":crate::proto::base64(&expected[8..])});
        let version = agent.version();
        agent.on_helper_event("audio", event.clone());
        let mut actual = vec![0; expected.len()];
        s.read_exact(&mut actual).unwrap();
        assert_eq!(actual, expected);
        assert_eq!(agent.version(), version);
        agent.suspending();
        agent.on_helper_event("audio", event);
        let mut rest = vec![];
        let _ = s.read_to_end(&mut rest);
        assert!(rest.is_empty());
        assert_eq!(h.notes.lock().unwrap().last().unwrap().0, "audio.stop");
        agent.stop();
    }

    #[test]
    fn input_frames_reach_the_helper() {
        use crate::agent::tests::FakeHelper;
        let (agent, port, fp) = start();
        let open = agent
            .on_helper_request("pair.open", &serde_json::json!({}))
            .unwrap();
        let qr = QrPayload::parse(open["uri"].as_str().unwrap()).unwrap();
        let mut s = BufReader::new(client(port, &fp));
        request(
            s.get_mut(),
            "POST",
            "/v1/pair",
            None,
            &format!(r#"{{"secret":"{}","name":"Pixel"}}"#, qr.secret),
        );
        let paired: PairResponse = serde_json::from_str(&response(&mut s).1).unwrap();
        let h = Arc::new(FakeHelper::default());
        agent.set_helper(Some(h.clone()));
        let mut c = BufReader::new(client(port, &fp));
        // The first frames follow the head at once, before the 101 is read.
        let frames = crate::nightlight::unhex_fixture(include_str!(
            "../../protocol/fixtures/input-frames.hex"
        ));
        write!(
            c.get_mut(),
            "GET /v1/input HTTP/1.1\r\nAuthorization: Bearer {}\r\nUpgrade: pc-input\r\nConnection: Upgrade\r\nPc-Input-Acks: 1\r\n\r\n",
            paired.token
        )
        .unwrap();
        c.get_mut().write_all(&frames).unwrap();
        c.get_mut().flush().unwrap();
        let mut head = String::new();
        while !head.ends_with("\r\n\r\n") {
            c.read_line(&mut head).unwrap();
        }
        assert!(head.starts_with("HTTP/1.1 101 Switching Protocols\r\n"));
        assert!(head.contains("Pc-Input-Acks: 1\r\n"));
        let want: Vec<crate::input::Input> =
            serde_json::from_str(include_str!("../../protocol/fixtures/input-frames.json"))
                .unwrap();
        let inputs = || -> Vec<crate::input::Input> {
            h.calls
                .lock()
                .unwrap()
                .iter()
                .filter(|(op, _)| op == "input")
                .flat_map(|(_, a)| {
                    serde_json::from_value::<Vec<crate::input::Input>>(a.clone()).unwrap()
                })
                .collect()
        };
        let mut waited = 0;
        while inputs().len() < want.len() - 1 {
            waited += 1;
            assert!(waited < 400, "the frames did not arrive");
            std::thread::sleep(Duration::from_millis(5));
        }
        assert_eq!(inputs(), want[1..]);
        // Every batch read was answered: Windows took them all.
        let acks: serde_json::Value =
            serde_json::from_str(include_str!("../../protocol/fixtures/input-acks.json")).unwrap();
        let (taken, refused) = (
            acks["taken"].as_u64().unwrap() as u8,
            acks["refused"].as_u64().unwrap() as u8,
        );
        c.get_ref()
            .sock
            .set_read_timeout(Some(Duration::from_millis(300)))
            .unwrap();
        let mut answered = Vec::new();
        let mut b = [0u8; 1];
        while c.read_exact(&mut b).is_ok() {
            answered.push(b[0]);
        }
        assert!(!answered.is_empty() && answered.iter().all(|&a| a == taken));
        c.get_ref()
            .sock
            .set_read_timeout(Some(Duration::from_secs(10)))
            .unwrap();
        // A ping alone is answered too, so the phone can tell the stream is alive.
        c.get_mut().write_all(&[0]).unwrap();
        c.get_mut().flush().unwrap();
        c.read_exact(&mut b).unwrap();
        assert_eq!(b[0], taken);
        // Windows refusing a click comes back as the refused byte.
        *h.input_taken.lock().unwrap() = Some(false);
        c.get_mut().write_all(&[3, 1]).unwrap();
        c.get_mut().flush().unwrap();
        c.read_exact(&mut b).unwrap();
        assert_eq!(b[0], refused);
        agent.stop();
    }

    #[test]
    fn forwarded_tls_still_requires_the_windows_pairing() {
        let target: serde_json::Value =
            serde_json::from_str(include_str!("../../protocol/fixtures/relay-target.json"))
                .unwrap();
        assert_eq!(target["port"], crate::proto::PORT);
        assert!(allowed(target["host"].as_str().unwrap().parse().unwrap()));
        let (agent, port, fp) = start();
        let qr = agent
            .on_helper_request("pair.open", &serde_json::json!({}))
            .unwrap();
        let secret = QrPayload::parse(qr["uri"].as_str().unwrap())
            .unwrap()
            .secret;
        let mut direct = BufReader::new(client(port, &fp));
        request(
            direct.get_mut(),
            "POST",
            "/v1/pair",
            None,
            &format!(r#"{{"secret":"{secret}","name":"Pixel"}}"#),
        );
        let pair: PairResponse = serde_json::from_str(&response(&mut direct).1).unwrap();

        let relay = TcpListener::bind("127.0.0.1:0").unwrap();
        let via = relay.local_addr().unwrap().port();
        std::thread::spawn(move || {
            let (mut outer, _) = relay.accept().unwrap();
            let mut inner = TcpStream::connect(("127.0.0.1", port)).unwrap();
            let mut from_phone = outer.try_clone().unwrap();
            let mut to_pc = inner.try_clone().unwrap();
            std::thread::spawn(move || {
                let _ = std::io::copy(&mut from_phone, &mut to_pc);
                let _ = to_pc.shutdown(std::net::Shutdown::Write);
            });
            let _ = std::io::copy(&mut inner, &mut outer);
        });
        let mut phone = BufReader::new(client(via, &fp));
        request(phone.get_mut(), "GET", "/v1/state", Some("relay-only"), "");
        assert_eq!(response(&mut phone).0, 401);
        request(phone.get_mut(), "GET", "/v1/state", Some(&pair.token), "");
        assert_eq!(response(&mut phone).0, 200);
        agent.stop();
    }

    #[test]
    fn wrong_certificate_is_refused_by_the_phone() {
        let (_agent, port, _) = start();
        let mut s = client(port, &"00".repeat(32));
        let wrote = s
            .write_all(b"GET /v1/state HTTP/1.1\r\n\r\n")
            .and_then(|_| s.flush());
        let mut buf = [0u8; 1];
        assert!(wrote.is_err() || s.read(&mut buf).is_err());
    }

    #[test]
    fn bad_requests_get_an_answer_and_a_close() {
        let (_agent, port, fp) = start();
        let mut s = BufReader::new(client(port, &fp));
        s.get_mut()
            .write_all(b"POST /v1/pair HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n")
            .unwrap();
        s.get_mut().flush().unwrap();
        assert_eq!(response(&mut s).0, 501);
    }

    #[test]
    fn only_home_and_tailnet_peers() {
        for ok in [
            "127.0.0.1",
            "192.168.31.20",
            "10.1.2.3",
            "172.16.0.1",
            "169.254.1.1",
            "100.64.0.1",
            "100.127.255.254",
            "::1",
            "fd7a:115c:a1e0::1",
            "fe80::1",
            "::ffff:192.168.1.2",
        ] {
            assert!(allowed(ok.parse().unwrap()), "{ok}");
        }
        for no in [
            "8.8.8.8",
            "100.128.0.1",
            "100.63.255.255",
            "172.32.0.1",
            "2001:db8::1",
            "::ffff:8.8.8.8",
        ] {
            assert!(!allowed(no.parse().unwrap()), "{no}");
        }
    }
}
