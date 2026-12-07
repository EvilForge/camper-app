# Android app design guide

How the app is built and why. Read it before changing behaviour. The user-facing description is in [../README.md](../README.md). The Bluetooth contract is `PROTOCOL.md` in the `camper-firmware` repo (`../camper-firmware/PROTOCOL.md`), mirrored in `Protocol.kt`.

## Goals and non-goals

Goals
- Show the camper's state and control it from a phone, with no network.
- Alert reliably while travelling: door and window openings, low battery, other problems.
- Use only platform APIs. No third-party Bluetooth, crypto or UI-state libraries.
- Keep working across firmware updates: new firmware features appear, old firmware keeps working.

Non-goals
- Cloud, accounts, analytics, internet access.
- Firmware updates over the air (USB only).
- Alerts away from the camper. Bluetooth range is about 10 m.
- Controlling the camper from Home Assistant (separate system).

## Platform and stack

- Kotlin, Jetpack Compose with Material 3, coroutines and StateFlow.
- Toolchain: AGP 9.4.1, Gradle 9.6.0, Kotlin 2.2.10, Compose BOM 2026.02.01, compile and target SDK 37 (see `gradle/libs.versions.toml` and `app/build.gradle.kts`; keep this line current).
- Min SDK 33 (Android 13). This removes the need for old-permission and legacy-API branches.
- Platform `BluetoothGatt`, `BluetoothLeScanner`, `Mac` (HmacSHA256), `NotificationManager`, foreground service of type `connectedDevice`.
- Permissions: `BLUETOOTH_SCAN` (`neverForLocation`, so no location permission), `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`.
- `allowBackup=false` so the key is never copied to a cloud backup.

## Architecture

```
   MainActivity (Compose UI)  ----------------+
        | collects                              | calls (setMode, setFan, ...)
        v                                       v
   CamperBle (singleton)  <---- started/stopped by ---- CamperService (foreground)
     - scan, connect, discover                           - status notification
     - serialized GATT operations                        - alert notifications
     - parse -> CamperState (StateFlow)                  - link-lost watch
     - send(): nonce -> HMAC -> write -> result
        |
   Protocol.kt  (UUIDs, parsers, command builders, MAC)      Prefs.kt (address, key, enabled)
```

| File | Responsibility | Must not |
|---|---|---|
| `Protocol.kt` | The wire format: UUIDs, data classes, parsers, command builders, `mac()`, `selfTest()`. Pure Kotlin. | Touch Android classes or state. |
| `CamperBle.kt` | One connection to the camper, operation queue, state flow, commands. | Contain UI or notification code. |
| `CamperService.kt` | Keeps the link alive, watches state, posts notifications. | Parse bytes or write GATT directly. |
| `MainActivity.kt` | Screens. Reads `CamperState`, calls `CamperBle` command functions. | Hold connection logic. |
| `Prefs.kt` | Saved address, key hex, service switch. | Log or expose the key. |

`CamperBle` is a process-wide singleton (`CamperBle.get(context)`) shared by the UI and the service, so there is exactly one GATT connection however many screens or the service are active.

## State model

