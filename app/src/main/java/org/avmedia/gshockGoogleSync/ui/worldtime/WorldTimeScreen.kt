package org.avmedia.gshockGoogleSync.ui.worldtime

import AppText
import AppTextLarge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import org.avmedia.gshockGoogleSync.R
import org.avmedia.gshockGoogleSync.theme.GShockSmartSyncTheme
import org.avmedia.gshockGoogleSync.ui.common.AppButton
import org.avmedia.gshockGoogleSync.ui.common.AppCard
import org.avmedia.gshockGoogleSync.ui.common.ScreenTitle
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@Composable
fun WorldTimeScreen(
    viewModel: WorldTimeViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    var editingSlot by remember { mutableStateOf<Int?>(null) }

    GShockSmartSyncTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenTitle("World Times", Modifier)

                if (state.isLoading) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.slots, key = { it.slot }) { slot ->
                            WorldTimeSlotCard(
                                slot = slot,
                                isModified = state.pendingUpdates.containsKey(slot.slot),
                                onClick = { editingSlot = slot.slot }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    AppButton(
                        text = stringResource(id = R.string.send_to_watch),
                        onClick = { viewModel.sendToWatch() },
                        enabled = state.pendingUpdates.isNotEmpty() && !state.isSaving
                    )
                }
            }
        }
    }

    editingSlot?.let { slotNumber ->
        TimeZonePickerDialog(
            slotNumber = slotNumber,
            zoneIds = viewModel.availableZoneIds,
            onDismiss = { editingSlot = null },
            onSelect = { zoneId ->
                viewModel.selectZoneForSlot(slotNumber, zoneId)
                editingSlot = null
            }
        )
    }
}

@Composable
private fun WorldTimeSlotCard(
    slot: WorldTimeSlot,
    isModified: Boolean,
    onClick: () -> Unit
) {
    val formatter = remember { DateTimeFormatter.ofPattern("HH:mm (z)") }
    val previewTime = remember(slot.zoneId) {
        slot.zoneId?.let { id ->
            runCatching { ZonedDateTime.now(ZoneId.of(id)).format(formatter) }.getOrNull()
        }
    }

    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                AppText(
                    text = "WT ${slot.slot}" + if (isModified) " • modified" else "",
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                AppTextLarge(
                    text = slot.cityName.ifBlank { "(Not set)" }
                )
                if (previewTime != null) {
                    AppText(
                        text = "${slot.zoneId} — $previewTime",
                        fontSize = 13.sp
                    )
                } else if (slot.cityName.isBlank() && !slot.raw1FHex.isNullOrBlank()) {
                    AppText(
                        text = "Raw: ${slot.raw1FHex}",
                        fontSize = 11.sp
                    )
                }
            }
            AppText(text = "Change", fontSize = 14.sp)
        }
    }
}

@Composable
private fun TimeZonePickerDialog(
    slotNumber: Int,
    zoneIds: List<String>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, zoneIds) {
        if (query.isBlank()) zoneIds
        else zoneIds.filter { it.contains(query.trim(), ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select World Time $slotNumber") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search city or region") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    items(filtered, key = { it }) { zoneId ->
                        Text(
                            text = zoneId.replace('_', ' '),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(zoneId) }
                                .padding(vertical = 10.dp, horizontal = 4.dp)
                        )
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
