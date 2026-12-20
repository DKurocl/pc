//! The PC Agent service: the HTTPS server, pairing, timers, power, DNS-SD and the tray helper's supervisor.

use super::session::Supervisor;
use crate::agent::{Agent, System};
use crate::link::{Handler, Link};
use crate::proto::{Addresses, PORT, TimerAction, WakeInfo};
use crate::tls::Identity;
use serde_json::Value;
use std::net::TcpListener;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use windows::Win32::Foundation::{ERROR_CALL_NOT_IMPLEMENTED, HANDLE, NO_ERROR};
use windows::Win32::System::Services::{
    RegisterServiceCtrlHandlerExW, SERVICE_ACCEPT_POWEREVENT, SERVICE_ACCEPT_SESSIONCHANGE,
    SERVICE_ACCEPT_STOP, SERVICE_CONTROL_INTERROGATE, SERVICE_CONTROL_POWEREVENT,
    SERVICE_CONTROL_SESSIONCHANGE, SERVICE_CONTROL_STOP, SERVICE_RUNNING, SERVICE_START_PENDING,
    SERVICE_STATUS, SERVICE_STATUS_CURRENT_STATE, SERVICE_STATUS_HANDLE, SERVICE_STOP_PENDING,
    SERVICE_STOPPED, SERVICE_TABLE_ENTRYW, SERVICE_WIN32_OWN_PROCESS, SetServiceStatus,
    StartServiceCtrlDispatcherW,
};
use windows::Win32::System::Threading::{CreateEventW, INFINITE, SetEvent, WaitForSingleObject};
use windows::core::PWSTR;

const PBT_APMRESUMEAUTOMATIC: u32 = 0x12;
const PBT_APMSUSPEND: u32 = 0x4;

pub struct WinSystem;

impl System for WinSystem {
    fn pc_name(&self) -> String {
        super::computer_name()
    }
    fn power(&self, action: TimerAction) -> Result<(), String> {
        super::power::run(action)
    }
    fn wake(&self) -> WakeInfo {
        super::net::wake()
    }
    fn addresses(&self) -> Addresses {
        super::net::addresses()
    }
    fn now(&self) -> i64 {
        super::now_unix()
    }
    fn sampler(&self) -> Box<dyn crate::agent::Sampler> {
        Box::new(WinSampler(super::sensors::Nvml::open()))
    }
    fn logon_store(&self, password: &str) -> Result<String, crate::logon::VaultError> {
        super::logon::store(password)
    }
    fn logon_clear(&self) {
        super::logon::clear()
    }
    fn logon_account(&self) -> Option<String> {
        super::logon::account()
    }
    fn keep_awake(&self, on: bool) -> Result<(), String> {
        super::power::keep_awake(on)
    }
    fn plans(&self) -> (Vec<crate::proto::PowerPlan>, Option<String>) {
        super::power::plans()
    }
    fn set_plan(&self, id: &str) -> Result<(), String> {
        super::power::set_plan(id)
    }
    fn session(&self, action: crate::proto::SessionAction) -> Result<(), String> {
        super::power::session(action)
    }
    fn firmware(&self) -> Result<(), String> {
        super::power::firmware()
    }
    fn utc_offset(&self) -> i64 {
        super::power::utc_offset()
    }
    fn power_events(&self) -> Vec<crate::proto::PowerEvent> {
        super::history::events()
    }
    fn power_requests(&self) -> Vec<crate::proto::AwakeHolder> {
        super::history::requests()
    }
    fn wake_armed(&self) -> (Vec<String>, Option<String>) {
        super::history::wake_armed()
    }
    fn set_wake_device(&self, name: &str, armed: bool) -> Result<(), String> {
        super::history::set_wake_device(name, armed)
    }
    fn network(&self, args: &serde_json::Value) -> Result<serde_json::Value, String> {
        super::network_report::request(args)
    }
    fn journal(&self) -> serde_json::Value {
        super::journal::read()
    }
    fn repairs(
        &self,
        command: Option<crate::proto::RepairRequest>,
        helper: Arc<dyn crate::agent::HelperLink>,
    ) -> Result<Value, String> {
        super::repairs::request(command, helper)
    }
    fn updates(&self) -> Result<serde_json::Value, String> {
        super::updates::read()
    }
    fn health(&self) -> crate::health::Health {
        super::health::read()
    }
    fn info(&self) -> crate::proto::Info {
        super::sensors::info()
    }
}

