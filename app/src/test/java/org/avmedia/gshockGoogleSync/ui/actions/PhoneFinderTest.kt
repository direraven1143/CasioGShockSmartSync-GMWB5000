package org.avmedia.gshockGoogleSync.ui.actions

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneFinderTest {

    @Test
    fun liftDetector_ignoresMotionDuringGracePeriod() {
        val detector = PhoneFinder.LiftDetector(startTimeMs = 1_000L)
        assertFalse(detector.onSample(0f, 0f, 18f, nowMs = 1_500L))
        assertFalse(detector.onSample(0f, 0f, 18f, nowMs = 2_000L))
        assertFalse(detector.onSample(0f, 0f, 18f, nowMs = 2_999L))
    }

    @Test
    fun liftDetector_ignoresSingleSpikeFromSpeakerVibration() {
        val detector = PhoneFinder.LiftDetector(startTimeMs = 1_000L)
        assertFalse(detector.onSample(0f, 0f, 15f, nowMs = 3_100L))
        assertFalse(detector.onSample(0f, 0f, 9.81f, nowMs = 3_300L))
        assertFalse(detector.onSample(0f, 0f, 15f, nowMs = 3_500L))
        assertFalse(detector.onSample(0f, 0f, 9.81f, nowMs = 3_700L))
    }

    @Test
    fun liftDetector_triggersOnSustainedLift() {
        val detector = PhoneFinder.LiftDetector(startTimeMs = 1_000L)
        assertFalse(detector.onSample(0f, 0f, 15f, nowMs = 3_100L))
        assertFalse(detector.onSample(0f, 0f, 15f, nowMs = 3_300L))
        assertTrue(detector.onSample(0f, 0f, 15f, nowMs = 3_500L))
    }
}
