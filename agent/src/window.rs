//! Paired window controls. A POST only targets one window from the current desktop.
use crate::agent::Agent;
use crate::http::{Request, Response};
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Serialize, Deserialize, Debug, Clone, Copy, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub enum Action {
    Focus,
    Minimize,
    Maximize,
    Restore,
    Close,
    Left,
    Right,
    TopLeft,
    TopRight,
    BottomLeft,
    BottomRight,
    Move,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Change {
    pub id: String,
    pub action: Action,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub monitor: Option<String>,
}

impl Change {
    fn valid(&self) -> bool {
        self.id.split_once(':').is_some_and(|(window, process)| {
            window.parse::<usize>().is_ok_and(|n| n > 0)
                && process.parse::<u32>().is_ok_and(|n| n > 0)
        }) && match &self.monitor {
            Some(name) => self.action == Action::Move && !name.is_empty() && name.len() <= 64,
            None => self.action != Action::Move,
        }
    }
}

pub fn serve(agent: &Agent, req: &Request) -> Result<Response, Response> {
    let args = if req.method == "POST" {
        let change = serde_json::from_slice::<Change>(&req.body)
            .ok()
            .filter(Change::valid)
            .ok_or_else(|| Response::error(400, "bad_request", "Invalid window action"))?;
        serde_json::json!(change)
    } else {
        Value::Null
    };
    let helper = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let list = helper
        .call("windows", args)
        .map_err(|e| Response::error(409, "window_unavailable", &e))?;
    Ok(Response::json(200, &list))
}

#[cfg(test)]
mod tests {
    use crate::agent::{HelperLink, tests::rig};
    use serde_json::Value;
    use std::sync::{Arc, Mutex};

    const WINDOWS: &str = include_str!("../../protocol/fixtures/windows.json");
    const SNAP: &str = include_str!("../../protocol/fixtures/windows-snap.json");
    const MOVE: &str = include_str!("../../protocol/fixtures/windows-move.json");
    const CLOSE: &str = include_str!("../../protocol/fixtures/windows-close.json");

    #[derive(Default)]
    struct Windows(Mutex<Vec<Value>>);

    impl HelperLink for Windows {
        fn call(&self, op: &str, args: Value) -> Result<Value, String> {
            assert_eq!(op, "windows");
            if args["id"] == "777:222" {
                return Err("That window closed".into());
            }
            self.0.lock().unwrap().push(args);
            Ok(serde_json::from_str(WINDOWS).unwrap())
        }

        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn lists_and_changes_require_pairing_and_a_live_window() {
        let r = rig();
        let path = "/v1/windows";
        assert_eq!(r.send("GET", path, None, "").status, 401);
        assert_eq!(r.send("POST", path, None, CLOSE).status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        let h = Arc::new(Windows::default());
        r.agent.set_helper(Some(h.clone()));
        let list = r.ok("GET", path, "");
        assert_eq!(list.status, 200);
        assert_eq!(
            serde_json::from_slice::<Value>(&list.body).unwrap(),
            serde_json::from_str::<Value>(WINDOWS).unwrap()
        );
        for change in [SNAP, MOVE, CLOSE] {
            assert_eq!(r.ok("POST", path, change).status, 200);
            assert_eq!(
                h.0.lock().unwrap().last().unwrap(),
                &serde_json::from_str::<Value>(change).unwrap()
            );
        }
        assert_eq!(
            r.ok("POST", path, &CLOSE.replace("1028:2084", "777:222"))
                .status,
            409
        );
        for bad in [
            CLOSE.replace("close", "kill"),
            CLOSE.replace("close", "move"),
            CLOSE.replace("1028:2084", "0:2084"),
            MOVE.replace("move", "left"),
        ] {
            assert_eq!(r.ok("POST", path, &bad).status, 400);
        }
        assert_eq!(h.0.lock().unwrap().len(), 4);
    }
}
