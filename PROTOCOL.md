# Camper BLE protocol (firmware 0.11)

All multi-byte values are little-endian. UUIDs are `7e1c<id>-5b3a-4f7e-9c2d-8a1f6b0d4e21`
(`<id>` is the 4-hex-digit ID below, so the service is `7e1c0001-5b3a-4f7e-9c2d-8a1f6b0d4e21`).
The device advertises as **Camper**. Reads and notifications need no authentication; only
writes to the Command characteristic do.

**Connecting (firmware 0.6+).** The controller keeps a GATT connection only while its join
window is open: someone presses the physical join button on the device, which opens a 30 s window
(a short press; the LED blinks blue). A connection attempt outside the window is accepted by the radio
and then dropped by the controller (the app sees a disconnect straight after connecting): at once in
0.6, within 1.5 s in 0.7 unless the phone encrypts with a stored bond (below). A link made inside the
window stays up after the window closes. Home Assistant's passive BTHome adverts are not affected.
Older firmware accepted connections at any time.

**Bonding (firmware 0.7+).** Inside the join window a phone may also *bond* with the controller:
LE Secure Connections, Just Works, no PIN (the phone starts pairing when it first needs encryption,
or when the app calls `createBond()`). Outside the window a connection is kept only if the phone
encrypts with a stored bond within 1.5 s, so a bonded phone reconnects at any time with no button
press; any other client is dropped within that 1.5 s (a client must treat a drop within about 2 s of
connecting as "refused"). Bonding is switched off outside the window, so a pairing attempt then stores
nothing. Up to 3 phones can be bonded. `bonds` lists them and `bonds clear` forgets them all on the USB
console; holding the join button for 5 s arms the same wipe and a second hold of 1 s within 15 s confirms it
(LED amber after 1 s, red blinking while armed, solid red for 2 s once cleared). A phone whose bond was cleared must forget the controller in its Bluetooth settings and join
again. A bonded phone's link is encrypted, but reading state never requires encryption. Device Info (0015) is readable before bonding;
read it first, because firmware below 0.7 does not bond and a client should not call `createBond()`
there. Characteristics, payloads, opcodes and the command key are unchanged.

## Characteristics

| ID | Name | Access | Payload |
|---|---|---|---|
| 0010 | Security | read, notify on change | `contacts u8` (bit0 side door, bit1 rear door, bit2 driver window, bit3 passenger window; **1 = open**), `mode u8`, `active u16`, `latched u16` |
| 0011 | Environment | read, notify every 5 s | `panel temp i16`, `panel humidity i16`, `inside temp i16`, `outside temp i16` (temps in 0.1 degF, humidity in 0.1 %, `0x7FFF` = no reading) |
| 0012 | Power | read, notify every 5 s | `main mV u16`, `flags u8` (bit0 reserved, bit1 low-V warning, bit2 low-V critical) |
| 0013 | Outputs | read, notify on change | `fan step u8` (actual, 0-10), `manual step u8`, `auto ventilation u8`, `panel fan u8`, `light on u8`, `light % u8`, `camera on u8` (7th byte; older firmware sends 6) |
| 0014 | Config | read | `setpoint i16` (degF), `warn set u16`, `warn clear u16`, `critical set u16`, `critical clear u16` (mV), `draw limit u16` (mA, unexpected-draw alarm while Secured; firmware 0.11+, older firmware sends 10 bytes) |
| 0015 | Device info | read | `fw major u8`, `fw minor u8`, `uptime u32` (s, refreshed every 10 s), `reset reason u8` |
| 0016 | Solar (Victron MPPT) | read, notify (5 s) | `status u8` (0 no key, 1 searching, 2 live, 3 key mismatch), `state u8` (Victron operation mode, 0xFF unknown), `error u8`, `battery mV u16` (0xFFFF unknown), `current 0.1 A i16` (0x7FFF unknown), `PV W u16` (0xFFFF unknown), `yield today Wh u32` (0xFFFFFFFF unknown), `age s u16` (0xFFFF never heard) |
| 0017 | Battery (Victron SmartShunt, firmware 0.8+) | read, notify (5 s) | 20 bytes: `status u8` (as 0016), `SOC u16` (0.1 %, 0xFFFF unknown), `current i32` (mA, positive = charging, 0x7FFFFFFF unknown), `battery mV u16` (0xFFFF unknown), `time to go u16` (minutes, 0xFFFF unknown or not discharging), `consumed u16` (0.1 Ah since the last full charge, 0xFFFF unknown), `alarm reason u16` (see below, 0 = none), `aux type u8` (0 starter voltage, 1 midpoint voltage, 2 temperature, 3 none, 0xFF unknown), `aux i16` (mV for types 0 and 1, 0.1 degF for type 2, 0x7FFF no reading), `age s u16` (0xFFFF never heard). Until the first good reading (status not 2) every value is its unknown sentinel |
| 0020 | Nonce | read | 8 random bytes. Each read returns a fresh nonce for that connection only; it is good for one write attempt within 30 s |
| 0021 | Command | write (with response) | see below |
| 0022 | Command result | read, notify | `sequence u8`, `code u8` (sequence increments per attempt). Since 0.5 a connection only sees the results of its own writes; a read before any write returns `00 ff` |

