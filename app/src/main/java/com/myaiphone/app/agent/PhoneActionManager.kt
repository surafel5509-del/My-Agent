package com.myaiphone.app.agent

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import com.myaiphone.app.accessibility.AiAccessibilityService
import java.util.Locale

/** Executes only ToolCatalog-validated actions through Android's public APIs. */
class PhoneActionManager(context: Context) {
    private val app = context.applicationContext

    fun execute(tool: ToolCatalog.ValidatedTool): String {
        return try {
            when (tool.name) {
                "navigate_back" -> globalAction(AiAccessibilityService.GLOBAL_BACK, "Back")
                "navigate_home" -> globalAction(AiAccessibilityService.GLOBAL_HOME, "Home")
                "open_recents" -> globalAction(AiAccessibilityService.GLOBAL_RECENTS, "Recent apps")
                "scroll_screen" -> accessibleScroll(tool.args.optString("direction"))
                "click_accessible" -> accessibleClick(tool.args.optString("label"))
                "type_text" -> accessibleType(tool.args.optString("text"))
                "launch_app" -> launchByName(tool.args.optString("name"))
                "open_camera" -> openIntent(Intent(MediaStoreActions.CAPTURE_IMAGE), "Camera")
                "open_gallery" -> openGallery()
                "open_calculator" -> openCalculator()
                "open_settings" -> openSettings(tool.args.optString("section"))
                "set_media_volume" -> setMediaVolume(tool.args.optInt("percent"))
                "adjust_media_volume" -> adjustMediaVolume(tool.args.optString("direction"))
                "set_ringer_mode" -> setRingerMode(tool.args.optString("mode"))
                "toggle_wifi" -> toggleWifi(tool.args.optBoolean("enabled"))
                "toggle_bluetooth" -> toggleBluetooth(tool.args.optBoolean("enabled"))
                "set_flashlight" -> setFlashlight(tool.args.optBoolean("enabled"))
                "set_brightness" -> setBrightness(tool.args.optInt("percent"))
                "create_alarm" -> createAlarm(tool.args.optInt("hour"), tool.args.optInt("minute"), tool.args.optString("label"))
                "create_timer" -> createTimer(tool.args.optInt("seconds"), tool.args.optString("label"))
                "open_calendar" -> openCalendar()
                "open_dialer" -> openDialer(tool.args.optString("number"))
                "open_sms" -> openSms(tool.args.optString("recipient"), tool.args.optString("message"))
                else -> "This phone action is not on the approved allowlist. No action was taken."
            }
        } catch (_: SecurityException) {
            "Android denied this action. Review the permission or use the matching Settings shortcut."
        } catch (_: Exception) {
            "The action could not be completed. No success is being assumed; try the relevant Android Settings page."
        }
    }

    private fun globalAction(action: Int, label: String): String {
        val service = AiAccessibilityService.current
            ?: return "Enable MY AI PHONE Accessibility in Android Settings before using $label."
        return if (service.performApprovedGlobalAction(action)) "$label action completed." else "$label is unavailable on this screen."
    }

    private fun accessibleScroll(direction: String): String {
        val service = AiAccessibilityService.current
            ?: return "Enable the MY AI PHONE Accessibility service first."
        val ok = service.scrollVisible(direction == "down")
        return if (ok) "Scroll action sent to a visible accessible list." else "No scrollable accessible element was found."
    }

    private fun accessibleClick(label: String): String {
        val service = AiAccessibilityService.current
            ?: return "Enable the MY AI PHONE Accessibility service first."
        return if (service.clickVisibleLabel(label)) "Clicked the visible accessible element ‘${label.take(80)}’."
        else "No unique, clickable accessible element matched ‘${label.take(80)}’; nothing was clicked."
    }

    private fun accessibleType(text: String): String {
        val service = AiAccessibilityService.current
            ?: return "Enable the MY AI PHONE Accessibility service first."
        return if (service.typeIntoFocusedField(text)) "Text was entered into the focused accessible field."
        else "No supported focused text field was found; nothing was entered."
    }

