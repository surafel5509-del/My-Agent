package com.myaiphone.agent.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalPolicyTest {

    @Test
    fun `read verbs are level 1`() {
        assertEquals(PermissionLevel.READ_ONLY, ApprovalPolicy.levelFor("GITHUB_GET_A_REPOSITORY"))
        assertEquals(PermissionLevel.READ_ONLY, ApprovalPolicy.levelFor("GITHUB_LIST_REPOS_FOR_USER"))
        assertEquals(PermissionLevel.READ_ONLY, ApprovalPolicy.levelFor("GMAIL_FETCH_EMAILS"))
        assertEquals(PermissionLevel.READ_ONLY, ApprovalPolicy.levelFor("GMAIL_SEARCH_MESSAGES"))
        // Unknown read-ish verbs fail safe at level 2 rather than guessing.
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("screen_capture"))
    }

    @Test
    fun `modifying verbs are level 2`() {
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("GITHUB_CREATE_AN_ISSUE"))
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("GITHUB_UPDATE_A_PULL_REQUEST"))
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("GMAIL_CREATE_EMAIL_DRAFT"))
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("open_app"))
    }

    @Test
    fun `irreversible verbs are level 3`() {
        assertEquals(PermissionLevel.SENSITIVE, ApprovalPolicy.levelFor("GMAIL_SEND_EMAIL"))
        assertEquals(PermissionLevel.SENSITIVE, ApprovalPolicy.levelFor("GITHUB_DELETE_A_REFERENCE"))
        assertEquals(PermissionLevel.SENSITIVE, ApprovalPolicy.levelFor("GITHUB_MERGE_A_PULL_REQUEST"))
        assertEquals(PermissionLevel.SENSITIVE, ApprovalPolicy.levelFor("call_number"))
    }

    @Test
    fun `destroy beats read when both appear`() {
        assertEquals(PermissionLevel.SENSITIVE, ApprovalPolicy.levelFor("GITHUB_LIST_AND_DELETE_REPOS"))
    }

    @Test
    fun `unknown tool names fail safe to level 2`() {
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor("FOO"))
        assertEquals(PermissionLevel.MODIFY, ApprovalPolicy.levelFor(""))
    }

    @Test
    fun `server annotations override name heuristics`() {
        assertEquals(
            PermissionLevel.SENSITIVE,
            ApprovalPolicy.levelFor("GITHUB_GET_REPO", ToolAnnotations(destructive = true))
        )
        assertEquals(
            PermissionLevel.READ_ONLY,
            ApprovalPolicy.levelFor("GITHUB_UPDATE_REPO", ToolAnnotations(readOnly = true))
        )
    }

    @Test
    fun `only level 1 runs without approval`() {
        assertFalse(PermissionLevel.READ_ONLY.requiresApproval)
        assertTrue(PermissionLevel.MODIFY.requiresApproval)
        assertTrue(PermissionLevel.SENSITIVE.requiresApproval)
    }
}