**Mode:** 0 Occupied, 1 Secured, 2 Sleeping, 3 Traveling.

**Alarm bits** (`active` and `latched`): bit0 side door, bit1 rear door, bit2 driver window,
bit3 passenger window, bit4 camera left on (Secured or Sleeping; never latched), bit5 low-V warning, bit6 low-V critical,
bit7 panel over-temperature, bit8 panel sensor failure, bit9 battery state of charge low (warning, firmware 0.9+),
bit10 battery state of charge critical (firmware 0.9+). Bits 9 and 10 come from the SmartShunt (warning below 40 %,
critical below 30 %) and are never raised while the shunt is missing or stale.
Bit11 unexpected draw while Secured (firmware 0.11+): net battery discharge above the Config draw limit for 5 minutes. Latched.

## Sending a command

1. Read the **Nonce** characteristic (8 bytes) on the same connection, right before writing.
2. Build `body = opcode || args`.
3. `mac = HMAC-SHA256(key, nonce || body)[0:8]`, with the 16-byte key set over USB (`key gen`).
4. Write `body || mac` to **Command**.
5. Read or wait for a notification on **Command result**; `code 0` means accepted and queued.

| Opcode | Args | Meaning |
|---|---|---|
| 01 | `mode u8` (0-3) | Set mode. Occupied or Sleeping clears door/window latches. |
| 02 | `step u8` (0-10) | Manual fan step. Automatic ventilation can still raise the actual speed. |
| 03 | `on u8`, `percent u8` | Light on (percent 1-100) or off (percent ignored). |
| 04 | `degF i16` (60-160) | Panel ventilation setpoint. |
| 05 | `which u8` (0 warn, 1 critical), `set mV u16`, `clear mV u16` | Low-voltage thresholds. 8000 <= set < clear <= 15000. |
| 06 | none | Acknowledge latched alarms that are no longer active. |
| 07 | `on u8` (0 or 1) | Backup camera power relay. It also switches off on entering Secured or Sleeping. |
| 08 | `limit mA u16` (100-10000) | Unexpected-draw limit while Secured (firmware 0.11+). Saved in flash. |

Result codes: 0 ok, 1 bad MAC, 2 bad length, 3 unknown opcode, 4 locked out (the 5th bad MAC
in a row on one connection; the controller then disconnects that connection), 5 no key set,
6 command queue full, 7 argument out of range, 8 nonce expired, already used or not read on this
connection (read it again; firmware 0.5+).
A nonce is good for exactly one attempt within 30 s, so a captured command cannot be replayed and a
withheld command soon becomes useless. Nonces and bad-MAC counts are per connection, so another
client in range cannot invalidate your nonce or lock you out. Before 0.5, 5 bad MACs locked writes
for everyone for 30 s.

