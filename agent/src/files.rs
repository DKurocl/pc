//! Paths stay in the signed-in helper. A phone sees only the opaque IDs it was given.
use crate::{
    agent::Agent,
    http::{Request, Response},
    proto::unbase64,
};
use serde::{Deserialize, Serialize};

pub const CHUNK: usize = 256 * 1024;
pub const PAGE: usize = 60;

#[derive(Deserialize, Serialize, Debug, Clone, Copy, PartialEq)]
#[serde(rename_all = "lowercase")]
pub enum Sort {
    Name,
    Newest,
    Largest,
}

#[derive(Deserialize, Serialize)]
#[serde(tag = "action", rename_all = "lowercase", deny_unknown_fields)]
pub enum Command {
    Camera {},
    List {
        folder: String,
        sort: Sort,
        page: u32,
    },
    Read {
        id: String,
        offset: u64,
    },
    Recycle {
        id: String,
        confirm: bool,
    },
}

pub fn token(s: &str) -> bool {
    s.len() == 32 && s.bytes().all(|b| b.is_ascii_hexdigit())
}

impl Command {
    fn valid(&self) -> bool {
        match self {
            Self::Camera {} => true,
            Self::List { folder, page, .. } => {
                *page < 1000
                    && (matches!(
                        folder.as_str(),
                        "home" | "downloads" | "screenshots" | "recent" | "videos" | "camera"
                    ) || token(folder))
            }
            Self::Read { id, .. } => token(id),
            Self::Recycle { id, confirm } => *confirm && token(id),
        }
    }
}

pub fn serve(agent: &Agent, req: &Request, phone: &str) -> Result<Response, Response> {
    let cmd: Command = serde_json::from_slice(&req.body)
        .ok()
        .filter(Command::valid)
        .ok_or_else(|| Response::error(400, "bad_request", "Select an item from Files"))?;
    let h = agent
        .helper()
        .ok_or_else(|| Response::error(503, "not_signed_in", "Sign in on the PC"))?;
    let reply = h
        .call("files", serde_json::json!({"phone":phone,"command":&cmd}))
        .map_err(|m| Response::error(409, "files", &m))?;
    match cmd {
        Command::List { .. } => Ok(Response::json(200, &reply)),
        Command::Camera {} | Command::Recycle { .. } => Ok(Response::empty(204)),
        Command::Read { .. } => {
            let body = reply["data"]
                .as_str()
                .and_then(unbase64)
                .filter(|b| b.len() <= CHUNK)
                .ok_or_else(|| Response::error(500, "files", "Invalid file block"))?;
            Ok(Response {
                status: 200,
                content_type: "application/octet-stream",
                body,
            })
        }
    }
}

#[cfg(test)]
mod tests {
    use crate::agent::{HelperLink, tests::rig};
    use serde_json::{Value, json};
    use std::sync::Arc;
    const CAMERA: &str = include_str!("../../protocol/fixtures/files-camera.json");
    const ROLL: &str = include_str!("../../protocol/fixtures/files-camera-list.json");
    const LIST: &str = include_str!("../../protocol/fixtures/files-list.json");
    const READ: &str = include_str!("../../protocol/fixtures/files-read.json");
    const RECYCLE: &str = include_str!("../../protocol/fixtures/files-recycle.json");

    struct Helper;
    impl HelperLink for Helper {
        fn call(&self, op: &str, args: Value) -> Result<Value, String> {
            assert_eq!(op, "files");
            assert!(!args["phone"].as_str().unwrap().is_empty());
            Ok(match args["command"]["action"].as_str().unwrap() {
                "list" if args["command"]["folder"] == "camera" => serde_json::from_str(
                    include_str!("../../protocol/fixtures/files-camera-roll.json"),
                )
                .unwrap(),
                "list" => serde_json::from_str(include_str!("../../protocol/fixtures/files.json"))
                    .unwrap(),
                "read" => json!({"data":"AAECAw=="}),
                "camera" | "recycle" => json!({}),
                _ => unreachable!(),
            })
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn only_paired_opaque_references_and_confirmed_recycling() {
        let r = rig();
        let path = "/v1/files";
        for body in [LIST, READ, RECYCLE, CAMERA, ROLL] {
            assert_eq!(r.send("POST", path, None, body).status, 401);
            assert_eq!(r.ok("POST", path, body).status, 503);
        }
        r.agent.set_helper(Some(Arc::new(Helper)));
        assert_eq!(r.ok("POST", path, READ).body, [0, 1, 2, 3]);
        assert_eq!(r.ok("POST", path, RECYCLE).status, 204);
        let listing: Value = serde_json::from_slice(&r.ok("POST", path, LIST).body).unwrap();
        assert_eq!(listing["items"][0]["name"], "Report.pdf");
        assert_eq!(r.ok("POST", path, CAMERA).status, 204);
        let roll: Value = serde_json::from_slice(&r.ok("POST", path, ROLL).body).unwrap();
        assert_eq!(roll["items"][0]["recycle"], json!(false));
        for bad in [
            json!({"action":"camera","capture":true}).to_string(),
            json!({"action":"camera","uri":"another:"}).to_string(),
            LIST.replace("downloads", "../private"),
            READ.replace("262144", "-1"),
            READ.replace("0123456789abcdef0123456789abcdef", "C:/file.txt"),
            RECYCLE.replace("true", "false"),
            RECYCLE.replace("recycle", "delete"),
        ] {
            assert_eq!(r.ok("POST", path, &bad).status, 400);
        }
    }
}
