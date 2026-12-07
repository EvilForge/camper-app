package com.camper.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test
    fun macMatchesProtocolTestVector() {
        assertTrue(Protocol.selfTest())
    }

    /** The example payload in PROTOCOL.md (SmartShunt section). */
    @Test
    fun parsesBatteryExample() {
        val b = Protocol.parseBattery(Protocol.hexToBytes("02af0266efffff7c33f20238010400026d010300")!!)
        assertNotNull(b)
        b!!
        assertEquals(2, b.status)
        assertEquals(68.7, b.socPct!!, 1e-9)
        assertEquals(-4.25, b.currentA!!, 1e-9)
        assertEquals(13.18, b.battV!!, 1e-9)
        assertEquals(754, b.minutesToGo)
        assertEquals(31.2, b.consumedAh!!, 1e-9)
        assertEquals(0x0004, b.alarm)
        assertEquals(listOf("Low state of charge"), Protocol.shuntAlarmNames(b.alarm))
        assertEquals(Protocol.Aux.TEMPERATURE_F, b.aux)
        assertEquals(36.5, b.auxValue!!, 1e-9)
        assertEquals(3, b.ageS)
    }

    /** What the controller sends before the first good reading: every value is its sentinel. */
    @Test
    fun batterySentinelsBecomeNull() {
        val b = Protocol.parseBattery(Protocol.hexToBytes("01ffffffffff7fffffffffffff0000ffff7fffff")!!)!!
        assertEquals(1, b.status)
        assertNull(b.socPct)
        assertNull(b.currentA)
        assertNull(b.battV)
        assertNull(b.minutesToGo)
        assertNull(b.consumedAh)
        assertEquals(0, b.alarm)
        assertEquals(Protocol.Aux.NONE, b.aux)
        assertNull(b.auxValue)
        assertNull(b.ageS)
    }

    @Test
    fun shortBatteryPayloadIsIgnored() {
        assertNull(Protocol.parseBattery(ByteArray(19)))
    }

    @Test
    fun shuntAlarmNamesCoverSeveralBits() {
        assertEquals(listOf("Low voltage", "Low temperature", "BMS lockout"), Protocol.shuntAlarmNames(0x2021))
        assertEquals(listOf("Alarm bit 15"), Protocol.shuntAlarmNames(0x8000))
    }

    @Test
    fun configReadsDrawLimitOnlyWhenPresent() {
        // setpoint 100 F, warn 12.5/12.8 V, critical 12.0/12.4 V
        val old = Protocol.hexToBytes("6400c4091009e02e7809580b")!!.copyOf(10)
        assertNull(Protocol.parseConfig(old)!!.drawLimitA)
        val withDraw = old + byteArrayOf(0xE8.toByte(), 0x03)          // 1000 mA
        assertEquals(1.0, Protocol.parseConfig(withDraw)!!.drawLimitA!!, 1e-9)
    }

    @Test
    fun drawCommandAndAlarmText() {
        assertEquals(listOf<Byte>(8, 0xE8.toByte(), 0x03), Protocol.cmdDraw(1000).toList())
        assertEquals(listOf("Unexpected power draw while secured"), Protocol.alarmNames(1 shl 11))
    }
}
