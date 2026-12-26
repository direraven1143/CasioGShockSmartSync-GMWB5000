package org.avmedia.gshockGoogleSync.ui.worldtime

import kotlinx.coroutines.delay
import org.avmedia.gshockGoogleSync.ui.actions.WatchTimeUpdater
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.ble.Connection
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CasioTimeZoneHelper
import org.avmedia.gshockapi.io.DstForWorldCitiesIO
import org.avmedia.gshockapi.io.DstWatchStateIO
import org.avmedia.gshockapi.io.IO
import org.avmedia.gshockapi.io.IOFunctional
import org.avmedia.gshockapi.io.TimeIOFunctional
import org.avmedia.gshockapi.io.WorldCitiesIO
import org.avmedia.gshockapi.utils.Utils
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

data class WorldTimeSlot(
    val slot: Int, // 1..5 on GMW-B5000 (slot 0 is Home Time)
    val cityName: String,
    val zoneId: String? = null,
    val raw1FHex: String? = null
)

/**
 * Reads and writes the 5 World Time city slots (indices 1..5) on the Casio GMW-B5000
 * using the full 15-register Casio city transaction (0x1D x3, 0x1E x6, 0x1F x6) awaited
 * in order via [Connection.writeInOrder].
 */
@Singleton
class WorldTimeRepository @Inject constructor(
    private val watchTimeUpdater: WatchTimeUpdater
) {

    suspend fun readWorldTimes(): List<WorldTimeSlot> {
        val slots = mutableListOf<WorldTimeSlot>()
        for (slot in 1..WORLD_CITY_COUNT) {
            val raw = WorldCitiesIO.request(slot)
            val cityName = decodeCityName(raw)
            slots.add(WorldTimeSlot(slot = slot, cityName = cityName, raw1FHex = raw))
        }
        return slots
    }

    /**
     * Applies all [updates] (slot 1..5 -> IANA zoneId) in a single full Casio 0x1D/0x1E/0x1F
     * table write so the GMW-B5000 commits every modified slot reliably, including previously
     * empty slots (where TZ_A/TZ_B would otherwise remain 0xFF 0xFF) and half-hour zones like
     * Australia/Adelaide.
     */
    suspend fun writeWorldTimeSlots(updates: Map<Int, String>) {
        if (updates.isEmpty()) return
        updates.keys.forEach { slot ->
            require(slot in 1..WORLD_CITY_COUNT) { "World time slot must be 1..$WORLD_CITY_COUNT" }
        }

        val resolvedUpdates = updates.mapValues { (_, zoneId) ->
            val casioTz = CasioTimeZoneHelper.findTimeZone(zoneId)
            val cityName = WorldCitiesIO.parseCity(zoneId) ?: casioTz.name
            val cityCode = cityCodeFor(zoneId, casioTz)
            ResolvedSlotUpdate(zoneId, casioTz, cityName, cityCode)
        }

        val dstStates = arrayOf(IO.DstState.ZERO, IO.DstState.TWO, IO.DstState.FOUR)
        val dstCount = WatchInfo.dstCount.coerceAtMost(dstStates.size)
        val cityCount = WatchInfo.worldCitiesCount.coerceAtMost(6)

        // Read current table before writing so untouched slots (including slot 0 Home Time) are preserved.
        val current1D = (0 until dstCount).map { DstWatchStateIO.request(dstStates[it]) }.toMutableList()
        val current1E = (0 until cityCount).map { DstForWorldCitiesIO.request(it) }.toMutableList()
        val current1F = (0 until cityCount).map { WorldCitiesIO.request(it) }.toMutableList()

        // Apply all slot updates to 0x1D, 0x1E, and 0x1F payloads.
        for ((slot, resolved) in resolvedUpdates) {
            val groupIndex = slot / 2
            if (groupIndex in current1D.indices) {
                val dstValue = TimeIOFunctional.calculateDSTValue(resolved.casioTz)
                current1D[groupIndex] = updateDstWatchStateForSlot(
                    dstStateHex = current1D[groupIndex],
                    slot = slot,
                    dstValue = dstValue,
                    tzA = resolved.cityCode.first,
                    tzB = resolved.cityCode.second
                )
            }

            if (slot in current1E.indices) {
                current1E[slot] = updateDstForCity(
                    dst1EHex = current1E[slot],
                    slot = slot,
                    casioTz = resolved.casioTz,
                    tzA = resolved.cityCode.first,
                    tzB = resolved.cityCode.second
                )
            }

            if (slot in current1F.indices) {
                current1F[slot] = WorldCitiesIO.encodeAndPad(resolved.cityName, slot)
            }
        }

        // Transmit the complete 15-register Casio batch in strict order, awaiting each BLE write,
        // then commit the staged city table with 0x09 (CASIO_CURRENT_TIME).
        for (payload in current1D) {
            writeHexCheckedAndInvalidate(payload)
        }
        for (payload in current1E) {
            writeHexCheckedAndInvalidate(payload)
        }
        for (payload in current1F) {
            writeHexCheckedAndInvalidate(payload)
        }
        watchTimeUpdater.sendCurrentTimeOnly()

        // Allow the watch to commit the city table before reading back.
        delay(COMMIT_SETTLE_DELAY_MS)
        Timber.i(
            "Updated GMW-B5000 World Time slots: %s",
            resolvedUpdates.entries.joinToString { "${it.key}=${it.value.cityName}(${it.value.zoneId})" }
        )
    }

    suspend fun writeWorldTimeSlot(slot: Int, zoneId: String): WorldTimeSlot {
        writeWorldTimeSlots(mapOf(slot to zoneId))
        val casioTz = CasioTimeZoneHelper.findTimeZone(zoneId)
        val cityName = WorldCitiesIO.parseCity(zoneId) ?: casioTz.name
        return WorldTimeSlot(slot = slot, cityName = cityName, zoneId = zoneId)
    }

    private suspend fun writeHexCheckedAndInvalidate(hexWithSpacesOrCompact: String) {
        val compact = Utils.toCompactString(hexWithSpacesOrCompact)
        IO.removeFromCache(compact)
        val ok = Connection.writeInOrder(GetSetMode.SET, IOFunctional.toCasioCmd(compact))
        if (!ok) {
            throw IllegalStateException("BLE write failed for command ${compact.take(4)}")
        }
    }

    private data class ResolvedSlotUpdate(
        val zoneId: String,
        val casioTz: CasioTimeZoneHelper.CasioTimeZone,
        val cityName: String,
        val cityCode: Pair<Int, Int>
    )

    companion object {
        const val WORLD_CITY_COUNT = 5
        private const val COMMIT_SETTLE_DELAY_MS = 250L

        /**
         * Casio Module 3459 (GMW-B5000 / GW-B5600) built-in 16-bit city codes (TZ_A, TZ_B).
         * Non-listed cities default to (0x00, 0x00) so TZ_A/TZ_B is never left as 0xFF 0xFF
         * (the watch's unset/empty slot sentinel).
         */
        private val CASIO_CITY_CODES: Map<String, Pair<Int, Int>> = mapOf(
            "UTC" to (0x00 to 0x00),
            "Pacific/Pago_Pago" to (0xD7 to 0x00),
            "Pacific/Honolulu" to (0x7B to 0x00),
            "Pacific/Marquesas" to (0x3A to 0x01),
            "America/Anchorage" to (0x0C to 0x00),
            "America/Los_Angeles" to (0xA1 to 0x00),
            "America/Denver" to (0x54 to 0x00),
            "America/Chicago" to (0x42 to 0x00),
            "America/New_York" to (0xCA to 0x00),
            "America/Halifax" to (0x71 to 0x00),
            "America/St_Johns" to (0x0C to 0x01),
            "America/Sao_Paulo" to (0xF1 to 0x00),
            "America/Noronha" to (0x62 to 0x00),
            "Atlantic/Cape_Verde" to (0xE9 to 0x00),
            "Atlantic/Azores" to (0xE4 to 0x00),
            "Europe/London" to (0xA0 to 0x00),
            "Europe/Paris" to (0xDC to 0x00),
            "Europe/Athens" to (0x13 to 0x00),
            "Africa/Casablanca" to (0x3A to 0x00),
            "Asia/Jerusalem" to (0x86 to 0x00),
            "Asia/Beirut" to (0x22 to 0x00),
            "Asia/Riyadh" to (0x85 to 0x00),
            "Asia/Tehran" to (0x16 to 0x01),
            "Asia/Dubai" to (0x5B to 0x00),
            "Asia/Kabul" to (0x88 to 0x00),
            "Asia/Karachi" to (0x8B to 0x00),
            "Asia/Kolkata" to (0x52 to 0x00),
            "Asia/Kathmandu" to (0x8C to 0x00),
            "Asia/Dhaka" to (0x56 to 0x00),
            "Asia/Yangon" to (0x2F to 0x01),
            "Asia/Bangkok" to (0x1C to 0x00),
            "Asia/Hong_Kong" to (0x7A to 0x00),
            "Asia/Pyongyang" to (0xEA to 0x00),
            "Australia/Eucla" to (0x36 to 0x01),
            "Asia/Tokyo" to (0x19 to 0x01),
            "Australia/Adelaide" to (0x05 to 0x00),
            "Australia/Sydney" to (0x0F to 0x01),
            "Australia/Melbourne" to (0x0F to 0x01),
            "Australia/Lord_Howe" to (0x37 to 0x01),
            "Pacific/Noumea" to (0xCD to 0x00),
            "Pacific/Norfolk" to (0x38 to 0x01),
            "Pacific/Auckland" to (0x2B to 0x01),
            "Pacific/Chatham" to (0x3F to 0x00),
            "Pacific/Tongatapu" to (0xD0 to 0x00),
            "Pacific/Kiritimati" to (0x93 to 0x00),
            "Pacific/Easter" to (0x5E to 0x00),
            "America/Havana" to (0x75 to 0x00),
            "America/Santiago" to (0x02 to 0x01),
            "America/Asuncion" to (0x12 to 0x00)
        )

        internal fun cityCodeFor(
            zoneId: String,
            casioTz: CasioTimeZoneHelper.CasioTimeZone
        ): Pair<Int, Int> {
            return CASIO_CITY_CODES[zoneId]
                ?: CASIO_CITY_CODES[casioTz.zoneName]
                ?: (0x00 to 0x00)
        }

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

        /**
         * Pure helper: updates both the DST flag and city code (TZ_A, TZ_B) for [slot] in a
         * 14-byte 0x1D packet:
         * `0x1D <even> <odd> <dstEven> <dstOdd> <tzEvenA> <tzEvenB> <tzOddA> <tzOddB> FF FF FF FF FF`
         */
        internal fun updateDstWatchStateForSlot(
            dstStateHex: String,
            slot: Int,
            dstValue: Int,
            tzA: Int,
            tzB: Int
        ): String {
            val intArray = Utils.toIntArray(dstStateHex)
            val isEven = slot % 2 == 0
            val dstIndex = if (isEven) 3 else 4
            val tzAIndex = if (isEven) 5 else 7
            val tzBIndex = if (isEven) 6 else 8
            if (intArray.size <= tzBIndex) return updateDstByteAt(dstStateHex, dstIndex, dstValue)

            intArray[dstIndex] = dstValue and 0xFF
            intArray[tzAIndex] = tzA and 0xFF
            intArray[tzBIndex] = tzB and 0xFF
            val bytes = Utils.byteArrayOfIntArray(intArray.toIntArray())
            return Utils.fromByteArrayToHexStrWithSpaces(bytes)
        }

        /**
         * Pure helper: builds a valid 7-byte 0x1E packet for [slot]:
         * `0x1E <slot> <tzA> <tzB> <offset> <dstOffset> <dstRules>`
         * Never leaves TZ_A/TZ_B as 0xFF 0xFF on previously empty slots.
         */
        internal fun updateDstForCity(
            dst1EHex: String,
            slot: Int,
            casioTz: CasioTimeZoneHelper.CasioTimeZone,
            tzA: Int,
            tzB: Int
        ): String {
            val parsed = Utils.toIntArray(dst1EHex)
            val intArray = if (parsed.size == 7) {
                parsed
            } else {
                arrayListOf(0x1E, slot, 0x00, 0x00, 0x00, 0x00, 0x00)
            }
            intArray[0] = 0x1E
            intArray[1] = slot and 0xFF
            intArray[2] = tzA and 0xFF
            intArray[3] = tzB and 0xFF
            intArray[4] = casioTz.offset and 0xFF
            intArray[5] = casioTz.dstOffset.toInt() and 0xFF
            intArray[6] = casioTz.dstRules and 0xFF
            val bytes = Utils.byteArrayOfIntArray(intArray.toIntArray())
            return Utils.fromByteArrayToHexStrWithSpaces(bytes)
        }
    }
}
