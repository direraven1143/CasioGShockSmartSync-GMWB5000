package org.avmedia.gshockGoogleSync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.avmedia.gshockGoogleSync.session.EntryReason
import org.avmedia.gshockGoogleSync.session.SessionManager
import org.avmedia.gshockGoogleSync.session.SessionPhase
import org.avmedia.gshockGoogleSync.session.SessionState
import javax.inject.Inject
import javax.inject.Singleton

enum class AppScreen {
    INITIAL,
    PRE_CONNECTION,
    CONTENT_SELECTOR,
    MAIN_NAVIGATION,
    RUN_ACTIONS,
    ERROR
}

data class AppNavigationState(
    val screen: AppScreen = AppScreen.INITIAL,
    val errorMessage: String? = null
)

@Singleton
class AppScreenState @Inject constructor(
    sessionManager: SessionManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val state: StateFlow<AppNavigationState> = sessionManager.sessionState
        .map { session ->
            navigationFor(session).also { result ->
                timber.log.Timber.i(
                    "NAV phase=${session.phase} button=${session.button} -> ${result.screen}",
                )
            }
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, navigationFor(sessionManager.sessionState.value))

    companion object {
        internal fun navigationFor(session: SessionState): AppNavigationState =
            when (val phase = session.phase) {
                SessionPhase.Disconnected -> AppNavigationState(AppScreen.INITIAL)

                SessionPhase.Connecting -> AppNavigationState(AppScreen.PRE_CONNECTION)

                is SessionPhase.Ready -> AppNavigationState(
                    when {
                        session.isRunningActions -> AppScreen.RUN_ACTIONS
                        else -> when (phase.entryReason) {
                            EntryReason.NORMAL -> AppScreen.MAIN_NAVIGATION
                            EntryReason.CONTENT_SELECTOR -> AppScreen.CONTENT_SELECTOR
                            EntryReason.RUN_ACTIONS -> AppScreen.RUN_ACTIONS
                            EntryReason.BACKGROUND -> AppScreen.INITIAL
                        }
                    }
                )

                is SessionPhase.Closed -> AppNavigationState(
                    screen = if (!phase.isError && session.button != null) {
                        AppScreen.INITIAL
                    } else {
                        AppScreen.PRE_CONNECTION
                    },
                    errorMessage = phase.reason.takeIf { phase.isError && it.isNotBlank() }
                )
            }
    }
}
