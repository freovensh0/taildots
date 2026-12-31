package app.taildots.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Per-app routing resolution, signing pins and installed app listing.

/** An installed app listed locally for the app selector. Never persisted or uploaded. */
data class VpnInstalledApp(
    val packageName: String,
    val label: String,
    val icon: Bitmap? = null,
    val system: Boolean = false,
)

/** Lists installed apps for the selector. Never persisted or uploaded. */
fun interface VpnAppSource {
    suspend fun load(): List<VpnInstalledApp>
}

class AndroidVpnAppSource(context: Context) : VpnAppSource {
    private val appContext = context.applicationContext

    override suspend fun load(): List<VpnInstalledApp> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val self = appContext.packageName
        val density = appContext.resources.displayMetrics.density
        val iconSize = (40f * density).toInt().coerceAtLeast(1)
        val installed = runCatching {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        }.getOrDefault(emptyList())
        installed.mapNotNull { info ->
            val pkg = info.packageName ?: return@mapNotNull null
            if (pkg == self) return@mapNotNull null
            val appInfo = info.applicationInfo ?: return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(appInfo).toString().trim() }
                .getOrNull().orEmpty().ifBlank { pkg }
            val system = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 ||
                (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val icon = runCatching {
                val drawable = appInfo.loadIcon(pm)
                val bitmap = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, iconSize, iconSize)
                drawable.draw(canvas)
                bitmap
            }.getOrNull()
            VpnInstalledApp(pkg, label, icon, system)
        }.sortedWith(compareBy({ it.label.lowercase(Locale.US) }, { it.packageName }))
    }
}

/** The resolved per-app routing plan for the active profile on this device. */
data class VpnAppPlan(
    val installed: Set<String>,
    val uninstalled: Set<String>,
    /** Installed packages with a valid explicit choice mapped to their effective route id or DIRECT. */
    val assignments: Map<String, String>,
    /** Installed packages with a valid explicit stored choice before shared-UID remapping. */
    val stored: Map<String, String>,
    val stale: Set<String>,
    val missingRoute: Set<String>,
    val missingIdentity: Set<String>,
    /** Installed package to fail-closed message naming the app. */
    val problems: Map<String, String>,
    /** Packages excluded at the OS level from the TUN. Empty under lockdown. */
    val exclusions: List<String>,
    /** Direct package to the installed sibling packages that keep it inside the TUN. */
    val sharedUidBlocked: Map<String, List<String>>,
    /** Installed packages assigned Block, including shared-UID kin. */
    val blocked: Set<String> = emptySet(),
    val blockLan: Boolean = true,
    val activeRouteIds: List<String>,
    val lockdown: Boolean,
) {
    val hasProblems: Boolean get() = problems.isNotEmpty()
}

