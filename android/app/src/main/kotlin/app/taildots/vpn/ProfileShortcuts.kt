package app.taildots.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Icon

object ProfileShortcuts {
    const val ACTION_OPEN_PROFILE = "app.taildots.action.OPEN_PROFILE"
    const val EXTRA_PROFILE_ID = "profile_id"
    const val MAX_SHORTCUTS = 3
    const val LABEL_MAX = 20

    fun sanitizeLabel(name: String, fallback: String): String {
        val clean = name.filterNot { it.isISOControl() }.trim()
        return clean.take(LABEL_MAX).ifBlank { fallback }
    }

    fun shortcutId(profileId: String): String = "profile:$profileId"

    fun shortcutSpecs(setup: VpnSetup?): List<Triple<String, String, String>> =
        setup?.profiles.orEmpty().take(MAX_SHORTCUTS).mapIndexed { index, profile ->
            Triple(shortcutId(profile.id), sanitizeLabel(profile.name, "Profile ${index + 1}"), profile.id)
        }

    fun refresh(context: Context, setup: VpnSetup?) {
        val manager = runCatching { context.getSystemService(android.content.pm.ShortcutManager::class.java) }.getOrNull() ?: return
        val previous = runCatching { manager.dynamicShortcuts }.getOrDefault(emptyList())
        val specs = shortcutSpecs(setup)
        val keepIds = specs.map { it.first }.toSet()
        val shortcuts = specs.mapIndexed { index, (id, label, profileId) ->
            val intent = Intent(ACTION_OPEN_PROFILE).setClassName(context.packageName, "app.taildots.MainActivity")
                .putExtra(EXTRA_PROFILE_ID, profileId)
            ShortcutInfo.Builder(context, id)
                .setShortLabel(label)
                .setLongLabel("Open $label in taildots")
                .setIcon(Icon.createWithResource(context, app.taildots.R.drawable.ic_vpn))
                .setIntent(intent)
                .setRank(index)
                .build()
        }
        runCatching {
            val stale = previous.filter { it.id.startsWith("profile:") && it.id !in keepIds }
            if (stale.isNotEmpty()) manager.disableShortcuts(stale.map { it.id }, "This profile is no longer among the first three")
            manager.setDynamicShortcuts(shortcuts)
        }
    }
}
