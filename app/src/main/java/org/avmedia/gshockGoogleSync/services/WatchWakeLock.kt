package org.avmedia.gshockGoogleSync.services

import android.content.Context
import android.os.PowerManager
import timber.log.Timber

/**
 * Shared CPU partial wake lock acquired on background BLE wake (when the screen is off / locked)
 * and held through GATT connection, button identification, NTP sync, and PhoneFinder ringing.
 */
object WatchWakeLock {
    private const val TAG = "gmwb5000sync:WatchWakeLock"
    private const val DEFAULT_TIMEOUT_MS = 45_000L

    private val lock = Any()
    private var wakeLock: PowerManager.WakeLock? = null

    fun acquire(context: Context, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        synchronized(lock) {
            runCatching {
                val wl = wakeLock ?: run {
                    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                    pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG).apply {
                        setReferenceCounted(false)
                    }.also { wakeLock = it }
                }
                wl.acquire(timeoutMs)
                Timber.d("WatchWakeLock acquired (%d ms)", timeoutMs)
            }.onFailure { e ->
                Timber.w(e, "WatchWakeLock: failed to acquire")
            }
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching {
                wakeLock?.let { wl ->
                    if (wl.isHeld) {
                        wl.release()
                        Timber.d("WatchWakeLock released")
                    }
                }
            }.onFailure { e ->
                Timber.w(e, "WatchWakeLock: failed to release")
            }
        }
    }
}
