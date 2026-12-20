//! On-demand plain text only. Nothing from this endpoint is part of state, events, logs or files.
use crate::agent::Agent;
use crate::http::{Request, Response};
use serde::{Deserialize, Serialize};

pub const LIMIT: usize = 8192;

#[derive(Serialize, Deserialize)]
#[serde(tag = "action", rename_all = "lowercase", deny_unknown_fields)]
pub enum Command {
    Read {},
    Selection {},
    Write { text: String },
}

pub fn valid(text: &str) -> bool {
    !text.is_empty() && !text.contains('\0') && text.encode_utf16().count() <= LIMIT
}

pub fn serve(agent: &Agent, req: &Request) -> Result<Response, Response> {
    let command: Command = serde_json::from_slice(&req.body)
        .map_err(|_| Response::error(400, "bad_request", "Invalid clipboard action"))?;
    if let Command::Write { text } = &command
        && !valid(text)
    {
        return Err(Response::error(
            400,
            "bad_request",
            "Use 1 to 8192 characters of plain text",
        ));
    }
    let helper = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let result = helper
        .call("clipboard", serde_json::json!(&command))
        .map_err(|e| Response::error(409, "clipboard_unavailable", &e))?;
    if matches!(command, Command::Write { .. }) {
        return Ok(Response::empty(204));
    }
    let text = result["text"]
        .as_str()
        .filter(|s| valid(s))
        .ok_or_else(|| Response::error(409, "no_text", "No supported text is available"))?;
    Ok(Response::json(200, &serde_json::json!({"text":text})))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::{HelperLink, tests::rig};
    use serde_json::Value;
    use std::sync::{Arc, Mutex};

    const REPLY: &str = include_str!("../../protocol/fixtures/clipboard.json");
    const SELECT: &str = include_str!("../../protocol/fixtures/clipboard-selection.json");
    const WRITE: &str = include_str!("../../protocol/fixtures/clipboard-write.json");

    #[derive(Default)]
    struct Clips(Mutex<Vec<Value>>);

    impl HelperLink for Clips {
        fn call(&self, op: &str, args: Value) -> Result<Value, String> {
            assert_eq!(op, "clipboard");
            self.0.lock().unwrap().push(args);
            Ok(serde_json::from_str(REPLY).unwrap())
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn plain_text_is_paired_and_never_pushed_in_state() {
        let r = rig();
        let path = "/v1/clipboard";
        assert_eq!(r.send("POST", path, None, SELECT).status, 401);
        assert_eq!(r.ok("POST", path, WRITE).status, 503);
        let h = Arc::new(Clips::default());
        r.agent.set_helper(Some(h.clone()));
        let version = r.agent.version();
        for body in [r#"{"action":"read"}"#, SELECT] {
            let response = r.ok("POST", path, body);
            assert_eq!(response.status, 200);
            assert_eq!(String::from_utf8(response.body).unwrap(), REPLY.trim());
        }
        assert_eq!(r.ok("POST", path, WRITE).status, 204);
        for body in [
            r#"{"action":"write","text":""}"#,
            r#"{"action":"write","text":"a\u0000b"}"#,
            r#"{"action":"read","text":"extra"}"#,
        ] {
            assert_eq!(r.ok("POST", path, body).status, 400);
        }
        assert_eq!(r.agent.version(), version);
        let calls = h.0.lock().unwrap();
        assert_eq!(calls.len(), 3);
        assert_eq!(calls[1], serde_json::from_str::<Value>(SELECT).unwrap());
        assert_eq!(calls[2], serde_json::from_str::<Value>(WRITE).unwrap());
    }

    #[test]
    fn limit_matches_android_utf16() {
        assert!(valid(&"🚀".repeat(LIMIT / 2)));
        assert!(!valid(&"🚀".repeat(LIMIT / 2 + 1)));
    }
}
