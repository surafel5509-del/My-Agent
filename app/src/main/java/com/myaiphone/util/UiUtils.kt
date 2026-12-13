package com.myaiphone.util

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import com.myaiphone.R
import com.myaiphone.core.AppError
import com.myaiphone.core.ErrorKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object UiUtils {

    fun errorMessage(context: Context, error: AppError): String {
        val base = when (error.kind) {
            ErrorKind.NETWORK -> context.getString(R.string.error_network)
            ErrorKind.TIMEOUT -> context.getString(R.string.error_timeout)
            ErrorKind.RATE_LIMIT -> context.getString(R.string.error_rate_limit)
            ErrorKind.AUTH -> context.getString(R.string.error_auth)
            ErrorKind.CONFIG -> context.getString(R.string.error_no_backend)
            else -> error.message.ifBlank { context.getString(R.string.error_generic) }
        }
        // Provider detail is useful (e.g. "model not found"), but never echo secrets.
        val detail = error.detail?.takeIf { it.isNotBlank() && it.length < 180 }
        return if (detail != null && error.kind !in listOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.CONFIG)) {
            "$base ($detail)"
        } else base
    }

    fun errorActionLabel(error: AppError): Int = when (error.kind) {
        ErrorKind.AUTH -> R.string.sign_in
        ErrorKind.CONFIG -> R.string.settings
        ErrorKind.RATE_LIMIT, ErrorKind.MODEL_UNAVAILABLE -> R.string.choose_model
        else -> R.string.retry
    }

    fun hideKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun timeLabel(epochMillis: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMillis))

    fun dayLabel(epochMillis: Long): String {
        val now = System.currentTimeMillis()
        val diff = now - epochMillis
        return when {
            diff < 60_000 -> "now"
            diff < 3_600_000 -> "${diff / 60_000}m"
            diff < 86_400_000 -> "${diff / 3_600_000}h"
            diff < 7 * 86_400_000L -> "${diff / 86_400_000}d"
            else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(epochMillis))
        }
    }

    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun formatContextTokens(contextLength: Int?): String? =
        contextLength?.let { if (it >= 1000) "${it / 1000}K" else it.toString() }

    fun stringOf(@StringRes id: Int, context: Context): String = context.getString(id)
}
