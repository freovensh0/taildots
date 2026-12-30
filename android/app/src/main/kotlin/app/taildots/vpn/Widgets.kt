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

data class GlanceRoute(
    val id: String,
    val badge: String,
    val label: String,
    val uses: String? = null,
    val savedOnly: Boolean = false,
    val unavailable: Boolean = false,
    val direct: Boolean = false,
    val healthAnswered: Boolean? = null,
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
)

object WidgetGlanceModel {
    fun compute(state: VpnState, setup: VpnSetup?, unreadable: Boolean, now: Long): WidgetGlance {
        if (unreadable) {
            return WidgetGlance(
                phase = state.phase, held = true, statusWord = "Apps offline",
                stateLine = "Settings won't open", actionLabel = "Open taildots", actionKind = "open",
            )
        }
        val profile = setup?.activeProfile
        val activeIds = profile?.let { p -> setup.activeRouteIds(p).filter { id -> id != DIRECT }.mapNotNull { setup.route(it) } }.orEmpty()
        val activeNonDirect = activeIds.filter { route ->
            route.kind != ROUTE_KIND_SOCKS5 || true
        }.filter { route -> route.kind in setOf(ROUTE_KIND_WIREGUARD, ROUTE_KIND_OPENVPN, ROUTE_KIND_SHADOWSOCKS, ROUTE_KIND_SOCKS5, ROUTE_KIND_PROVIDER, ROUTE_KIND_CONFIG) || route.isTailscale }
        val protects = state.phase == VpnPhase.On && profile?.defaultRouteId != null && profile.defaultRouteId != DIRECT && activeNonDirect.isNotEmpty()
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
        val defaultLabel = when (defaultRoute?.kind) {
            ROUTE_KIND_TAILNET -> "Tailnet"
            ROUTE_KIND_TAILSCALE_EXIT -> "Exit node"
            ROUTE_KIND_WIREGUARD -> "WireGuard"
            ROUTE_KIND_OPENVPN -> "OpenVPN"
            ROUTE_KIND_SHADOWSOCKS -> "Shadowsocks"
            ROUTE_KIND_SOCKS5 -> "SOCKS5"
            ROUTE_KIND_PROVIDER -> ProvidersLabel.short(defaultRoute.provider.orEmpty())
            ROUTE_KIND_CONFIG -> ConfigLabel.sanitize(defaultRoute.name)
            else -> if (profile?.defaultRouteId == DIRECT) "Direct" else null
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
        profile?.apps?.values?.forEach { id -> appCounts[id] = (appCounts[id] ?: 0) + 1 }
        val siteCounts = mutableMapOf<String, Int>()
        profile?.sites?.values?.forEach { id -> siteCounts[id] = (siteCounts[id] ?: 0) + 1 }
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
                (route.kind == ROUTE_KIND_CONFIG && route.config == null)
            GlanceRoute(
                id = route.id,
                badge = routeBadge(route),
                label = routeLabel(route),
                uses = uses(route.id),
                savedOnly = route.id !in activeIdSet && route.id != defaultTag,
                unavailable = unavailable,
                direct = direct,
            )
        }.sortedWith(compareBy<GlanceRoute>(
            { if (it.id == defaultTag) 0 else if (it.unavailable) 1 else if (!it.savedOnly) 2 else if (it.direct) 4 else 3 },
            { it.label.lowercase(Locale.US) },
            { it.id },
        ))
        val actionLabel: String
        val actionKind: String
        when (state.phase) {
            VpnPhase.Off, VpnPhase.Error -> { actionLabel = "Connect"; actionKind = "connect" }
            VpnPhase.Paused -> { actionLabel = "Resume"; actionKind = "resume" }
            VpnPhase.On -> { actionLabel = "Pause 15 min"; actionKind = "pause" }
            VpnPhase.Connecting -> { actionLabel = "Connecting"; actionKind = "disabled" }
            VpnPhase.Blocked -> { actionLabel = "Open taildots"; actionKind = "open" }
        }
        val defaultRow = when {
            profile?.defaultRouteId == null -> GlanceRoute("default", "--", "Default not set")
            profile.defaultRouteId == DIRECT -> GlanceRoute(DIRECT, "DIRECT", "Direct", direct = true)
            else -> rows.firstOrNull { it.id == profile.defaultRouteId }
        }
        val known = rows.filter { it.healthAnswered != null }
        val healthSummary = if (known.isEmpty()) "Not checked" else "${known.count { it.healthAnswered == true }}/${known.size} OK"
        val failed = rows.filter { it.healthAnswered == false }.map { it.id }.toSet()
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

    private fun routeBadge(route: VpnRoute): String = when (route.kind) {
        ROUTE_KIND_WIREGUARD -> "WG"
        ROUTE_KIND_OPENVPN -> "OV"
        ROUTE_KIND_SHADOWSOCKS -> "SS"
        ROUTE_KIND_SOCKS5 -> "S5"
        ROUTE_KIND_PROVIDER -> ProvidersLabel.short(route.provider.orEmpty())
        ROUTE_KIND_CONFIG -> "CFG"
        ROUTE_KIND_TAILNET -> "TS"
        ROUTE_KIND_TAILSCALE_EXIT -> "EXIT"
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
    fun update(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, TaildotsWidgetProvider::class.java))
        if (ids.isEmpty()) return
        val store: VpnStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStore>() }.getOrNull()
        val stateStore: VpnStateStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStateStore>() }.getOrNull()
        val ready = store?.state?.value
        val setup = (ready as? VpnStoreState.Ready)?.setup
        val unreadable = ready is VpnStoreState.Unreadable
        val state = stateStore?.state?.value ?: VpnState()
        val glance = WidgetGlanceModel.compute(state, setup, unreadable, System.currentTimeMillis())
        for (id in ids) render(context, manager, id, glance)
    }

    private fun render(context: Context, manager: AppWidgetManager, widgetId: Int, glance: WidgetGlance) {
        val views = RemoteViews(context.packageName, R.layout.widget_status)
        views.setTextViewText(R.id.widget_status_word, glance.statusWord)
        views.setTextViewText(R.id.widget_state_line, glance.stateLine)
        views.setTextViewText(R.id.widget_profile, glance.profileName ?: "")
        views.setTextViewText(R.id.widget_action, glance.actionLabel)
        val open = PendingIntent.getActivity(
            context, widgetId,
            Intent(context, Class.forName("app.taildots.MainActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        views.setOnClickPendingIntent(R.id.widget_status_root, open)
        manager.updateAppWidget(widgetId, views)
    }
}

open class TaildotsWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Widgets.update(context)
    }

    override fun onEnabled(context: Context) {
        Widgets.update(context)
    }

    override fun onDisabled(context: Context) {
    }
}

class StatusWidgetProvider : TaildotsWidgetProvider()
class OverviewWidgetProvider : TaildotsWidgetProvider()
class RoutesWidgetProvider : TaildotsWidgetProvider()
class BoardWidgetProvider : TaildotsWidgetProvider()
