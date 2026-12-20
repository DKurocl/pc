//! Actions use a process's creation time as well as its PID. A newly started app must never
//! inherit an action confirmed for a different process that happened to have the same PID.
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub enum Priority {
    Low,
    BelowNormal,
    Normal,
    AboveNormal,
}

#[derive(Serialize, Deserialize, Debug)]
#[serde(tag = "action", rename_all = "camelCase", deny_unknown_fields)]
pub enum Command {
    Priority { id: String, level: Priority },
    Close { id: String },
    EndHung { id: String },
    CloseOthers { id: String, targets: Vec<String> },
}

pub fn identity(s: &str) -> Option<(u32, u64)> {
    let (pid, start) = s.split_once(':')?;
    let pid = pid.parse::<u32>().ok()?;
    let start = start.parse::<u64>().ok()?;
    (pid > 4 && start > 0 && format!("{pid}:{start}") == s).then_some((pid, start))
}

impl Command {
    pub fn checked(args: Value) -> Result<Self, String> {
        let bad = "Invalid process action";
        let c: Self = serde_json::from_value(args).map_err(|_| bad)?;
        let id = match &c {
            Self::CloseOthers { id, targets } => {
                let mut seen = std::collections::HashSet::new();
                if targets.is_empty()
                    || targets.len() > 256
                    || targets
                        .iter()
                        .any(|s| s == id || identity(s).is_none() || !seen.insert(s))
                {
                    return Err(bad.into());
                }
                id
            }
            Self::Priority { id, .. } | Self::Close { id } | Self::EndHung { id } => id,
        };
        identity(id).ok_or(bad)?;
        Ok(c)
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
    let h = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let result = h
        .call("processes", args)
        .map_err(|e| Response::error(409, "process", &e))?;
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
            assert_eq!(op, "processes");
            if !args.is_null() {
                Command::checked(args)?;
            }
            Ok(
                serde_json::from_str(include_str!("../../protocol/fixtures/processes.json"))
                    .unwrap(),
            )
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn only_selected_processes_in_the_signed_in_session() {
        let r = rig();
        let path = "/v1/processes";
        assert_eq!(r.send("GET", path, None, "").status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        r.agent.set_helper(Some(Arc::new(Helper)));
        let body: Value = serde_json::from_slice(&r.ok("GET", path, "").body).unwrap();
        assert_eq!(body["items"][0]["name"], "Racing.exe");
        for text in [
            include_str!("../../protocol/fixtures/process-priority.json"),
            include_str!("../../protocol/fixtures/process-close.json"),
            include_str!("../../protocol/fixtures/process-hung.json"),
            include_str!("../../protocol/fixtures/process-others.json"),
        ] {
            assert_eq!(r.send("POST", path, None, text).status, 401);
            assert_eq!(r.ok("POST", path, text).status, 200);
        }
        for bad in [
            json!({"action":"close","id":"4:1"}),
            json!({"action":"close","id":"100:0"}),
            json!({"action":"priority","id":"100:1","level":"realtime"}),
            json!({"action":"close","id":"100:1","force":true}),
            json!({"action":"endHung","id":"100"}),
            json!({"action":"closeOthers","id":"100:1","targets":["100:1"]}),
            json!({"action":"closeOthers","id":"100:1","targets":["101:1","101:1"]}),
            json!({"action":"closeOthers","id":"100:1","targets":[]}),
        ] {
            assert_eq!(r.ok("POST", path, &bad.to_string()).status, 400);
        }
    }
}
