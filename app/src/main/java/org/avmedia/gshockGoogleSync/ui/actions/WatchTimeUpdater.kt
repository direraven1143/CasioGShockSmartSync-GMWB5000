package org.avmedia.gshockGoogleSync.ui.actions

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import org.avmedia.gshockGoogleSync.data.repository.GShockRepository
import org.avmedia.gshockGoogleSync.time.NtpSyncResult
import org.avmedia.gshockGoogleSync.time.SntpClient
import org.avmedia.gshockGoogleSync.utils.LocalDataStorage
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.ble.Connection
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CasioTimeZoneHelper
import org.avmedia.gshockapi.io.DstForWorldCitiesIO
import org.avmedia.gshockapi.io.DstWatchStateIO
import org.avmedia.gshockapi.io.IO
import org.avmedia.gshockapi.io.IOFunctional
import org.avmedia.gshockapi.io.TimeIO
import org.avmedia.gshockapi.io.TimeIOFunctional
import org.avmedia.gshockapi.io.WorldCitiesIO
import org.avmedia.gshockapi.utils.Utils
import timber.log.Timber
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WatchTimeUpdater @Inject constructor(
    private val api: GShockRepository,
    private val sntpClient: SntpClient,
    @param:ApplicationContext private val context: Context
) {
    val lastNtpSync: StateFlow<NtpSyncResult?> = sntpClient.lastSync

    /**
     * Fetches the current UTC clock offset from an NTP server, updates Home Time (slot 0) and
     * DST rules for the phone's live IANA timezone, awaits completion of every BLE setup write,
     * and only then samples the NTP-corrected clock and transmits `CASIO_CURRENT_TIME` (0x09).
     *
     * Bypasses two upstream GShockAPI TimeIO bugs that caused ~2-3.6s error:
     * 1. TimeIO.initializeForSettingTime() used fire-and-forget IO.writeCmd(), leaving 15 BLE
     *    writes queued ahead of 0x09 so the timestamp was 1.5-3s stale by the time it arrived.
     * 2. TimeIOFunctional.calculateDSTDurationMs() added dstOffset*60*15ms (+3.6s) on top of
     *    LocalDateTime.ofInstant() (which already applies DST via ZoneId).
     */
    suspend fun updateTime(): NtpSyncResult {
        val fineAdjustment = LocalDataStorage.getFineTimeAdjustment(context)
        val ntpResult = sntpClient.fetchClockOffset()
        val currentTimeZone = TimeZone.getDefault().id
        val casioTz = CasioTimeZoneHelper.findTimeZone(currentTimeZone)

        Timber.i(
            "Syncing watch time: tz=%s, source=%s (%s), ntpOffset=%dms, fineAdj=%dms",
            currentTimeZone,
            ntpResult.source,
            ntpResult.server,
            ntpResult.offsetMs,
            fineAdjustment
        )

        TimeIO.setTimezone(currentTimeZone)
        syncTimezoneAndWorldCitiesChecked(currentTimeZone, casioTz)

        // BLE queue is now completely drained — sample NTP-corrected UTC right before writing 0x09.
        sendCurrentTimeCommand(ntpResult.offsetMs, fineAdjustment, casioTz.zoneId)

        return ntpResult
    }

    /**
     * Transmits `CASIO_CURRENT_TIME` (0x09) using the NTP-corrected clock for the phone's live
     * timezone. Also used by WorldTimeRepository to commit a 0x1D/0x1E/0x1F city-table write on
     * the GMW-B5000, which stages 0x1F city names until 0x09 is received.
     */
    suspend fun sendCurrentTimeOnly(): NtpSyncResult {
        val fineAdjustment = LocalDataStorage.getFineTimeAdjustment(context)
        val ntpResult = sntpClient.fetchClockOffset()
        val casioTz = CasioTimeZoneHelper.findTimeZone(TimeZone.getDefault().id)
        sendCurrentTimeCommand(ntpResult.offsetMs, fineAdjustment, casioTz.zoneId)
        return ntpResult
    }

    private suspend fun sendCurrentTimeCommand(
        ntpOffsetMs: Long,
        fineAdjustmentMs: Int,
        zoneId: ZoneId
    ) {
        val exactUtcMs = System.currentTimeMillis() + ntpOffsetMs + fineAdjustmentMs
        val localDateTime = buildExactLocalDateTime(exactUtcMs, zoneId)
        val timeCommand = TimeIOFunctional.buildTimeCommand(localDateTime)
        Connection.writeInOrder(GetSetMode.SET, timeCommand)
    }

    private suspend fun syncTimezoneAndWorldCitiesChecked(
        timeZoneId: String,
        casioTz: CasioTimeZoneHelper.CasioTimeZone
    ) {
        val dstStates = arrayOf(IO.DstState.ZERO, IO.DstState.TWO, IO.DstState.FOUR)
        val dstCount = WatchInfo.dstCount.coerceAtMost(dstStates.size)
        for (i in 0 until dstCount) {
            val orig = DstWatchStateIO.request(dstStates[i])
            val payload = if (i == 0) {
                val dstValue = TimeIOFunctional.calculateDSTValue(casioTz)
                DstWatchStateIO.setDST(orig, dstValue)
            } else {
                orig
            }
            writeHexChecked(payload)
        }

        val cityCount = WatchInfo.worldCitiesCount.coerceAtMost(6)
        for (i in 0 until cityCount) {
            val orig = DstForWorldCitiesIO.request(i)
            val payload = if (i == 0) DstForWorldCitiesIO.setDST(orig, casioTz) else orig
            writeHexChecked(payload)
        }

        for (i in 0 until cityCount) {
            val payload = if (i == 0) {
                val city = WorldCitiesIO.parseCity(timeZoneId) ?: casioTz.name
                val encoded = WorldCitiesIO.encodeAndPad(city, 0)
                IO.removeFromCache(encoded)
                encoded
            } else {
                WorldCitiesIO.request(i)
            }
            writeHexChecked(payload)
        }
    }

    private suspend fun writeHexChecked(hexWithSpacesOrCompact: String) {
        val compact = Utils.toCompactString(hexWithSpacesOrCompact)
        Connection.writeInOrder(GetSetMode.SET, IOFunctional.toCasioCmd(compact))
    }

    companion object {
        /**
         * Pure conversion from UTC epoch millis to local wall time in [zoneId].
         * `LocalDateTime.ofInstant` already applies standard + DST offsets for [zoneId].
         */
        internal fun buildExactLocalDateTime(utcEpochMs: Long, zoneId: ZoneId): LocalDateTime {
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(utcEpochMs), zoneId)
        }
    }
}
