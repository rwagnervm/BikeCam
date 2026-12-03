package com.bikecam

import com.bikecam.gopro.GoProDevice
import com.bikecam.gopro.GoProProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class GoProProtocolTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun uuids() {
        assertEquals("b5f90072-aa8d-11e3-9046-0002a5d5c51b", GoProProtocol.COMMAND.toString())
        assertEquals("b5f90077-aa8d-11e3-9046-0002a5d5c51b", GoProProtocol.QUERY_RESPONSE.toString())
        assertEquals("0000fea6-0000-1000-8000-00805f9b34fb", GoProProtocol.ADVERTISED_SERVICE.toString())
    }

    @Test
    fun commands() {
        assertArrayEquals(bytes(0x03, 0x01, 0x01, 0x01), GoProProtocol.shutter(true))
        assertArrayEquals(bytes(0x03, 0x01, 0x01, 0x00), GoProProtocol.shutter(false))
        assertArrayEquals(bytes(0x01, 0x18), GoProProtocol.hilight())
        assertArrayEquals(bytes(0x03, 0x5B, 0x01, 0x42), GoProProtocol.keepAlive())
        assertArrayEquals(bytes(0x0A, 0x53, 6, 8, 10, 13, 33, 35, 54, 70, 85), GoProProtocol.registerStatuses())
        assertArrayEquals(bytes(0x03, 0x17, 0x01, 0x01), GoProProtocol.apControl(true))
        assertArrayEquals(bytes(0x03, 0x17, 0x01, 0x00), GoProProtocol.apControl(false))
        assertEquals("b5f90002-aa8d-11e3-9046-0002a5d5c51b", GoProProtocol.WIFI_AP_SSID.toString())
    }

    @Test
    fun setDateTime() {
        val cal = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 30, 7, 5, 9) }
        assertArrayEquals(bytes(0x09, 0x0D, 0x07, 0x07, 0xEA, 11, 30, 7, 5, 9), GoProProtocol.setDateTime(cal))
    }

    @Test
    fun clockSyncWaitsForWholeSecond() {
        assertEquals(1_000L, GoProProtocol.clockSyncAt(0L))
        assertEquals(2_000L, GoProProtocol.clockSyncAt(1_000L))
        assertEquals(2_000L, GoProProtocol.clockSyncAt(1_700L)) // 1,7 s + 0,3 s cai exatamente em 2 s
        assertEquals(3_000L, GoProProtocol.clockSyncAt(1_701L))
        assertEquals(1_796_000_001_000L, GoProProtocol.clockSyncAt(1_796_000_000_123L))
        assertEquals(5_000L, GoProProtocol.clockSyncAt(5_000L, minWaitMs = 0L))
    }

    @Test
    fun commandResponse() {
        val r = GoProProtocol.parseCommandResponse(bytes(0x01, 0x00))!!
        assertEquals(GoProProtocol.CMD_SHUTTER, r.id)
        assertTrue(r.ok)
        assertEquals(2, GoProProtocol.parseCommandResponse(bytes(0x01, 0x02))!!.result)
        assertNull(GoProProtocol.parseCommandResponse(bytes(0x01)))
    }

    @Test
    fun statusMessage() {
        // 0x93 (aviso), ok, encoding=1, bateria=87%, progresso do vídeo = 300 s (4 bytes)
        val m = GoProProtocol.parseStatusMessage(bytes(0x93, 0x00, 10, 1, 1, 70, 1, 87, 13, 4, 0, 0, 0x01, 0x2C))!!
        assertEquals(GoProProtocol.QUERY_STATUS_PUSH, m.queryId)
        assertEquals(1L, m.values[GoProProtocol.STATUS_ENCODING])
        assertEquals(87L, m.values[GoProProtocol.STATUS_BATTERY_PERCENT])
        assertEquals(300L, m.values[GoProProtocol.STATUS_VIDEO_PROGRESS])
        // valor truncado no fim: ignorado sem quebrar
        val t = GoProProtocol.parseStatusMessage(bytes(0x53, 0x00, 8, 1, 0, 70, 4, 1))!!
        assertEquals(0L, t.values[GoProProtocol.STATUS_BUSY])
        assertNull(t.values[GoProProtocol.STATUS_BATTERY_PERCENT])
    }

    @Test
    fun assemblerSinglePacket() {
        val a = GoProProtocol.Assembler()
        assertArrayEquals(bytes(0x01, 0x00), a.accept(bytes(0x02, 0x01, 0x00)))
    }

    @Test
    fun assemblerContinuation() {
        val a = GoProProtocol.Assembler()
        // cabeçalho estendido de 13 bits: tamanho 25
        val payload = ByteArray(25) { it.toByte() }
        val first = byteArrayOf(0x20, 25) + payload.copyOfRange(0, 18)
        val second = byteArrayOf(0x80.toByte()) + payload.copyOfRange(18, 25)
        assertNull(a.accept(first))
        assertArrayEquals(payload, a.accept(second))
        // continuação solta é descartada
        assertNull(a.accept(bytes(0x81, 1, 2)))
    }

    @Test
    fun deviceEncoding() {
        val d = GoProDevice("AA:BB:CC:DD:EE:FF", "GoPro 1234")
        assertEquals(d, GoProDevice.decode(d.encode()))
        assertNull(GoProDevice.decode(null))
        assertNull(GoProDevice.decode("lixo"))
    }
}
