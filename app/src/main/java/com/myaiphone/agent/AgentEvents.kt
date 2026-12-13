package com.myaiphone.agent

import com.myaiphone.core.AppError

sealed class AgentEvent {
    /** A chunk of assistant text, in arrival order. */
    data class Delta(val text: String) : AgentEvent()

    /** Progress marker: the loop is on [index] of [total] steps. */
    data class Step(val index: Int, val total: Int) : AgentEvent()

    /** A transient transport failure is being retried automatically. */
    data class Retry(val attempt: Int, val error: AppError) : AgentEvent()

    /** A tool call was validated and is about to run. */
    data class ToolStarted(val name: String, val summary: String) : AgentEvent()

    /** A tool call finished. [message] is the verified outcome. */
    data class ToolFinished(val name: String, val message: String, val success: Boolean) : AgentEvent()

    /** The loop is waiting for the user to approve a sensitive action. */
    data class AwaitingConfirmation(val name: String, val summary: String) : AgentEvent()

    /** Final assistant text after the whole tool loop. */
    data class Completed(val text: String, val actions: List<ActionRecord>) : AgentEvent()

    data class Failed(val error: AppError) : AgentEvent()

    data object Stopped : AgentEvent()
}

data class ActionRecord(
    val toolName: String,
    val summary: String,
    val success: Boolean,
    val detail: String
)