`CamperState` is an immutable data class: link status, plus nullable parsed values (`security`, `env`, `power`, `outputs`, `config`, `info`, `solar`, `battery`), `lastUpdateMs`, `solarOffered` and `batteryOffered` (whether the phone's service list has the solar and battery characteristics) and `issue` (a `ConnIssue` while the app waits for the user: `WindowClosed`, `BondLost`, `BondFailed` or `PermissionDenied`; each has the text shown to the user).

- Values are nullable so the UI can show "No data yet" before the first read.
- `Link`: `Stopped`, `NoDevice`, `BluetoothOff`, `Searching`, `Connected`, `NeedsJoin` (stopped retrying, waiting for the user to press the controller's button).
- All updates go through `_state.update { it.copy(...) }` from `handleValue()`, so notifications and reads share one path.

## Bluetooth behaviour

### Connecting
- The scan runs unfiltered at the radio level and keeps only results that advertise the camper's service UUID or are named "Camper". The chosen device's address is saved.
- `connectGatt(autoConnect = true)` lets Android reconnect by itself when the camper comes into range. This is why the app survives driving away and back.
- On connect the app clears Android's cached service list (hidden `refresh()` through reflection, inside try/catch) then discovers services. The firmware cannot signal "services changed", so this keeps phones from missing characteristics added by a firmware update.
- Characteristics added after the first firmware are **optional** in `buildChars()` (for example solar and battery). Required ones are checked; missing ones set `solarOffered` or `batteryOffered` to false so the UI can explain. The Battery card (firmware 0.8+) is hidden when the characteristic is missing and Device Info says the firmware is older than 0.8 (`Protocol.supportsBattery`); with 0.8+ firmware a missing characteristic means a stale service cache.

### Join button and bonding (firmware 0.6 and 0.7)
- 0.6 accepts a connection only for 30 s after the controller's button press, otherwise it connects and drops the phone within about a second. 0.7 lets a phone bond (LE Secure Connections, Just Works) during that window; bonded phones may then connect at any time.
- `onConnectionStateChange`: a disconnect less than 2 s after connecting, before the session is up, is treated as "refused" (`onRefused`). An unbonded phone gets `ConnIssue.WindowClosed`; a bonded one gets one automatic retry, then `ConnIssue.BondLost`. Either way `holdOff` stops automatic retries until the user acts (`join()` or choosing a device). Never retry in a loop: it floods the controller.
- `setupSession` reads Device Info first (the only read before bonding). If the phone is unbonded and the firmware is 0.7+ (`Protocol.supportsBonding`) or its version cannot be read, it calls `createBond()` and waits for `ACTION_BOND_STATE_CHANGED`. Firmware older than 0.7 is never asked to bond.
- `connectNow` prefers the bonded Camper from `BluetoothAdapter.bondedDevices` over a saved scan address, because Android resolves the controller's private address for bonded devices. It uses `autoConnect = true` except right after a user action, which connects directly because the join window is short.
- The removeBond API is hidden; the app tells the user to forget the device in Android settings.

### Serialized GATT operations
Android allows only one GATT operation at a time. Every read, write and descriptor write goes through `doOp()`, guarded by a `Mutex`, started with a callback that returns whether the operation began, and completed by `suspendCancellableCoroutine` with a timeout. Never call `gatt.readCharacteristic` or similar directly.

### Session setup
After discovery: enable notifications (security, environment, power, outputs, solar, battery, result), read everything once, then set the link to Connected. Config does not notify, so it is re-read 600 ms after any successful command.

### Sending a command
`send(body)`: read Nonce, compute `HMAC-SHA256(key, nonce || body)` truncated to 8 bytes, write `body || mac`, wait for a notification on Command Result (sequence, code), map the code to text with `resultText()`. Each attempt uses a fresh nonce. A missing key or a disconnected link returns a clear message instead of trying.

### Bonding is for the connection gate, not for commands
Firmware 0.7 uses bonding to decide who may stay connected, so the app pairs (Just Works, no PIN) during the controller's join window. Commands are still authenticated at application level with the shared key (`send()` above), and reads never require encryption, so Home Assistant's Bluetooth proxies keep reading the controller's adverts without pairing. The firmware design guide has the details.

A stale bond is the main failure to expect: if the controller is wiped (the two-step button wipe or `bonds clear`) the phone keeps its half. Android's Bluetooth list often hides LE-only bonds, so the app tells the user to forget the device in Android settings (it cannot do so itself without the hidden `removeBond` API, which it does not use).

## Alerts

`CamperService.onState()` runs on every state change:
- Takes `(active or latched) and ALARM_MASK` as "current".
- `fresh = current and alerted.inv()`: bits not yet notified.
- A notification is posted for fresh bits. Title is "Camper alarm" if any opening bit is set, else "Camper warning". If none of the fresh bits are active now, the text begins "While you were away".
- `alerted` keeps only bits still current, so a problem that clears and returns alerts again.
- Separate watch every 10 s: link down for over 60 s in Traveling mode raises "Lost contact with the camper"; it clears when the link returns.
- Known limit: the link-lost alert fires only in Traveling mode. In Secured a jammed or busy link raises no alert. Closing this needs a firmware-side change as well (see "Threat model and open hardening items" in the `camper-firmware` design guide).
- Channels: a low-importance status channel and a high-importance alert channel with vibration.
- The service returns `START_STICKY` and the app does not start on boot (the user prefers that). It is started from the UI switch.

## UI

- Two tabs, Status and Settings, in one scrolling column each. Cards are the `Section` composable; rows are `KeyValueRow`.
- Controls (`Switch`, `Slider`, buttons) are disabled unless `Link.Connected`.
- Sliders keep a local draft state and send on release (`onValueChangeFinished`) to avoid flooding the controller.
- Command results appear as a short message under the cards.
- Voltages use two decimals; temperatures one. `fmt()` shows an em dash for null.
- Colours come from the Material theme (`colorScheme.error` for alarms). Do not hard-code colours for status.
- The local helper `send { ... }` in screens launches a command and shows the result; the service toggle function is `changeService` (avoid the name `setServiceOn`, which clashes with the generated getter).

## Compatibility rules

- The protocol grows by appending bytes. Parsers check the minimum size and read optional trailing fields only if present (for example the camera byte in Outputs).
- Unknown alarm bits are ignored by `ALARM_MASK`.
- New characteristics are optional in `buildChars()`.
- Never change UUIDs or reorder fields. `Protocol.selfTest()` uses the shared test vector; keep it passing.

## Testing

- Build: `./gradlew assembleDebug` must succeed.
- `Protocol.selfTest()` (Settings, Run crypto self-test) proves the app's MAC matches the firmware's.
- Parser and builder changes: check against the byte layouts in `PROTOCOL.md`. These are pure functions and are good candidates for unit tests under `app/src/test`.
- Unit tests: `./gradlew testDebugUnitTest` runs `ProtocolTest` (the MAC test vector, and the Battery parser against the example payload in `PROTOCOL.md`, all-sentinel and short payloads).
- Manual: connect, change each control, watch the controller's console print "BLE command executed", cause each alarm, walk out of range and back, restart Bluetooth, reinstall.
- Join and bonding (real phone and controller, firmware 0.7): join with the button; force-stop and reopen the app (it must reconnect with no button); reboot the controller; wipe the bonds (hold 5 s, release, hold 1 s) and recover by forgetting Camper on the phone and joining again; try a second phone while the first is connected. Confirm the 0.6 behaviour (no bonding attempt) if you still have that firmware.
- Alerts need a real phone and the camper, or a bench controller.

## Extending the app

### Show a new value from the controller
1. Firmware adds it (see the firmware design guide) and documents it in `PROTOCOL.md`.
2. `Protocol.kt`: add a data class or field and a parser. Treat sentinel values (`0x7FFF`, `0xFFFF`) as null.
3. `CamperBle.kt`: add the field to `CamperState`; add the UUID to `buildChars()` as optional; read and notify it in `setupSession()`; handle it in `handleValue()`.
4. `MainActivity.kt`: add a card or row.

### Add a command
1. `Protocol.kt`: builder (`cmdXxx`) with the opcode and arguments.
2. `CamperBle.kt`: a suspend function that calls `send(Protocol.cmdXxx(...))`.
3. `MainActivity.kt`: a control that calls it through the screen's `send { }` helper.

### Add a new alarm
Add the bit and text to `ALARMS` in `Protocol.kt`. Notifications and the alarm list pick it up automatically. Add it to `OPENING_MASK` only if it means "something was opened".

## Decisions worth remembering

| Decision | Reason |
|---|---|
| No third-party BLE library | Fewer dependencies; the platform API is enough with a serialized queue. |
| `autoConnect = true` | Reconnect when the camper returns, without scanning. |
| Foreground service of type `connectedDevice` | Required for reliable background Bluetooth on current Android. |
| No start on boot | The user does not use the app often and prefers it manual. |
| Key in private SharedPreferences, backup off | Simple; the key never leaves the phone. Keystore-backed storage was not needed for this threat model. |
| Key never sent to the camper | It is entered on the controller over USB. |
| Reflection `refresh()` | Hidden API, but wrapped in a catch; failure only means a stale cache, which the UI explains. |
| Optional characteristics | Old firmware keeps working with a new app. |
| Bond only on firmware 0.7+, read Device Info first | Older firmware cannot bond; the version read works before encryption. |
| `holdOff` after a refused connection | Retrying in a loop floods the controller and gives the user no signal; the app shows what to do instead. |
| Direct connect after a user action, `autoConnect` otherwise | The join window is only 30 s; background reconnect is for bonded phones that come back into range. |
