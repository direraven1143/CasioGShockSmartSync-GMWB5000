package org.avmedia.gshockGoogleSync.ui.actions

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class PhoneFinderStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_STOP_RING) {
            PhoneFinder.stopRing(context, "Stopped from notification")
        }
    }

    companion object {
        const val ACTION_STOP_RING = "org.avmedia.gmwb5000sync.ACTION_STOP_PHONE_FINDER"
    }
}
