package org.avmedia.gshockGoogleSync

sealed class Screens(val route: String) {
    data object Time : Screens("Time")
    data object WorldTime : Screens("WorldTime")
    data object Alarms : Screens("Alarms")
    data object Settings : Screens("Settings")
}
