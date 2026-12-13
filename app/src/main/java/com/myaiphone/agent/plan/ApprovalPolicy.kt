package com.myaiphone.agent.plan

/**
 * Three-level permission model shared by phone tools and MCP integration tools.
 *
 *  Level 1 — read-only: runs after the integration permission is granted.
 *  Level 2 — modify: always shows the intended change first.
 *  Level 3 — sensitive/irreversible: explicit, action-specific confirmation.
 */
enum class PermissionLevel(val level: Int, val wire: String) {
    READ_ONLY(1, "read"),
    MODIFY(2, "modify"),
    SENSITIVE(3, "sensitive");

    val requiresApproval: Boolean get() = level >= 2
}

/** Optional MCP tool annotations, when the server provides them. */
data class ToolAnnotations(val readOnly: Boolean? = null, val destructive: Boolean? = null)

object ApprovalPolicy {

    /** Verbs that mean "this changes something the user owns". */
    private val MODIFY_VERBS = listOf(
        "create", "update", "edit", "patch", "write", "insert", "comment", "add", "upload",
        "push", "commit", "branch", "label", "assign", "draft", "reply", "archive",
        "star", "mark", "modify", "set", "move", "rename", "apply"
    )

    /** Verbs that are irreversible or leave the user's account/identity. */
    private val SENSITIVE_VERBS = listOf(
        "send", "delete", "remove", "destroy", "revoke", "transfer", "pay", "purchase",
        "close", "drop", "purge", "wipe", "uninstall", "format", "sign_out",
        "merge", "call", "dial"
    )

    private val READ_PREFIXES = listOf("get", "list", "search", "read", "fetch", "find", "show", "describe", "check", "count")

    /**
     * Classifies a tool by name, using server annotations when they are trustworthy.
     * Unknown tools default to MODIFY: the safe side of a mistake.
     */
    fun levelFor(toolName: String, annotations: ToolAnnotations? = null): PermissionLevel {
        annotations?.destructive?.let { if (it) return PermissionLevel.SENSITIVE }
        annotations?.readOnly?.let { if (it) return PermissionLevel.READ_ONLY }

        val tokens = toolName.lowercase()
            .replace('-', '_')
            .split('_')
            .filter { it.isNotBlank() }

        // Composio names are usually APP_VERB_NOUN (e.g. GITHUB_CREATE_AN_ISSUE).
        val meaningful = tokens.dropWhile { it in setOf("github", "gmail", "google", "composio", "tool") }

        if (meaningful.any { it in SENSITIVE_VERBS }) return PermissionLevel.SENSITIVE
        if (meaningful.any { it in MODIFY_VERBS }) return PermissionLevel.MODIFY
        if (meaningful.isNotEmpty() && meaningful.first() in READ_PREFIXES) return PermissionLevel.READ_ONLY
        if (meaningful.isEmpty() && tokens.any { it in READ_PREFIXES }) return PermissionLevel.READ_ONLY
        return PermissionLevel.MODIFY
    }

    /** Short, user-facing description of what approval means at this level. */
    fun explain(level: PermissionLevel): String = when (level) {
        PermissionLevel.READ_ONLY -> "Read-only: runs without asking."
        PermissionLevel.MODIFY -> "Modification: asks for approval before changing anything."
        PermissionLevel.SENSITIVE -> "Sensitive: asks for explicit approval every single time."
    }
}
