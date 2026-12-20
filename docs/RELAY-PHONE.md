# Setting up the relay phone (Xiaomi Mi A3)

The relay (`relay/`, released as `relay-v<n>`) runs on a spare phone at home so PC can wake the PC from away.
The owner is getting a Xiaomi Mi A3 (Android One, stock Android 11). Steps for the agent doing it, with the owner:

1. Factory reset, Wi-Fi only (no SIM, no Google sign-in needed), developer options, wireless debugging.
   The owner pairs `adb pair` from their own terminal; the agent then uses `adb connect`.
2. Optional but planned: unlock the bootloader with `fastboot flashing unlock` (Android One: no Xiaomi
   account wait; this wipes the phone), then root with Magisk on the stock boot image of the installed build.
   Ask the owner before each of these: they are hard to undo.
3. With root: charge limit about 80/70 % through the battery sysfs charging switch (find the node on the device,
   test it, keep the phone on the charger), so the battery does not swell. Without root: keep it on a low-current
   charger and say the battery wears.
4. Debloat only with `pm disable-user --user 0` (reversible), never uninstall system packages; keep a list of
   what was disabled and a restore script next to it. Do not disable anything Wi-Fi, telephony-core or keystore.
5. Install Tailscale from the Play Store or its official APK (owner signs in), set it to always on.
6. Install PC Relay through Obtainium (filter `^relay-`), open it, tap "Let the relay run in the background",
   and add it to the doze whitelist: `adb shell dumpsys deviceidle whitelist +ua.olex.pc.relay`.
7. Pair: PC app -> Settings -> Wake away from home -> Pair a relay, scan the relay's QR.
8. Prove it: PC asleep, phone on mobile data with Tailscale on, tap Wake; the PC must come up. Check
   `adb forward tcp:47601 tcp:47601` and `curl -k https://127.0.0.1:47601/v1/relay` answers with its name.
   The Keystore-backed TLS server has never run on a real device before this step; report what happens.

History: an old Redmi 10C was tried first and died (worn battery and charging port); nothing was written to it.

## Done on 2026-12-20 (what actually worked)

- Bootloader unlocked and rooted: Magisk 31.1 on slot a, boot patched from the official fastboot ROM
  `laurel_sprout_eea_global_images_V12.0.23.0.RFQEUXM_20220815.0000.00_11.0_2d87b18c16.tgz` (md5 starts 2d87b18c16,
  from cdnorg.d.miui.com; bigota answers 403). Shell has root (Magisk Superuser).
- On the owner's Ryzen PC Xiaomi fastboot drops a few seconds after the first command. Fixed by
  `HKLM\SYSTEM\CurrentControlSet\Control\usbflags\18D1D00D0100`: osvc=0000, SkipContainerIdQuery=01000000,
  SkipBOSDescriptorQuery=01000000 (REG_BINARY). The fastboot device (18D1:D00D) needs the Google USB driver bound by
  hand in Device Manager: add `android_winusb.inf` with pnputil, then pick Android Bootloader Interface.
- `fastboot flashing unlock` is the right command; it answered "unknown command" while
  `fastboot flashing get_unlock_ability` was 0. Toggling OEM unlocking off and on with Wi-Fi made it 1.
- The cable sits loosely in the phone's port; reseat it when the PC stops seeing the phone.
- Charging switch for the 80/70 limit: `/sys/class/power_supply/battery/input_suspend` (1 stops charging).
- Never relock the bootloader.
- Set up as the relay on 2026-12-20:
  - charge limit: `docs/relay-phone/charge-limit.sh` in `/data/adb/service.d/` (Magisk runs it at boot), 80/70 %
    through `input_suspend`;
  - 40 packages disabled (`docs/relay-phone/disabled.txt`, undo with `restore.sh`); Play Store, Play services,
    WebView, keyboard, Files picker and system parts kept;
  - brightness 1, screen off after 15 s, animations off, Wi-Fi never sleeps, scanning, location, Bluetooth and
    mobile data off, automatic system updates off;
  - PC Relay relay-v18 installed (owner signer checked), in the Doze whitelist with background running allowed; its
    foreground service runs. Over an adb tunnel it answers on 47601 with TLS 1.3, certificate CN=PC Relay from the
    Keystore, and 401 not_paired without a token: the Keystore-backed TLS server works on a real device.
- Left for the owner: install Tailscale from the Play Store and sign in, then pair the relay from PC (Settings ->
  Wake away from home) and try Wake on mobile data.

## Through the router, no Tailscale (from relay-v of 2026-12-20 on)

- The relay needs a fixed home address: a DHCP reservation for the Mi A3 on the Mi Router 4A (192.168.31.1). It moved
  from .69 to .38 once already.
- A port forward on the router from a random high external TCP port to the relay's home address, port 47601. Type the
  router's public address and that port on the relay's screen (Save the address from outside) before pairing, so
  the QR carries it; PC can change it later in Settings, Address from outside.
- Pair at home: PC must reach the relay's home address, and pairing pins PC's client certificate.
- Prove mutual TLS: `adb forward tcp:47601 tcp:47601`, then `curl -k https://127.0.0.1:47601/v1/relay` must fail in
  the handshake (no client certificate). Loopback counts as home, so while the relay's screen shows the code a curl
  with any client certificate reaches HTTP and gets 401; with the screen closed it fails too.
