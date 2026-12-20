# PC multitool idea list (2026-12-20)

Approved on 2026-12-20: the owner said build all of it and strike in practice what turns out useless. Order is PLAN.md M10-M21. Lighting, fans and peripheral battery come through Omni (SPEC 1.12).

Concept (owner): PC connects the PC TO THE PHONE: the phone sees and controls the PC. Phone-to-PC things (phone
screen on PC, phone as mic, photo sync to PC, PC ringing the phone) belong to Library, not here. Desktop UI tools
(fans, RGB, overlay, peripherals) belong to Omni. Struck already: 25, 49, 68.

Navigation proposal: bottom bar Home (status, Wake/Sleep, scenes, pinned) / Control (touchpad, keyboard, hotkeys,
media, presenter) / Screen (mirror, display, screenshot) / Apps (launch, windows, processes, mixer) / System
(monitoring, info, files, clipboard, network, settings). Each tab keeps its scroll. Plus QS tiles, widgets, search.

Power: 1 schedule by weekday; 2 off when download/render/update ends; 3 off when I fall asleep; 4 reboot to BIOS,
safe mode, other OS; 5 sign out, switch user; 6 keep awake 1h/3h; 7 power plan; 8 warning with cancel on phone.
Input: 9 touchpad gestures; 10 gyro mouse; 11 full keyboard F1-F12; 12 hotkey panels per app; 13 voice typing;
14 paste phone clipboard; 15 presenter (slides, laser, talk timer); 16 media on lock screen; 17 phone volume keys
drive PC volume; 18 virtual gamepad (driver, later).
Sound: 19 per-app mixer; 20 output switch; 21 mic mute/level/device; 22 sound profiles; 23 loudness eq if Windows
offers; 24 PC audio on phone.
Screen: 26 mirror demo with tap control; 27 real extra monitor (virtual display driver); 28 one window on phone;
29 DDC/CI brightness/contrast; 30 DDC/CI input switch; 31 HDR/Hz/res/scale/rotate; 32 night light schedule;
33 screen off; 34 projection mode; 35 screenshot/recording to phone; 36 wallpaper from phone photo.
Apps: 37 launch (Steam, Epic, GOG, links, folders); 38 open windows; 39 snap layouts, move monitor; 40 processes,
priority; 41 startup apps; 42 services; 43 game mode; 44 open link/video on PC; 45 custom commands.
Files: 46 clipboard both ways + history; 47 Share -> PC; 48 browse PC drives, download; 50 last download to phone;
51 open PC file on phone; 52 empty recycle bin, temp clean.
Monitoring: 53 live CPU/GPU/RAM/VRAM/disk/net; 54 graphs hour/day; 55 GPU temp/fans/power; 56 top processes;
57 SMART, free space; 58 net speed, ping, per-app traffic; 59 uptime, last error, last shutdown reason;
60 Windows/driver updates; 61 hardware info; 62 alerts (hot, disk full, download done, woke/slept).
Network/security: 63 Tailscale/IP/link; 64 adapter on/off; 65 lock when phone leaves home; 66 unlock when near
(only via Windows' own mechanism, research); 67 audit log.
Scenes: 69 one-tap scenes; 70 triggers home/away; 71 scheduled scenes; 72 NFC tag.
App comfort: 73 QS tiles; 74 widgets; 75 action search; 76 launcher shortcuts; 77 pin favourites; 78 Pixel Watch;
79 Android Auto; 80 second phone allowed.
Notifications: 81 Windows toasts mirrored; 82 while you were away; 83 download progress; 84 game updated;
85 PC hung + kill fullscreen app; 86 crash/BSOD reason.
Games: 87 in-game stats screen (FPS, frametime, GPU) via PresentMon/ETW; 88 Steam library, playtime, downloads;
89 screen time per game/app; 90 kill hung game; 91 GPU driver reset.
Stream: 92 Discord mute/deafen/leave; 93 OBS record/stream/scenes; 94 Stream Deck grid; 95 macros record/replay.
Media: 96 now playing with art, seek, queue; 97 sleep timer for media; 98 alarm wakes PC with music; 99 TTS through
PC speakers; 100 message on PC screen; 101 night volume limit.
Devices: 102 PC Bluetooth connect/disconnect; 103 UPS charge/runtime/auto shutdown; 104 power returns -> PC on
(BIOS + alert); 105 printer; 106 webcam snapshot; 107 what monitors/devices are in use.
Fix: 108 restart Explorer; 109 restart audio service; 110 reset network/DNS; 111 restore point; 112 Windows Update
install/pause/schedule; 113 NVIDIA driver check/install; 114 disk check, TRIM; 115 PowerShell terminal;
116 event log in plain words.
Energy: 117 watts now; 118 cost per day/month in UAH; 119 thermal throttling alert.
Quick: 120 panic button; 121 lock keyboard/mouse; 122 mouse jiggler; 123 find cursor; 124 which monitor sleeps;
125 OCR a PC screenshot; 126 recent files; 127 torrent client.
Phone modes: 128 always-on dashboard on a stand; 129 couch remote; 130 away mode.
Open questions: browser tabs (needs extension), cloud access without Tailscale (SPEC says no cloud).

More (round 4):
131 PC usage history: when it was on, slept, woke, by whom (phone, schedule, relay).
132 Wake reasons: why the PC woke at night (powercfg lastwake), block the culprit.
133 Sleep blockers: what keeps the PC awake now (powercfg requests).
135 Game launch with profile: Hz, HDR, sound output, mic, Discord mute, all at once.
136 Ping to game servers / packet loss right now.
137 Speed test from the PC.
138 Which apps use the microphone or camera right now (privacy dots).
139 Close every app except the game (cleanup before playing).
140 RAM: free standby memory.
141 Disk space: biggest folders, delete from phone.
142 Downloads folder: sort, open, delete.
143 Screenshots folder from PC to phone gallery on request.
144 Keyboard layout switch (EN/UA) on the PC.
145 Caps/Num lock state.
146 Display: colour profile switch (sRGB, native), G-Sync/V-Sync state.
147 NVIDIA: digital vibrance / low latency mode toggles, if the public API allows.
148 Windows: focus / do not disturb on the PC.
149 Windows: dark/light theme switch.
150 Windows: notifications silence while gaming.
151 Task Scheduler: run a saved task.
152 Remind me on the PC: show a reminder on the PC screen at a time.
153 Countdown on PC screen (e.g. "food in 10 min").
154 Read what's on PC screen aloud on the phone (TTS of selected text).
155 Selected text on PC -> phone (copy selection).
156 Translate selected PC text on the phone.
158 PC as a media server for the phone (play PC movies on the phone).
159 Wake-on-LAN for other home devices from the relay (TV, NAS) through the same relay.
160 Home network: devices online (ARP scan from the PC).
161 Router status (if the router has an API), not now.
162 Scheduled backup of a folder on the PC to another disk, status on the phone.
163 Self-test page: everything PC can do, each with a green/red result.
164 Agent update from the phone (download signed build, install).
165 Export and import of all settings, scenes and hotkeys.

More (round 5, owner 2026-12-20):
166 Sign in from the phone after a boot (credential provider; SPEC 1.13, PLAN M9b).
167 Unlock and lock from the phone.
168 Optional automatic sign-in and lock after a boot the phone started.
169 "PC is ready" notification when the desktop and helper are up.
170 One tap: wake, sign in, run a scene (for example open Steam and a game).
171 Reopen the apps that were open before the PC slept or restarted.
172 Warning when Windows wants to restart for an update, with "later" and "now" on the phone.
173 Boot counter and boot time (how long from Wake to a usable desktop).
