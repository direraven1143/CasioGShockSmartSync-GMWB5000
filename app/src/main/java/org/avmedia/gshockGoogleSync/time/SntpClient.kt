package org.avmedia.gshockGoogleSync.time

import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.avmedia.gshockGoogleSync.utils.LocalDataStorage
import timber.log.Timber
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

enum class TimeSyncSource {
    NTP,
    NTP_CACHED,
    PHONE_FALLBACK
}

data class NtpSyncResult(
    val offsetMs: Long,
    val roundTripMs: Long,
    val server: String,
    val source: TimeSyncSource,
    val syncedAtEpochMs: Long
)

/**
 * Pure-Kotlin RFC 4330 SNTP client (UDP port 123).
 *
 * Computes the clock offset between an NTP server (UTC) and the phone's wall clock:
 *   offsetMs = ((t2 - t1) + (t3 - t4)) / 2
 * so that `System.currentTimeMillis() + offsetMs` equals NTP UTC time.
 *
 * Uses [SystemClock.elapsedRealtime] for monotonic RTT measurement so local clock jumps
 * during the UDP round-trip cannot corrupt the offset.
 */
@Singleton
class SntpClient @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val _lastSync = MutableStateFlow<NtpSyncResult?>(null)
    val lastSync: StateFlow<NtpSyncResult?> = _lastSync.asStateFlow()

    @Volatile
    private var cachedOffsetMs: Long? = null

    @Volatile
    private var cachedElapsedRealtimeMs: Long = 0L

    @Volatile
    private var cachedServer: String = DEFAULT_PRIMARY_SERVER

    /**
     * Queries NTP servers in priority order and returns the best clock offset in milliseconds.
     * Falls back to a recent cached NTP offset (< 24h) or 0L (phone time) when offline.
     */
    suspend fun fetchClockOffset(timeoutMs: Int = DEFAULT_TIMEOUT_MS): NtpSyncResult =
        withContext(Dispatchers.IO) {
            val primary = LocalDataStorage.getNtpServer(context).trim().ifBlank { DEFAULT_PRIMARY_SERVER }
            val servers = buildList {
                add(primary)
                FALLBACK_SERVERS.forEach { if (!it.equals(primary, ignoreCase = true)) add(it) }
            }

            var bestSample: NtpSample? = null
            var bestServer: String? = null

            for (server in servers) {
                val sample = queryServer(server, timeoutMs)
                if (sample != null) {
                    if (bestSample == null || sample.roundTripMs < bestSample.roundTripMs) {
                        bestSample = sample
                        bestServer = server
                    }
                    // Good enough if RTT is under 150ms — no need to burn extra time on fallbacks.
                    if (sample.roundTripMs <= FAST_RTT_THRESHOLD_MS) {
                        break
                    }
                }
            }

            if (bestSample != null && bestServer != null) {
                val nowElapsed = SystemClock.elapsedRealtime()
                cachedOffsetMs = bestSample.offsetMs
                cachedElapsedRealtimeMs = nowElapsed
                cachedServer = bestServer
                val result = NtpSyncResult(
                    offsetMs = bestSample.offsetMs,
                    roundTripMs = bestSample.roundTripMs,
                    server = bestServer,
                    source = TimeSyncSource.NTP,
                    syncedAtEpochMs = System.currentTimeMillis()
                )
                _lastSync.value = result
                Timber.i("NTP sync OK from %s: offset=%dms, rtt=%dms", bestServer, bestSample.offsetMs, bestSample.roundTripMs)
                return@withContext result
            }

            val cached = cachedOffsetMs
            val cacheAgeMs = SystemClock.elapsedRealtime() - cachedElapsedRealtimeMs
            if (cached != null && cacheAgeMs in 0..MAX_CACHE_AGE_MS) {
                val result = NtpSyncResult(
                    offsetMs = cached,
                    roundTripMs = -1L,
                    server = cachedServer,
                    source = TimeSyncSource.NTP_CACHED,
                    syncedAtEpochMs = System.currentTimeMillis()
                )
                _lastSync.value = result
                Timber.w("NTP unreachable; using cached offset=%dms from %s (age=%ds)", cached, cachedServer, cacheAgeMs / 1000)
                return@withContext result
            }

            val fallback = NtpSyncResult(
                offsetMs = 0L,
                roundTripMs = -1L,
                server = "Phone Clock",
                source = TimeSyncSource.PHONE_FALLBACK,
                syncedAtEpochMs = System.currentTimeMillis()
            )
            _lastSync.value = fallback
            Timber.w("NTP unreachable and no valid cache; falling back to phone clock")
            fallback
        }

    private fun queryServer(host: String, timeoutMs: Int): NtpSample? {
        return runCatching {
            val address = InetAddress.getByName(host)
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val buffer = ByteArray(NTP_PACKET_SIZE)
                // LI = 0, VN = 3 (NTPv3), Mode = 3 (Client) -> 0b00_011_011 = 0x1B
                buffer[0] = NTP_MODE_CLIENT_V3

                val requestWallMs = System.currentTimeMillis()
                val requestTicksMs = SystemClock.elapsedRealtime()
                writeTimestamp(buffer, TRANSMIT_TIME_OFFSET, requestWallMs)

                val requestPacket = DatagramPacket(buffer, buffer.size, address, NTP_PORT)
                socket.send(requestPacket)

                val responsePacket = DatagramPacket(buffer, buffer.size)
                socket.receive(responsePacket)

                val responseTicksMs = SystemClock.elapsedRealtime()
                val responseWallMs = requestWallMs + (responseTicksMs - requestTicksMs)

                parseResponse(buffer, requestWallMs, responseWallMs)
            }
        }.onFailure { e ->
            Timber.w("NTP query failed for %s: %s", host, e.message)
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_PRIMARY_SERVER = "time.cloudflare.com"
        val FALLBACK_SERVERS = listOf("time.google.com", "pool.ntp.org")

        private const val NTP_PORT = 123
        private const val NTP_PACKET_SIZE = 48
        private const val NTP_MODE_CLIENT_V3: Byte = 0x1B
        private const val ORIGINATE_TIME_OFFSET = 24
        private const val RECEIVE_TIME_OFFSET = 32
        private const val TRANSMIT_TIME_OFFSET = 40

        // Seconds between 1900-01-01 (NTP epoch) and 1970-01-01 (Unix epoch)
        internal const val OFFSET_1900_TO_1970 = ((365L * 70L) + 17L) * 24L * 60L * 60L

        private const val DEFAULT_TIMEOUT_MS = 2_500
        private const val FAST_RTT_THRESHOLD_MS = 150L
        private const val MAX_CACHE_AGE_MS = 24L * 60L * 60L * 1000L

        data class NtpSample(
            val offsetMs: Long,
            val roundTripMs: Long
        )

        /**
         * Pure parser for RFC 4330 SNTP response packet. Exposed as internal for unit tests.
         */
        internal fun parseResponse(
            buffer: ByteArray,
            requestTimeMs: Long,
            responseTimeMs: Long
        ): NtpSample? {
            if (buffer.size < NTP_PACKET_SIZE) return null

            val leap = (buffer[0].toInt() shr 6) and 0x3
            val mode = buffer[0].toInt() and 0x7
            val stratum = buffer[1].toInt() and 0xFF

            // Reject unsynchronized (leap == 3), non-server (mode != 4 && mode != 5), or KoD/invalid stratum
            if (leap == 3 || (mode != 4 && mode != 5) || stratum == 0 || stratum > 15) {
                return null
            }

            val receiveTimeMs = readTimestamp(buffer, RECEIVE_TIME_OFFSET)
            val transmitTimeMs = readTimestamp(buffer, TRANSMIT_TIME_OFFSET)
            if (receiveTimeMs == 0L || transmitTimeMs == 0L) return null

            val roundTripMs = (responseTimeMs - requestTimeMs) - (transmitTimeMs - receiveTimeMs)
            val clockOffsetMs = ((receiveTimeMs - requestTimeMs) + (transmitTimeMs - responseTimeMs)) / 2L

            return NtpSample(
                offsetMs = clockOffsetMs,
                roundTripMs = roundTripMs.coerceAtLeast(0L)
            )
        }

        internal fun writeTimestamp(buffer: ByteArray, offset: Int, timeMs: Long) {
            val seconds = timeMs / 1000L
            val millis = timeMs - seconds * 1000L
            val ntpSeconds = seconds + OFFSET_1900_TO_1970
            val fraction = (millis * 0x100000000L) / 1000L

            buffer[offset] = (ntpSeconds shr 24).toByte()
            buffer[offset + 1] = (ntpSeconds shr 16).toByte()
            buffer[offset + 2] = (ntpSeconds shr 8).toByte()
            buffer[offset + 3] = ntpSeconds.toByte()

            buffer[offset + 4] = (fraction shr 24).toByte()
            buffer[offset + 5] = (fraction shr 16).toByte()
            buffer[offset + 6] = (fraction shr 8).toByte()
            buffer[offset + 7] = fraction.toByte()
        }

        internal fun readTimestamp(buffer: ByteArray, offset: Int): Long {
            val seconds = readUnsigned32(buffer, offset)
            val fraction = readUnsigned32(buffer, offset + 4)
            if (seconds == 0L && fraction == 0L) return 0L
            return ((seconds - OFFSET_1900_TO_1970) * 1000L) + ((fraction * 1000L) / 0x100000000L)
        }

        private fun readUnsigned32(buffer: ByteArray, offset: Int): Long {
            val b0 = buffer[offset].toLong() and 0xFF
            val b1 = buffer[offset + 1].toLong() and 0xFF
            val b2 = buffer[offset + 2].toLong() and 0xFF
            val b3 = buffer[offset + 3].toLong() and 0xFF
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }
}