object VpnApps {
    fun plan(
        setup: VpnSetup,
        profile: VpnProfile,
        gateway: VpnCompanionGateway?,
        lockdown: Boolean,
        selfPackage: String,
    ): VpnAppPlan {
        val installedMap: Map<String, Int>? = gateway?.let { runCatching { it.installedPackages() }.getOrNull() }
        val installed: Set<String> = if (installedMap != null) {
            installedMap.keys.filterTo(LinkedHashSet()) { it != selfPackage }
        } else if (gateway != null) {
            profile.apps.keys.filterTo(LinkedHashSet()) { pkg ->
                pkg != selfPackage && runCatching { gateway.isInstalled(pkg) }.getOrDefault(false)
            }
        } else {
            emptySet()
        }
        val knownInstalled = installedMap != null || gateway != null
        val uninstalled = LinkedHashSet<String>()
        val stored = LinkedHashMap<String, String>()
        val stale = LinkedHashSet<String>()
        val missingRoute = LinkedHashSet<String>()
        val missingIdentity = LinkedHashSet<String>()
        val problems = LinkedHashMap<String, String>()

        for ((pkg, routeId) in profile.apps) {
            if (pkg == selfPackage) continue
            val isInstalled = when {
                installedMap != null -> pkg in installedMap && pkg != selfPackage
                gateway != null -> runCatching { gateway.isInstalled(pkg) }.getOrDefault(false)
                else -> false
            }
            if (!isInstalled) {
                uninstalled += pkg
                continue
            }
            val label = appLabel(gateway, pkg)
            var failed = false
            if (routeId == BLOCK) {
                stored[pkg] = BLOCK
                continue
            }
            if (routeId != DIRECT && setup.route(routeId) == null) {
                missingRoute += pkg
                problems[pkg] = "App '$label' uses a route that no longer exists. Re-choose its route in VPN."
                failed = true
            }
            val identity = gateway?.let { gw -> runCatching { gw.identity(pkg) }.getOrNull() }
            val pin = profile.appSigners[pkg]
            if (identity == null) {
                missingIdentity += pkg
                if (!failed) {
                    problems[pkg] = "App '$label' has no verifiable signing identity. Re-choose it or reset it to Follow default in VPN."
                }
                failed = true
            } else if (!identity.accepts(pin)) {
                stale += pkg
                if (!failed) {
                    problems[pkg] = "App '$label' signing identity changed. Review its choice in VPN."
                }
                failed = true
            }
            if (!failed) stored[pkg] = routeId
        }

        val defaultRouteId = profile.defaultRouteId?.takeIf { it.isNotBlank() }
        val defaultNeedsVpn = defaultRouteId != null && defaultRouteId != DIRECT
        val throughFilter = setup.filter.throughPackages(stored)
        val assignments = LinkedHashMap<String, String>(stored)
        val exclusions = LinkedHashSet<String>()
        val sharedUidBlocked = LinkedHashMap<String, List<String>>()
        val blocked = LinkedHashSet<String>()
        stored.filterValues { it == BLOCK }.keys.forEach { blocked += it }
        for ((pkg, routeId) in stored) {
            if (routeId == BLOCK) continue
            val uid = gateway?.let { gw -> runCatching { gw.uid(pkg) }.getOrNull() }
            val owners: List<String> = if (gateway != null && uid != null) {
                runCatching { gateway.packagesForUid(uid) }.getOrDefault(emptyList())
            } else emptyList()
            val blockedKin = owners.filter { it != selfPackage && it in blocked }
            if (blockedKin.isNotEmpty()) {
                blocked += pkg
                sharedUidBlocked[pkg] = blockedKin.sorted()
                assignments.remove(pkg)
            }
        }
        for ((pkg, routeId) in stored) {
            if (routeId != DIRECT) continue
            val uid = gateway?.let { gw -> runCatching { gw.uid(pkg) }.getOrNull() }
            val owners: List<String> = if (gateway != null && uid != null) {
                runCatching { gateway.packagesForUid(uid) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val siblings = owners.filter { it != selfPackage && it != pkg }.distinct().sorted()
            val vpnSiblings = siblings.filter { sibling ->
                val siblingChoice = stored[sibling]
                when {
                    siblingChoice != null -> siblingChoice != DIRECT
                    else -> defaultNeedsVpn
                }
            }.sorted()
            if (vpnSiblings.isNotEmpty()) {
                sharedUidBlocked[pkg] = vpnSiblings
                val follower = vpnSiblings.first()
                val followed = stored[follower] ?: defaultRouteId
                if (followed != null) assignments[pkg] = followed else assignments.remove(pkg)
            } else if (!lockdown && pkg !in throughFilter) {
                exclusions += pkg
            }
        }

        if (gateway != null) {
            val uidOwners = LinkedHashMap<Int, MutableList<String>>()
            for (pkg in installed) {
                val uid = runCatching { gateway.uid(pkg) }.getOrNull() ?: continue
                uidOwners.getOrPut(uid) { mutableListOf() } += pkg
            }
            for ((_, owners) in uidOwners) {
                val blockedOwners = owners.filter { it in blocked }
                if (blockedOwners.isNotEmpty()) {
                    for (pkg in owners) {
                        if (pkg !in blocked) {
                            blocked += pkg
                            sharedUidBlocked[pkg] = blockedOwners.sorted()
                            assignments.remove(pkg)
                        }
                    }
                }
            }
        }
        blocked.forEach { assignments.remove(it) }
        val activeIds = linkedSetOf<String>()
        if (defaultRouteId != null && defaultRouteId != DIRECT) activeIds += defaultRouteId
        setup.globalTailnetRouteId(profile)?.let { activeIds += it }
        assignments.values.forEach { id -> if (id != DIRECT) activeIds += id }
        DnsRules.activeRouteIds(setup).forEach { id -> activeIds += id }
        val withVia = Via.activeIdsWithEntries(setup, activeIds.toList())

        return VpnAppPlan(
            installed = if (knownInstalled) installed else stored.keys,
            uninstalled = uninstalled,
            assignments = assignments,
            stored = stored,
            stale = stale,
            missingRoute = missingRoute,
            missingIdentity = missingIdentity,
            problems = problems,
            exclusions = exclusions.toList(),
            sharedUidBlocked = sharedUidBlocked,
            blocked = blocked.toSet(),
            blockLan = profile.blockLan,
            activeRouteIds = withVia,
            lockdown = lockdown,
        )
    }

    /** Legacy compile plan used when no device gateway is supplied. */
    fun unchecked(setup: VpnSetup, profile: VpnProfile, lockdown: Boolean, selfPackage: String): VpnAppPlan {
        val stored = profile.apps.filterKeys { it != selfPackage }.toMap()
        val blocked = stored.filterValues { it == BLOCK }.keys
        val missing = stored.filter { (_, id) -> id != DIRECT && id != BLOCK && setup.route(id) == null }
        val problems = missing.entries.associate { (pkg, _) ->
            pkg to "App '$pkg' uses a route that no longer exists. Re-choose its route in VPN."
        }
        val valid = stored.filterKeys { it !in problems }
        val exclusions = if (lockdown) emptyList() else valid.filterValues { it == DIRECT }.keys.sorted()
        val blockedValid = valid.filterValues { it == BLOCK }.keys
        val defaultRouteId = profile.defaultRouteId?.takeIf { it.isNotBlank() }
        val activeIds = linkedSetOf<String>()
        if (defaultRouteId != null && defaultRouteId != DIRECT) activeIds += defaultRouteId
        setup.globalTailnetRouteId(profile)?.let { activeIds += it }
        valid.values.forEach { id -> if (id != DIRECT && id != BLOCK) activeIds += id }
        DnsRules.activeRouteIds(setup).forEach { id -> activeIds += id }
        val withVia = Via.activeIdsWithEntries(setup, activeIds.toList())
        return VpnAppPlan(
            installed = valid.keys,
            uninstalled = emptySet(),
            assignments = valid,
            stored = valid,
            stale = emptySet(),
            missingRoute = missing.keys,
            missingIdentity = emptySet(),
            problems = problems,
            exclusions = exclusions,
            sharedUidBlocked = emptyMap(),
            blocked = blockedValid,
            blockLan = profile.blockLan,
            activeRouteIds = withVia,
            lockdown = lockdown,
        )
    }

    fun appLabel(gateway: VpnCompanionGateway?, packageName: String): String {
        val label = gateway?.let { gw -> runCatching { gw.label(packageName) }.getOrNull() }
            ?.trim().orEmpty()
        return label.ifEmpty { packageName }
    }

    fun removeAssignment(profile: VpnProfile, packageName: String): VpnProfile {
        if (packageName !in profile.apps && packageName !in profile.appSigners) return profile
        return profile.copy(
            apps = profile.apps - packageName,
            appSigners = profile.appSigners - packageName,
        )
    }

    /**
     * Installed sibling packages sharing [packageName]'s UID that would need the VPN if
     * [packageName] were assigned Direct. Empty when the app has its own UID or every
     * sibling is Direct or follows a Direct default.
     */
    fun sharedUidSiblingsIfDirect(
        setup: VpnSetup,
        profile: VpnProfile,
        gateway: VpnCompanionGateway?,
        packageName: String,
        selfPackage: String,
    ): List<String> {
        if (gateway == null) return emptyList()
        val uid = runCatching { gateway.uid(packageName) }.getOrNull() ?: return emptyList()
        val owners: List<String> = runCatching { gateway.packagesForUid(uid) }.getOrDefault(emptyList())
        val defaultRouteId = profile.defaultRouteId?.takeIf { it.isNotBlank() }
        val defaultNeedsVpn = defaultRouteId != null && defaultRouteId != DIRECT
        return owners
            .filter { it != selfPackage && it != packageName }
            .distinct()
            .filter { sibling ->
                val installed = runCatching { gateway.isInstalled(sibling) }.getOrDefault(false)
                if (!installed) return@filter false
                val choice = profile.apps[sibling]
                when (choice) {
                    null -> defaultNeedsVpn
                    else -> choice != DIRECT
                }
            }
            .sorted()
    }

    fun setAssignment(profile: VpnProfile, packageName: String, routeId: String, pin: String): VpnProfile =
        if (routeId == BLOCK) {
            profile.copy(
                apps = profile.apps + (packageName to BLOCK),
                appSigners = profile.appSigners - packageName,
            )
        } else {
            profile.copy(
                apps = profile.apps + (packageName to routeId),
                appSigners = profile.appSigners + (packageName to pin),
            )
        }

    fun updateActiveProfile(setup: VpnSetup, transform: (VpnProfile) -> VpnProfile): VpnSetup {
        val active = setup.activeProfile ?: return setup
        val updated = transform(active)
        if (updated == active) return setup
        return setup.copy(profiles = setup.profiles.map { if (it.id == active.id) updated else it })
    }
}
