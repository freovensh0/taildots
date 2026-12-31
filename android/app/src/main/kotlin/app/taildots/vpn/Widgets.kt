package app.taildots.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.taildots.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

data class GlanceRoute(
    val id: String,
    val badge: String,
    val label: String,
    val uses: String? = null,
    val savedOnly: Boolean = false,
    val unavailable: Boolean = false,
    val direct: Boolean = false,
    val healthAnswered: Boolean? = null,
    val stateWord: String = "",
)

data class WidgetGlance(
    val phase: VpnPhase = VpnPhase.Off,
    val held: Boolean = false,
    val protects: Boolean = false,
    val statusWord: String = "Off",
    val stateLine: String = "VPN is off",
    val profileId: String? = null,
    val profileName: String? = null,
    val defaultRoute: GlanceRoute? = null,
    val routes: List<GlanceRoute> = emptyList(),
    val actionLabel: String = "Connect",
    val actionKind: String = "connect",
    val healthSummary: String = "Not checked",
    val healthFailedIds: Set<String> = emptySet(),
) {
    val actionOpensApp: Boolean get() = actionKind == "open" || actionKind == "disabled"
    val accessibleSummary: String
        get() = buildString {
            append(statusWord)
            profileName?.takeIf { it.isNotBlank() }?.let { append(", profile ").append(it) }
            if (held) return@buildString
            defaultRoute?.let { append(", default ").append(it.label) }
            if (routes.isNotEmpty()) append(", ").append(routes.size).append(if (routes.size == 1) " route" else " routes")
            if (healthSummary != "Not checked") append(", ").append(healthSummary)
        }
}

