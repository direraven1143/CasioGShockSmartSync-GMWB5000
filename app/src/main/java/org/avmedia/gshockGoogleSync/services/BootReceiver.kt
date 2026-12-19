package org.avmedia.gshockGoogleSync.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.avmedia.gshockGoogleSync.GShockApplication
import timber.log.Timber

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        Timber.i("BootReceiver: received %s — initializing companion device sync", action)
        runCatching {
            (context.applicationContext as? GShockApplication)?.init()
        }.onFailure { error ->
            Timber.e(error, "BootReceiver: failed to initialize app")
        }
    }
}