**Test vector** (key `000102030405060708090a0b0c0d0e0f`, nonce `a1b2c3d4e5f60718`,
set mode Traveling): write `01037c78c3ba3634d76c`.

Note: writes are not rejected with a BLE ATT error; the NimBLE library accepts the write and the
firmware reports the outcome on **Command result**.

## Key management (USB console)

`key gen` creates and stores a new random key and prints it. `key show` prints it again,
`key set <32 hex>` installs a known key, `key clear` disables writes.

## BTHome v2 advertisements (for Home Assistant)

Unencrypted, service UUID `0xFCD2`, alternating every 2 s. Home Assistant's BTHome integration
discovers the device automatically.

| Packet | Objects, in order | Home Assistant entities |
|---|---|---|
| Security | packet id, voltage, door x2, problem, tamper, window x2 | `voltage` controller supply voltage from its own ADC (V; the low-voltage alarms use the MPPT battery voltage instead, firmware 0.10+), `door_1` side door, `door_2` rear door, `problem` low voltage / over-temp / sensor failure / camera left on, `tamper` latched door or window alarm, `window_1` driver, `window_2` passenger |
| Environment | packet id, temperature x3, humidity | `temperature_1` panel, `temperature_2` inside, `temperature_3` outside (degC), `humidity` panel (%) |

Doors and windows are `on` when open. A missing probe is reported as -327.68 degC so the
positional temperature names never shift; treat that value as "no reading" in HA automations.

## Victron MPPT (Instant Readout)

The controller passively scans for the charger's encrypted advertisement (manufacturer id 0x02E1, readout type 0x01),
decrypts it with AES-128-CTR (counter block = 16-byte little-endian IV) and publishes it on characteristic 0016.
Setup: in VictronConnect enable *Instant readout via Bluetooth* on the VE.Direct dongle (firmware 2.41+), copy the
encryption key (32 hex characters), and on the controller's USB console run `vkey set <hex>`.
`vkey` alone prints status; `vkey show` / `vkey clear` manage the stored key. The key is never sent over BLE.
Home Assistant can read the charger directly with its own Victron BLE integration; no change is needed there.

## Victron SmartShunt (Instant Readout, firmware 0.8+)

The same scan also picks up the SmartShunt's own advertisement (readout type 0x02, battery monitor), which is decrypted
with the shunt's own key and published on characteristic 0017. Setup: enable *Instant readout via Bluetooth* on the
SmartShunt in VictronConnect, copy its encryption key, and run `skey set <hex>` on the USB console (`skey`, `skey show`,
`skey clear` as for `vkey`). The key is never sent over BLE. The MPPT does not relay the shunt's data, so 0016 is unchanged.

**Alarm reason** bits (the shunt's own alarms, as configured in VictronConnect; several can be set): bit0 low voltage,
bit1 high voltage, bit2 low SOC, bit3 low starter voltage, bit4 high starter voltage, bit5 low temperature,
bit6 high temperature, bit7 midpoint voltage, bit8 overload, bit9 DC ripple, bit10 low AC out voltage,
bit11 high AC out voltage, bit12 short circuit, bit13 BMS lockout. These are separate from the controller's alarm bits
in 0010. The controller raises only its own state-of-charge alarms (bits 9 and 10) from the SOC value, not from this field.

**Example payload**: `02af0266efffff7c33f20238010400026d010300` = live, SOC 68.7 %, -4.250 A (discharging), 13.18 V,
754 min to go, 31.2 Ah consumed, alarm reason 0x0004 (low SOC), aux type 2, 36.5 degF, 3 s old.

A client should treat a reading as stale when `age` is more than about 60 s, and show "looking for the shunt"
rather than an alarm.

## Backup camera relay

GPIO 5 drives a relay module (`CAMERA_ACTIVE_HIGH` in `config.h` selects the polarity). The state is not saved:
the camera is off after any reset. Changing to Secured or Sleeping switches it off once; it can be switched on again
afterwards. While it is on in those two modes, alarm bit 4 ("camera-on") is active. It is a warning only, is never
latched, and appears in the BTHome `problem` flag.