object WidgetGlanceModel {
    fun compute(
        state: VpnState,
        setup: VpnSetup?,
        unreadable: Boolean,
        now: Long,
        health: Map<String, HealthStatus> = emptyMap(),
    ): WidgetGlance {
        if (unreadable) {
            return WidgetGlance(
                phase = state.phase, held = true, statusWord = "Apps offline",
                stateLine = "Settings won't open", actionLabel = "Open taildots", actionKind = "open",
            )
        }
        val profile = setup?.activeProfile
        val activeIds = profile?.let { p -> setup.activeRouteIds(p).filter { id -> id != DIRECT }.mapNotNull { setup.route(it) } }.orEmpty()
        val activeNonDirect = activeIds.filter { route ->
            route.kind in setOf(
                ROUTE_KIND_WIREGUARD, ROUTE_KIND_OPENVPN, ROUTE_KIND_SHADOWSOCKS,
                ROUTE_KIND_SOCKS5, ROUTE_KIND_PROVIDER, ROUTE_KIND_CONFIG,
            ) || route.isTailscale
        }
        val protects = state.phase == VpnPhase.On && profile?.defaultRouteId != null &&
            profile.defaultRouteId != DIRECT && activeNonDirect.isNotEmpty()
        val statusWord = when {
            state.phase == VpnPhase.On -> if (protects) "Protected" else "Connected"
            state.phase == VpnPhase.Connecting -> "Connecting"
            state.phase == VpnPhase.Paused -> "Paused"
            state.phase == VpnPhase.Blocked -> "Apps offline"
            state.phase == VpnPhase.Error -> "Error"
            setup?.routes?.isNotEmpty() == true -> "Not protected"
            else -> "Off"
        }
        val defaultRoute = profile?.defaultRouteId?.let { id -> setup?.route(id) }
        val defaultLabel = when {
            profile?.defaultRouteId == DIRECT -> "Direct"
            defaultRoute != null -> routeLabel(defaultRoute)
            profile?.defaultRouteId != null -> "Missing route"
            else -> null
        }
        val stateLine = when (state.phase) {
            VpnPhase.On -> if (defaultLabel != null) defaultLabel else "VPN on"
            VpnPhase.Paused -> {
                val until = state.pauseUntil
                if (until == null) "Until resumed" else {
                    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                    val word = if (state.pauseApprox) "Back around" else "Back on at"
                    "$word ${fmt.format(Date(until))}"
                }
            }
            VpnPhase.Connecting -> "Starting"
            VpnPhase.Off -> "VPN is off"
            VpnPhase.Blocked -> "All apps offline"
            VpnPhase.Error -> "Couldn't connect"
        }
        val defaultTag = profile?.defaultRouteId?.takeIf { it != DIRECT }
        val activeIdSet = activeIds.map { it.id }.toSet()
        val appCounts = mutableMapOf<String, Int>()
        profile?.apps?.values?.forEach { id -> if (id != BLOCK) appCounts[id] = (appCounts[id] ?: 0) + 1 }
        val siteCounts = mutableMapOf<String, Int>()
        profile?.sites?.values?.forEach { id -> if (id != BLOCK) siteCounts[id] = (siteCounts[id] ?: 0) + 1 }
        fun uses(routeId: String): String? {
            val parts = buildList {
                appCounts[routeId]?.takeIf { it > 0 }?.let { add("$it app${if (it == 1) "" else "s"}") }
                siteCounts[routeId]?.takeIf { it > 0 }?.let { add("$it website${if (it == 1) "" else "s"}") }
            }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        }
        val rows = setup?.routes.orEmpty().map { route ->
            val direct = route.kind == DIRECT
            val unavailable = route.providerUnavailable != null || route.configUnavailable != null ||
                (route.kind == ROUTE_KIND_PROVIDER && route.provider != null && setup?.providerAccounts?.get(route.provider) == null) ||
                (route.kind == ROUTE_KIND_CONFIG && route.config == null) ||
                (route.via != null && setup != null && Via.viaProblem(setup, route) != null)
            val savedOnly = route.id !in activeIdSet && route.id != defaultTag
            val stateWord = when {
                direct -> "Direct"
                unavailable -> "Unavailable"
                savedOnly -> "Saved"
                state.phase == VpnPhase.Off -> "Off"
                state.phase == VpnPhase.Paused -> "Paused"
                state.phase == VpnPhase.Connecting -> "Starting"
                else -> ""
            }
            val answered = when (health[route.id]) {
                HealthStatus.Answered -> true
                HealthStatus.NoAnswer -> false
                else -> null
            }
            GlanceRoute(
                id = route.id,
                badge = routeBadge(route),
                label = routeLabel(route),
                uses = uses(route.id),
                savedOnly = savedOnly,
                unavailable = unavailable,
                direct = direct,
                healthAnswered = answered,
                stateWord = stateWord,
            )
        }.sortedWith(compareBy<GlanceRoute>(
            { if (it.id == defaultTag) 0 else if (it.unavailable) 1 else if (!it.savedOnly) 2 else if (it.direct) 4 else 3 },
            { it.label.lowercase(Locale.US) },
            { it.id },
        ))
        val actionLabel: String
        val actionKind: String
        when (state.phase) {
            VpnPhase.Off, VpnPhase.Error -> {
                val ready = setup != null && profile?.defaultRouteId?.isNotBlank() == true
                if (ready) { actionLabel = "Connect"; actionKind = "connect" }
                else { actionLabel = "Open taildots"; actionKind = "open" }
            }
            VpnPhase.Paused -> { actionLabel = "Resume"; actionKind = "resume" }
            VpnPhase.On -> { actionLabel = "Pause 15 min"; actionKind = "pause" }
            VpnPhase.Connecting -> { actionLabel = "Connecting"; actionKind = "disabled" }
            VpnPhase.Blocked -> { actionLabel = "Open taildots"; actionKind = "open" }
        }
        val defaultRow = when {
            profile?.defaultRouteId == null -> GlanceRoute("default", "--", "Default not set")
            profile.defaultRouteId == DIRECT -> GlanceRoute(DIRECT, "DIRECT", "Direct", direct = true, stateWord = "Direct")
            else -> rows.firstOrNull { it.id == profile.defaultRouteId }
                ?: GlanceRoute(profile.defaultRouteId, "--", "Missing route", unavailable = true, stateWord = "Unavailable")
        }
        val known = rows.filter { it.healthAnswered != null && it.id in activeIdSet }
        val healthSummary = if (known.isEmpty()) "Not checked" else "${known.count { it.healthAnswered == true }}/${known.size} OK"
        val failed = rows.filter { it.healthAnswered == false && it.id in activeIdSet }.map { it.id }.toSet()
        return WidgetGlance(
            phase = state.phase,
            held = false,
            protects = protects,
            statusWord = statusWord,
            stateLine = stateLine,
            profileId = profile?.id,
            profileName = profile?.name,
            defaultRoute = defaultRow,
            routes = rows,
            actionLabel = actionLabel,
            actionKind = actionKind,
            healthSummary = healthSummary,
            healthFailedIds = failed,
        )
    }

    fun connectOpensApp(setup: VpnSetup?, unreadable: Boolean, consentPresent: Boolean): Boolean {
        if (unreadable || setup == null) return true
        val active = setup.activeProfile ?: return true
        if (!NetworkProfiles.isReady(active)) return true
        return !consentPresent
    }

