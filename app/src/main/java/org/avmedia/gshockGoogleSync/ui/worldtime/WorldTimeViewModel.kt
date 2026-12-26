package org.avmedia.gshockGoogleSync.ui.worldtime

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.avmedia.gshockGoogleSync.ui.common.AppSnackbar
import timber.log.Timber
import java.time.ZoneId
import javax.inject.Inject

data class WorldTimeUiState(
    val slots: List<WorldTimeSlot> = emptyList(),
    val pendingUpdates: Map<Int, String> = emptyMap(), // slot -> IANA zoneId
    val isLoading: Boolean = false,
    val isSaving: Boolean = false
)

@HiltViewModel
class WorldTimeViewModel @Inject constructor(
    private val worldTimeRepository: WorldTimeRepository
) : ViewModel() {

    private val _state = MutableStateFlow(WorldTimeUiState())
    val state: StateFlow<WorldTimeUiState> = _state.asStateFlow()

    val availableZoneIds: List<String> = ZoneId.getAvailableZoneIds()
        .filter { "/" in it && !it.startsWith("Etc/") && !it.startsWith("SystemV/") }
        .sorted()

    init {
        loadWorldTimes()
    }

    fun loadWorldTimes() {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isLoading = true) }
            runCatching {
                worldTimeRepository.readWorldTimes()
            }.onSuccess { slots ->
                _state.update { it.copy(slots = slots, pendingUpdates = emptyMap(), isLoading = false) }
            }.onFailure { e ->
                Timber.e(e, "Failed to read world times")
                _state.update { it.copy(isLoading = false) }
                AppSnackbar("Failed to read World Times: ${e.message ?: "Error"}")
            }
        }
    }

    fun selectZoneForSlot(slot: Int, zoneId: String) {
        val displayCity = zoneId.substringAfterLast('/').replace('_', ' ').uppercase()
        _state.update { current ->
            val updatedSlots = current.slots.map {
                if (it.slot == slot) it.copy(cityName = displayCity, zoneId = zoneId) else it
            }
            current.copy(
                slots = updatedSlots,
                pendingUpdates = current.pendingUpdates + (slot to zoneId)
            )
        }
    }

    fun sendToWatch() {
        val updates = _state.value.pendingUpdates
        if (updates.isEmpty() || _state.value.isSaving) return

        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isSaving = true) }
            runCatching {
                worldTimeRepository.writeWorldTimeSlots(updates)
                worldTimeRepository.readWorldTimes()
            }.onSuccess { refreshed ->
                val mismatchedSlots = updates.entries.filter { (slot, zoneId) ->
                    val expected = zoneId.substringAfterLast('/').replace('_', ' ').uppercase().take(18)
                    val actual = refreshed.find { it.slot == slot }?.cityName.orEmpty()
                    !actual.equals(expected, ignoreCase = true)
                }.map { it.key }
                _state.update { it.copy(slots = refreshed, pendingUpdates = emptyMap(), isSaving = false) }
                if (mismatchedSlots.isEmpty()) {
                    AppSnackbar("World Times updated on watch")
                } else {
                    AppSnackbar("Watch did not save WT slot(s): ${mismatchedSlots.joinToString()}")
                }
            }.onFailure { e ->
                Timber.e(e, "Failed to write world times")
                _state.update { it.copy(isSaving = false) }
                AppSnackbar("Failed to send World Times: ${e.message ?: "Error"}")
            }
        }
    }
}
