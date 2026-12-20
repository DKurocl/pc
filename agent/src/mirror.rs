//! One frame per authenticated call. Windows never captures ahead of the phone or stores an image.
use crate::agent::Agent;
use crate::http::{Request, Response};
use crate::proto::unbase64;
use serde::{Deserialize, Serialize};

#[derive(Deserialize, Serialize)]
#[serde(tag = "action", rename_all = "lowercase", deny_unknown_fields)]
pub enum Command {
    Windows,
    Ocr {
        window: String,
    },
    /// Empty window means the primary display. A nonempty ID identifies a window and its process.
    Frame {
        window: String,
        full: bool,
    },
    /// Fractions of the displayed image, from 0 through 65535 inclusive on each axis.
    Tap {
        window: String,
        x: u16,
        y: u16,
    },
}

pub fn serve(agent: &Agent, req: &Request) -> Result<Response, Response> {
    let cmd: Command = serde_json::from_slice(&req.body)
        .map_err(|_| Response::error(400, "bad_request", "Invalid mirror request"))?;
    let helper = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let result = helper
        .call("mirror", serde_json::json!(&cmd))
        .map_err(|e| Response::error(409, "mirror", &e))?;
    Ok(match cmd {
        Command::Windows | Command::Ocr { .. } => Response::json(200, &result),
        Command::Tap { .. } => Response::empty(204),
        Command::Frame { .. } => Response {
            status: 200,
            content_type: "image/jpeg",
            body: result["jpeg"]
                .as_str()
                .and_then(unbase64)
                .ok_or_else(|| Response::error(500, "mirror", "No picture from the PC"))?,
        },
    })
}

#[cfg(test)]
mod tests {
    use crate::agent::{HelperLink, tests::rig};
    use serde_json::{Value, json};
    use std::sync::Arc;

    const FRAME: &str = include_str!("../../protocol/fixtures/mirror-frame.json");
    const OCR: &str = include_str!("../../protocol/fixtures/mirror-ocr.json");
    const TAP: &str = include_str!("../../protocol/fixtures/mirror-tap.json");
    const WINDOWS: &str = include_str!("../../protocol/fixtures/mirror-windows.json");

    struct Mirror(bool);

    impl HelperLink for Mirror {
        fn call(&self, op: &str, args: Value) -> Result<Value, String> {
            assert_eq!(op, "mirror");
            if !self.0 {
                return Err("Unlock the PC".into());
            }
            if args == serde_json::from_str::<Value>(FRAME).unwrap() {
                Ok(json!({"jpeg": "/9j/2Q=="}))
            } else if args == serde_json::from_str::<Value>(OCR).unwrap() {
                Ok(json!({"text":"Notes"}))
            } else if args == serde_json::from_str::<Value>(TAP).unwrap() {
                Ok(json!({}))
            } else {
                assert_eq!(args, json!({"action":"windows"}));
                Ok(serde_json::from_str(WINDOWS).unwrap())
            }
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn only_a_paired_phone_can_see_or_tap_an_unlocked_desktop() {
        let r = rig();
        let path = "/v1/mirror";
        assert_eq!(r.send("POST", path, None, FRAME).status, 401);
        assert_eq!(r.ok("POST", path, FRAME).status, 503);
        r.agent.set_helper(Some(Arc::new(Mirror(false))));
        for req in [FRAME, TAP, OCR] {
            assert_eq!(r.ok("POST", path, req).status, 409);
        }
        r.agent.set_helper(Some(Arc::new(Mirror(true))));
        let jpeg = r.ok("POST", path, FRAME);
        assert_eq!(jpeg.content_type, "image/jpeg");
        assert_eq!(jpeg.body, [255, 216, 255, 217]);
        let list = r.ok("POST", path, r#"{"action":"windows"}"#);
        assert_eq!(
            serde_json::from_slice::<Value>(&list.body).unwrap(),
            serde_json::from_str::<Value>(WINDOWS).unwrap()
        );
        assert_eq!(r.ok("POST", path, TAP).status, 204);
        assert_eq!(
            serde_json::from_slice::<Value>(&r.ok("POST", path, OCR).body).unwrap()["text"],
            "Notes"
        );
        for bad in ["65536", "-1", "1.5", "null"] {
            assert_eq!(r.ok("POST", path, &TAP.replace("65535", bad)).status, 400);
        }
    }
}
