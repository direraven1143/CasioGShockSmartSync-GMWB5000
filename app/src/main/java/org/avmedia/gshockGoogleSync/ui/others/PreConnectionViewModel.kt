package org.avmedia.gshockGoogleSync.ui.others

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.avmedia.gshockGoogleSync.R
import org.avmedia.gshockGoogleSync.data.repository.GShockRepository
import org.avmedia.gshockGoogleSync.pairing.CompanionDeviceCoordinator
import org.avmedia.gshockGoogleSync.pairing.WatchCompanionHelper
import org.avmedia.gshockGoogleSync.session.SessionManager
import org.avmedia.gshockGoogleSync.utils.LocalDataStorage
import org.avmedia.gshockapi.ICDPDelegate
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class PreConnectionViewModel @Inject constructor(
    private val api: GShockRepository,
    private val sessionManager: SessionManager,
    @param:ApplicationContext private val appContext: Context
) : ViewModel() {

    private companion object {
        const val KEY_LAST_DEVICE_NAME = "LastDeviceName"
        const val KEY_LAST_DEVICE_ADDRESS = "LastDeviceAddress"
        const val PREFIX_CASIO = "CASIO"
    }

    private val noWatchString = appContext.getString(R.string.no_watch)
    private val _watchName = MutableStateFlow(noWatchString)
    val watchName: StateFlow<String> = _watchName

    private val _triggerPairing = MutableStateFlow(false)
    val triggerPairing: StateFlow<Boolean> = _triggerPairing

    data class DeviceItem(
        val name: String,
        val address: String,
        val isLastUsed: Boolean
    )

    @Inject lateinit var companionDeviceCoordinator: CompanionDeviceCoordinator

    private val _pairedDevices = MutableStateFlow<List<DeviceItem>>(emptyList())
    val pairedDevices: StateFlow<List<DeviceItem>> = _pairedDevices

    private val _showPreparing = MutableStateFlow(false)
    val showPreparing: StateFlow<Boolean> = _showPreparing

    init {
        viewModelScope.launch {
            val savedName = LocalDataStorage.get(appContext, KEY_LAST_DEVICE_NAME, noWatchString) ?: noWatchString
            _watchName.value = savedName
            loadPairedDevices()
        }
        observeConnectedWatch()
    }

    private fun observeConnectedWatch() {
        viewModelScope.launch {
            sessionManager.sessionState
                .map { it.watch.name }
                .distinctUntilChanged()
                .drop(1)
                .collect { name ->
                    if (name.isNotBlank()) _watchName.value = name
                }
        }
        viewModelScope.launch {
            sessionManager.sessionState
                .map { it.watch.address }
                .distinctUntilChanged()
                .drop(1)
                .collect { address ->
                    if (address.isNotBlank()) {
                        LocalDataStorage.put(appContext, KEY_LAST_DEVICE_ADDRESS, address)
                        loadPairedDevices()
                    }
                }
        }
    }

    fun hidePreparing() {
        _showPreparing.value = false
    }

    fun associateWithUi(context: Context, delegate: ICDPDelegate) {
        try {
            if (context is android.app.Activity && context.isFinishing) {
                delegate.onError(appContext.getString(R.string.pairing_activity_finishing))
                return
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                _showPreparing.value = true
            }

            associate(context, object : ICDPDelegate {
                override fun onChooserReady(chooserLauncher: IntentSender) {
                    _showPreparing.value = false
                    delegate.onChooserReady(chooserLauncher)
                }

                override fun onError(error: String) {
                    _showPreparing.value = false
                    delegate.onError(error)
                }
            })
        } catch (e: Exception) {
            _showPreparing.value = false
            delegate.onError(appContext.getString(R.string.pairing_failed_generic, e.message ?: "Unknown error"))
        }
    }

    fun loadPairedDevices() {
        val associations = api.getAssociationsWithNames(appContext)
        val lastAddress = LocalDataStorage.get(appContext, KEY_LAST_DEVICE_ADDRESS, "")

        val associationsByAddress = associations.associateBy { it.address.uppercase() }
        val allAddresses = (associations.map { it.address } + LocalDataStorage.getDeviceAddresses(appContext))
            .distinctBy { it.uppercase() }

        val items = allAddresses.map { address ->
            val association = associationsByAddress[address.uppercase()]
            val isLastUsed = address.equals(lastAddress, ignoreCase = true)
            val name = association?.name?.takeIf { it.isNotBlank() }
                ?: LocalDataStorage.getDeviceName(appContext, address)
                ?: noWatchString
            DeviceItem(name, address, isLastUsed)
        }

        _pairedDevices.value = formatDeviceNames(items)
    }

    private fun formatDeviceNames(items: List<DeviceItem>): List<DeviceItem> {
        val nameCount = mutableMapOf<String, Int>()
        items.forEach { item ->
            val baseName = item.name.removePrefix(PREFIX_CASIO).trim()
            nameCount[baseName] = nameCount.getOrDefault(baseName, 0) + 1
        }
        val currentCount = mutableMapOf<String, Int>()
        return items.map { item ->
            val baseName = item.name.removePrefix(PREFIX_CASIO).trim()
            val total = nameCount[baseName] ?: 1
            val formattedName = if (total > 1) {
                val index = currentCount.getOrDefault(baseName, 0) + 1
                currentCount[baseName] = index
                "$baseName-$index"
            } else {
                baseName
            }
            item.copy(name = formattedName)
        }
    }

    fun associate(context: Context, delegate: ICDPDelegate) {
        // Uses DEVICE_PROFILE_WATCH for proper CompanionDeviceManager background wake privileges.
        WatchCompanionHelper.associateWatch(context, delegate)
    }

    fun setDevice(address: String, name: String) {
        viewModelScope.launch {
            try {
                LocalDataStorage.putAndWait(appContext, KEY_LAST_DEVICE_ADDRESS, address)
                LocalDataStorage.addDeviceAddress(appContext, address)
                LocalDataStorage.putAndWait(appContext, KEY_LAST_DEVICE_NAME, name)
                LocalDataStorage.setDeviceName(appContext, address, name)
                _watchName.value = name
                companionDeviceCoordinator.syncAssociations()
                loadPairedDevices()
            } catch (e: Exception) {
                Timber.e(e, "Failed to set device")
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disassociate(context: Context, address: String) {
        viewModelScope.launch {
            try {
                api.disassociate(context, address)
                LocalDataStorage.removeDeviceAddress(context, address)

                val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
                val device: BluetoothDevice? = bluetoothManager.adapter?.getRemoteDevice(address)
                if (device != null && device.bondState != BluetoothDevice.BOND_NONE) {
                    Timber.i("Device $address bonded (state: ${device.bondState}).")
                }

                val lastAddress = LocalDataStorage.get(context, KEY_LAST_DEVICE_ADDRESS, "")
                if (address.equals(lastAddress, ignoreCase = true)) {
                    LocalDataStorage.put(context, KEY_LAST_DEVICE_ADDRESS, "")
                    LocalDataStorage.put(context, KEY_LAST_DEVICE_NAME, noWatchString)
                    _watchName.value = noWatchString
                }

                companionDeviceCoordinator.syncAssociations()
                loadPairedDevices()
            } catch (e: Exception) {
                Timber.e(e, "Failed to disassociate device: $address")
            }
        }
    }

    fun onPairingTriggered() {
        _triggerPairing.value = false
    }
}
