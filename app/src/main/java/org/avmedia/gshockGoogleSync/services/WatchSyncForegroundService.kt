package org.avmedia.gshockGoogleSync.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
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
import org.avmedia.gshockGoogleSync.ui.actions.PhoneFinder
import org.avmedia.gshockGoogleSync.ui.actions.PhoneFinderStopReceiver
import timber.log.Timber
import javax.inject.Inject

/**
 * Short-lived foreground service started on background BLE wake (`connectedDevice`) and promoted
 * to `mediaPlayback` when [PhoneFinder] is actively ringing while the phone is locked/screen off.
 */
@AndroidEntryPoint
class WatchSyncForegroundService : Service() {

    @Inject
    lateinit var sessionManager: SessionManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var timeoutJob: Job? = null
    private var watcherJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WatchWakeLock.acquire(this)
        val isPhoneFinder = intent?.action == ACTION_PHONE_FINDER || PhoneFinder.isRinging.value
        if (isPhoneFinder) {
            promoteForPhoneFinder()
            armAutoStopForPhoneFinder()
        } else {
            promoteForWatchSync()
            armAutoStopForWatchSync()
        }
        return START_NOT_STICKY
    }

    private fun promoteForWatchSync() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Watch Sync", NotificationManager.IMPORTANCE_LOW)
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("GMW-B5000 Sync")
            .setContentText("Syncing with watch...")
            .setSmallIcon(R.drawable.ic_watch_later_black_24dp)
            .setOngoing(true)
            .build()

        startForegroundTyped(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
    }

    private fun promoteForPhoneFinder() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                PHONE_FINDER_CHANNEL_ID,
                "Find My Phone",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )

        val stopIntent = Intent(this, PhoneFinderStopReceiver::class.java).apply {
            action = PhoneFinderStopReceiver.ACTION_STOP_RING
        }
        val stopPendingIntent = PendingIntent.getBroadcast(
            this,
            PHONE_FINDER_NOTIFICATION_ID,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, PHONE_FINDER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_watch_later_black_24dp)
            .setContentTitle(getString(R.string.find_phone))
            .setContentText(getString(R.string.when_found_lift_phone_to_stop_ringing))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .addAction(0, "Stop", stopPendingIntent)
            .setContentIntent(stopPendingIntent)
            .build()

        startForegroundTyped(
            PHONE_FINDER_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
    }

    private fun startForegroundTyped(id: Int, notification: Notification, type: Int) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(id, notification, type)
            } else {
                startForeground(id, notification)
            }
        }.onFailure { e ->
            Timber.e(e, "WatchSyncForegroundService: failed to promote to foreground (type=%d)", type)
            if (!PhoneFinder.isRinging.value) {
                stopSelf()
            }
        }
    }

    private fun armAutoStopForWatchSync() {
        timeoutJob?.cancel()
        timeoutJob = serviceScope.launch {
            delay(MAX_WAKE_DURATION_MS)
            Timber.i("WatchSyncForegroundService: sync timeout reached, stopping")
            stopForegroundAndSelf()
        }

        watcherJob?.cancel()
        watcherJob = serviceScope.launch {
            val session = sessionManager.currentSession.filterNotNull().first { it.isActive }
            session.state.first { it.phase is SessionPhase.Closed }
            delay(250L)
            PhoneFinder.isRinging.first { !it }
            Timber.i("WatchSyncForegroundService: session closed and not ringing, stopping")
            stopForegroundAndSelf()
        }
    }

    private fun armAutoStopForPhoneFinder() {
        timeoutJob?.cancel()
        timeoutJob = serviceScope.launch {
            delay(MAX_WAKE_DURATION_MS)
            Timber.i("WatchSyncForegroundService: PhoneFinder timeout reached, stopping")
            stopForegroundAndSelf()
        }

        watcherJob?.cancel()
        watcherJob = serviceScope.launch {
            PhoneFinder.isRinging.first { !it }
            Timber.i("WatchSyncForegroundService: PhoneFinder stopped, stopping service")
            stopForegroundAndSelf()
        }
    }

    private fun stopForegroundAndSelf() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        if (!PhoneFinder.isRinging.value) {
            WatchWakeLock.release()
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "gmwb5000_sync_channel"
        private const val PHONE_FINDER_CHANNEL_ID = "phone_finder_channel"
        private const val NOTIFICATION_ID = 1984
        private const val PHONE_FINDER_NOTIFICATION_ID = 1001
        private const val MAX_WAKE_DURATION_MS = 45_000L

        const val ACTION_WATCH_SYNC = "org.avmedia.gmwb5000sync.ACTION_WATCH_SYNC"
        const val ACTION_PHONE_FINDER = "org.avmedia.gmwb5000sync.ACTION_PHONE_FINDER"

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, WatchSyncForegroundService::class.java).apply {
                        action = ACTION_WATCH_SYNC
                    }
                )
            }.onFailure { e ->
                Timber.w(e, "WatchSyncForegroundService: could not start sync foreground service")
            }
        }

        fun startForPhoneFinder(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, WatchSyncForegroundService::class.java).apply {
                        action = ACTION_PHONE_FINDER
                    }
                )
            }.onFailure { e ->
                Timber.w(e, "WatchSyncForegroundService: could not start PhoneFinder foreground service")
            }
        }
    }
}
