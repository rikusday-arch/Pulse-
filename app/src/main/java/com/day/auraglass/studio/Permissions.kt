package com.day.auraglass.studio

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.app.NotificationManager
import com.day.auraglass.overlay.IslandAccessibilityService
import com.day.auraglass.overlay.IslandNotificationListener

object Permissions {
    fun accessibilityEnabled(c: Context): Boolean {
        val flat = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(c, IslandAccessibilityService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun notificationAccess(c: Context): Boolean =
        c.getSystemService(NotificationManager::class.java)!!
            .isNotificationListenerAccessGranted(ComponentName(c, IslandNotificationListener::class.java))

    fun batteryUnrestricted(c: Context): Boolean =
        c.getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(c.packageName)

    fun openAccessibility(c: Context) = launch(c, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openNotificationAccess(c: Context) = launch(
        c,
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            ComponentName(c, IslandNotificationListener::class.java).flattenToString(),
        ),
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
    )

    fun openBattery(c: Context) = launch(
        c,
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${c.packageName}")),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
    )

    fun openAppInfo(c: Context) = launch(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}")))

    private fun launch(c: Context, intent: Intent, fallback: Intent? = null) {
        try {
            c.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            if (fallback != null) runCatching { c.startActivity(fallback) }
        } catch (e: SecurityException) {
            if (fallback != null) runCatching { c.startActivity(fallback) }
        }
    }
}