    private fun routeBadge(route: VpnRoute): String = when (route.kind) {
        ROUTE_KIND_WIREGUARD -> "WG"
        ROUTE_KIND_OPENVPN -> "OV"
        ROUTE_KIND_SHADOWSOCKS -> "SS"
        ROUTE_KIND_SOCKS5 -> "S5"
        ROUTE_KIND_PROVIDER -> ProvidersLabel.short(route.provider.orEmpty())
        ROUTE_KIND_CONFIG -> "CFG"
        ROUTE_KIND_TAILNET -> "TS"
        ROUTE_KIND_TAILSCALE_EXIT -> "EXIT"
        DIRECT -> "DIRECT"
        else -> "VPN"
    }

    private fun routeLabel(route: VpnRoute): String = when (route.kind) {
        ROUTE_KIND_WIREGUARD -> "WireGuard"
        ROUTE_KIND_OPENVPN -> "OpenVPN"
        ROUTE_KIND_SHADOWSOCKS -> "Shadowsocks"
        ROUTE_KIND_SOCKS5 -> "SOCKS5"
        ROUTE_KIND_TAILNET -> "Tailnet"
        ROUTE_KIND_TAILSCALE_EXIT -> "Exit node"
        ROUTE_KIND_PROVIDER -> ProvidersLabel.locationLabel(route)
        ROUTE_KIND_CONFIG -> ConfigLabel.sanitize(route.name)
        DIRECT -> "Direct"
        else -> ConfigLabel.sanitize(route.name)
    }
}

private object ProvidersLabel {
    fun short(id: String): String = app.taildots.vpn.provider.Providers.short(id).take(6).uppercase(Locale.US)
    fun locationLabel(route: VpnRoute): String {
        val short = app.taildots.vpn.provider.Providers.short(route.provider.orEmpty())
        val place = route.providerLocation?.let { it.city ?: it.country }?.takeIf { it.isNotBlank() }
        return if (place != null) "$short · $place" else short
    }
}

private object ConfigLabel {
    fun sanitize(raw: String): String = raw.filterNot { it.isISOControl() }.trim().take(48).ifBlank { "Config" }
}

object Widgets {
    const val ACTION_CONNECT = "app.taildots.action.WIDGET_CONNECT"
    const val ACTION_RESUME = "app.taildots.action.WIDGET_RESUME"
    const val ACTION_OPEN_VPN = "app.taildots.action.WIDGET_OPEN_VPN"
    const val ACTION_OPEN_ROUTES = "app.taildots.action.OPEN_VPN_ROUTES"
    const val ACTION_OPEN_PROFILES = "app.taildots.action.WIDGET_OPEN_PROFILES"
    const val ACTION_PAUSE_CONFIRM = "app.taildots.action.WIDGET_PAUSE_CONFIRM"

