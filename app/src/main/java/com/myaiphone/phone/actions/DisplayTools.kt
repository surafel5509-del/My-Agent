package com.myaiphone.phone.actions

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.provider.Settings
import com.myaiphone.phone.Permissions
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

object DisplayTools {

    private const val PREFS = "myai_flashlight"

    fun all(deps: ActionDeps): List<ToolDefinition> = listOf(flashlight(deps), brightness(deps))

    private fun cameraManager(deps: ActionDeps): CameraManager? =
        deps.context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private fun torchCameraId(cm: CameraManager): String? = runCatching {
        cm.cameraIdList.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrNull()

    private fun flashlight(deps: ActionDeps): ToolDefinition = ToolDefinition(
        name = "set_flashlight",
        description = "Turn the camera flashlight (torch) on or off.",
        parameters = Schemas.obj(
            required = listOf("enabled"),
            props = mapOf("enabled" to Schemas.boolean("True for on, false for off"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> if (args.bool("enabled") == true) "Turn the flashlight on" else "Turn the flashlight off" },
        execute = { args ->
            val want = args.bool("enabled") ?: return@ToolDefinition ToolResult.fail("No state provided.")
            // Remember the previous state so we can restore it if a later step fails.
            val cm = cameraManager(deps)
                ?: return@ToolDefinition ToolResult.fail("The camera service is unavailable.")
            val id = torchCameraId(cm)
                ?: return@ToolDefinition ToolResult.fail("This device has no flashlight.")

            val latch = CountDownLatch(1)
            var confirmed = false
            val callback = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (cameraId == id) {
                        confirmed = confirmed || enabled == want
                        latch.countDown()
                    }
                }
            }
            return@ToolDefinition try {
                cm.registerTorchCallback(callback, null)
                cm.setTorchMode(id, want)
                latch.await(1200, TimeUnit.MILLISECONDS)
                if (confirmed) {
                    deps.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean("on", want).apply()
                    ToolResult.ok("Flashlight is ${if (want) "on" else "off"}.")
                } else {
                    ToolResult.fail("The camera did not confirm the flashlight change (another app may be using the camera).")
                }
            } catch (e: SecurityException) {
                ToolResult.fail("Android blocked flashlight control.")
            } catch (t: Throwable) {
                ToolResult.fail("Could not control the flashlight: ${t.javaClass.simpleName}")
            } finally {
                runCatching { cm.unregisterTorchCallback(callback) }
            }
        }
    )

    private fun brightness(deps: ActionDeps): ToolDefinition = ToolDefinition(
        name = "set_brightness",
        description = "Set screen brightness as a percentage (0-100). Requires the 'Modify system settings' permission.",
        parameters = Schemas.obj(
            required = listOf("percent"),
            props = mapOf("percent" to Schemas.integer("Brightness 0-100", 1, 100))
        ),
        risk = RiskLevel.SENSITIVE,
        summarize = { args -> "Set screen brightness to ${args.int("percent") ?: 50}%" },
        execute = { args ->
            val percent = args.int("percent") ?: return@ToolDefinition ToolResult.fail("No brightness value provided.")
            if (!Permissions.canWriteSettings(deps.context)) {
                return@ToolDefinition ToolResult.fail(
                    "I need 'Modify system settings' permission to change brightness. Grant it in Settings, then ask again."
                )
            }
            val resolver = deps.context.contentResolver
            return@ToolDefinition try {
                Settings.System.putInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                val value = (percent.coerceIn(1, 100) / 100.0 * 255).roundToInt()
                val applied = Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
                val readBack = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
                if (applied && readBack >= 0) {
                    ToolResult.ok(
                        "Brightness set to ${(readBack / 255.0 * 100).roundToInt()}%.",
                        "value" to readBack.toString()
                    )
                } else {
                    ToolResult.fail("Android did not accept the brightness change.")
                }
            } catch (e: SecurityException) {
                ToolResult.fail("Android blocked the brightness change. Grant 'Modify system settings' permission.")
            }
        }
    )
}
