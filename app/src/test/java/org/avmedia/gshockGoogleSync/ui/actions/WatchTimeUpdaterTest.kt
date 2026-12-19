package org.avmedia.gshockGoogleSync.ui.actions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class WatchTimeUpdaterTest {

    @Test
    fun buildExactLocalDateTimeDoesNotAddExtraDstSeconds() {
        // 2026-12-05T09:00:00.500Z -> Australia/Sydney is in AEDT (UTC+11)
        val utcMs = Instant.parse("2026-12-05T09:00:00.500Z").toEpochMilli()
        val sydney = WatchTimeUpdater.buildExactLocalDateTime(utcMs, ZoneId.of("Australia/Sydney"))
        assertEquals(20, sydney.hour)
        assertEquals(0, sydney.minute)
        assertEquals(0, sydney.second)
        assertEquals(500_000_000, sydney.nano)

        // 2026-07-05T09:00:00.250Z -> Europe/London is in BST (UTC+1)
        val summerUtcMs = Instant.parse("2026-07-05T09:00:00.250Z").toEpochMilli()
        val london = WatchTimeUpdater.buildExactLocalDateTime(summerUtcMs, ZoneId.of("Europe/London"))
        assertEquals(10, london.hour)
        assertEquals(0, london.minute)
        assertEquals(0, london.second)
        assertEquals(250_000_000, london.nano)
    }
}
