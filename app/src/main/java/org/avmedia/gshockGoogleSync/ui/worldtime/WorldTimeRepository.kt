package org.avmedia.gshockGoogleSync.ui.worldtime

import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CasioTimeZoneHelper
import org.avmedia.gshockapi.io.DstForWorldCitiesIO
import org.avmedia.gshockapi.io.DstWatchStateIO
import org.avmedia.gshockapi.io.IO
import org.avmedia.gshockapi.io.TimeIOFunctional
import org.avmedia.gshockapi.io.WorldCitiesIO
import org.avmedia.gshockapi.utils.Utils
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

data class WorldTimeSlot(
    val slot: Int, // 1..5 on GMW-B5000 (slot 0 is Home Time)
    val cityName: String,
    val zoneId: String? = null
)

/**
 * Reads and writes the 5 World Time city slots (indices 1..5) on the Casio GMW-B5000
 * using GShockAPI's low-level 0x1D (DST state), 0x1E (TZ offset/DST rules), and 0x1F (city name) registers.
 */
@Singleton
class WorldTimeRepository @Inject constructor() {

    suspend fun readWorldTimes(): List<WorldTimeSlot> {
        val slots = mutableListOf<WorldTimeSlot>()
        for (slot in 1..WORLD_CITY_COUNT) {
            val raw = WorldCitiesIO.request(slot)
            val cityName = decodeCityName(raw)
            slots.add(WorldTimeSlot(slot = slot, cityName = cityName))
        }
        return slots
    }

    suspend fun writeWorldTimeSlot(slot: Int, zoneId: String): WorldTimeSlot {
        require(slot in 1..WORLD_CITY_COUNT) { "World time slot must be 1..$WORLD_CITY_COUNT" }

        val casioTz = CasioTimeZoneHelper.findTimeZone(zoneId)
        val cityName = WorldCitiesIO.parseCity(zoneId) ?: casioTz.name

        // 1. Update 0x1D (DST state pair: (0,1), (2,3), (4,5))
        val dstStateGroup = when (slot) {
            1 -> IO.DstState.ZERO
            2, 3 -> IO.DstState.TWO
            else -> IO.DstState.FOUR
        }
        val dstByteIndex = if (slot % 2 == 0) 3 else 4
        val origDstState = DstWatchStateIO.request(dstStateGroup)
        val dstValue = TimeIOFunctional.calculateDSTValue(casioTz)
        val updatedDstState = updateDstByteAt(origDstState, dstByteIndex, dstValue)
        val compactDstState = Utils.toCompactString(updatedDstState)
        IO.removeFromCache(compactDstState)
        IO.writeCmd(GetSetMode.SET, compactDstState)

        // 2. Update 0x1E (TZ offset, DST offset, DST rules for this slot)
        val orig1E = DstForWorldCitiesIO.request(slot)
        val updated1E = DstForWorldCitiesIO.setDST(orig1E, casioTz)
        val compact1E = Utils.toCompactString(updated1E)
        IO.removeFromCache(compact1E)
        IO.writeCmd(GetSetMode.SET, compact1E)

        // 3. Update 0x1F (18-char ASCII city name)
        val encoded1F = WorldCitiesIO.encodeAndPad(cityName, slot)
        IO.removeFromCache(encoded1F)
        IO.writeCmd(GetSetMode.SET, encoded1F)

        Timber.i("Updated GMW-B5000 World Time slot %d -> %s (%s)", slot, cityName, zoneId)
        return WorldTimeSlot(slot = slot, cityName = cityName, zoneId = zoneId)
    }

    companion object {
        const val WORLD_CITY_COUNT = 5

        /**
         * Decodes the 0x1F response ("1F 01 4C 4F 4E 44 4F 4E 00 ...") to an ASCII city name.
         */
        internal fun decodeCityName(rawHex: String): String {
            val bytes = Utils.toIntArray(rawHex)
            if (bytes.size <= 2) return ""
            return bytes.drop(2)
                .takeWhile { it != 0 && it != 0xFF }
                .map { it.toChar() }
                .joinToString("")
                .trim()
        }

        /**
         * Pure helper: updates byte [index] (3 for even slot, 4 for odd slot) in a 0x1D hex string.
         */
        internal fun updateDstByteAt(dstStateHex: String, index: Int, dstValue: Int): String {
            val intArray = Utils.toIntArray(dstStateHex)
            if (index !in intArray.indices) return dstStateHex
            intArray[index] = dstValue
            val bytes = Utils.byteArrayOfIntArray(intArray.toIntArray())
            return Utils.fromByteArrayToHexStrWithSpaces(bytes)
        }
    }
}
