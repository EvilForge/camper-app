# AGENTS.md: camper Android app

Rules and context for AI coding agents (and humans) working in this repo. Read [docs/DESIGN.md](docs/DESIGN.md) for the architecture. The Bluetooth contract lives in the **`camper-firmware` repo's `PROTOCOL.md`**; `Protocol.kt` mirrors it.

## What this is

A native Android app (Kotlin, Jetpack Compose, Material 3, min SDK 33, package `com.camper.controller`) that monitors and controls a camper's ESP32 controller over **Bluetooth Low Energy only**, and raises travel alerts through a foreground service.

## Two-repo project

This is one of two repos that make up the camper project. They are developed together and often opened side by side.

| Repo | Role | Local folder | Remote |
|---|---|---|---|
| `camper-app` (this one) | Android app (Kotlin) | `../camper-app` | `camper-app` on your git server |
| `camper-firmware` | ESP32-S3 firmware, **source of truth for `PROTOCOL.md`** | `../camper-firmware` | `camper-firmware` on your git server |

Protocol changes start in the firmware repo. Then copy its `PROTOCOL.md` over this repo's copy (never edit it here) and update `Protocol.kt`, `CamperBle.kt` and the UI. Each repo has its own git history; commit them separately.

## Commands

```
./gradlew assembleDebug      # build; must succeed
./gradlew lint               # should not add new warnings
./gradlew test               # unit tests, if present (Protocol.kt is a good target)
```

In some agent sandboxes Gradle and the Android SDK cannot be downloaded. If you cannot build, say so plainly and list what you could only review by reading. Never report a change as working that you did not compile.

## Hard constraints

1. **Platform APIs only.** No third-party Bluetooth, crypto or networking libraries. Use `BluetoothGatt`, `Mac`, etc.
2. **No internet.** Do not add the `INTERNET` permission, analytics, crash reporters or cloud services.
3. **Serialize GATT.** Android allows one operation at a time. All reads, writes and descriptor writes go through `doOp()` under `opMutex`. Never call GATT methods directly from the UI or service.
4. **Never log, display or commit the key.** It is stored in private `SharedPreferences` with backup disabled (`allowBackup=false`). Do not add the key to logs, notifications, analytics, exception messages, test fixtures or commit messages. The test-vector key (`000102...0f`) in `Protocol.selfTest()` is a public example only.
5. **Never commit signing material.** `*.jks`, `*.keystore`, `keystore.properties` and passwords stay out of the repo.
6. **The protocol is a contract.** Do not change UUIDs, opcode numbers, byte order (little-endian) or field order. Add by appending. `Protocol.selfTest()` must keep passing.
7. **Backward compatible with older firmware.** New characteristics are optional in `buildChars()`; new trailing bytes are read only if present; nullable state values show "No data yet" or an em dash.
8. **Keep the UI thread free.** No blocking calls in composables. Commands run in a coroutine through the screen's `send { }` helper.
9. **Alerts must not be lost.** Do not change the `alerted` bookkeeping in `CamperService.onState()` without understanding it (see the design guide). A problem notifies once, and again after it clears and returns.
10. **Permissions stay minimal:** `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`. Do not add location.
11. Don’t enable R8 shrinking for release builds.
12. **Never retry connections in a loop.** After the controller refuses a connection (a drop within 2 s of connecting), `CamperBle` sets `holdOff` and waits for the user (`join()` or choosing a device). Rapid retries flood the controller. A bonded phone gets exactly one automatic retry first.
13. **Bonding only for firmware 0.7 or newer** (`Protocol.supportsBonding`). Read Device Info before calling `createBond()`; never bond with older firmware.
14. **No hidden Bluetooth APIs for pairing.** The app does not call `removeBond`; it tells the user to forget the device in Android settings. `BluetoothGatt.refresh()` via reflection is the one tolerated exception (see below).

## Code conventions

- Kotlin official style, 4-space indent. Immutable data classes for state, `StateFlow` for observation.
- `Protocol.kt` is pure Kotlin: no Android classes, so it can be unit-tested on the JVM.
- Keep connection logic in `CamperBle`, notifications in `CamperService`, screens in `MainActivity`, bytes in `Protocol`.
- Comments explain why, not what. Keep units in names or comments (`mV`, `0.1 degF`, `Wh`).
- Status colours come from `MaterialTheme.colorScheme`; do not hard-code them.
- Sentinels from the controller (`0x7FFF`, `0xFFFF`, `0xFFFFFFFF`) become `null`.
- Name collisions to avoid: do not name a Kotlin function `setServiceOn` (the generated property setter clashes). The service toggle is `changeService`.

## When you change something, also update

| You changed | Update |
|---|---|
| A parser, builder, UUID or alarm text | `Protocol.kt`; check it still matches firmware `PROTOCOL.md`; README if user-visible |
| A new controller value or command | Firmware repo first (`PROTOCOL.md`, `FW_MINOR`), then `Protocol.kt`, `CamperBle.kt`, `MainActivity.kt` |
| Alert behaviour | README "Alerts" and `docs/DESIGN.md` "Alerts" |
| The join, bond or reconnect flow, or any `ConnIssue` text | README "Joining a controller" and "Troubleshooting", `docs/DESIGN.md` "Join button and bonding"; and check the firmware `PROTOCOL.md` still matches |
| `PROTOCOL.md` in this repo | It must be an exact copy of `../camper-firmware/PROTOCOL.md`; copy it, do not edit it here |
| Permissions or the manifest | README "Privacy and security" and "Installing" |
| The icon | `res/drawable/ic_camper_*.xml`, `res/mipmap-anydpi-v26/ic_launcher*.xml` |

## Things that look wrong but are intentional

- `connectGatt(autoConnect = true)` triggers a deprecation warning on some SDKs. It is deliberate; do not "fix" it without testing reconnection behaviour.
- The app calls the hidden `BluetoothGatt.refresh()` through reflection inside a try/catch to clear Android's cached service list. Failure is harmless.
- The Config characteristic does not notify. The app re-reads it 600 ms after a successful command.
- Commands are not rejected with a Bluetooth error; the result is read from the Command Result characteristic (sequence, code).
- The app does not start after a phone reboot. That is the owner's preference.
- The app does not alert about the Victron solar charger or the SmartShunt (including its alarm reason). Status only. The SOC alarms (bits 9 and 10) come from the controller as ordinary alarm bits, so they are not an exception.
- A drop less than 2 s after connecting is treated as "refused" (`QUICK_DROP_MS`). The firmware gives an unbonded phone 1.5 s outside its join window, so these two numbers must stay in that order.
- Device Info is read before bonding on purpose: it is the one read that works before encryption and it tells the app whether the firmware bonds at all.
- On Android the Bluetooth settings usually hide the Low Energy Camper bond; a stale bond there is the common reason a phone "does nothing" after the controller was wiped.
- Launcher icons are XML only (no `.webp` in the density folders). Leaving both causes "duplicate resources".

## Do not

- Do not add Wi-Fi/HTTP/cloud features, account systems or telemetry.
- Do not store or transmit the key anywhere but private app storage and the one place it is used (`Protocol.mac`).
- Do not add automatic key transfer over Bluetooth: the command key is entered by hand, and reads never depend on encryption.
- Do not rename the package or the application ID once phones have it installed (updates would fail).
- Do not commit `build/`, `.gradle/`, `local.properties`, APKs or keystores.

## Before you finish

1. The project builds, or you state clearly that you could not build it.
2. Docs in the table above are updated.
3. No secrets, no leftover debug logging of data, no new warnings you introduced.
4. List what needs a real phone or the real controller to confirm.
