import org.junit.Assert.assertEquals
import org.junit.Test

class RealTimeClockTest {

    @Test
    fun exactSecondBoundary_waitsFullSecond() {
        assertEquals(1000L, millisUntilNextSecond(nowMs = 1_700_000_000_000L, offsetMs = 0L))
        assertEquals(1000L, millisUntilNextSecond(nowMs = 1_700_000_000_208L, offsetMs = 792L))
    }

    @Test
    fun midSecond_waitsOnlyRemainingMillis() {
        assertEquals(508L, millisUntilNextSecond(nowMs = 1_700_000_000_492L, offsetMs = 0L))
        assertEquals(208L, millisUntilNextSecond(nowMs = 1_700_000_000_000L, offsetMs = 792L))
    }

    @Test
    fun negativeOffset_wrapsCleanly() {
        assertEquals(250L, millisUntilNextSecond(nowMs = 1_700_000_000_000L, offsetMs = -250L))
    }
}
