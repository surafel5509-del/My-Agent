package com.myaiphone.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Central permission + capability checks with API-26-safe fallbacks. */
object Permissions {

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasMic(context: Context): Boolean = has(context, Manifest.permission.RECORD_AUDIO)

    fun hasNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            has(context, "android.permission.POST_NOTIFICATIONS")
        } else true

    fun canDrawOverlays(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true

    fun overlaySettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    )

    fun accessibilitySettingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    /** True when any accessibility service of this package is enabled in system settings. */
    fun isAccessibilityEnabled(context: Context): Boolean {
        if (ScreenController.isEnabled()) return true
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val expected = "${context.packageName}/${ScreenAccessServiceName.name}"
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun canWriteSettings(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.System.canWrite(context) else true

    fun writeSettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_WRITE_SETTINGS,
        Uri.parse("package:${context.packageName}")
    )

    /** Package-manager level Bluetooth toggle was blocked from Android 13 (API 33). */
    fun canToggleBluetoothDirectly(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

    fun canToggleWifiDirectly(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun hasCallPermission(context: Context): Boolean = has(context, Manifest.permission.CALL_PHONE)
}

/** Keeps the accessibility component name in one place (used in manifest too). */
object ScreenAccessServiceName {
    const val name = "com.myaiphone.service.ScreenAccessService"
}
