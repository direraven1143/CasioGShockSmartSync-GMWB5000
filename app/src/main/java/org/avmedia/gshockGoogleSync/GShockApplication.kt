package org.avmedia.gshockGoogleSync

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.avmedia.gshockGoogleSync.data.repository.GShockRepository
import org.avmedia.gshockGoogleSync.pairing.CompanionDeviceCoordinator
import org.avmedia.gshockGoogleSync.services.DeviceManager
import org.avmedia.gshockGoogleSync.ui.actions.ActionRunner
import org.avmedia.gshockGoogleSync.utils.ActivityProvider
import org.avmedia.gshockGoogleSync.utils.LocalDataStorage
import timber.log.Timber
import javax.inject.Inject

@HiltAndroidApp
class GShockApplication : Application() {
    private lateinit var eventHandler: MainEventHandler

    @Inject
    lateinit var deviceManager: DeviceManager

    @Inject
    lateinit var repository: GShockRepository

    @Inject
    lateinit var companionDeviceCoordinator: CompanionDeviceCoordinator

    @Inject
    lateinit var actionRunner: ActionRunner

    @Inject
    lateinit var sessionManager: org.avmedia.gshockGoogleSync.session.SessionManager

    @Inject
    lateinit var sessionEventBridge: org.avmedia.gshockGoogleSync.session.SessionEventBridge

    fun init() {
        Timber.i("Initializing GShockApplication")
        CoroutineScope(Dispatchers.IO).launch {
            companionDeviceCoordinator.init()
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("NewApi")
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
            Timber.d("Timber planted for Debug")
        }

        LocalDataStorage.preload(this)
        ActivityProvider.initialize(this)
        eventHandler = MainEventHandler(
            context = this,
            repository = repository,
            sessionManager = sessionManager
        )
        eventHandler.setupEventSubscription()
        actionRunner.setupActionSubscriptions()
        sessionEventBridge.setupEventBridge()

        // Arm CDM presence & low-power fallback scan even when woken in the background without UI.
        if (hasBluetoothPermissions() && repository.isBluetoothEnabled(this)) {
            init()
        }
    }
}
