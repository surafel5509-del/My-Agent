package com.myaiphone.local

import com.myaiphone.ai.ToolSpec
import kotlinx.coroutines.flow.StateFlow

/** The inference surface the offline assistant depends on (fake-able in unit tests). */
interface LocalBrain {
    val ready: Boolean
    val state: StateFlow<ModelSnapshot>

    suspend fun interpret(turns: List<Pair<String, String>>, tools: List<ToolSpec>): NeedleOutcome
    suspend fun embed(text: String): FloatArray?
}
