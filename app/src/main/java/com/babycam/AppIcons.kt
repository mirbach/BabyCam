package com.babycam

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/**
 * The launcher icon the user picked in Settings. Each icon is an `activity-alias` of MainActivity in the manifest;
 * exactly one is enabled. Teddy is enabled in the manifest, so it is the icon until the user picks another one.
 * The start screen (Android's splash screen) shows the icon of the alias that was tapped, so it follows the choice.
 */
enum class AppIcon(val alias: String, @DrawableRes val foreground: Int, @StringRes val label: Int) {
    TEDDY("LauncherTeddy", R.drawable.ic_launcher_fg_teddy, R.string.app_icon_teddy),
    MOON("LauncherMoon", R.drawable.ic_launcher_fg_moon, R.string.app_icon_moon),
    EYE("LauncherEye", R.drawable.ic_launcher_fg_eye, R.string.app_icon_eye),
    BABY("LauncherBaby", R.drawable.ic_launcher_fg_baby, R.string.app_icon_baby),
    CLOUD("LauncherCloud", R.drawable.ic_launcher_fg_cloud, R.string.app_icon_cloud),
    HEART("LauncherHeart", R.drawable.ic_launcher_fg_heart, R.string.app_icon_heart);

    companion object {
        val DEFAULT = TEDDY
    }
}

object AppIcons {
    private fun component(ctx: Context, icon: AppIcon) = ComponentName(ctx.packageName, "com.babycam." + icon.alias)

    private fun isEnabled(ctx: Context, icon: AppIcon): Boolean =
        when (ctx.packageManager.getComponentEnabledSetting(component(ctx, icon))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == AppIcon.DEFAULT
            else -> false
        }

    fun current(ctx: Context): AppIcon = AppIcon.entries.firstOrNull { isEnabled(ctx, it) } ?: AppIcon.DEFAULT

    /** Enables the new icon first, then disables the others, so there is never a moment without a launcher entry. */
    fun set(ctx: Context, icon: AppIcon) {
        val pm = ctx.packageManager
        runCatching {
            pm.setComponentEnabledSetting(
                component(ctx, icon), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
            )
            AppIcon.entries.filter { it != icon }.forEach {
                pm.setComponentEnabledSetting(
                    component(ctx, it), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
                )
            }
        }
    }
}
