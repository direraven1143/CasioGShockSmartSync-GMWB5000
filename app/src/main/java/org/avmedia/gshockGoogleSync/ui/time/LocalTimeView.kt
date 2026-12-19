package org.avmedia.gshockGoogleSync.ui.time

import AppText
import AppTextLarge
import RealTimeClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.delay
import org.avmedia.gshockGoogleSync.R
import org.avmedia.gshockGoogleSync.time.TimeSyncSource
import org.avmedia.gshockGoogleSync.ui.common.AppButton
import org.avmedia.gshockGoogleSync.ui.common.AppCard
import java.util.TimeZone

@Composable
fun LocalTimeView(
    modifier: Modifier,
    timeModel: TimeViewModel = hiltViewModel()
) {
    val state by timeModel.state.collectAsState()
    var systemTimeZoneId by remember { mutableStateOf(TimeZone.getDefault().id) }

    LaunchedEffect(Unit) {
        while (true) {
            systemTimeZoneId = TimeZone.getDefault().id
            delay(1000L)
        }
    }

    val ntpLabel = state.lastNtpSync?.let { ntp ->
        when (ntp.source) {
            TimeSyncSource.NTP -> "NTP: ${ntp.server} (${ntp.offsetMs} ms, RTT ${ntp.roundTripMs} ms)"
            TimeSyncSource.NTP_CACHED -> "NTP (cached): ${ntp.server} (${ntp.offsetMs} ms)"
            TimeSyncSource.PHONE_FALLBACK -> "Source: Phone clock (NTP offline)"
        }
    } ?: "NTP: time.cloudflare.com"

    AppCard(modifier = modifier) {
        Row(
            modifier = Modifier.padding(vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(2f)
                    .padding(horizontal = 12.dp),
            ) {
                AppTextLarge(
                    modifier = Modifier.padding(start = 6.dp),
                    text = stringResource(id = R.string.local_time),
                )

                RealTimeClock(
                    modifier = Modifier.align(Alignment.Start),
                    offsetMs = state.timeOffset
                )

                AppText(
                    text = systemTimeZoneId,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(start = 6.dp, top = 4.dp)
                )

                AppText(
                    text = ntpLabel,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 6.dp, top = 2.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(0.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AppButton(
                    onClick = { timeModel.onAction(TimeAction.SendTimeToWatch) },
                    text = stringResource(id = R.string.send_to_watch),
                    enabled = !state.isSendingTime
                )
            }
        }
    }
}
