package com.myaiphone.local

/** Everything the UI and the assistant need to know about the on-device model. */
enum class ModelState(val wire: String) {
    /** No archive on disk and no bundled asset. */
    NOT_INSTALLED("not_installed"),
    /** Archive present but the SHA-256 does not match the published checksum. */
    CORRUPT("corrupt"),
    /** Archive verified; the native runtime has not been asked to load it yet. */
    INSTALLED("installed"),
    /** `libcactus_engine.so` could not be loaded for this device/ABI. */
    RUNTIME_UNAVAILABLE("runtime_unavailable"),
    LOADING("loading"),
    READY("ready"),
    ERROR("error");

    val canRunInference: Boolean get() = this == READY
}

data class ModelSnapshot(
    val state: ModelState = ModelState.NOT_INSTALLED,
    val path: String? = null,
    val bytes: Long = 0,
    val checksum: String? = null,
    val checksumValid: Boolean = false,
    val abi: String = "",
    val runtimeLoaded: Boolean = false,
    val message: String? = null,
    val loadMillis: Long? = null
) {
    /** Human sentence used by Compose and the assistant, never a fabricated success. */
    fun describe(): String = when (state) {
        ModelState.NOT_INSTALLED ->
            "Needle 3 is not installed. Add needle3.cact to the app's models directory."
        ModelState.CORRUPT ->
            "The model archive failed its SHA-256 check and will not be loaded."
        ModelState.INSTALLED ->
            "Needle 3 is verified on disk and ready to load."
        ModelState.RUNTIME_UNAVAILABLE ->
            "The Cactus engine library is not packaged for ${abi.ifBlank { "this ABI" }}."
        ModelState.LOADING -> "Loading Needle 3…"
        ModelState.READY -> "Needle 3 is loaded and running fully offline."
        ModelState.ERROR -> message ?: "The model could not be loaded."
    }
}

/** Result of one on-device interpretation. */
sealed class NeedleOutcome {
    /** The model produced a constrained tool call. */
    data class ToolCall(
        val name: String,
        val arguments: Map<String, String>,
        val raw: String,
        val confidence: Double? = null
    ) : NeedleOutcome()

    /** The model answered without a tool call (short structured answer). */
    data class Answer(val text: String, val raw: String, val confidence: Double? = null) : NeedleOutcome()

    /** The model ran but its output could not be understood — surfaced, never faked. */
    data class Unparsable(val raw: String, val reason: String) : NeedleOutcome()

    /** The local model cannot answer; the app falls back to deterministic dialogue. */
    data class Unavailable(val state: ModelState, val reason: String) : NeedleOutcome()
}
