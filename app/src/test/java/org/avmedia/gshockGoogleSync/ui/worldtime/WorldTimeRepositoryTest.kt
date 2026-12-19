package org.avmedia.gshockGoogleSync.ui.worldtime

import org.junit.Assert.assertEquals
import org.junit.Test

class WorldTimeRepositoryTest {

    @Test
    fun decodeCityNameExtractsTrimmedAsciiFrom1FResponse() {
        // 0x1F 0x01 "TOKYO" padded with 0x00
        val raw = "1F 01 54 4F 4B 59 4F 00 00 00 00 00 00 00 00 00 00 00 00 00"
        assertEquals("TOKYO", WorldTimeRepository.decodeCityName(raw))
    }

    @Test
    fun updateDstByteAtModifiesCorrectSlotIndex() {
        // 0x1d 00 01 DST0 DST1 TZ0A TZ0B TZ1A TZ1B ff ff ff ff ff
        val orig = "1D 00 01 03 00 0C 01 0C 01 FF FF FF FF FF"
        // Update odd slot (slot 1 -> index 4) to 0x02 (AUTO)
        val updatedOdd = WorldTimeRepository.updateDstByteAt(orig, 4, 2)
        assertEquals("0X1D 00 01 03 02 0C 01 0C 01 FF FF FF FF FF", updatedOdd.uppercase())

        // Update even slot (slot 2 -> index 3) to 0x01 (ON)
        val updatedEven = WorldTimeRepository.updateDstByteAt(orig, 3, 1)
        assertEquals("0X1D 00 01 01 00 0C 01 0C 01 FF FF FF FF FF", updatedEven.uppercase())
    }
}
