# PC

The owner's remote for their Windows PC: Wake, Sleep, Restart, Shut down, Lock, timers, sound and media from the
phone, at home and through Tailscale. See [SPEC.md](SPEC.md) and [PLAN.md](PLAN.md).

- `apps/pc`: the Android app, released as `pc-v<versionCode>` (Obtainium: this repository, filter `^pc-`).
- `agent`: PC Agent for Windows 11, in Rust. Build it and, as administrator, run `pc-agent.exe install`
  (`pc-agent.exe uninstall` removes it). For Wake, turn on Power On By PCI-E and turn off ErP in the BIOS.
- `protocol/fixtures`: the messages both sides are tested against.
