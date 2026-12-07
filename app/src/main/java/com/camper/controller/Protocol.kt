package com.camper.controller

import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Wire format of the camper firmware. See PROTOCOL.md in the firmware project. */
object Protocol {
    private fun uuid(id: Int): UUID =
        UUID.fromString(String.format("7e1c%04x-5b3a-4f7e-9c2d-8a1f6b0d4e21", id))

    val SERVICE: UUID = uuid(0x0001)
    val SECURITY: UUID = uuid(0x0010)
    val ENVIRONMENT: UUID = uuid(0x0011)
    val POWER: UUID = uuid(0x0012)
    val OUTPUTS: UUID = uuid(0x0013)
    val CONFIG: UUID = uuid(0x0014)
    val INFO: UUID = uuid(0x0015)
    val SOLAR: UUID = uuid(0x0016)
    val BATTERY: UUID = uuid(0x0017)   // firmware 0.8+
    val NONCE: UUID = uuid(0x0020)
    val COMMAND: UUID = uuid(0x0021)
    val RESULT: UUID = uuid(0x0022)
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // ---- Modes and alarms -------------------------------------------------
    val MODE_NAMES = listOf("Occupied", "Secured", "Sleeping", "Traveling")
    const val MODE_TRAVELING = 3

    // Bit 4: camera power left on while Secured or Sleeping (clears itself, never latched).
    private val ALARMS = listOf(
        0 to "Side door open",
        1 to "Rear door open",
        2 to "Driver window open",
        3 to "Passenger window open",
        4 to "Backup camera left on",
        5 to "Battery low",
        6 to "Battery CRITICAL",
        7 to "Panel over-temperature",
        8 to "Panel temperature sensor failed",
        9 to "Battery charge low",
        10 to "Battery charge CRITICAL",
        11 to "Unexpected power draw while secured",
    )
    val ALARM_MASK: Int = ALARMS.fold(0) { acc, p -> acc or (1 shl p.first) }

    fun alarmNames(bits: Int): List<String> =
        ALARMS.filter { (bits and (1 shl it.first)) != 0 }.map { it.second }

    /** Alarm bits that mean someone opened something (as opposed to power/thermal problems). */
    const val OPENING_MASK = 0x0F

    val CONTACT_NAMES = listOf("Side door", "Rear door", "Driver window", "Passenger window")

    // ---- Decoded values ---------------------------------------------------
    data class Security(val contacts: Int, val mode: Int, val active: Int, val latched: Int)
    data class Env(val panelF: Double?, val humidity: Double?, val insideF: Double?, val outsideF: Double?)
    data class Power(val mainV: Double, val flags: Int)
    data class Outputs(
        val fan: Int, val manualFan: Int, val autoOn: Boolean,
        val panelFan: Boolean, val lightOn: Boolean, val lightPct: Int,
        val cameraOn: Boolean = false,
    )
    data class Config(
        val setpointF: Int, val warnSetV: Double, val warnClrV: Double,
        val critSetV: Double, val critClrV: Double,
        val drawLimitA: Double? = null,   // unexpected-draw limit while Secured; null on firmware older than 0.11
    )
    /** Victron MPPT as heard by the camper. status: 0 no key, 1 searching, 2 live, 3 key does not match. */
    data class Solar(
        val status: Int, val state: Int, val error: Int,
        val battV: Double?, val currentA: Double?, val pvW: Int?, val yieldWh: Long?, val ageS: Int?,
    )
    /**
     * Victron SmartShunt as heard by the camper (firmware 0.8+). status as [Solar].
     * currentA is positive while charging. minutesToGo is null when unknown or not discharging.
     * alarm holds the shunt's own alarm reason bits (see [shuntAlarmNames]); 0 = none.
     */
    data class Battery(
        val status: Int, val socPct: Double?, val currentA: Double?, val battV: Double?,
        val minutesToGo: Int?, val consumedAh: Double?, val alarm: Int,
        val aux: Aux, val auxValue: Double?, val ageS: Int?,
    )

    /** What the shunt's aux input measures, as set in VictronConnect. Values: V for voltages, degF for temperature. */
    enum class Aux { STARTER_V, MIDPOINT_V, TEMPERATURE_F, NONE }

    data class Info(val fwMajor: Int, val fwMinor: Int, val uptimeS: Long, val resetReason: Int)

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun i16(b: ByteArray, i: Int): Int = u16(b, i).toShort().toInt()
    private fun i32(b: ByteArray, i: Int): Int = u16(b, i) or (u16(b, i + 2) shl 16)
    private fun tenths(raw: Int): Double? = if (raw == 0x7FFF) null else raw / 10.0

