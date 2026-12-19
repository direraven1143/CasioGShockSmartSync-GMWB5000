package org.avmedia.gshockGoogleSync

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Public
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import org.avmedia.gshockGoogleSync.utils.Utils

data class BottomNavigationItem(
    val label: String = "",
    val icon: ImageVector = Icons.Filled.Home,
    val route: String = "",
) {
    @Composable
    fun bottomNavigationItems(): List<BottomNavigationItem> {
        return listOf(
            BottomNavigationItem(
                label = Utils.shortenString(stringResource(R.string.time), 7),
                icon = ImageVector.vectorResource(id = R.drawable.time),
                route = Screens.Time.route
            ),
            BottomNavigationItem(
                label = "World",
                icon = Icons.Outlined.Public,
                route = Screens.WorldTime.route
            ),
            BottomNavigationItem(
                label = Utils.shortenString(stringResource(R.string.alarms), 7),
                icon = ImageVector.vectorResource(id = R.drawable.ic_alarm_black_24dp),
                route = Screens.Alarms.route
            ),
            BottomNavigationItem(
                label = Utils.shortenString(stringResource(R.string.settings), 7),
                icon = ImageVector.vectorResource(id = R.drawable.ic_settings),
                route = Screens.Settings.route
            )
        )
    }
}
