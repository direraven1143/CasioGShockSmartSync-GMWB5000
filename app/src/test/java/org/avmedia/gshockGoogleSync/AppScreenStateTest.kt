package org.avmedia.gshockGoogleSync

import org.avmedia.gshockGoogleSync.session.ConnectionButton
import org.avmedia.gshockGoogleSync.session.EntryReason
import org.avmedia.gshockGoogleSync.session.SessionPhase
import org.avmedia.gshockGoogleSync.session.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppScreenStateTest {
    private fun screenFor(state: SessionState) = AppScreenState.navigationFor(state)

    private fun ready(
        entry: EntryReason,
        button: ConnectionButton = ConnectionButton.NORMAL,
        runningActions: Boolean = false
    ) = SessionState(
        phase = SessionPhase.Ready(entry),
        button = button,
        isRunningActions = runningActions
    )

    @Test
    fun startsOnInitialScreen() {
        assertEquals(AppScreen.INITIAL, screenFor(SessionState()).screen)
    }

    @Test
    fun connectingStaysOnPreConnectionScreen() {
        val state = SessionState(phase = SessionPhase.Connecting)
        assertEquals(AppScreen.PRE_CONNECTION, screenFor(state).screen)
    }

    @Test
    fun readySessionOpensTheScreenForItsEntryReason() {
        assertEquals(AppScreen.MAIN_NAVIGATION, screenFor(ready(EntryReason.NORMAL)).screen)
        assertEquals(AppScreen.CONTENT_SELECTOR, screenFor(ready(EntryReason.CONTENT_SELECTOR)).screen)
        assertEquals(AppScreen.RUN_ACTIONS, screenFor(ready(EntryReason.RUN_ACTIONS)).screen)
    }

    @Test
    fun runningActionsShowsRunActionsScreenThenReturnsToEntryScreen() {
        val running = ready(EntryReason.CONTENT_SELECTOR, ConnectionButton.ALWAYS_CONNECTED, runningActions = true)
        assertEquals(AppScreen.RUN_ACTIONS, screenFor(running).screen)

        assertEquals(
            AppScreen.CONTENT_SELECTOR,
            screenFor(running.copy(isRunningActions = false)).screen
        )
    }

    @Test
    fun connectionEndingNormallyReturnsToInitialScreen() {
        val state = SessionState(
            phase = SessionPhase.Closed("Watch Disconnected"),
            button = ConnectionButton.NORMAL
        )
        assertEquals(AppScreen.INITIAL, screenFor(state).screen)
    }

    @Test
    fun failedAttemptStaysOnPreConnectionScreen() {
        val state = SessionState(phase = SessionPhase.Closed("Connection Failed"))
        assertEquals(AppScreen.PRE_CONNECTION, screenFor(state).screen)
        assertNull(screenFor(state).errorMessage)
    }

    @Test
    fun errorGoesToPreConnectionScreenAndRetainsMessage() {
        val state = SessionState(
            phase = SessionPhase.Closed("Connection failed", isError = true),
            button = ConnectionButton.NORMAL
        )

        assertEquals(AppScreen.PRE_CONNECTION, screenFor(state).screen)
        assertEquals("Connection failed", screenFor(state).errorMessage)
    }

    @Test
    fun blankErrorReasonHasNoMessage() {
        val state = SessionState(phase = SessionPhase.Closed("", isError = true))
        assertNull(screenFor(state).errorMessage)
    }

    @Test
    fun entryReasonFollowsTheConnectionButton() {
        assertEquals(EntryReason.NORMAL, EntryReason.forButton(ConnectionButton.NORMAL))
        assertEquals(EntryReason.RUN_ACTIONS, EntryReason.forButton(ConnectionButton.FROM_ACTION))
        assertEquals(EntryReason.RUN_ACTIONS, EntryReason.forButton(ConnectionButton.AUTOMATIC_SYNC))
        assertEquals(EntryReason.CONTENT_SELECTOR, EntryReason.forButton(ConnectionButton.FIND))
        assertEquals(EntryReason.BACKGROUND, EntryReason.forButton(ConnectionButton.ALWAYS_CONNECTED))
    }

    @Test
    fun alwaysConnectedConnectionStaysOnTheInitialScreen() {
        assertEquals(AppScreen.INITIAL, screenFor(ready(EntryReason.BACKGROUND)).screen)
    }
}
