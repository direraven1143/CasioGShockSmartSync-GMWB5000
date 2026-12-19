package org.avmedia.gshockGoogleSync.ui.actions

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.avmedia.gshockGoogleSync.R
import org.avmedia.gshockGoogleSync.services.WatchSyncForegroundService
import org.avmedia.gshockGoogleSync.services.WatchWakeLock
import org.avmedia.gshockGoogleSync.session.Session
import org.avmedia.gshockGoogleSync.ui.common.AppSnackbar
import timber.log.Timber
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

object PhoneFinder {
    private const val NOTIFICATION_ID = 1001
    private const val CHANNEL_ID = "phone_finder_channel"
    private const val WAKE_LOCK_TAG = "gshockGoogleSync:PhoneFinderWakeLock"
    private const val SCREEN_WAKE_LOCK_TAG = "gshockGoogleSync:PhoneFinderScreenWake"
    private const val RING_DURATION_MS = 30_000L
    private const val WAKE_LOCK_TIMEOUT_MS = 35_000L

    private val lock = Any()
    private val _isRinging = MutableStateFlow(false)
    val isRinging: StateFlow<Boolean> = _isRinging.asStateFlow()

    private data class State(
        val mediaPlayer: MediaPlayer? = null,
        val toneGenerator: ToneGenerator? = null,
        val vibrator: Vibrator? = null,
        val sensorHandler: SensorHandler? = null,
        val wakeLock: PowerManager.WakeLock? = null,
        val screenWakeLock: PowerManager.WakeLock? = null,
        val audioFocusRequest: AudioFocusRequest? = null,
        val resetVolume: () -> Unit = {}
    )

    private var state = State()

    /**
     * Rings the phone at max alarm volume until it is lifted, the user taps "Stop" on the
     * notification, or 30 seconds pass. Intentionally does NOT stop when the watch BLE link
     * disconnects, since GMW-B5000 Find-Phone sessions can drop after a few seconds.
     */
    fun ring(context: Context, session: Session? = null): Result<Unit> = runCatching {
        val appContext = context.applicationContext
        Timber.d("PhoneFinder: ring() called (session=%s)", session?.id)
        synchronized(lock) {
            if (_isRinging.value) {
                stopRingLocked(appContext, "Restarting ring")
            }
            _isRinging.value = true
            WatchWakeLock.acquire(appContext, WAKE_LOCK_TIMEOUT_MS)
            acquireWakeLocks(appContext)
            WatchSyncForegroundService.startForPhoneFinder(appContext)
            startAudio(appContext)
            startVibration(appContext)
            showRingingNotification(appContext)
            startLiftDetectionAndTimeout(appContext)
        }
    }.onFailure { e ->
        Timber.e(e, "Failed to ring phone")
        AppSnackbar(context.getString(R.string.unable_to_get_default_sound_uri))
        stopRing(context, "Ring failure")
    }

    fun stopRing(context: Context, reason: String = "Unknown") {
        synchronized(lock) {
            stopRingLocked(context.applicationContext, reason)
        }
    }

