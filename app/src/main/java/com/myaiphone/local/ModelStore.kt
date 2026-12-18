package com.myaiphone.local

import android.content.Context
import com.myaiphone.core.Log
import java.io.File

/**
 * Locates (and verifies) `needle3.cact` inside the app's private storage.
 *
 * Two installation paths are supported and both are honest about what they found:
 *  * bundled — `assets/models/needle3.cact` is copied into `<filesDir>/models` on first
 *    launch (the on-device CI workflow builds the APK this way);
 *  * sideloaded — the archive is placed in `<filesDir>/models/needle3.cact`
 *    (e.g. via `adb push`), which keeps the APK small.
 */
class ModelStore(private val context: Context) {

    fun modelsDir(): File = File(context.filesDir, ModelManifest.MODELS_DIR).apply { mkdirs() }

    fun archive(): File = File(modelsDir(), ModelManifest.FILE_NAME)

    fun bundledAssetExists(): Boolean = runCatching {
        context.assets.open("${ModelManifest.ASSET_DIR}/${ModelManifest.FILE_NAME}").close()
        true
    }.getOrDefault(false)

    /** Copies a bundled archive into private storage the first time it is needed. */
    fun ensureInstalledFromAssets(): Boolean {
        val target = archive()
        if (target.isFile && target.length() > 0) return true
        if (!bundledAssetExists()) return false
        return runCatching {
            context.assets.open("${ModelManifest.ASSET_DIR}/${ModelManifest.FILE_NAME}").use { input ->
                target.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
            true
        }.getOrElse {
            Log.w("Could not copy the bundled model", it)
            target.delete()
            false
        }
    }

    suspend fun snapshot(): ModelSnapshot {
        val file = archive()
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        if (!file.isFile || file.length() == 0L) {
            return ModelSnapshot(
                state = ModelState.NOT_INSTALLED,
                path = file.absolutePath,
                bytes = 0,
                abi = abi,
                message = if (bundledAssetExists()) {
                    "A bundled archive exists in the APK but has not been copied yet."
                } else {
                    null
                }
            )
        }
        val checksum = ModelManifest.sha256(file)
        val valid = ModelManifest.isChecksumValid(checksum)
        return ModelSnapshot(
            state = if (valid) ModelState.INSTALLED else ModelState.CORRUPT,
            path = file.absolutePath,
            bytes = file.length(),
            checksum = checksum,
            checksumValid = valid,
            abi = abi,
            message = if (valid) null else "Expected ${ModelManifest.EXPECTED_SHA256.take(16)}…, got ${checksum?.take(16)}…"
        )
    }

    fun delete(): Boolean = archive().let { if (it.isFile) it.delete() else false }

    fun installedBytes(): Long = archive().length()
}
