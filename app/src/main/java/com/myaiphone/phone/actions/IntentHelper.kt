package com.myaiphone.phone.actions

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import com.myaiphone.core.Log
import com.myaiphone.phone.ToolResult

/** Intent launching with honest reporting and API-26-safe flags. */
object IntentHelper {

    fun launch(deps: ActionDeps, intent: Intent, successMessage: String): ToolResult {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            deps.context.startActivity(intent)
            ToolResult.ok(successMessage)
        } catch (e: ActivityNotFoundException) {
            Log.w("No handler for ${intent.action}")
            ToolResult.fail("This device has no app that can handle that action.")
        } catch (e: SecurityException) {
            Log.w("Security exception launching ${intent.action}")
            ToolResult.fail("Android blocked that launch because a required permission is missing.")
        } catch (t: Throwable) {
            Log.w("Launch failed", t)
            ToolResult.fail("Could not open that app or screen.")
        }
    }

    fun resolve(deps: ActionDeps, intent: Intent): ResolveInfo? {
        @Suppress("DEPRECATION")
        return deps.pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }

    fun isResolvable(deps: ActionDeps, intent: Intent): Boolean = resolve(deps, intent) != null

    fun launchableApps(deps: ActionDeps): List<Pair<String, String>> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = deps.pm.queryIntentActivities(intent, 0)
        return list.mapNotNull { info ->
            val activity = info.activityInfo ?: return@mapNotNull null
            val label = runCatching { activity.loadLabel(deps.pm).toString() }.getOrDefault(activity.packageName)
            activity.packageName to label
        }.distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }

    fun appLabel(deps: ActionDeps, packageName: String): String = runCatching {
        val ai = deps.pm.getApplicationInfo(packageName, 0)
        deps.pm.getApplicationLabel(ai).toString()
    }.getOrDefault(packageName)
}
