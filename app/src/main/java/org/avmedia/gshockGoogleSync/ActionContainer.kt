package org.avmedia.gshockGoogleSync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.avmedia.gshockGoogleSync.data.repository.GShockRepository
import org.avmedia.gshockGoogleSync.scratchpad.AlarmNameStorage
import org.avmedia.gshockGoogleSync.session.SessionManager
import org.avmedia.gshockGoogleSync.time.NtpSyncResult
import org.avmedia.gshockGoogleSync.ui.actions.PhoneFinder
import org.avmedia.gshockGoogleSync.ui.actions.WatchTimeUpdater
import org.avmedia.gshockGoogleSync.ui.common.AppSnackbar
import org.avmedia.gshockGoogleSync.ui.common.IWatchFeatureManager
import org.avmedia.gshockGoogleSync.utils.LocalDataStorage
import org.avmedia.gshockapi.ProgressEvents
import org.avmedia.gshockapi.model.Alarm
import org.avmedia.gshockapi.model.Settings
import timber.log.Timber
import java.text.DateFormat
import java.time.Clock
import java.util.Date
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

data class AlarmsWritten(val alarms: List<Alarm>)

@Singleton
class ActionContainer @Inject constructor(
    private val api: GShockRepository,
    @param:ApplicationContext val appContext: Context,
    private val watchTimeUpdater: WatchTimeUpdater,
    private val watchFeatureManager: IWatchFeatureManager,
    private val alarmNameStorage: AlarmNameStorage,
    private val sessionManager: SessionManager
) {
    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _actions = MutableStateFlow<List<Action>>(emptyList())
    val actions: StateFlow<List<Action>> = _actions

    private val actionMap = mutableMapOf<Class<out Action>, Action>()

    enum class RunMode { SYNC, ASYNC }

    enum class RunEnvironment {
        NORMAL_CONNECTION,
        ACTION_BUTTON_PRESSED,
        AUTO_TIME_ADJUSTMENT,
        FIND_PHONE_PRESSED,
        ALWAYS_CONNECTED,
        DIRECT_INVOCATION,
    }

    init {
        val initialActions = listOf(
            SetTimeAction(appContext.getString(R.string.set_time), true, watchTimeUpdater),
            FindPhoneAction(appContext.getString(R.string.find_phone), true),
            SetAlarmAction(appContext.getString(R.string.set_alarm), true),
            SetSettingsAction("Set Settings", true),
            SetTimerAction("Set Timer", true),
        )
        initialActions.forEach { actionMap[it::class.java] = it }
        _actions.value = initialActions
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Action> getAction(type: Class<T>): T {
        return actionMap[type] as? T
            ?: throw IllegalStateException("Action of type ${type.simpleName} not found in actionMap.")
    }

    abstract inner class Action(
        open var title: String,
        open var enabled: Boolean,
        var runMode: RunMode = RunMode.SYNC,
    ) {
        open fun shouldRun(runEnvironment: RunEnvironment): Boolean = false
        abstract fun run(context: Context)
    }

    inner class SetTimeAction(
        override var title: String,
        override var enabled: Boolean,
        val watchTimeUpdater: WatchTimeUpdater
    ) : Action(title, enabled, RunMode.ASYNC) {

        override fun shouldRun(runEnvironment: RunEnvironment): Boolean = when (runEnvironment) {
            RunEnvironment.ACTION_BUTTON_PRESSED,
            RunEnvironment.AUTO_TIME_ADJUSTMENT -> true
            else -> false
        }

        override fun run(context: Context) {
            containerScope.launch {
                runCatching {
                    val ntp = watchTimeUpdater.updateTime()
                    if (LocalDataStorage.getTimeAdjustmentNotification(context)) {
                        showTimeSyncNotification(ntp)
                    }
                }.onFailure {
                    Timber.e(it, "Failed to update watch time")
                }
            }
        }
    }

    inner class FindPhoneAction(
        override var title: String,
        override var enabled: Boolean
    ) : Action(title, enabled, RunMode.SYNC) {
        override fun shouldRun(runEnvironment: RunEnvironment): Boolean =
            runEnvironment == RunEnvironment.FIND_PHONE_PRESSED

        override fun run(context: Context) {
            PhoneFinder.ring(context, sessionManager.activeSession)
        }
    }

    private suspend fun writeAlarmsToWatch(
        alarms: List<Alarm>,
        clearNames: Boolean = false,
        updateHourlyChime: Boolean = false,
    ) {
        if (clearNames) {
            alarmNameStorage.clear()
        } else {
            alarms.forEachIndexed { index, alarm ->
                alarmNameStorage.put(alarm.name ?: "", index)
            }
        }
        alarmNameStorage.save()

        api.setAlarms(ArrayList(alarms))

        val hasHourlyChime = watchFeatureManager.isFeatureSupported("alarms.chime")
        if (hasHourlyChime && updateHourlyChime) {
            val chimeEnabled = alarms.firstOrNull()?.hasHourlyChime ?: false
            api.setSettings(api.getSettings().copy(hourlyChime = chimeEnabled))
        }
        val settings = if (hasHourlyChime) api.getSettings() else null

        val alarmsFromWatch = api.getAlarms()
            .take(watchFeatureManager.getAlarmCount())
            .mapIndexed { index, alarm ->
                val name = alarmNameStorage.get(index)
                alarm.copy(
                    name = name,
                    hasHourlyChime = if (index == 0 && settings != null) {
                        settings.hourlyChime
                    } else alarm.hasHourlyChime
                )
            }

        ProgressEvents.onNext("AlarmsUpdated", AlarmsWritten(alarmsFromWatch))
    }

    inner class SetAlarmAction(
        override var title: String,
        override var enabled: Boolean,
    ) : Action(title, enabled, RunMode.ASYNC) {
        override fun run(context: Context) = Unit

        suspend fun runWithAlarms(
            context: Context,
            alarms: List<Alarm>,
            updateHourlyChime: Boolean = false,
        ): Boolean {
            return runCatching {
                writeAlarmsToWatch(alarms, updateHourlyChime = updateHourlyChime)
                true
            }.onFailure {
                Timber.e(it, "Failed to send alarms to watch")
                AppSnackbar("Failed to set watch alarm")
            }.getOrDefault(false)
        }

        override fun shouldRun(runEnvironment: RunEnvironment): Boolean =
            runEnvironment == RunEnvironment.DIRECT_INVOCATION
    }

    inner class SetSettingsAction(
        override var title: String,
        override var enabled: Boolean,
    ) : Action(title, enabled, RunMode.ASYNC) {
        override fun run(context: Context) = Unit

        suspend fun runWithSettings(context: Context, settings: Settings): Boolean {
            return runCatching {
                api.setSettings(settings)
                val freshSettings = api.getSettings()
                ProgressEvents.onNext("SettingsUpdated", freshSettings)
                true
            }.onFailure {
                Timber.e(it, "Failed to send settings to watch")
            }.getOrDefault(false)
        }

        override fun shouldRun(runEnvironment: RunEnvironment): Boolean =
            runEnvironment == RunEnvironment.DIRECT_INVOCATION
    }

    inner class SetTimerAction(
        override var title: String,
        override var enabled: Boolean,
    ) : Action(title, enabled, RunMode.ASYNC) {
        override fun run(context: Context) = Unit

        suspend fun runWithTimer(context: Context, timerValueSeconds: Int): Boolean =
            runCatching {
                val before = api.getTimer()
                api.setTimer(timerValueSeconds)
                var freshTimer = before
                for (attempt in 1..3) {
                    delay(500)
                    freshTimer = api.getTimer()
                    if (freshTimer != before) break
                }
                ProgressEvents.onNext("TimerUpdated", freshTimer)
                true
            }.onFailure {
                Timber.e(it, "Failed to send timer to watch")
            }.getOrDefault(false)

        override fun shouldRun(runEnvironment: RunEnvironment): Boolean =
            runEnvironment == RunEnvironment.DIRECT_INVOCATION
    }

    private fun runFor(
        environment: RunEnvironment,
        context: Context,
        announce: Boolean = false,
        afterRun: () -> Unit = {},
    ) {
        containerScope.launch {
            val actions = _actions.value.filter { it.shouldRun(environment) }
            if (announce) ProgressEvents.onNext("ActionNames", actions.map { it.title })
            actions.forEach { action ->
                runCatching { action.run(context) }
                    .onFailure { Timber.e(it, "Action failed: %s", action.title) }
            }
            afterRun()
        }
    }

    fun runActionsForActionButton(context: Context, afterRun: () -> Unit = {}) =
        runFor(RunEnvironment.ACTION_BUTTON_PRESSED, context, announce = true, afterRun = afterRun)

    fun runActionForConnection(context: Context) =
        runFor(RunEnvironment.NORMAL_CONNECTION, context)

    fun runActionForAlwaysConnected(context: Context) = Unit

    fun runActionFindPhone(context: Context) =
        runFor(RunEnvironment.FIND_PHONE_PRESSED, context)

    fun runActionsForAutoTimeSetting(context: Context) =
        runFor(RunEnvironment.AUTO_TIME_ADJUSTMENT, context, announce = true)

    private fun showTimeSyncNotification(ntp: NtpSyncResult) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val nm = appContext.getSystemService(NotificationManager::class.java)
        val channelId = "gmwb5000_time_sync_result"
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Time Sync Notifications", NotificationManager.IMPORTANCE_DEFAULT)
        )

        val dateStr = DateFormat.getTimeInstance().format(Date(Clock.systemDefaultZone().millis()))
        val tz = TimeZone.getDefault().id
        val text = "Synced at $dateStr ($tz) via ${ntp.server} (${ntp.offsetMs} ms)"

        val notification = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_watch_later_black_24dp)
            .setContentTitle("GMW-B5000 Time Synced")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()

        nm.notify(2026, notification)
    }
}