    fun parseSecurity(b: ByteArray): Security? =
        if (b.size < 6) null else Security(u8(b, 0), u8(b, 1), u16(b, 2), u16(b, 4))

    fun parseEnv(b: ByteArray): Env? =
        if (b.size < 8) null
        else Env(tenths(i16(b, 0)), tenths(i16(b, 2)), tenths(i16(b, 4)), tenths(i16(b, 6)))

    fun parsePower(b: ByteArray): Power? =
        if (b.size < 3) null else Power(u16(b, 0) / 1000.0, u8(b, 2))

    fun parseOutputs(b: ByteArray): Outputs? =
        if (b.size < 6) null
        else Outputs(
            u8(b, 0), u8(b, 1), u8(b, 2) != 0, u8(b, 3) != 0, u8(b, 4) != 0, u8(b, 5),
            b.size >= 7 && u8(b, 6) != 0,   // older firmware sends 6 bytes
        )

    fun parseConfig(b: ByteArray): Config? =
        if (b.size < 10) null
        else Config(
            i16(b, 0), u16(b, 2) / 1000.0, u16(b, 4) / 1000.0,
            u16(b, 6) / 1000.0, u16(b, 8) / 1000.0,
            if (b.size >= 12) u16(b, 10) / 1000.0 else null,
        )

    fun parseSolar(b: ByteArray): Solar? {
        if (b.size < 15) return null
        val batt = u16(b, 3)
        val cur = i16(b, 5)
        val pv = u16(b, 7)
        val yieldRaw = u16(b, 9).toLong() or (u16(b, 11).toLong() shl 16)
        val age = u16(b, 13)
        return Solar(
            u8(b, 0), u8(b, 1), u8(b, 2),
            if (batt == 0xFFFF) null else batt / 1000.0,
            if (cur == 0x7FFF) null else cur / 10.0,
            if (pv == 0xFFFF) null else pv,
            if (yieldRaw == 0xFFFFFFFFL) null else yieldRaw,
            if (age == 0xFFFF) null else age,
        )
    }

    fun parseBattery(b: ByteArray): Battery? {
        if (b.size < 20) return null
        val soc = u16(b, 1)
        val cur = i32(b, 3)
        val batt = u16(b, 7)
        val ttg = u16(b, 9)
        val used = u16(b, 11)
        val auxRaw = i16(b, 16)
        val age = u16(b, 18)
        val aux = when (u8(b, 15)) {
            0 -> Aux.STARTER_V
            1 -> Aux.MIDPOINT_V
            2 -> Aux.TEMPERATURE_F
            else -> Aux.NONE   // 3 none, 0xFF unknown
        }
        val auxValue = when {
            auxRaw == 0x7FFF || aux == Aux.NONE -> null
            aux == Aux.TEMPERATURE_F -> auxRaw / 10.0   // 0.1 degF
            else -> auxRaw / 1000.0                     // mV
        }
        return Battery(
            u8(b, 0),
            if (soc == 0xFFFF) null else soc / 10.0,
            if (cur == 0x7FFFFFFF) null else cur / 1000.0,
            if (batt == 0xFFFF) null else batt / 1000.0,
            if (ttg == 0xFFFF) null else ttg,
            if (used == 0xFFFF) null else used / 10.0,
            u16(b, 13),
            aux, auxValue,
            if (age == 0xFFFF) null else age,
        )
    }

    // The SmartShunt's own alarm reason bits (Victron Instant Readout), not the controller's alarm bits.
    private val SHUNT_ALARMS = listOf(
        "Low voltage", "High voltage", "Low state of charge", "Low starter voltage",
        "High starter voltage", "Low temperature", "High temperature", "Midpoint voltage",
        "Overload", "DC ripple", "Low AC output voltage", "High AC output voltage",
        "Short circuit", "BMS lockout",
    )

    fun shuntAlarmNames(bits: Int): List<String> =
        (0 until 16).filter { (bits and (1 shl it)) != 0 }
            .map { SHUNT_ALARMS.getOrNull(it) ?: "Alarm bit $it" }

    /** Text for the ESP32 reset reason (esp_reset_reason_t); the controller sends the raw code. */
    fun resetReasonName(code: Int): String = when (code) {
        0 -> "Unknown"
        1 -> "Power on"
        2 -> "External reset"
        3 -> "Software restart"
        4 -> "Crash (panic)"
        5 -> "Interrupt watchdog"
        6 -> "Task watchdog"
        7 -> "Other watchdog"
        8 -> "Woke from deep sleep"
        9 -> "Brownout (supply voltage dipped)"
        10 -> "SDIO reset"
        11 -> "USB reset"
        12 -> "JTAG reset"
        13 -> "eFuse error"
        14 -> "Power glitch"
        15 -> "CPU lockup"
        else -> "Unknown ($code)"
    }

