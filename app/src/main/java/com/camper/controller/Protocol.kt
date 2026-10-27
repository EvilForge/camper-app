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
    val NONCE: UUID = uuid(0x0020)
    val COMMAND: UUID = uuid(0x0021)
    val RESULT: UUID = uuid(0x0022)
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // ---- Modes and alarms -------------------------------------------------
    val MODE_NAMES = listOf("Occupied", "Secured", "Sleeping", "Traveling")
    const val MODE_TRAVELING = 3

    // Bit 4 is reserved (it used to be "camera powered").
    private val ALARMS = listOf(
        0 to "Side door open",
        1 to "Rear door open",
        2 to "Driver window open",
        3 to "Passenger window open",
        5 to "Battery low",
        6 to "Battery CRITICAL",
        7 to "Panel over-temperature",
        8 to "Panel temperature sensor failed",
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
    )
    data class Config(
        val setpointF: Int, val warnSetV: Double, val warnClrV: Double,
        val critSetV: Double, val critClrV: Double,
    )
    data class Info(val fwMajor: Int, val fwMinor: Int, val uptimeS: Long, val resetReason: Int)

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun i16(b: ByteArray, i: Int): Int = u16(b, i).toShort().toInt()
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
        else Outputs(u8(b, 0), u8(b, 1), u8(b, 2) != 0, u8(b, 3) != 0, u8(b, 4) != 0, u8(b, 5))

    fun parseConfig(b: ByteArray): Config? =
        if (b.size < 10) null
        else Config(
            i16(b, 0), u16(b, 2) / 1000.0, u16(b, 4) / 1000.0,
            u16(b, 6) / 1000.0, u16(b, 8) / 1000.0,
        )

    fun parseInfo(b: ByteArray): Info? =
        if (b.size < 7) null
        else Info(u8(b, 0), u8(b, 1), u16(b, 2).toLong() or (u16(b, 4).toLong() shl 16), u8(b, 6))

    // ---- Commands ---------------------------------------------------------
    fun cmdMode(mode: Int) = byteArrayOf(1, mode.toByte())
    fun cmdFan(step: Int) = byteArrayOf(2, step.toByte())
    fun cmdLight(on: Boolean, percent: Int) = byteArrayOf(3, if (on) 1 else 0, percent.toByte())
    fun cmdSetpoint(degF: Int) = byteArrayOf(4, (degF and 0xFF).toByte(), ((degF shr 8) and 0xFF).toByte())
    fun cmdAck() = byteArrayOf(6)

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

    fun resultText(code: Int): String = when (code) {
        0 -> "Done"
        1 -> "Rejected: the key does not match the camper's key"
        2 -> "Rejected: bad command length"
        3 -> "Rejected: unknown command"
        4 -> "Locked out after repeated bad keys; wait 30 seconds"
        5 -> "The camper has no key set (run 'key gen' on its USB console)"
        6 -> "Camper is busy, try again"
        7 -> "Rejected: value out of range"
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
