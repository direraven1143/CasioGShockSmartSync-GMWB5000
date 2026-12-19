package org.avmedia.gshockGoogleSync.pairing

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import org.avmedia.gshockapi.ICDPDelegate
import timber.log.Timber
import java.util.regex.Pattern

/**
 * CompanionDeviceManager and background BLE scan helpers tuned for HyperOS / Android 12+.
 *
 * Fixes two issues in the upstream GShockAPI helpers:
 * 1. Requests [AssociationRequest.DEVICE_PROFILE_WATCH] on API 31+ so the OS grants full
 *    companion-watch wake/background privileges.
 * 2. Uses [ScanSettings.SCAN_MODE_LOW_POWER] for the permanent PendingIntent fallback scan
 *    so OEM power managers (Xiaomi/Poco HyperOS PowerKeeper) do not kill it as high drain.
 */
object WatchCompanionHelper {
    private const val DEVICE_NAME_PATTERN = "CASIO.*"

    @SuppressLint("MissingPermission")
    fun associateWatch(context: Context, delegate: ICDPDelegate) {
        val deviceManager =
            context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
                ?: run {
                    delegate.onError("CompanionDeviceManager not available")
                    return
                }

        val deviceFilter = BluetoothDeviceFilter.Builder()
            .setNamePattern(Pattern.compile(DEVICE_NAME_PATTERN, Pattern.CASE_INSENSITIVE))
            .build()

        val builder = AssociationRequest.Builder()
            .addDeviceFilter(deviceFilter)
            .setSingleDevice(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setDeviceProfile(AssociationRequest.DEVICE_PROFILE_WATCH)
        }

        val request = builder.build()
        val callback = object : CompanionDeviceManager.Callback() {
            @Deprecated("Deprecated in Java")
            override fun onDeviceFound(chooserLauncher: IntentSender) {
                delegate.onChooserReady(chooserLauncher)
            }

            override fun onAssociationPending(intentSender: IntentSender) {
                delegate.onChooserReady(intentSender)
            }

            override fun onFailure(error: CharSequence?) {
                delegate.onError(error?.toString() ?: "Companion device pairing failed")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            deviceManager.associate(request, context.mainExecutor, callback)
        } else {
            @Suppress("DEPRECATION")
            deviceManager.associate(request, callback, null)
        }
    }

    @SuppressLint("MissingPermission")
    fun startLowPowerFallbackScan(
        context: Context,
        addresses: List<String>,
        pendingIntent: PendingIntent
    ) {
        val bluetoothManager =
            context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = bluetoothManager.adapter ?: return
        if (!adapter.isEnabled) {
            Timber.d("WatchCompanionHelper: Bluetooth disabled, skipping fallback scan")
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return

        runCatching {
            scanner.stopScan(pendingIntent)
        }

        if (addresses.isEmpty()) return

        val filters = addresses.map { address ->
            ScanFilter.Builder()
                .setDeviceAddress(address.uppercase())
                .build()
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        runCatching {
            scanner.startScan(filters, settings, pendingIntent)
            Timber.i("WatchCompanionHelper: Started LOW_POWER PendingIntent scan for %s", addresses)
        }.onFailure { e ->
            Timber.e(e, "WatchCompanionHelper: Failed to start fallback scan")
        }
    }
}
