package org.avmedia.gshockGoogleSync.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SntpClientTest {

    @Test
    fun writeAndReadTimestampRoundTripsWithinOneMillisecond() {
        val buffer = ByteArray(48)
        val epochMs = 1_764_310_667_432L
        SntpClient.writeTimestamp(buffer, 32, epochMs)

        val decoded = SntpClient.readTimestamp(buffer, 32)
        assertTrue("Expected within 1ms, got diff=${kotlin.math.abs(decoded - epochMs)}", kotlin.math.abs(decoded - epochMs) <= 1L)
    }

    @Test
    fun parseResponseComputesClockOffsetAndRttAccurately() {
        // Phone clock is 250ms behind true NTP UTC time; network RTT is 40ms (20ms each way).
        val t1 = 1_764_310_000_000L // client send (phone clock)
        val t2 = 1_764_310_000_270L // server receive (true UTC: t1 + 250 + 20)
        val t3 = 1_764_310_000_274L // server transmit (4ms processing)
        val t4 = 1_764_310_000_044L // client receive (phone clock: t1 + 44)

        val buffer = ByteArray(48)
        // LI = 0, VN = 4, Mode = 4 (Server) -> 0x24
        buffer[0] = 0x24
        buffer[1] = 2 // Stratum 2
        SntpClient.writeTimestamp(buffer, 32, t2)
        SntpClient.writeTimestamp(buffer, 40, t3)

        val sample = SntpClient.parseResponse(buffer, t1, t4)
        assertNotNull(sample)
        // Expected offset: ((270) + (230)) / 2 = +250ms
        assertTrue("Expected ~250ms offset, got ${sample!!.offsetMs}", kotlin.math.abs(sample.offsetMs - 250L) <= 1L)
        // Expected RTT: (44) - (4) = 40ms
        assertTrue("Expected ~40ms RTT, got ${sample.roundTripMs}", kotlin.math.abs(sample.roundTripMs - 40L) <= 1L)
    }

    @Test
    fun parseResponseRejectsKissOfDeathAndUnsyncedPackets() {
        val buffer = ByteArray(48)
        buffer[0] = 0x24
        buffer[1] = 0 // Stratum 0 (Kiss-o'-Death)
        SntpClient.writeTimestamp(buffer, 32, 1_764_310_000_000L)
        SntpClient.writeTimestamp(buffer, 40, 1_764_310_000_000L)

        assertNull(SntpClient.parseResponse(buffer, 1_764_310_000_000L, 1_764_310_000_020L))

        // Leap == 3 (unsynchronized)
        buffer[0] = (0xC0 or 0x24).toByte()
        buffer[1] = 2
        assertNull(SntpClient.parseResponse(buffer, 1_764_310_000_000L, 1_764_310_000_020L))
    }

    @Test
    fun readTimestampReturnsZeroForUnsetField() {
        assertEquals(0L, SntpClient.readTimestamp(ByteArray(48), 32))
    }
}