    private fun launchByName(query: String): String {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isBlank()) return "App name is missing."
        val pm = app.packageManager
        val matches = pm.getInstalledApplications(PackageManager.GET_META_DATA).mapNotNull { info ->
            val intent = pm.getLaunchIntentForPackage(info.packageName) ?: return@mapNotNull null
            val label = pm.getApplicationLabel(info).toString()
            if (label.lowercase(Locale.ROOT) == needle) Triple(label, info.packageName, intent)
            else if (label.lowercase(Locale.ROOT).contains(needle)) Triple(label, info.packageName, intent)
            else null
        }
        val exact = matches.filter { it.first.lowercase(Locale.ROOT) == needle }
        val candidates = if (exact.isNotEmpty()) exact else matches
        if (candidates.isEmpty()) return "No installed app matched ‘${query.take(80)}’."
        if (candidates.size > 1) return "More than one installed app matches ‘${query.take(80)}’. Use the exact app name."
        val (label, _, intent) = candidates.single()
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
        return "Opened $label."
    }

    private fun openCalculator(): String {
        val pm = app.packageManager
        val matches = pm.getInstalledApplications(PackageManager.GET_META_DATA).mapNotNull { info ->
            val label = pm.getApplicationLabel(info).toString()
            val lower = label.lowercase(Locale.ROOT)
            if (lower.contains("calculator") || lower.contains("calc")) {
                pm.getLaunchIntentForPackage(info.packageName)?.let { Triple(label, info.packageName, it) }
            } else null
        }
        if (matches.isEmpty()) return "No installed calculator app was found."
        val candidate = matches.firstOrNull { it.first.lowercase(Locale.ROOT) == "calculator" } ?: matches.first()
        candidate.third.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(candidate.third)
        return "Opened ${candidate.first}."
    }

    private fun openSettings(section: String): String {
        val action = when (section) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "network" -> Settings.ACTION_WIRELESS_SETTINGS
            "mobile_network" -> Settings.ACTION_NETWORK_OPERATOR_SETTINGS
            "hotspot" -> "android.settings.TETHER_SETTINGS"
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "general" -> Settings.ACTION_SETTINGS
            else -> return "Unknown Settings page; no action was taken."
        }
        val intent = Intent(action)
        if (intent.resolveActivity(app.packageManager) == null && section in setOf("mobile_network", "hotspot")) {
            return openIntent(Intent(Settings.ACTION_WIRELESS_SETTINGS), "Wireless Settings")
        }
        return openIntent(intent, "$section Settings")
    }

    private fun setMediaVolume(percent: Int): String {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val requested = (max * percent.coerceIn(0, 100) / 100.0).toInt().coerceIn(0, max)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, requested, 0)
        val actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return if (actual == requested) "Media volume is now ${if (max == 0) 0 else actual * 100 / max}%."
        else "Android accepted a volume update, but the current media volume could not be verified."
    }

    private fun adjustMediaVolume(direction: String): String {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val adjustment = if (direction == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, adjustment, 0)
        return "Media volume adjustment requested. The device may limit volume changes in its current state."
    }

    @Suppress("DEPRECATION")
    private fun setRingerMode(mode: String): String {
        val target = when (mode) {
            "normal" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent" -> AudioManager.RINGER_MODE_SILENT
            else -> return "Unsupported ringer mode. No change was attempted."
        }
        val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (mode == "silent" && !notifications.isNotificationPolicyAccessGranted) {
            openIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Notification policy access settings")
            return "Android requires Notification Policy access for silent mode. The permission page was opened; no ringer change is claimed."
        }
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.ringerMode = target
        return if (audio.ringerMode == target) "Ringer mode is ${mode}." else "Android did not confirm the requested ringer mode. No success is claimed."
    }

    private fun toggleWifi(enabled: Boolean): String {
        if (Build.VERSION.SDK_INT >= 29) {
            openIntent(Intent(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi Settings")
            return "Android restricts direct Wi-Fi toggling on this version. Wi-Fi Settings was opened; no change is claimed."
        }
        val wifi = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return "Wi-Fi control is not available on this device."
        if (wifi.isWifiEnabled == enabled) return "Wi-Fi is already ${if (enabled) "on" else "off"}."
        val accepted = wifi.setWifiEnabled(enabled)
        if (accepted) return "Android accepted the Wi-Fi ${if (enabled) "enable" else "disable"} request. Check the status bar to verify the final state."
        openIntent(Intent(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi Settings")
        return "Android did not accept the direct Wi-Fi request. Wi-Fi Settings was opened instead."
    }

    @Suppress("DEPRECATION")
    private fun toggleBluetooth(enabled: Boolean): String {
        if (Build.VERSION.SDK_INT >= 31 && app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            openIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth Settings")
            return "Bluetooth permission is unavailable to the app. Bluetooth Settings was opened instead."
        }
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return "This device has no Bluetooth adapter."
        if (adapter.isEnabled == enabled) return "Bluetooth is already ${if (enabled) "on" else "off"}."
        val accepted = if (enabled) adapter.enable() else adapter.disable()
        if (accepted) return "Android accepted the Bluetooth ${if (enabled) "enable" else "disable"} request. Verify the final state in Settings."
        openIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth Settings")
        return "Android did not accept the direct Bluetooth request. Bluetooth Settings was opened instead."
    }

    private fun setFlashlight(enabled: Boolean): String {
        if (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return "Camera permission is needed for flashlight control. Grant it from MY AI PHONE settings first."
        }
        val manager = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "No torch-capable camera was found."
        manager.setTorchMode(cameraId, enabled)
        return "Flashlight ${if (enabled) "on" else "off"} command sent to Android."
    }

    private fun setBrightness(percent: Int): String {
        if (!Settings.System.canWrite(app)) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${app.packageName}"))
            openIntent(intent, "Write settings permission")
            return "Grant the system brightness permission on the Settings page, then try again."
        }
        val requested = (percent.coerceIn(1, 100) * 255 / 100).coerceIn(1, 255)
        val wrote = Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, requested)
        if (!wrote) return "Android rejected the brightness update. No change is claimed."
        val actual = Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        return if (actual == requested) "System brightness set to ${percent.coerceIn(1, 100)}%."
        else "Android accepted a brightness update, but the final value could not be verified."
    }

    private fun createAlarm(hour: Int, minute: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        if (label.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label.take(80))
        return openIntent(intent, "Alarm")
    }

    private fun createTimer(seconds: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        if (label.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label.take(80))
        return openIntent(intent, "Timer")
    }

    private fun openCalendar(): String = openIntent(Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI), "Calendar")

    private fun openDialer(number: String): String {
        if (number.isNotBlank() && !number.matches(Regex("[+0-9*#(),. -]{1,30}"))) return "The phone number has unsupported characters. Nothing was opened."
        val uri = if (number.isBlank()) Uri.parse("tel:") else Uri.fromParts("tel", number, null)
        return openIntent(Intent(Intent.ACTION_DIAL, uri), "Dialer")
    }

    private fun openSms(recipient: String, message: String): String {
        if (recipient.isNotBlank() && !recipient.matches(Regex("[+0-9*#(),. -]{1,30}"))) return "The recipient has unsupported characters. Nothing was opened."
        val uri = if (recipient.isBlank()) Uri.parse("smsto:") else Uri.fromParts("smsto", recipient, null)
        val intent = Intent(Intent.ACTION_SENDTO, uri).putExtra("sms_body", message.take(500))
        return openIntent(intent, "SMS composer")
    }

    private fun openGallery(): String {
        val picker = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        return openIntent(Intent.createChooser(picker, "Choose an image"), "Image picker")
    }

    private fun openIntent(intent: Intent, label: String): String {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(app.packageManager) == null) return "No compatible $label app is installed."
        app.startActivity(intent)
        return "$label opened."
    }

    private object MediaStoreActions {
        const val CAPTURE_IMAGE = "android.media.action.IMAGE_CAPTURE"
    }
}
