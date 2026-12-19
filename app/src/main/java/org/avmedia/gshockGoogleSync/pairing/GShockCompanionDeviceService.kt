package org.avmedia.gshockGoogleSync.pairing

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.avmedia.gshockGoogleSync.R
import org.avmedia.gshockGoogleSync.session.SessionManager
import org.avmedia.gshockGoogleSync.session.SessionPhase
import org.avmedia.gshockGoogleSync.services.WatchWakeLock
import org.avmedia.gshockGoogleSync.ui.actions.PhoneFinder
import org.avmedia.gshockapi.ProgressEvents
import timber.log.Timber
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.S)
@AndroidEntryPoint
class GShockCompanionDeviceService : CompanionDeviceService() {

    @Inject
    lateinit var sessionManager: SessionManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var foregroundStopJob: Job? = null

    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(address: String) {
        handleDeviceEvent("DeviceAppeared", address, "Device appeared (Legacy API 31-32): $address")
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(address: String) {
        handleDeviceEvent(
            "DeviceDisappeared",
            address,
            "Device disappeared (Legacy API 31-32): $address"
        )

        // Re-arm the observation so next appearance fires again
        val cdm = getSystemService(CompanionDeviceManager::class.java)
        try {
            @Suppress("DEPRECATION")
            cdm.startObservingDevicePresence(address)
            Timber.i("Re-armed device presence observation for $address")
        } catch (e: Exception) {
            Timber.e(e, "Failed to re-arm device presence observation")
        }
    }

    @Deprecated("Deprecated in Java")
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceAppeared(associationInfo: android.companion.AssociationInfo) {
        val address = associationInfo.deviceMacAddress?.toString() ?: return
        handleDeviceEvent("DeviceAppeared", address, "Device appeared (API 33+): $address")
    }

    @Deprecated("Deprecated in Java")
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceDisappeared(associationInfo: android.companion.AssociationInfo) {
        val address = associationInfo.deviceMacAddress?.toString() ?: return
        handleDeviceEvent(
            "DeviceDisappeared",
            address,
            "Device disappeared (API 33+): $address, associationId: ${associationInfo.id}"
        )
    }

    private fun sanitizeAddress(address: String): String {
        return address.uppercase().replace("-", ":")
    }

    @SuppressLint("NewApi")
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        super.onDevicePresenceEvent(event)

        val companionDeviceManager = getSystemService(CompanionDeviceManager::class.java)
        val associationInfo =
            companionDeviceManager.myAssociations.find { it.id == event.associationId }
        val address = associationInfo?.deviceMacAddress?.toString() ?: return

        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED, DevicePresenceEvent.EVENT_BT_CONNECTED -> {
                handleDeviceEvent("DeviceAppeared", address, "Device appeared (API 36+): $address")
            }

            DevicePresenceEvent.EVENT_BLE_DISAPPEARED, DevicePresenceEvent.EVENT_BT_DISCONNECTED -> {
                handleDeviceEvent(
                    "DeviceDisappeared",
                    address,
                    "Device disappeared (API 36+): $address"
                )
            }
        }
    }

    private fun handleDeviceEvent(type: String, address: String, logMessage: String) {
        val sanitized = sanitizeAddress(address)
        if (!CompanionDeviceEventGate.recordCdmEvent(sanitized, type)) return

        Timber.i(logMessage)

        if (type == "DeviceAppeared") {
            WatchWakeLock.acquire(this)
            startForegroundServicePromotion()
        } else if (type == "DeviceDisappeared" && !PhoneFinder.isRinging.value) {
            stopForegroundPromotion()
        }
        ProgressEvents.onNext(type, sanitized)
    }

    private fun startForegroundServicePromotion() {
        val channelId = "gshock_companion_channel"
        val channel = NotificationChannel(
            channelId,
            "Device Connection",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("GMW-B5000 Sync")
            .setContentText("Syncing with watch...")
            .setSmallIcon(R.drawable.ic_watch_later_black_24dp)
            .setOngoing(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    1983,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(1983, notification)
            }
            scheduleForegroundCleanup()
        } catch (e: Exception) {
            Timber.e(e, "Failed to start foreground service")
        }
    }

    private fun scheduleForegroundCleanup() {
        foregroundStopJob?.cancel()
        foregroundStopJob = serviceScope.launch {
            val timeoutJob = launch {
                delay(FOREGROUND_TIMEOUT_MS)
                stopForegroundPromotion()
            }
            val session = sessionManager.currentSession.filterNotNull().first { it.isActive }
            session.state.first { it.phase is SessionPhase.Closed }
            delay(250L)
            PhoneFinder.isRinging.first { !it }
            timeoutJob.cancel()
            stopForegroundPromotion()
        }
    }

    private fun stopForegroundPromotion() {
        foregroundStopJob?.cancel()
        foregroundStopJob = null
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        if (!PhoneFinder.isRinging.value) {
            WatchWakeLock.release()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val FOREGROUND_TIMEOUT_MS = 45_000L
    }
}
