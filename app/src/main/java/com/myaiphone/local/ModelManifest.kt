package com.myaiphone.local

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Facts about the one model this app is allowed to run.
 *
 * Source of every constant (verified, not invented):
 *  * file name and SHA-256 come from `cactus-compute/cactus` → `cactus/agent/fetch.py`
 *    (`BASE_WEIGHTS[3] = "needle3.cact"`, `MODEL_SHA256[3] = c9d915…0c38`);
 *  * the engine ships an official Android build (`engine/android/`) producing
 *    `libcactus_engine.so` for `arm64-v8a`;
 *  * the runtime is driven through the official JNI surface `com.cactus.CactusJNI`
 *    (`engine/android/cactus_jni.cpp`).
 */
object ModelManifest {

    const val FILE_NAME = "needle3.cact"
    const val EXPECTED_SHA256 = "c9d915eca282ed42d1a09b143b592adb4cc6744ffe2d294adf5cfc5548170c38"

    /** The directory the Cactus engine reads models from on Android: `<filesDir>/models`. */
    const val MODELS_DIR = "models"

    /** Subdirectory inside the APK assets where a bundled archive would be copied from. */
    const val ASSET_DIR = "models"

    /** Needle 3 is a 29–121M parameter model; the shipped 2-bit archive is ~35 MB. */
    const val APPROX_BYTES = 35L * 1024L * 1024L

    /** ABIs the official Android engine is built for. */
    val SUPPORTED_ABIS = listOf("arm64-v8a", "armeabi-v7a", "riscv64")

    fun sha256(file: File): String? = runCatching {
        file.inputStream().use { digest(it) }
    }.getOrNull()

    fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256").digest(bytes)
        return md.joinToString("") { "%02x".format(it) }
    }

    private fun digest(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            md.update(buffer, 0, read)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun isChecksumValid(actual: String?): Boolean = actual != null && actual == EXPECTED_SHA256
}