    fun update(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val store: VpnStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStore>() }.getOrNull()
        val stateStore: VpnStateStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStateStore>() }.getOrNull()
        val ready = store?.state?.value
        val setup = (ready as? VpnStoreState.Ready)?.setup
        val unreadable = ready is VpnStoreState.Unreadable
        val state = stateStore?.state?.value ?: VpnState()
        val healthStore: HealthStore? = runCatching { org.koin.core.context.GlobalContext.get().get<HealthStore>() }.getOrNull()
        val healthIds = if (setup != null && state.phase == VpnPhase.On) {
            healthStore?.all()?.mapValues { it.value.status }.orEmpty()
        } else emptyMap()
        val glance = WidgetGlanceModel.compute(state, setup, unreadable, System.currentTimeMillis(), healthIds)
        renderProvider(context, manager, StatusWidgetProvider::class.java, R.layout.widget_status, glance)
        renderProvider(context, manager, OverviewWidgetProvider::class.java, R.layout.widget_overview, glance)
        renderProvider(context, manager, RoutesWidgetProvider::class.java, R.layout.widget_routes, glance)
        renderProvider(context, manager, BoardWidgetProvider::class.java, R.layout.widget_board, glance)
    }

    private fun renderProvider(context: Context, manager: AppWidgetManager, provider: Class<*>, layout: Int, glance: WidgetGlance) {
        val ids = manager.getAppWidgetIds(ComponentName(context, provider))
        for (id in ids) render(context, manager, id, layout, glance)
    }

    fun pendingFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun requestCode(widgetId: Int, kind: String): Int = (widgetId * 31 + kind.hashCode()) and 0x7fffffff

    private fun openIntent(context: Context, action: String = ACTION_OPEN_VPN): Intent =
        Intent(context, Class.forName("app.taildots.MainActivity")).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

    private fun actionIntent(context: Context, widgetId: Int, glance: WidgetGlance): PendingIntent {
        val kind = glance.actionKind
        val action = when (kind) {
            "connect" -> ACTION_CONNECT
            "resume" -> ACTION_RESUME
            "pause" -> ACTION_PAUSE_CONFIRM
            else -> ACTION_OPEN_VPN
        }
        val intent = openIntent(context, action).putExtra("widget_id", widgetId)
        val receiver = if (kind == "connect" || kind == "resume") WidgetActionReceiver::class.java else null
        return if (receiver != null) {
            PendingIntent.getBroadcast(context, requestCode(widgetId, kind), Intent(context, receiver).setAction(action).putExtra("widget_id", widgetId), pendingFlags())
        } else {
            PendingIntent.getActivity(context, requestCode(widgetId, kind), intent, pendingFlags())
        }
    }

    private fun render(context: Context, manager: AppWidgetManager, widgetId: Int, layout: Int, glance: WidgetGlance) {
        val views = RemoteViews(context.packageName, layout)
        views.setTextViewText(R.id.widget_status_word, glance.statusWord)
        views.setTextViewText(R.id.widget_state_line, glance.stateLine)
        views.setTextViewText(R.id.widget_profile, glance.profileName ?: "")
        views.setTextViewText(R.id.widget_action, glance.actionLabel)
        views.setOnClickPendingIntent(R.id.widget_status_root, PendingIntent.getActivity(context, requestCode(widgetId, "open"), openIntent(context), pendingFlags()))
        views.setOnClickPendingIntent(R.id.widget_action, actionIntent(context, widgetId, glance))
        if (layout == R.layout.widget_status) {
            views.setContentDescription(R.id.widget_status_root, glance.accessibleSummary)
        }
        if (layout == R.layout.widget_overview || layout == R.layout.widget_routes || layout == R.layout.widget_board) {
            val def = glance.defaultRoute
            views.setTextViewText(R.id.widget_default_badge, def?.badge ?: "--")
            views.setTextViewText(R.id.widget_default_label, def?.label ?: "Default not set")
            views.setTextViewText(R.id.widget_default_uses, def?.uses ?: "")
            views.setOnClickPendingIntent(R.id.widget_default_row, PendingIntent.getActivity(context, requestCode(widgetId, "default"), openIntent(context, ACTION_OPEN_ROUTES), pendingFlags()))
        }
        if (layout == R.layout.widget_routes || layout == R.layout.widget_board) {
            val first = glance.routes.firstOrNull()
            views.setTextViewText(R.id.widget_route1_badge, first?.badge ?: "")
            views.setTextViewText(R.id.widget_route1_label, first?.label ?: "No routes yet")
            views.setTextViewText(R.id.widget_route1_uses, first?.uses ?: first?.stateWord ?: "")
            val second = glance.routes.getOrNull(1)
            views.setTextViewText(R.id.widget_route2_badge, second?.badge ?: "")
            views.setTextViewText(R.id.widget_route2_label, second?.label ?: "")
            views.setTextViewText(R.id.widget_route2_uses, second?.uses ?: second?.stateWord ?: "")
        }
        if (layout == R.layout.widget_board) {
            views.setTextViewText(R.id.widget_board_profile, glance.profileName ?: "No profile")
            views.setOnClickPendingIntent(R.id.widget_board_profile_row, PendingIntent.getActivity(context, requestCode(widgetId, "profiles"), openIntent(context, ACTION_OPEN_PROFILES), pendingFlags()))
            views.setTextViewText(R.id.widget_board_health, glance.healthSummary)
        }
        manager.updateAppWidget(widgetId, views)
    }

    fun widgetIds(context: Context, provider: Class<*>): IntArray =
        AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, provider)) ?: IntArray(0)
}

class WidgetActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Widgets.ACTION_CONNECT && action != Widgets.ACTION_RESUME) return
        val controller = runCatching { org.koin.core.context.GlobalContext.get().get<VpnController>() }.getOrNull() ?: return
        val store = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStore>() }.getOrNull()
        val setup = (store?.state?.value as? VpnStoreState.Ready)?.setup
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                if (action == Widgets.ACTION_CONNECT) {
                    val active = setup?.activeProfile
                    if (setup != null && active != null && NetworkProfiles.isReady(active)) controller.requestConnect()
                } else {
                    controller.requestResume()
                }
            } finally {
                pending.finish()
            }
        }
    }
}

open class TaildotsWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Widgets.update(context)
    }

    override fun onEnabled(context: Context) {
        Widgets.update(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in setOf(
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED,
            AppWidgetManager.ACTION_APPWIDGET_RESTORED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )) return
        super.onReceive(context, intent)
    }
}

class StatusWidgetProvider : TaildotsWidgetProvider()
class OverviewWidgetProvider : TaildotsWidgetProvider()
class RoutesWidgetProvider : TaildotsWidgetProvider()
class BoardWidgetProvider : TaildotsWidgetProvider()
