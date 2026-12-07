# Camper controller: Android app

An Android app for the camper's ESP32 controller (the `camper-firmware` repo). It shows doors, windows, power, temperatures, the Victron SmartShunt battery monitor and the Victron solar charger; controls mode, ventilation, area light and the backup camera; sets the cooling and low-battery limits; and raises notifications for door and window openings, low battery and other problems while you travel.

It talks to the controller over **Bluetooth Low Energy only**. There is no cloud account, no internet use and no Wi-Fi. Alerts work while the phone is within Bluetooth range of the camper (about 10 m). Away from the camper, only Home Assistant at home can see it.

This file is the user manual. For how the app is built, see [docs/DESIGN.md](docs/DESIGN.md). Rules for AI coding agents are in [AGENTS.md](AGENTS.md). The Bluetooth wire format is defined in the `camper-firmware` repo's `PROTOCOL.md`.

## Requirements

- Android 13 or newer (API 33).
- A phone with Bluetooth Low Energy.
- The camper controller with firmware **0.7 or newer** for the full experience: a phone joins once with the controller's join button and then reconnects by itself. Firmware 0.6 works but needs the button every time you connect; 0.5 and older accept any phone and work without the button, with fewer features (for example no camera switch on 0.4, weaker security before 0.5).
- The controller's Bluetooth key (shown by `key show` on the controller's USB console).

## Installing

### From an APK file
1. Send the APK to the phone (email, cloud drive, a download from your own server, Nearby Share).
2. Tap the file. When Android asks, allow installs from that app (the browser, Files or Drive app you opened it from).
3. Tap Install. If Play Protect warns about an unknown app, choose Install anyway.

### Updating
Install the new APK over the old one. Settings and the key are kept as long as both APKs were signed with the same key (see "Building and signing"). If Android refuses the update, uninstall the old app first and set it up again.

## First run

1. Open the app, then **Settings** and tap **Grant permissions** (Bluetooth and notifications).
2. On the controller's USB console type `key show`. Enter the 32 characters under **Camper key** and tap **Save key**. Tap **Run crypto self-test**; it should say "passed".
3. Stand near the camper. **Press the join button on the controller** (the LED blinks blue for 30 s), then in the app tap **Join controller, Connect**, and accept Android's "Pair with Camper?" prompt. Alternatively tap **Find camper** and **Use** next to the "Camper" entry, but only while the window is open.
4. On the **Status** tab turn on **Stay connected and alert me**.
5. Set the phone so it does not stop the app (see "Reliable alerts" below).

Everyone who uses the camper installs the app and enters the same key. Share the key privately (a password manager or a direct message). Anyone with the key can send commands.

### Joining a controller with a join button (firmware 0.6 and 0.7)

Newer controllers have a physical **join button** and refuse connections unless it was pressed in the last 30 seconds.

- **Firmware 0.6:** the controller accepts connections only for 30 s after the button press. Outside that window it drops every phone at once, even one with the right key. The app shows "The controller refused the connection. Press the join button..." and does not retry by itself. Press the button, then **Settings, Join controller, Connect**.
- **Firmware 0.7:** pressing the button also lets the phone **bond** (Android may ask "Pair with Camper?"; there is no PIN). After that the phone reconnects at any time with no button press, even after the camper has been in storage. Up to three phones can be bonded.
- **Removing phones:** hold the controller's button for 5 s (the LED goes amber, then blinks red), let go, and hold it again for 1 s within 15 s (amber, then solid red) or use `bonds clear` on its USB console. That forgets every phone. Each phone must then forget Camper too: if Android shows a message that the controller "needs to be forgotten and reconnected", follow it. Android's Bluetooth list often hides Low Energy devices like this one; if Camper is not listed, an app such as nRF Connect for Mobile can delete the bond (Delete bond information). Then press the button and join again.
- If the app says the controller no longer recognises the phone, that is the same situation: forget Camper on the phone, press the button and join again.
- Older firmware (0.5 and earlier) needs none of this.

## Status tab

