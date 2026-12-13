package com.myaiphone.phone.actions

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import com.myaiphone.phone.Permissions
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import kotlinx.coroutines.delay

object ConnectivityTools {

    fun all(deps: ActionDeps): List<ToolDefinition> = listOf(
        setWifi(deps), wifiStatus(deps), setBluetooth(deps), bluetoothStatus(deps),
        openSettings(deps, "open_wifi_settings", "Open Wi-Fi settings.", Settings.ACTION_WIFI_SETTINGS),
        openSettings(deps, "open_bluetooth_settings", "Open Bluetooth settings.", Settings.ACTION_BLUETOOTH_SETTINGS),
        openSettings(deps, "open_hotspot_settings", "Open hotspot / tethering settings.", Settings.ACTION_WIRELESS_SETTINGS),
        openSettings(deps, "open_mobile_network_settings", "Open mobile network settings.", Settings.ACTION_DATA_ROAMING_SETTINGS),
        openSettings(deps, "open_airplane_settings", "Open airplane mode settings.", Settings.ACTION_AIRPLANE_MODE_SETTINGS)
    )

    private fun openSettings(deps: ActionDeps, name: String, description: String, action: String) =
        ToolDefinition(
            name = name,
            description = description,
            parameters = Schemas.obj(),
            risk = RiskLevel.SAFE,
            summarize = { description },
            execute = { IntentHelper.launch(deps, Intent(action), "Opened ${description.removePrefix("Open ").removeSuffix(".")}.") }
        )

    private fun wifi(deps: ActionDeps): WifiManager? =
        deps.context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private fun setWifi(deps: ActionDeps) = ToolDefinition(
        name = "set_wifi",
        description = "Turn Wi-Fi on or off. Android 10 and newer blocks apps from toggling Wi-Fi, so this " +
            "opens the Wi-Fi settings panel instead and tells the user what to tap.",
        parameters = Schemas.obj(
            required = listOf("enabled"),
            props = mapOf("enabled" to Schemas.boolean("True to turn Wi-Fi on, false to turn it off"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> if (args.bool("enabled") == true) "Turn Wi-Fi on" else "Turn Wi-Fi off" },
        execute = { args ->
            val want = args.bool("enabled") ?: return@ToolDefinition ToolResult.fail("No state provided.")
            val wm = wifi(deps) ?: return@ToolDefinition ToolResult.fail("Wi-Fi is not available on this device.")
            if (!Permissions.canToggleWifiDirectly()) {
                val opened = IntentHelper.launch(deps, Intent(Settings.ACTION_WIFI_SETTINGS), "")
                ToolResult(
                    success = false,
                    message = "Android ${Build.VERSION.RELEASE} does not let apps change Wi-Fi directly. " +
                        "I opened Wi-Fi settings — ${if (opened.success) "please toggle it there." else "please open Settings > Wi-Fi."}",
                    data = mapOf("settingsOpened" to opened.success.toString(), "currentState" to wm.isWifiEnabled.toString())
                )
            } else {
                @Suppress("DEPRECATION")
                val changed = runCatching {
                    wm.isWifiEnabled = want
                    true
                }.getOrDefault(false)
                if (!changed) {
                    ToolResult.fail("Android refused the Wi-Fi change (missing CHANGE_WIFI_STATE permission).")
                } else {
                    delay(700)
                    @Suppress("DEPRECATION")
                    val now = wm.isWifiEnabled
                    if (now == want) ToolResult.ok("Wi-Fi is now ${if (now) "on" else "off"}.")
                    else ToolResult.fail("Wi-Fi did not change (still ${if (now) "on" else "off"}).")
                }
            }
        }
    )

    private fun wifiStatus(deps: ActionDeps) = ToolDefinition(
        name = "wifi_status",
        description = "Report whether Wi-Fi is on and whether the phone has an internet connection. " +
            "Network names (SSID) need location permission, so they are not reported.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Check network status" },
        execute = {
            val wm = wifi(deps)
            @Suppress("DEPRECATION")
            val wifiOn = wm?.isWifiEnabled ?: false
            val cm = deps.context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            ToolResult.ok(
                "wifi=${if (wifiOn) "on" else "off"}, internet=${if (online) "yes" else "no"}, " +
                    "active=${if (cellular) "mobile data" else if (wifiOn) "wifi" else "none"}",
                "wifi" to wifiOn.toString(),
                "online" to online.toString()
            )
        }
    )

    private fun btAdapter(deps: ActionDeps): BluetoothAdapter? =
        (deps.context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun setBluetooth(deps: ActionDeps) = ToolDefinition(
        name = "set_bluetooth",
        description = "Turn Bluetooth on or off where Android allows it; otherwise opens Bluetooth settings.",
        parameters = Schemas.obj(
            required = listOf("enabled"),
            props = mapOf("enabled" to Schemas.boolean("True to enable, false to disable"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> if (args.bool("enabled") == true) "Turn Bluetooth on" else "Turn Bluetooth off" },
        execute = { args ->
            val want = args.bool("enabled") ?: return@ToolDefinition ToolResult.fail("No state provided.")
            val adapter = btAdapter(deps) ?: return@ToolDefinition ToolResult.fail("No Bluetooth adapter on this device.")
            val needsConnect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            if (needsConnect && !Permissions.has(deps.context, Manifest.permission.BLUETOOTH_CONNECT)) {
                return@ToolDefinition ToolResult.fail("Bluetooth permission is missing. Grant 'Nearby devices' access first.")
            }
            if (!Permissions.canToggleBluetoothDirectly()) {
                val opened = IntentHelper.launch(deps, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "")
                return@ToolDefinition ToolResult(
                    success = false,
                    message = "Android 13+ blocks apps from turning Bluetooth on/off. " +
                        "I opened Bluetooth settings — ${if (opened.success) "toggle it there." else "please open Settings > Bluetooth."}"
                )
            }
            @Suppress("DEPRECATION")
            val requested = runCatching { if (want) adapter.enable() else adapter.disable() }.getOrDefault(false)
            if (!requested) {
                ToolResult.fail("Android refused the Bluetooth change.")
            } else {
                delay(900)
                @Suppress("DEPRECATION")
                val now = adapter.isEnabled
                if (now == want) ToolResult.ok("Bluetooth is now ${if (now) "on" else "off"}.")
                else ToolResult.fail("Bluetooth did not change.")
            }
        }
    )

    private fun bluetoothStatus(deps: ActionDeps) = ToolDefinition(
        name = "bluetooth_status",
        description = "Report whether Bluetooth is enabled.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Check Bluetooth" },
        execute = {
            val adapter = btAdapter(deps) ?: return@ToolDefinition ToolResult.fail("No Bluetooth adapter on this device.")
            val canRead = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                Permissions.has(deps.context, Manifest.permission.BLUETOOTH_CONNECT)
            if (!canRead) return@ToolDefinition ToolResult.fail("Bluetooth permission is missing.")
            @Suppress("DEPRECATION")
            val on = adapter.isEnabled
            ToolResult.ok("Bluetooth is ${if (on) "on" else "off"}.", "enabled" to on.toString())
        }
    )
}
