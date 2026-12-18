/*
 * Thin JNI declarations for the official Cactus engine (libcactus_engine.so).
 *
 * Symbol names and signatures are copied verbatim from the upstream source
 * `cactus-compute/engine` → `android/cactus_jni.cpp` and `bindings/kotlin/Cactus.kt`
 * (Copyright (c) 2025 Cactus Compute, Inc., distributed under the permissive licence
 * in that repository). Nothing here is invented: if a symbol is not in that file, it
 * is not declared here. Only the subset this app uses is included.
 */
package com.cactus

/** Mirrors `cactus_token_callback`: `onToken(String, int)`. */
interface CactusTokenCallback {
    fun onToken(token: String, tokenId: Int)
}

object CactusJNI {

    @JvmStatic external fun nativeInit(modelPath: String, corpusDir: String?, cacheIndex: Boolean): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeReset(handle: Long)
    @JvmStatic external fun nativeStop(handle: Long)

    @JvmStatic external fun nativeComplete(
        handle: Long,
        messagesJson: String,
        responseBuffer: ByteArray,
        optionsJson: String?,
        toolsJson: String?,
        callback: CactusTokenCallback?,
        pcmData: ByteArray?
    ): Int

    @JvmStatic external fun nativeEmbed(
        handle: Long,
        text: String,
        embeddingsBuffer: FloatArray,
        outEmbeddingDim: LongArray,
        normalize: Boolean
    ): Int

    @JvmStatic external fun nativeGetLastError(): String
}