struct WinSampler(Option<super::sensors::Nvml>);

impl crate::agent::Sampler for WinSampler {
    fn sample(&mut self, batteries: bool) -> crate::sensors::Sample {
        super::sensors::sample(self.0.as_ref(), batteries)
    }
}

struct ServiceHandler(Arc<Agent>);

impl Handler for ServiceHandler {
    fn event(&self, op: &str, args: Value) {
        self.0.on_helper_event(op, args);
    }
    fn request(&self, op: &str, args: Value) -> Result<Value, String> {
        self.0.on_helper_request(op, &args)
    }
}

pub struct Core {
    pub agent: Arc<Agent>,
    pub supervisor: Option<Arc<Supervisor>>,
    _dns: Option<super::dnssd::Announcement>,
}

/// Starts everything but the service plumbing (shared with `pc-agent console`).
pub fn start(dir: PathBuf, supervise: bool) -> Result<Core, String> {
    std::fs::create_dir_all(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    let id = Identity::load_or_create(&dir, super::dpapi::seal, super::dpapi::unseal)?;
    let config = id.server_config()?;
    let agent = Agent::new(Box::new(WinSystem), Some(dir), id.fingerprint());

    let a = agent.clone();
    std::thread::spawn(move || a.run_timers());
    let a = agent.clone();
    std::thread::spawn(move || a.run_power());
    let a = agent.clone();
    std::thread::spawn(move || a.run_reminders());

    // PC_AGENT_DEV_BIND (a console check) listens on one address, such as 127.0.0.1, instead of every one.
    let bind = std::env::var("PC_AGENT_DEV_BIND").unwrap_or_else(|_| "0.0.0.0".into());
    let listener =
        TcpListener::bind((bind.as_str(), PORT)).map_err(|e| format!("port {PORT}: {e}"))?;
    let a = agent.clone();
    std::thread::spawn(move || crate::server::serve(a, listener, config));

    let a = agent.clone();
    std::thread::spawn(move || {
        loop {
            let pipes = match super::pipe::ServerPipes::create() {
                Ok(p) => p,
                Err(e) => {
                    crate::log(&format!("helper pipes: {e}"));
                    std::thread::sleep(std::time::Duration::from_secs(5));
                    continue;
                }
            };
            let Ok((to_helper, from_helper)) = pipes.accept() else {
                continue;
            };
            let link = Link::new(Box::new(to_helper));
            a.set_helper(Some(link.clone()));
            crate::log("helper connected");
            link.run(from_helper, Arc::new(ServiceHandler(a.clone())));
            a.set_helper(None);
            crate::log("helper left");
        }
    });

    if supervise {
        let a = agent.clone();
        std::thread::spawn(move || super::logon::serve(a));
    }

    let dns = super::dnssd::announce(&super::computer_name(), &agent.fingerprint)
        .map_err(|e| crate::log(&format!("DNS-SD: {e}")))
        .ok();

    let supervisor = if supervise {
        let s = Arc::new(Supervisor::new()?);
        let r = s.clone();
        std::thread::spawn(move || r.run());
        Some(s)
    } else {
        None
    };
    crate::log(&format!(
        "PC Agent {} listening on {PORT}",
        crate::agent::VERSION
    ));
    Ok(Core {
        agent,
        supervisor,
        _dns: dns,
    })
}

struct Ctx {
    status: SERVICE_STATUS_HANDLE,
    stop: HANDLE,
    core: OnceLock<Core>,
}

unsafe impl Send for Ctx {}
unsafe impl Sync for Ctx {}

static CTX: OnceLock<Ctx> = OnceLock::new();

fn report(state: SERVICE_STATUS_CURRENT_STATE, exit: u32) {
    let Some(ctx) = CTX.get() else { return };
    let accepts = if state == SERVICE_RUNNING {
        SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SESSIONCHANGE | SERVICE_ACCEPT_POWEREVENT
    } else {
        0
    };
    let status = SERVICE_STATUS {
        dwServiceType: SERVICE_WIN32_OWN_PROCESS,
        dwCurrentState: state,
        dwControlsAccepted: accepts,
        dwWin32ExitCode: exit,
        dwWaitHint: if state == SERVICE_RUNNING || state == SERVICE_STOPPED {
            0
        } else {
            10_000
        },
        ..Default::default()
    };
    unsafe {
        let _ = SetServiceStatus(ctx.status, &status);
    }
}

unsafe extern "system" fn control(
    code: u32,
    event: u32,
    _data: *mut core::ffi::c_void,
    _ctx: *mut core::ffi::c_void,
) -> u32 {
    let Some(ctx) = CTX.get() else {
        return NO_ERROR.0;
    };
    match code {
        SERVICE_CONTROL_STOP => {
            report(SERVICE_STOP_PENDING, 0);
            if let Some(core) = ctx.core.get() {
                core.agent.stop();
                if let Some(s) = &core.supervisor {
                    s.stop();
                }
            }
            unsafe {
                let _ = SetEvent(ctx.stop);
            }
        }
        SERVICE_CONTROL_SESSIONCHANGE => {
            if let Some(s) = ctx.core.get().and_then(|c| c.supervisor.as_ref()) {
                s.poke();
            }
        }
        SERVICE_CONTROL_POWEREVENT if event == PBT_APMSUSPEND => {
            if let Some(core) = ctx.core.get() {
                core.agent.suspending();
            }
        }
        SERVICE_CONTROL_POWEREVENT if event == PBT_APMRESUMEAUTOMATIC => {
            if let Some(core) = ctx.core.get() {
                core.agent.resumed();
                core.agent.poke_timers();
            }
        }
        SERVICE_CONTROL_POWEREVENT | SERVICE_CONTROL_INTERROGATE => {}
        _ => return ERROR_CALL_NOT_IMPLEMENTED.0,
    }
    NO_ERROR.0
}

unsafe extern "system" fn service_main(_argc: u32, _argv: *mut PWSTR) {
    let name = super::wide(super::SERVICE_NAME);
    let Ok(status) =
        (unsafe { RegisterServiceCtrlHandlerExW(super::pcwstr(&name), Some(control), None) })
    else {
        return;
    };
    let Ok(stop) = (unsafe { CreateEventW(None, true, false, None) }) else {
        return;
    };
    let _ = CTX.set(Ctx {
        status,
        stop,
        core: OnceLock::new(),
    });
    report(SERVICE_START_PENDING, 0);
    let dir = super::data_dir();
    crate::open_log(&dir.join("agent.log"));
    match start(dir, true) {
        Ok(core) => {
            let _ = CTX.get().unwrap().core.set(core);
            report(SERVICE_RUNNING, 0);
            unsafe { WaitForSingleObject(stop, INFINITE) };
            crate::log("stopping");
            report(SERVICE_STOPPED, 0);
        }
        Err(e) => {
            crate::log(&format!("cannot start: {e}"));
            report(SERVICE_STOPPED, 1);
        }
    }
}

/// Entry point when the Service Control Manager starts `pc-agent.exe service`.
pub fn dispatch() -> Result<(), String> {
    let mut name = super::wide(super::SERVICE_NAME);
    let table = [
        SERVICE_TABLE_ENTRYW {
            lpServiceName: PWSTR(name.as_mut_ptr()),
            lpServiceProc: Some(service_main),
        },
        SERVICE_TABLE_ENTRYW::default(),
    ];
    unsafe { StartServiceCtrlDispatcherW(table.as_ptr()) }.map_err(|e| e.to_string())
}