    fun chargeStateName(state: Int): String = when (state) {
        0 -> "Off"
        1 -> "Low power"
        2 -> "Fault"
        3 -> "Bulk"
        4 -> "Absorption"
        5 -> "Float"
        6 -> "Storage"
        7 -> "Equalize"
        245 -> "Starting up"
        247 -> "Auto-equalize"
        252 -> "External control"
        0xFF -> "Unknown"
        else -> "State $state"
    }

    fun chargerErrorName(code: Int): String = when (code) {
        0 -> "None"
        2 -> "Battery voltage too high"
        17 -> "Charger overheated"
        18 -> "Charger over-current"
        26 -> "Terminals overheated"
        33 -> "Solar voltage too high"
        34 -> "Solar current too high"
        0xFF -> "Unknown"
        else -> "Error $code"
    }

    fun parseInfo(b: ByteArray): Info? =
        if (b.size < 7) null
        else Info(u8(b, 0), u8(b, 1), u16(b, 2).toLong() or (u16(b, 4).toLong() shl 16), u8(b, 6))

    // ---- Commands ---------------------------------------------------------
    fun cmdMode(mode: Int) = byteArrayOf(1, mode.toByte())
    fun cmdFan(step: Int) = byteArrayOf(2, step.toByte())
    fun cmdLight(on: Boolean, percent: Int) = byteArrayOf(3, if (on) 1 else 0, percent.toByte())
    fun cmdSetpoint(degF: Int) = byteArrayOf(4, (degF and 0xFF).toByte(), ((degF shr 8) and 0xFF).toByte())
    fun cmdAck() = byteArrayOf(6)
    fun cmdCamera(on: Boolean) = byteArrayOf(7, if (on) 1 else 0)
    fun cmdDraw(limitMa: Int) = byteArrayOf(8, (limitMa and 0xFF).toByte(), ((limitMa shr 8) and 0xFF).toByte())

    /** which: 0 = warning, 1 = critical. Thresholds in millivolts. */
    fun cmdVolts(which: Int, setMv: Int, clearMv: Int) = byteArrayOf(
        5, which.toByte(),
        (setMv and 0xFF).toByte(), ((setMv shr 8) and 0xFF).toByte(),
        (clearMv and 0xFF).toByte(), ((clearMv shr 8) and 0xFF).toByte(),
    )

    /** First 8 bytes of HMAC-SHA256(key, nonce || body). */
    fun mac(key: ByteArray, nonce: ByteArray, body: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(nonce + body).copyOf(8)
    }

    /** First firmware minor version (major 0) that bonds with phones during the join window. */
    const val BONDING_MIN_MINOR = 7

    fun supportsBonding(i: Info): Boolean = i.fwMajor > 0 || i.fwMinor >= BONDING_MIN_MINOR

    /** First firmware minor version (major 0) with the Battery (SmartShunt) characteristic. */
    const val BATTERY_MIN_MINOR = 8

    fun supportsBattery(i: Info): Boolean = i.fwMajor > 0 || i.fwMinor >= BATTERY_MIN_MINOR

    fun resultText(code: Int): String = when (code) {
        0 -> "Done"
        1 -> "Rejected: the key does not match the camper's key"
        2 -> "Rejected: bad command length"
        3 -> "Rejected: unknown command"
        // Firmware 0.5+ disconnects after 5 bad keys and the app reconnects; older firmware locks writes for 30 s.
        4 -> "Too many bad keys: check the key in Settings, then try again (older firmware: wait 30 seconds)"
        5 -> "The camper has no key set (run 'key gen' on its USB console)"
        6 -> "Camper is busy, try again"
        7 -> "Rejected: value out of range"
        8 -> "The command expired before it reached the camper, try again"
        else -> "Unexpected result code $code"
    }

    // ---- Hex helpers and self-test ---------------------------------------
    fun hexToBytes(s: String): ByteArray? {
        val c = s.trim().lowercase()
        if (c.isEmpty() || c.length % 2 != 0) return null
        if (!c.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return ByteArray(c.length / 2) { i -> c.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    fun toHex(b: ByteArray): String = b.joinToString("") { String.format("%02x", it.toInt() and 0xFF) }

    /** Same vector as PROTOCOL.md: proves this app computes the same MAC as the firmware expects. */
    fun selfTest(): Boolean {
        val key = hexToBytes("000102030405060708090a0b0c0d0e0f") ?: return false
        val nonce = hexToBytes("a1b2c3d4e5f60718") ?: return false
        return toHex(mac(key, nonce, cmdMode(3))) == "7c78c3ba3634d76c"
    }
}
