package app.taildots.presentation.common

enum class BackAction {
    PopDetail,
    GoToDevices,
    ExitApp,
}

object NavRoutes {
    const val DEVICES = "devices"
    const val SEND = "send"
    const val INBOX = "inbox"
    const val SETTINGS = "settings"
    const val TERMINAL = "terminal"
    const val VPN = "vpn"
    const val DEVICE_DETAIL_PATTERN = "device/{nodeId}"
    const val DEVICE_DETAIL_PREFIX = "device/"

    fun deviceDetail(nodeId: String): String = "$DEVICE_DETAIL_PREFIX$nodeId"

    fun isDetailRoute(route: String?): Boolean =
        route == VPN || route?.startsWith(DEVICE_DETAIL_PREFIX) == true

    fun rootTabFor(tab: String?): String = when (tab) {
        DEVICES, SEND, INBOX, SETTINGS, TERMINAL -> tab
        else -> DEVICES
    }
}

object NavBackPolicy {
    fun decide(currentRoute: String?): BackAction = when {
        NavRoutes.isDetailRoute(currentRoute) -> BackAction.PopDetail
        currentRoute == NavRoutes.DEVICES -> BackAction.ExitApp
        currentRoute == NavRoutes.SEND || currentRoute == NavRoutes.INBOX ||
            currentRoute == NavRoutes.SETTINGS || currentRoute == NavRoutes.TERMINAL -> BackAction.GoToDevices
        else -> BackAction.GoToDevices
    }
}
