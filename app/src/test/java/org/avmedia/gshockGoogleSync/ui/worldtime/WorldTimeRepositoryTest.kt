package org.avmedia.gshockGoogleSync.ui.worldtime

import org.avmedia.gshockapi.casio.CasioTimeZoneHelper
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

    @Test
    fun adelaideUpdatesEmptyEvenSlotWithExactCasioCityCodeAndHalfHourOffset() {
        val casioTz = CasioTimeZoneHelper.findTimeZone("Australia/Adelaide")
        val (tzA, tzB) = WorldTimeRepository.cityCodeFor("Australia/Adelaide", casioTz)
        assertEquals(0x05, tzA)
        assertEquals(0x00, tzB)
        assertEquals(0x26, casioTz.offset) // +9:30 = 38 * 15 min
        assertEquals(0x04L, casioTz.dstOffset) // +1:00 = 4 * 15 min
        assertEquals(0x04, casioTz.dstRules)

        // Previously empty slot 2 in 0x1D (DST2=FF, TZ2A/B=FF FF)
        val empty1D = "1D 02 03 FF 00 FF FF 19 01 FF FF FF FF FF"
        val updated1D = WorldTimeRepository.updateDstWatchStateForSlot(
            dstStateHex = empty1D,
            slot = 2,
            dstValue = 0x03,
            tzA = tzA,
            tzB = tzB
        )
        assertEquals("0X1D 02 03 03 00 05 00 19 01 FF FF FF FF FF", updated1D.uppercase())

        // Previously empty slot 2 in 0x1E (TZ_A/B=FF FF)
        val empty1E = "1E 02 FF FF FF FF FF"
        val updated1E = WorldTimeRepository.updateDstForCity(
            dst1EHex = empty1E,
            slot = 2,
            casioTz = casioTz,
            tzA = tzA,
            tzB = tzB
        )
        assertEquals("0X1E 02 05 00 26 04 04", updated1E.uppercase())
    }

    @Test
    fun updateDstWatchStateForOddSlotUpdatesOddBytesOnly() {
        val empty1D = "1D 00 01 03 FF 0F 01 FF FF FF FF FF FF FF"
        val updated1D = WorldTimeRepository.updateDstWatchStateForSlot(
            dstStateHex = empty1D,
            slot = 1,
            dstValue = 0x03,
            tzA = 0x05,
            tzB = 0x00
        )
        assertEquals("0X1D 00 01 03 03 0F 01 05 00 FF FF FF FF FF", updated1D.uppercase())
    }
}
