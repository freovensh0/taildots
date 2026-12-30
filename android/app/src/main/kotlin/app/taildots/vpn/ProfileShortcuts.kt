package app.taildots.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Icon

object ProfileShortcuts {
    const val ACTION_OPEN_PROFILE = "app.taildots.action.OPEN_PROFILE"
    const val EXTRA_PROFILE_ID = "profile_id"

    fun refresh(context: Context, setup: VpnSetup?) {
        val manager = runCatching { context.getSystemService(android.content.pm.ShortcutManager::class.java) }.getOrNull() ?: return
        val profiles = setup?.profiles.orEmpty().take(3)
        val shortcuts = profiles.mapIndexed { index, profile ->
            val intent = Intent(ACTION_OPEN_PROFILE).setClassName(context.packageName, "app.taildots.MainActivity")
                .putExtra(EXTRA_PROFILE_ID, profile.id)
            ShortcutInfo.Builder(context, "profile:${profile.id}")
                .setShortLabel(profile.name.take(20))
                .setLongLabel("Open ${profile.name} in taildots")
                .setIcon(Icon.createWithResource(context, app.taildots.R.drawable.ic_vpn))
                .setIntent(intent)
                .setRank(index)
                .build()
        }
        runCatching { manager.setDynamicShortcuts(shortcuts) }
    }
}
