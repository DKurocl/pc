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
