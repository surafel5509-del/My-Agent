package com.myaiphone.phone.actions

import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import com.myaiphone.phone.Permissions
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.Schemas
import com.myaiphone.phone.ToolDefinition
import com.myaiphone.phone.ToolResult

object CommsTools {

    fun all(deps: ActionDeps): List<ToolDefinition> =
        listOf(dialer(deps), call(deps), smsComposer(deps), contacts(deps))

    private fun dialer(deps: ActionDeps) = ToolDefinition(
        name = "open_dialer",
        description = "Open the phone dialer, optionally pre-filled with a number.",
        parameters = Schemas.obj(
            props = mapOf("number" to Schemas.string("Optional phone number to pre-fill"))
        ),
        risk = RiskLevel.SAFE,
        summarize = { args -> args.string("number")?.let { "Open the dialer with $it" } ?: "Open the dialer" },
        execute = { args ->
            val number = args.string("number")?.trim().orEmpty()
            val intent = if (number.isEmpty()) Intent(Intent.ACTION_DIAL)
            else Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}"))
            IntentHelper.launch(deps, intent, "Opened the dialer.")
        }
    )

    private fun call(deps: ActionDeps) = ToolDefinition(
        name = "call_number",
        description = "Place a phone call. Requires the phone permission and always asks the user first.",
        parameters = Schemas.obj(
            required = listOf("number"),
            props = mapOf("number" to Schemas.string("Phone number to dial"))
        ),
        risk = RiskLevel.SENSITIVE,
        summarize = { args -> "Call ${args.string("number").orEmpty()}" },
        execute = { args ->
            val number = args.string("number")?.trim().orEmpty()
            if (number.isEmpty()) return@ToolDefinition ToolResult.fail("No number provided.")
            if (!Permissions.hasCallPermission(deps.context)) {
                return@ToolDefinition ToolResult.fail(
                    "I need the Phone permission to place calls. I can open the dialer instead if you prefer."
                )
            }
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}"))
            IntentHelper.launch(deps, intent, "Calling $number.")
        }
    )

    private fun smsComposer(deps: ActionDeps) = ToolDefinition(
        name = "open_sms_composer",
        description = "Open the Messages app with a recipient and optional message draft, without sending it.",
        parameters = Schemas.obj(
            props = mapOf(
                "number" to Schemas.string("Recipient phone number"),
                "message" to Schemas.string("Draft message body")
            )
        ),
        risk = RiskLevel.SAFE,
        summarize = { args ->
            args.string("number")?.let { "Draft a message to $it" } ?: "Open the SMS composer"
        },
        execute = { args ->
            val number = args.string("number")?.trim().orEmpty()
            val body = args.string("message").orEmpty()
            val uri = if (number.isEmpty()) Uri.parse("smsto:") else Uri.parse("smsto:${Uri.encode(number)}")
            val intent = Intent(Intent.ACTION_SENDTO, uri)
            if (body.isNotEmpty()) intent.putExtra("sms_body", body)
            if (!IntentHelper.isResolvable(deps, intent)) {
                ToolResult.fail("No messaging app can open a draft on this device.")
            } else {
                IntentHelper.launch(deps, intent, "Opened a message draft.")
            }
        }
    )

    private fun contacts(deps: ActionDeps) = ToolDefinition(
        name = "open_contacts",
        description = "Open the contacts / people app.",
        parameters = Schemas.obj(),
        risk = RiskLevel.SAFE,
        summarize = { "Open contacts" },
        execute = {
            val intent = Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
            val fallback = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS)
            when {
                IntentHelper.isResolvable(deps, intent) -> IntentHelper.launch(deps, intent, "Opened contacts.")
                IntentHelper.isResolvable(deps, fallback) -> IntentHelper.launch(deps, fallback, "Opened contacts.")
                else -> ToolResult.fail("No contacts app was found on this device.")
            }
        }
    )
}