| Card | What it shows or does |
|---|---|
| Connection | Link state (Connected, Looking for the camper, Waiting for you to join the controller, No camper chosen, Bluetooth off), a red explanation when the controller refused the connection, time since last data, and the **Stay connected and alert me** switch. |
| Alarms | "NOW" for active alarms, "Earlier" for alarms that happened and are still latched. **Acknowledge** clears the ones that are no longer active. |
| Mode | Occupied, Secured, Sleeping, Traveling. Door and window alarms are armed only in Secured and Traveling. |
| Doors and windows | Side door, rear door, driver window, passenger window: open or closed. |
| Power and climate | Controller supply voltage, panel temperature and humidity, inside and outside temperature. |
| Battery (SmartShunt) | Firmware 0.8 or newer. State of charge with a bar, current (charging or discharging, with watts), time to go, the shunt's own alarm reason (in red when set), consumed Ah, the shunt's battery voltage and its aux input (battery temperature, starter or midpoint voltage, depending on how the shunt is set up). Says "Looking for the shunt" when the last reading is more than a minute old, and what to do if the controller has no shunt key. Hidden on older firmware. |
| Solar charger (Victron) | Charge state, solar watts, charge current, battery voltage and yield today. Shows what to do if the controller has no key yet. |
| Ventilation | Current fan speed (0 to 10), whether automatic cooling is active, manual speed slider, and the "Cool above" setpoint with minus and plus buttons. |
| Light | Area light switch and brightness. |
| Backup camera | Camera power switch. It switches off by itself when you change to Secured or Sleeping. If you turn it on in those modes you get a reminder. |

Controls are disabled when the app is not connected. After a command the app shows whether the controller accepted it ("Done", or the reason it was refused).

## Settings tab

| Section | Purpose |
|---|---|
| Join controller | After pressing the join button on the controller, tap **Connect** (30 s). Connects and, on firmware 0.7+, pairs with the controller. |
| Camper device (Find camper) | Scan for nearby controllers and choose yours. The app remembers it. |
| Camper key | Enter and save the 32-character key. Self-test checks the app computes the same authentication code as the controller. |
| Limits | Cooling setpoint (60 to 160 °F), battery **warning** and **critical** voltages. Each has a trigger level and a higher clear level, adjustable in 0.05 V steps. The trigger cannot go below 10.00 V. With firmware 0.11 or newer, also the **power draw while Secured** limit (default 1.0 A, 0.1 A steps). |
| Background alerts | Help and a shortcut to the phone's app settings. |
| Camper firmware | Version, uptime and last reset reason as text (for example "Power on" or "Brownout"). |

## Alerts

With **Stay connected and alert me** on, the app runs a foreground service (a small status notification shows the state) and posts a high-priority notification when:

- A door or window opens while the camper is Secured, or open for more than 1 s while Traveling.
- The battery goes below the warning or critical voltage (read from the solar charger), or (with a SmartShunt) its charge falls below 40 % or 30 %.
- The battery discharges faster than the draw limit for 5 minutes while Secured (something left on).
- The panel is too hot or its sensor fails.
- The backup camera is left on in Secured or Sleeping.
- An alarm happened while you were out of range. These say "While you were away".
- The Bluetooth link has been lost for over a minute while in Traveling mode.

Each problem notifies once, and again if it clears and returns. The app does not alert about the solar charger or the SmartShunt; the shunt's alarm reason is shown on the Battery card only.

### Reliable alerts

Android and Samsung try to stop background apps. For dependable alerts:
- Settings, Apps, Camper, Battery: **Unrestricted**.
- Turn off **Put unused apps to sleep** (Samsung).
- Keep Bluetooth on.
- Open the app once after the phone restarts. It does not start by itself.

## Troubleshooting

| Symptom | What to try |
|---|---|
| "No camper chosen yet" | Settings, Find camper, Use. |
| Connected but commands say "Rejected: the key does not match" | Re-enter the key from `key show`. |
| "The camper has no key set" | Run `key gen` on the controller's USB console, then enter the key. |
| "Too many bad keys" | Fix the key (`key show` on the controller), wait 30 seconds and retry. Firmware 0.5+ disconnects the phone instead of locking everyone out; the app reconnects by itself. |
| "The command expired before it reached the camper" | Try again. If it keeps happening, the link is very slow or something is interfering. |
| A card is empty or says the saved service list is out of date | Turn Bluetooth off and on, or clear the Bluetooth app's cache (Settings, Apps, show system apps, Bluetooth, Storage, Clear cache), then reconnect. |
| No alerts when the screen is off | Battery set to Unrestricted; Stay connected switch on; notification permission allowed. |
| "The controller refused the connection" | Firmware 0.6+: press the join button on the controller, then Settings, Join controller, Connect within 30 s. |
| "The controller no longer recognises this phone" | Forget Camper in Android Bluetooth settings (or with nRF Connect if it is not listed), press the join button, join again. |
| Status says "Looking for the camper" and nothing happens after Connect | The phone may still hold a pairing the controller has forgotten (after a wipe or `bonds clear`). Forget Camper on the phone as above, then press the button and tap Connect again. |
| The controller was wiped (button wipe or `bonds clear`) and all phones stopped | Expected. Every phone must forget Camper and join again with the button. |
| Icon looks wrong after an update | Uninstall and reinstall; the launcher caches icons. |
| Solar card: "No Victron key set" | On the controller's USB console: `vkey set <32 hex from VictronConnect>`. |
| Solar card: "Looking for the charger" | Check Instant readout is on in VictronConnect and the dongle is near the controller. |
| Battery card: "No SmartShunt key set" | On the controller's USB console: `skey set <32 hex from the SmartShunt in VictronConnect>`. |
| Battery card: "the key does not match" | The charger's key was probably used. Copy the key from the SmartShunt's own product information. |
| Battery card: "out of date (no battery entry)" | The phone cached the controller's old service list. Turn Bluetooth off and on, then reconnect. |