    private fun stopRingLocked(context: Context, reason: String) {
        if (!_isRinging.value && state == State()) return
        Timber.d("PhoneFinder: stopRing() called. Reason: %s", reason)

        RingCanceler.cancel()

        state.mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
            }.onFailure { Timber.w(it, "Error stopping MediaPlayer") }
            runCatching { player.release() }
                .onFailure { Timber.w(it, "Error releasing MediaPlayer") }
        }

        state.toneGenerator?.let { tone ->
            runCatching { tone.stopTone() }
            runCatching { tone.release() }
        }

        state.vibrator?.let { vib ->
            runCatching { vib.cancel() }
        }

        runCatching { state.resetVolume() }
            .onFailure { Timber.w(it, "Error restoring volume/audio focus") }

        runCatching { state.sensorHandler?.stopListening() }

        state.screenWakeLock?.let { wl ->
            runCatching { if (wl.isHeld) wl.release() }
        }
        state.wakeLock?.let { wl ->
            runCatching { if (wl.isHeld) wl.release() }
        }

        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIFICATION_ID)
        }

        state = State()
        _isRinging.value = false
        WatchWakeLock.release()
        Timber.d("PhoneFinder: Ringing stopped and state reset")
    }

    private fun acquireWakeLocks(context: Context) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val cpuWakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            WAKE_LOCK_TAG
        ).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }

        // Best-effort screen wake; never fail ringing if OEM restricts screen wake locks.
        val screenWakeLock = runCatching {
            @Suppress("DEPRECATION")
            powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                SCREEN_WAKE_LOCK_TAG
            ).apply {
                setReferenceCounted(false)
                acquire(10_000L)
            }
        }.onFailure {
            Timber.w(it, "PhoneFinder: optional screen wake lock unavailable")
        }.getOrNull()

        state = state.copy(wakeLock = cpuWakeLock, screenWakeLock = screenWakeLock)
    }

    private fun startAudio(context: Context) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val previousVolume = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)

        // On Android 14+ / HyperOS, setStreamVolume can throw SecurityException in DND mode.
        val volumeChanged = runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVolume, 0)
            true
        }.onFailure { e ->
            Timber.w(e, "PhoneFinder: could not raise STREAM_ALARM volume (DND/policy); continuing")
        }.getOrDefault(false)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener { }
            .build()

        val focusResult = runCatching { audioManager.requestAudioFocus(focusRequest) }
            .onFailure { Timber.w(it, "PhoneFinder: audio focus request failed") }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        Timber.d("PhoneFinder: Audio focus request result: %d", focusResult)

        val resetVolume: () -> Unit = {
            if (volumeChanged) {
                runCatching {
                    audioManager.setStreamVolume(AudioManager.STREAM_ALARM, previousVolume, 0)
                }.onFailure { Timber.w(it, "PhoneFinder: could not restore STREAM_ALARM volume") }
            }
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        }

        val mediaPlayer = tryStartMediaPlayer(context, audioAttributes)
        if (mediaPlayer != null) {
            state = state.copy(
                mediaPlayer = mediaPlayer,
                audioFocusRequest = focusRequest,
                resetVolume = resetVolume
            )
            Timber.d("PhoneFinder: MediaPlayer started. isPlaying=%b", mediaPlayer.isPlaying)
            return
        }

        // Guaranteed fallback if every system alarm/ringtone URI fails on OEM ROMs.
        Timber.w("PhoneFinder: all URIs failed; falling back to ToneGenerator")
        val toneGenerator = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME).apply {
            startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, RING_DURATION_MS.toInt())
        }
        state = state.copy(
            toneGenerator = toneGenerator,
            audioFocusRequest = focusRequest,
            resetVolume = resetVolume
        )
    }

    private fun startVibration(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return

            val effect = VibrationEffect.createWaveform(longArrayOf(0L, 600L, 400L), 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                vibrator.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect)
            }
            state = state.copy(vibrator = vibrator)
        }.onFailure { e ->
            Timber.w(e, "PhoneFinder: vibration unavailable")
        }
    }

    private fun tryStartMediaPlayer(
        context: Context,
        audioAttributes: AudioAttributes
    ): MediaPlayer? {
        for (uri in candidateUris(context)) {
            val player = MediaPlayer()
            val started = runCatching {
                player.setAudioAttributes(audioAttributes)
                player.setDataSource(context, uri)
                player.isLooping = true
                player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                player.prepare()
                player.start()
                true
            }.onFailure { e ->
                Timber.w(e, "PhoneFinder: failed to play URI %s, trying next", uri)
                runCatching { player.release() }
            }.getOrDefault(false)

            if (started) return player
        }
        return null
    }

    private fun candidateUris(context: Context): List<Uri> {
        val uris = LinkedHashSet<Uri>()
        listOf(
            RingtoneManager.TYPE_ALARM,
            RingtoneManager.TYPE_RINGTONE,
            RingtoneManager.TYPE_NOTIFICATION
        ).forEach { type ->
            runCatching { RingtoneManager.getDefaultUri(type) }.getOrNull()?.let(uris::add)
        }

        runCatching {
            val manager = RingtoneManager(context).apply { setType(RingtoneManager.TYPE_ALARM) }
            manager.cursor?.use { cursor ->
                if (cursor.moveToFirst()) {
                    manager.getRingtoneUri(cursor.position)?.let(uris::add)
                }
            }
        }
        return uris.toList()
    }

    private fun showRingingNotification(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Find My Phone",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )

        val stopIntent = Intent(context, PhoneFinderStopReceiver::class.java).apply {
            action = PhoneFinderStopReceiver.ACTION_STOP_RING
        }
        val stopPendingIntent = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_watch_later_black_24dp)
            .setContentTitle(context.getString(R.string.find_phone))
            .setContentText(context.getString(R.string.when_found_lift_phone_to_stop_ringing))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .addAction(0, "Stop", stopPendingIntent)
            .setContentIntent(stopPendingIntent)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun startLiftDetectionAndTimeout(context: Context) {
        val sensorHandler = SensorHandler(context) {
            stopRing(context, "Phone lifted")
        }
        state = state.copy(sensorHandler = sensorHandler)
        sensorHandler.startListening()

        RingCanceler.schedule(RING_DURATION_MS) {
            stopRing(context, "30s timeout reached")
        }
    }

    private object RingCanceler {
        private var executor: ScheduledExecutorService? = null

        @Synchronized
        fun schedule(delay: Long, action: () -> Unit) {
            executor?.shutdownNow()
            executor = Executors.newSingleThreadScheduledExecutor().apply {
                schedule(action, delay, TimeUnit.MILLISECONDS)
            }
        }

        @Synchronized
        fun cancel() {
            executor?.shutdownNow()
            executor = null
        }
    }

    /**
     * Pure lift-detection state machine. Ignores samples during the initial [gracePeriodMs]
     * and requires [requiredConsecutiveHits] consecutive samples exceeding [thresholdMps2]
     * deviation from gravity so speaker vibration or a single bump does not cut off ringing.
     */
    internal class LiftDetector(
        private val startTimeMs: Long,
        private val gracePeriodMs: Long = 2_000L,
        private val thresholdMps2: Float = 3.5f,
        private val requiredConsecutiveHits: Int = 3
    ) {
        private var consecutiveHits = 0

        fun onSample(x: Float, y: Float, z: Float, nowMs: Long): Boolean {
            if (nowMs - startTimeMs < gracePeriodMs) {
                consecutiveHits = 0
                return false
            }
            val magnitude = sqrt(x * x + y * y + z * z)
            val deviation = abs(magnitude - SensorManager.GRAVITY_EARTH)
            if (deviation > thresholdMps2) {
                consecutiveHits++
                if (consecutiveHits >= requiredConsecutiveHits) {
                    return true
                }
            } else {
                consecutiveHits = 0
            }
            return false
        }
    }

    private class SensorHandler(
        context: Context,
        private val onPhoneLifted: () -> Unit
    ) : SensorEventListener {
        private val sensorManager =
            context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        private var detector = LiftDetector(System.currentTimeMillis())

        fun startListening() {
            detector = LiftDetector(System.currentTimeMillis())
            accelerometer?.let { sensor ->
                sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }

        fun stopListening() {
            sensorManager.unregisterListener(this)
        }

        override fun onSensorChanged(event: SensorEvent?) {
            event?.takeIf { it.sensor.type == Sensor.TYPE_ACCELEROMETER }?.let { e ->
                if (detector.onSample(e.values[0], e.values[1], e.values[2], System.currentTimeMillis())) {
                    Timber.d("PhoneFinder: sustained lift detected, stopping ring")
                    stopListening()
                    onPhoneLifted()
                }
            }
        }

        override fun onAccuracyChanged(p0: Sensor?, p1: Int) {}
    }
}
