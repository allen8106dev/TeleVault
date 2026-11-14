package com.allen.televault.core.navigation

import androidx.navigation.NavHostController

/** The start tab must not restore a saved stack whose top is the setup/settings route. */
internal fun NavHostController.openPrimaryDestination(route: String) {
    navigate(route) {
        popUpTo(graph.startDestinationId) { saveState = true }
        restoreState = route != "photos"
        launchSingleTop = true
    }
}
