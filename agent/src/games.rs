//! Games (SPEC 1.40). The phone can select a numeric Steam app ID, never a command or a path.
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Profile {
    pub hz: Option<u32>,
    pub hdr: Option<bool>,
    pub output: Option<String>,
    pub mic_muted: Option<bool>,
    #[serde(default)]
    pub discord_mute: bool,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", tag = "action", deny_unknown_fields)]
pub enum Command {
    Launch {
        id: String,
        profile: Option<Profile>,
    },
    ScreenTime {
        enabled: bool,
    },
}

pub fn game_id(s: &str) -> bool {
    !s.starts_with('0')
        && s.len() <= 10
        && s != "228980"
        && s.bytes().all(|b| b.is_ascii_digit())
        && s.parse::<u32>().is_ok()
}

impl Command {
    pub fn checked(args: Value) -> Result<Self, String> {
        let invalid = "Invalid games request";
        let cmd: Self = serde_json::from_value(args).map_err(|_| invalid)?;
        if let Self::Launch { id, profile } = &cmd
            && (!game_id(id)
                || profile.as_ref().is_some_and(|p| {
                    p.hz.is_some_and(|hz| !(1..=2000).contains(&hz))
                        || p.output
                            .as_ref()
                            .is_some_and(|v| v.is_empty() || v.len() > 1024 || v.contains('\0'))
                }))
        {
            return Err(invalid.into());
        }
        Ok(cmd)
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
        let c = Command::checked(serde_json::from_slice(&req.body).unwrap_or_default())
            .map_err(|e| Response::error(400, "bad_request", &e))?;
        json!(c)
    };
    let helper = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let result = helper
        .call("games", args)
        .map_err(|e| Response::error(409, "games", &e))?;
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
            assert_eq!(op, "games");
            if args.is_null() {
                Ok(
                    serde_json::from_str(include_str!("../../protocol/fixtures/games.json"))
                        .unwrap(),
                )
            } else {
                Command::checked(args)?;
                Ok(json!({}))
            }
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn only_paired_phone_and_numeric_game_id() {
        let r = rig();
        let path = "/v1/games";
        assert_eq!(r.send("GET", path, None, "").status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        r.agent.set_helper(Some(Arc::new(Helper)));
        let body: Value = serde_json::from_slice(&r.ok("GET", path, "").body).unwrap();
        assert_eq!(body["games"][0]["id"], "100");
        for text in [
            include_str!("../../protocol/fixtures/game-launch.json"),
            include_str!("../../protocol/fixtures/game-launch-discord.json"),
            include_str!("../../protocol/fixtures/game-time.json"),
            r#"{"action":"launch","id":"100"}"#,
        ] {
            assert_eq!(r.send("POST", path, None, text).status, 401);
            assert_eq!(r.ok("POST", path, text).status, 200);
        }
        for bad in [
            json!({"action":"launch","id":"steam://run/1"}),
            json!({"action":"launch","id":"0"}),
            json!({"action":"launch","id":"228980"}),
            json!({"action":"launch","id":"100","profile":{"hz":0}}),
            json!({"action":"launch","id":"100","profile":{"output":"x\0y"}}),
            json!({"action":"launch","id":"100","args":"--help"}),
            json!({"action":"screenTime","enabled":"on"}),
        ] {
            assert_eq!(r.ok("POST", path, &bad.to_string()).status, 400);
        }
    }
}
