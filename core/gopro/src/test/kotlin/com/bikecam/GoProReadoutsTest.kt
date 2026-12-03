package com.bikecam

import com.bikecam.gopro.GoProFormat
import com.bikecam.gopro.GoProProtocol
import com.bikecam.gopro.SdCardStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoProReadoutsTest {
    @Test
    fun sdCardStatusIsSigned() {
        assertEquals(SdCardStatus.UNKNOWN, SdCardStatus.fromStatus(0xFF))
        assertEquals(SdCardStatus.OK, SdCardStatus.fromStatus(0))
        assertEquals(SdCardStatus.REMOVED, SdCardStatus.fromStatus(2))
        assertEquals(SdCardStatus.SWAPPED, SdCardStatus.fromStatus(8))
        assertEquals(SdCardStatus.UNKNOWN, SdCardStatus.fromStatus(5))
    }

    @Test
    fun clock() {
        assertEquals("0:00", GoProFormat.clock(0))
        assertEquals("0:42", GoProFormat.clock(42))
        assertEquals("12:05", GoProFormat.clock(725))
        assertEquals("1:02:03", GoProFormat.clock(3723))
    }

    @Test
    fun remainingAndSpace() {
        assertEquals("< 1 min", GoProFormat.remaining(59))
        assertEquals("42 min", GoProFormat.remaining(42 * 60 + 30))
        assertEquals("2 h 05 min", GoProFormat.remaining(125 * 60))
        assertEquals("850 MB", GoProFormat.space(850L * 1024))
        assertEquals("58,3 GB", GoProFormat.space((58.3 * 1024 * 1024).toLong()))
    }

    @Test
    fun recordingSeconds() {
        assertNull(GoProFormat.recordingSeconds(false, 10, 1_000, 0, 5_000))
        // Último aviso: 10 s gravados em t = 1 s; agora t = 3,5 s.
        assertEquals(12L, GoProFormat.recordingSeconds(true, 10, 1_000, 0, 3_500))
        // Sem o status 13: conta desde o início.
        assertEquals(4L, GoProFormat.recordingSeconds(true, null, 0, 1_000, 5_200))
    }

    @Test
    fun statusMessageWith64BitSpaceAndSignedStorage() {
        // [0x13, ok, 54 (8 bytes) = 61 GB em KB, 33 (1 byte) = -1, 35 (4 bytes) = 7200 s]
        val kb = 61L * 1024 * 1024
        val bytes = mutableListOf(0x13, 0x00, 54, 8)
        for (i in 7 downTo 0) bytes += ((kb shr (8 * i)) and 0xFF).toInt()
        bytes += listOf(33, 1, 0xFF, 35, 4, 0x00, 0x00, 0x1C, 0x20)
        val m = GoProProtocol.parseStatusMessage(ByteArray(bytes.size) { bytes[it].toByte() })!!
        assertEquals(kb, m.values[GoProProtocol.STATUS_SD_REMAINING_KB])
        assertEquals(SdCardStatus.UNKNOWN, SdCardStatus.fromStatus(m.values[GoProProtocol.STATUS_PRIMARY_STORAGE]!!))
        assertEquals(7200L, m.values[GoProProtocol.STATUS_REMAINING_VIDEO_SECONDS])
    }
}
