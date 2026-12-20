//! Use the visible Settings toggle. Windows has no supported global Game Mode setter for ordinary apps.
use crate::win::{audio, launch, mirror, studio};
use serde_json::{Value, json};
use std::time::Duration;
use windows::Win32::System::Com::{
    CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize,
};
use windows::Win32::UI::Accessibility::*;
use windows::Win32::UI::WindowsAndMessaging::GetForegroundWindow;

const UNAVAILABLE: &str = "Make the matching switch visible in Windows Settings, then try again.";

fn game_mode(name: &str, automation_id: &str) -> bool {
    let id = automation_id.to_ascii_lowercase();
    matches!(
        name.trim().to_lowercase().as_str(),
        "game mode" | "ігровий режим" | "режим гри" | "игровой режим"
    ) || (id.starts_with("systemsettings_")
        && id.contains("_gamemode_")
        && id.contains("gamemodeenabled"))
}

#[derive(Copy, Clone)]
enum Setting {
    Game,
    Quiet,
    Playing,
}

fn matches_control(target: Setting, name: &str, id: &str) -> bool {
    let label = name.trim().to_lowercase();
    match target {
        Setting::Game => game_mode(name, id),
        Setting::Quiet => matches!(
            label.as_str(),
            "do not disturb" | "не турбувати" | "не беспокоить"
        ),
        Setting::Playing => matches!(
            label.as_str(),
            "when playing a game"
                | "when i'm playing a game"
                | "під час гри"
                | "коли я граю в гру"
                | "во время игры"
                | "когда я играю в игру"
        ),
    }
}

fn state(toggle: &IUIAutomationTogglePattern) -> Option<bool> {
    let value = unsafe { toggle.CurrentToggleState() }.ok()?;
    (value == ToggleState_Off || value == ToggleState_On).then_some(value == ToggleState_On)
}

fn control(api: &IUIAutomation, desired: Option<bool>, which: Setting) -> Result<bool, String> {
    let window = unsafe { GetForegroundWindow() };
    if window.0.is_null() {
        return Err(UNAVAILABLE.into());
    }
    let root = unsafe { api.ElementFromHandle(window) }.map_err(|_| UNAVAILABLE)?;
    let windows = std::env::var("SystemRoot")
        .map_err(|_| UNAVAILABLE)?
        .to_lowercase();
    let settings = format!(r"{windows}\immersivecontrolpanel\systemsettings.exe");
    let mut target = None;
    for kind in [UIA_ButtonControlTypeId, UIA_CheckBoxControlTypeId] {
        for e in studio::elements(api, &root, kind) {
            let id = unsafe { e.CurrentAutomationId() }
                .map(|v| String::from_utf16_lossy(&v))
                .unwrap_or_default();
            if !matches_control(which, &studio::label(&e), &id) {
                continue;
            }
            let pid = unsafe { e.CurrentProcessId() }.map_err(|_| UNAVAILABLE)? as u32;
            if !studio::available(&e, pid)
                || audio::program(pid).is_none_or(|(path, _)| path != settings)
            {
                continue;
            }
            let Ok(toggle) = (unsafe {
                e.GetCurrentPatternAs::<IUIAutomationTogglePattern>(UIA_TogglePatternId)
            }) else {
                continue;
            };
            if target.is_some() {
                return Err(UNAVAILABLE.into());
            }
            target = Some((e, pid, toggle));
        }
    }
    let (e, pid, toggle) = target.ok_or(UNAVAILABLE)?;
    let current = state(&toggle).ok_or(UNAVAILABLE)?;
    let Some(on) = desired.filter(|v| *v != current) else {
        return Ok(current);
    };
    mirror::available()?;
    if unsafe { GetForegroundWindow() } != window
        || !studio::available(&e, pid)
        || state(&toggle) != Some(current)
    {
        return Err(UNAVAILABLE.into());
    }
    unsafe { toggle.Toggle() }.map_err(|_| UNAVAILABLE)?;
    for _ in 0..12 {
        std::thread::sleep(Duration::from_millis(50));
        if state(&toggle) == Some(on) {
            return Ok(on);
        }
    }
    Err("Check the switch on the PC".into())
}

fn read_or_set(desired: Option<bool>, which: Setting) -> Result<bool, String> {
    let api: IUIAutomation =
        unsafe { CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER) }
            .map_err(|_| UNAVAILABLE)?;
    if desired.is_some() {
        return control(&api, desired, which);
    }
    launch::open(match which {
        Setting::Game => "ms-settings:gaming-gamemode",
        _ => "ms-settings:notifications",
    })?;
    for _ in 0..7 {
        std::thread::sleep(Duration::from_millis(350));
        mirror::available()?;
        if let Ok(on) = control(&api, None, which) {
            return Ok(on);
        }
    }
    Err(UNAVAILABLE.into())
}

pub(super) fn settings(desired: Option<bool>) -> Result<Value, String> {
    Ok(json!({"gameMode":run(desired,Setting::Game)?}))
}

pub(in crate::win) fn notifications(args: &Value) -> Result<Value, String> {
    let key = args["setting"]
        .as_str()
        .ok_or("Choose a notification rule")?;
    let which = match key {
        "quiet" => Setting::Quiet,
        "playing" => Setting::Playing,
        _ => return Err("Unknown notification rule".into()),
    };
    let desired = args
        .get("enabled")
        .map(|v| v.as_bool().ok_or("Choose on or off"))
        .transpose()?;
    Ok(json!({"setting":key,"enabled":run(desired,which)?}))
}

fn run(desired: Option<bool>, which: Setting) -> Result<bool, String> {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) }
        .ok()
        .map_err(|_| UNAVAILABLE)?;
    let result = read_or_set(desired, which);
    unsafe {
        CoUninitialize();
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_unrelated_settings() {
        let example: Value =
            serde_json::from_str(include_str!("../../../../protocol/fixtures/focus.json")).unwrap();
        assert_eq!(example["setting"], "quiet");
        assert!(matches_control(Setting::Quiet, "Не турбувати", ""));
        assert!(!matches_control(
            Setting::Quiet,
            "Turn on do not disturb automatically",
            ""
        ));
        assert!(matches_control(Setting::Playing, "When playing a game", ""));
        assert!(!matches_control(Setting::Playing, "Game Mode", ""));
        assert!(notifications(&json!({"setting":"other"})).is_err());
        assert!(notifications(&json!({"setting":"quiet","enabled":1})).is_err());
        assert!(game_mode("Game Mode", ""));
        assert!(game_mode("Ігровий режим", ""));
        assert!(!game_mode(
            "Game Bar",
            "SystemSettings_Gaming_GameBar_Enabled"
        ));
        assert!(!game_mode("Game Mode Settings", ""));
    }
}
