package com.myaiphone.phone.actions

import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult

object AppTools {

    private val settingsPages = mapOf(
        "main" to Settings.ACTION_SETTINGS,
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "data" to Settings.ACTION_DATA_ROAMING_SETTINGS,
        "hotspot" to Settings.ACTION_WIRELESS_SETTINGS,
        "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "apps" to Settings.ACTION_APPLICATION_SETTINGS,
        "battery" to Settings.ACTION_BATTERY_SAVER_SETTINGS,
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "language" to Settings.ACTION_LOCALE_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "about" to Settings.ACTION_DEVICE_INFO_SETTINGS,
        "privacy" to Settings.ACTION_PRIVACY_SETTINGS
    )

    fun all(deps: ActionDeps): List<ToolDefinition> = listOf(
        openApp(deps),
        listApps(deps),
        openAppSettings(deps),
        openSettingsPage(deps),
        openCamera(deps),
        openGallery(deps),
        openCalculator(deps),
        openBrowser(deps)
    )

    private fun openApp(deps: ActionDeps) = ToolDefinition(
        name = "open_app",
        description = "Launch an installed app by its name (e.g. WhatsApp, YouTube, Chrome) or package name.",
        parameters = Schemas.obj(
            required = listOf("app"),
            props = mapOf("app" to Schemas.string("App name or package name"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Open ${args.string("app").orEmpty()}" },
        execute = { args ->
            val query = args.string("app")?.trim().orEmpty()
            if (query.isEmpty()) return@ToolDefinition ToolResult.fail("No app name was provided.")
            val apps = IntentHelper.launchableApps(deps)
            val q = query.lowercase()
            val match = apps.firstOrNull { it.first.equals(query, ignoreCase = true) }
                ?: apps.firstOrNull { it.second.equals(query, ignoreCase = true) }
                ?: apps.firstOrNull { it.second.lowercase().startsWith(q) }
                ?: apps.firstOrNull { it.second.lowercase().contains(q) }
                ?: apps.firstOrNull { it.first.lowercase().contains(q) }

            if (match == null) {
                val suggestions = apps.filter { it.second.lowercase().take(2).any { c -> q.firstOrNull() == c } }
                    .take(5).joinToString(", ") { it.second }
                return@ToolDefinition ToolResult.fail(
                    "I couldn't find an installed app matching \"$query\"." +
                        if (suggestions.isNotEmpty()) " Similar: $suggestions." else ""
                )
            }
            val intent = deps.pm.getLaunchIntentForPackage(match.first)
                ?: return@ToolDefinition ToolResult.fail("${match.second} has no launchable screen.")
            val result = IntentHelper.launch(deps, intent, "Opened ${match.second}.")
            result.copy(data = result.data + ("package" to match.first))
        }
    )

    private fun listApps(deps: ActionDeps) = ToolDefinition(
        name = "list_apps",
        description = "List installed apps that can be launched, to find the right name for open_app.",
        parameters = Schemas.obj(
            props = mapOf("limit" to Schemas.integer("Maximum apps to list", 1, 100))
        ),
        risk = RiskLevel.SAFE,
        summarize = { "List installed apps" },
        execute = { args ->
            val limit = args.int("limit") ?: 40
            val apps = IntentHelper.launchableApps(deps)
            if (apps.isEmpty()) ToolResult.fail("No launchable apps were found on this device.")
            else ToolResult.ok(
                "Installed apps (${apps.size}): " + apps.take(limit).joinToString(", ") { "${it.second} [${it.first}]" }
            )
        }
    )

    private fun openAppSettings(deps: ActionDeps) = ToolDefinition(
        name = "open_app_settings",
        description = "Open the Android settings page for an app (permissions, storage, force stop).",
        parameters = Schemas.obj(
            required = listOf("app"),
            props = mapOf("app" to Schemas.string("App name or package name"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Open settings for ${args.string("app").orEmpty()}" },
        execute = { args ->
            val query = args.string("app")?.trim().orEmpty()
            val apps = IntentHelper.launchableApps(deps)
            val pkg = apps.firstOrNull { it.first.equals(query, true) }?.first
                ?: apps.firstOrNull { it.second.equals(query, true) }?.first
                ?: apps.firstOrNull { it.second.contains(query, true) }?.first
                ?: deps.context.packageName
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
            IntentHelper.launch(deps, intent, "Opened app settings for ${IntentHelper.appLabel(deps, pkg)}.")
        }
    )

    private fun openSettingsPage(deps: ActionDeps) = ToolDefinition(
        name = "open_settings_page",
        description = "Open a specific Android Settings page.",
        parameters = Schemas.obj(
            props = mapOf(
                "page" to Schemas.string(
                    "Which settings page",
                    enum = settingsPages.keys.toList(),
                    defaultValue = "main"
                )
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> "Open ${args.string("page") ?: "main"} settings" },
        execute = { args ->
            val page = args.string("page") ?: "main"
            val action = settingsPages[page]
                ?: return@ToolDefinition ToolResult.fail("Unknown settings page \"$page\".")
            IntentHelper.launch(deps, Intent(action), "Opened $page settings.")
        }
    )

    private fun openCamera(deps: ActionDeps) = ToolDefinition(
        name = "open_camera",
        description = "Open the device camera app.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Open the camera" },
        execute = {
            val still = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            if (IntentHelper.isResolvable(deps, still)) IntentHelper.launch(deps, still, "Opened the camera.")
            else IntentHelper.launch(deps, Intent(MediaStore.ACTION_IMAGE_CAPTURE), "Opened the camera.")
        }
    )

    private fun openGallery(deps: ActionDeps) = ToolDefinition(
        name = "open_gallery",
        description = "Open the gallery / photo picker.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Open the gallery" },
        execute = {
            val pick = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            if (IntentHelper.isResolvable(deps, pick)) IntentHelper.launch(deps, pick, "Opened the gallery.")
            else {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*"
                )
                IntentHelper.launch(deps, view, "Opened photos.")
            }
        }
    )

    private fun openCalculator(deps: ActionDeps) = ToolDefinition(
        name = "open_calculator",
        description = "Open a calculator app on the device.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Open the calculator" },
        execute = {
            val apps = IntentHelper.launchableApps(deps)
            val calc = apps.firstOrNull { it.second.contains("calc", true) }
                ?: apps.firstOrNull { it.first.contains("calc", true) }
            if (calc != null) {
                val intent = deps.pm.getLaunchIntentForPackage(calc.first)
                if (intent != null) IntentHelper.launch(deps, intent, "Opened ${calc.second}.")
                else ToolResult.fail("A calculator is installed but it exposes no launch intent.")
            } else ToolResult.fail("No calculator app was found on this device.")
        }
    )

    private fun openBrowser(deps: ActionDeps) = ToolDefinition(
        name = "open_browser",
        description = "Open a web page in the browser, or just open the browser to its home page.",
        parameters = Schemas.obj(
            props = mapOf("url" to Schemas.string("Optional http(s) URL to open"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> args.string("url")?.let { "Open $it" } ?: "Open the browser" },
        execute = { args ->
            val raw = args.string("url")?.trim().orEmpty()
            if (raw.isEmpty()) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
                IntentHelper.launch(deps, intent, "Opened the browser.")
            } else {
                val url = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
                IntentHelper.launch(deps, Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Opened $url.")
            }
        }
    )
}
