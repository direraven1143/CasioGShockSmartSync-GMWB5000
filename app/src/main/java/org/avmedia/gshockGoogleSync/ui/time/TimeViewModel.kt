package org.avmedia.gshockGoogleSync.ui.time

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.avmedia.gshockGoogleSync.ActionContainer
import org.avmedia.gshockGoogleSync.data.repository.GShockRepository
import org.avmedia.gshockGoogleSync.session.ChangeTracker
import org.avmedia.gshockGoogleSync.session.ComponentId
import org.avmedia.gshockGoogleSync.session.SessionManager
import org.avmedia.gshockGoogleSync.time.NtpSyncResult
import org.avmedia.gshockGoogleSync.ui.actions.WatchTimeUpdater
import org.avmedia.gshockGoogleSync.ui.common.AppSnackbar
import org.avmedia.gshockGoogleSync.ui.common.IWatchFeatureManager
import org.avmedia.gshockapi.EventAction
import org.avmedia.gshockapi.ProgressEvents
import javax.inject.Inject

private const val FEATURE_HOME_TIME = "time.home_time"
private const val FEATURE_TIMER = "time.timer"

data class TimeState(
    val timer: Int = 0,
    val homeTime: String = "",
    val batteryLevel: Int = 0,
    val temperature: Int = 0,
    val watchName: String = "",
    val timeOffset: Long = 0L,
    val lastNtpSync: NtpSyncResult? = null,
    val isSendingTime: Boolean = false,
)

sealed interface TimeAction {
    data class SetTimer(val hours: Int, val minutes: Int, val seconds: Int) : TimeAction
    data class UpdateTimer(val timeMs: Int) : TimeAction
    data object SendTimeToWatch : TimeAction
    data object RefreshState : TimeAction
}

@HiltViewModel
class TimeViewModel @Inject constructor(
    private val api: GShockRepository,
    private val watchTimeUpdater: WatchTimeUpdater,
    private val watchFeatureManager: IWatchFeatureManager,
    private val actionContainer: ActionContainer,
    private val sessionManager: SessionManager,
    @param:ApplicationContext private val appContext: Context
) : ViewModel() {

    private val _state = MutableStateFlow(TimeState())
    val state = _state.asStateFlow()

    private val timerChanges = ChangeTracker<Int>(ComponentId.TIMER, sessionManager)

    val isTimerModified: StateFlow<Boolean> = sessionManager.isPendingSaveFlow(ComponentId.TIMER)
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.isPendingSave(ComponentId.TIMER))

    private var eventSubscription: AutoCloseable? = null

    init {
        refreshState()
        setupEventSubscription()
        observeNtpStatus()
    }

    private fun observeNtpStatus() {
        viewModelScope.launch {
            watchTimeUpdater.lastNtpSync.collect { result ->
                _state.update {
                    it.copy(
                        lastNtpSync = result,
                        timeOffset = result?.offsetMs ?: 0L
                    )
                }
            }
        }
    }

    private fun setupEventSubscription() {
        eventSubscription = ProgressEvents.subscribe(
            arrayOf(
                EventAction("TimerUpdated") {
                    val payload = ProgressEvents.getPayload("TimerUpdated") as? Int
                    if (payload != null) {
                        _state.update { it.copy(timer = payload) }
                        timerChanges.setBaseline(payload, payload)
                    } else {
                        refreshState()
                    }
                }
            )
        )
    }

    fun onAction(action: TimeAction) {
        when (action) {
            is TimeAction.SetTimer -> {
                val newTimer = action.hours * 3600 + action.minutes * 60 + action.seconds
                _state.update { it.copy(timer = newTimer) }
                timerChanges.update(newTimer)
            }

            is TimeAction.UpdateTimer -> viewModelScope.launch {
                val setTimerAction =
                    actionContainer.getAction(ActionContainer.SetTimerAction::class.java)
                if (setTimerAction.shouldRun(ActionContainer.RunEnvironment.DIRECT_INVOCATION)) {
                    val sent = _state.value.timer
                    val previousBaseline = timerChanges.baseline()
                    timerChanges.setBaseline(sent, sent)
                    if (!setTimerAction.runWithTimer(appContext, action.timeMs)) {
                        timerChanges.setBaseline(previousBaseline, _state.value.timer)
                    }
                }
            }

            TimeAction.SendTimeToWatch -> {
                if (_state.value.isSendingTime) return
                _state.update { it.copy(isSendingTime = true) }
                viewModelScope.launch {
                    runCatching {
                        val ntp = watchTimeUpdater.updateTime()
                        readState()
                        AppSnackbar("Synced via ${ntp.server} (${ntp.offsetMs} ms)")
                    }.onFailure { e ->
                        AppSnackbar(e.message ?: "Api Error")
                    }
                    _state.update { it.copy(isSendingTime = false) }
                }
            }

            TimeAction.RefreshState -> refreshState()
        }
    }

    override fun onCleared() {
        eventSubscription?.close()
    }

    private fun refreshState() {
        viewModelScope.launch { readState() }
    }

    private suspend fun readState() {
        runCatching {
            val timer = if (watchFeatureManager.isFeatureSupported(FEATURE_TIMER)) api.getTimer() else 0
            timerChanges.setBaseline(timer, timer)
            val homeTime = if (watchFeatureManager.isFeatureSupported(FEATURE_HOME_TIME)) api.getHomeTime() else ""
            val batteryLevel = api.getBatteryLevel()
            val temperature = api.getWatchTemperature()
            val watchName = api.getWatchName()

            _state.update {
                it.copy(
                    timer = timer,
                    homeTime = homeTime,
                    batteryLevel = batteryLevel,
                    temperature = temperature,
                    watchName = watchName,
                )
            }
        }.onFailure {
            AppSnackbar("Api Error")
        }
    }
}
