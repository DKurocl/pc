//! Game tools in the unlocked desktop session. No paths, argument lists or executable names in requests.
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

#[derive(Debug, Serialize, Deserialize)]
#[serde(tag = "action", rename_all = "camelCase", deny_unknown_fields)]
pub enum Action {
    Run { id: String, confirm: bool },
    Reset { confirm: bool },
    Settings {},
    GameMode { enabled: bool },
    Frames {},
}

impl Action {
    pub fn checked(value: Value) -> Result<Self, String> {
        let bad = "Invalid game tool request";
        let a: Self = serde_json::from_value(value).map_err(|_| bad)?;
        match &a {
            Self::Run { id, confirm }
                if !confirm || id.len() != 32 || !id.bytes().all(|b| b.is_ascii_hexdigit()) =>
            {
                Err(bad.into())
            }
            Self::Reset { confirm: false } => Err(bad.into()),
            _ => Ok(a),
        }
    }
}

pub fn serve(
    agent: &crate::agent::Agent,
    req: &crate::http::Request,
) -> Result<crate::http::Response, crate::http::Response> {
    use crate::http::Response;
    let args = if req.method == "GET" {
        Value::Null
    } else {
        let c = Action::checked(serde_json::from_slice(&req.body).unwrap_or_default())
            .map_err(|e| Response::error(400, "bad_request", &e))?;
        json!(c)
    };
    let h = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let result = h
        .call("game.tools", args)
        .map_err(|e| Response::error(409, "game_tool", &e))?;
    Ok(Response::json(200, &result))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::{HelperLink, tests::rig};
    use std::sync::Arc;

    struct Helper;
    impl HelperLink for Helper {
        fn call(&self, op: &str, args: Value) -> Result<Value, String> {
            assert_eq!(op, "game.tools");
            if args.is_null() {
                return Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/game-tools.json"
                ))
                .unwrap());
            }
            Action::checked(args)?;
            Ok(json!({}))
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn paired_and_confirmed_only() {
        let r = rig();
        let path = "/v1/game-tools";
        assert_eq!(r.send("GET", path, None, "").status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        r.agent.set_helper(Some(Arc::new(Helper)));
        assert_eq!(r.ok("GET", path, "").status, 200);
        for text in [
            include_str!("../../protocol/fixtures/game-tools-run.json"),
            include_str!("../../protocol/fixtures/game-tools-reset.json"),
            include_str!("../../protocol/fixtures/game-tools-mode.json"),
            r#"{"action":"settings"}"#,
            r#"{"action":"frames"}"#,
        ] {
            assert_eq!(r.send("POST", path, None, text).status, 401);
            assert_eq!(r.ok("POST", path, text).status, 200);
        }
        for bad in [
            json!({"action":"run","id":"C:\\game.exe","confirm":true}),
            json!({"action":"run","id":"a".repeat(32),"confirm":false}),
            json!({"action":"run","id":"a".repeat(32),"confirm":true,"args":"--test"}),
            json!({"action":"reset","confirm":false}),
            json!({"action":"reset"}),
            json!({"action":"frames","exe":"test"}),
            json!({"action":"gameMode","enabled":"1"}),
        ] {
            assert_eq!(r.ok("POST", path, &bad.to_string()).status, 400);
        }
    }
}