## Privacy and security

- The key is stored in the app's private storage. Android backup is disabled so it is not copied to a cloud backup.
- Reading the controller's status needs no key. Sending commands does.
- Once bonded, the phone's link to the controller is encrypted, but the controller does not require that for reading status, and its Home Assistant adverts are plain text, so anyone in range can read the camper's status. Commands cannot be forged or replayed without the key. A bond only decides who can stay connected; it is not a command password.
- The app asks for Bluetooth and notification permissions only. It does not use location, the internet or contacts.

## Building and signing

Requirements: Android Studio (current stable). It bundles the JDK and offers to install the Android SDK version the project targets. Minimum supported Android is 13 (API 33).

Current toolchain (the Gradle files are the source of truth, `gradle/libs.versions.toml` and `app/build.gradle.kts`): Android Gradle Plugin 9.4.1, Gradle 9.6.0, Kotlin 2.2.10, Compose BOM 2026.02.01, compile and target SDK 37, min SDK 33. Update this line when you upgrade them.
Don’t enable R8 shrinking for release builds.

```
./gradlew assembleDebug      # debug APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # release APK, needs signing configured
```

In Android Studio: **Build, Generate Signed App Bundle / APK, APK** and create a keystore the first time.

Signing:
- Android does not use certificate authorities for APKs. A self-made signing key is correct. A Let's Encrypt (web) key is not suitable.
- Keep one keystore for the life of the app. Phones only accept an update signed with the same key.
- **Back up the keystore file and its passwords** (password manager or off-site). **Never commit them.** The `.gitignore` excludes `*.jks` and `keystore.properties`.
- A debug build is signed with a key tied to your computer. For sharing the app with other phones, use a release build with your own keystore.

If the build complains:
- *Unresolved reference `kotlinx.coroutines...`*: add `implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")` to `app/build.gradle.kts`.
- *`Theme.Camper` not found*: use the style name in `res/values/themes.xml` in both `android:theme` lines of the manifest.
- *Duplicate resources for `ic_launcher`*: delete the template's `.webp` launcher icons in the `mipmap-*dpi` folders and keep the XML in `mipmap-anydpi-v26`.

## App icon

The icon is the Material Design Icons `rv-truck` (Pictogrammers, Apache-2.0), white on teal (`#0E5A6B`), as an adaptive icon with a single-colour layer for themed icons. Files: `res/drawable/ic_camper_background.xml`, `res/drawable/ic_camper_foreground.xml`, and `res/mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`.

## Repository layout

| Path | Contents |
|---|---|
| `app/src/main/java/com/camper/controller/Protocol.kt` | Wire format, parsers, command builders, authentication code. |
| `.../CamperBle.kt` | Bluetooth connection, scanning, reads, notifications, sending commands. |
| `.../CamperService.kt` | Foreground service, status notification and alerts. |
| `.../MainActivity.kt` | The screens (Jetpack Compose). |
| `.../Prefs.kt` | Saved device address, key and service switch. |
| `.../ui/theme/` | Material 3 colours, theme and typography. |
| `app/src/test/` | JVM unit tests (currently only the template `ExampleUnitTest`; `Protocol.kt` is the place to add real ones). |
| `app/src/main/AndroidManifest.xml` | Permissions and the service declaration. |
| `docs/DESIGN.md` | Design guide. |
| `PROTOCOL.md` | Exact copy of `camper-firmware`'s Bluetooth wire format (`../camper-firmware/PROTOCOL.md`). Copy it from there; do not edit it here. |
| `AGENTS.md` | Rules for AI coding agents. |

## Related

- Firmware repo (`camper-firmware`, next to this repo): the ESP32 controller this app talks to, including `PROTOCOL.md` (the Bluetooth contract) and the full hardware manual.
