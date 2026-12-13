package com.myaiphone.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.myaiphone.app.MyAiPhoneApp

 data class Palette(
    val background: Int,
    val surface: Int,
    val raised: Int,
    val text: Int,
    val muted: Int,
    val border: Int,
    val accent: Int,
    val accentSoft: Int,
    val userBubble: Int,
    val danger: Int
)

object UiKit {
    fun palette(context: Context): Palette {
        val settings = (context.applicationContext as? MyAiPhoneApp)?.settings
        val theme = settings?.theme ?: "system"
        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = when (theme) { "dark" -> true; "light" -> false; else -> systemDark }
        return if (dark) Palette(
            Color.parseColor("#0B1015"), Color.parseColor("#131B22"), Color.parseColor("#19242D"),
            Color.parseColor("#EEF4F7"), Color.parseColor("#A1AEB9"), Color.parseColor("#293641"),
            Color.parseColor("#49D7A5"), Color.parseColor("#12372D"), Color.parseColor("#15392F"), Color.parseColor("#FF7777")
        ) else Palette(
            Color.parseColor("#F4F6F8"), Color.WHITE, Color.parseColor("#EEF2F5"),
            Color.parseColor("#101820"), Color.parseColor("#64717E"), Color.parseColor("#E1E7EC"),
            Color.parseColor("#0B9872"), Color.parseColor("#E1F8EF"), Color.parseColor("#E1F8EF"), Color.parseColor("#C83F4B")
        )
    }

    fun dp(context: Context, value: Float): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun text(context: Context, value: CharSequence = "", size: Float = 14f, color: Int = palette(context).text, bold: Boolean = false): TextView {
        return TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
            includeFontPadding = true
        }
    }

    fun card(context: Context, padding: Int = 16): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, padding.toFloat()), dp(context, padding.toFloat()), dp(context, padding.toFloat()), dp(context, padding.toFloat()))
        background = rounded(palette(context).surface, dp(context, 20f), palette(context).border, dp(context, 1f))
    }

    fun rounded(color: Int, radiusPx: Int, strokeColor: Int? = null, strokePx: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx.toFloat()
        if (strokeColor != null && strokePx > 0) setStroke(strokePx, strokeColor)
    }

    fun button(
        context: Context,
        label: String,
        primary: Boolean = false,
        compact: Boolean = false,
        danger: Boolean = false,
        onClick: (() -> Unit)? = null
    ): TextView {
        val p = palette(context)
        val view = text(context, label, if (compact) 12.5f else 14f, when {
            danger -> p.danger
            primary -> Color.parseColor("#06251D")
            else -> p.text
        }, true)
        view.gravity = Gravity.CENTER
        view.minHeight = dp(context, if (compact) 38f else 44f)
        view.setPadding(dp(context, if (compact) 12f else 16f), dp(context, 8f), dp(context, if (compact) 12f else 16f), dp(context, 8f))
        view.background = rounded(
            when { primary -> p.accent; danger -> p.surface; else -> p.raised },
            dp(context, 14f),
            if (danger) p.danger else if (primary) null else p.border,
            if (danger || !primary) dp(context, 1f) else 0
        )
        if (onClick != null) {
            view.isClickable = true
            view.isFocusable = true
            view.setOnClickListener { onClick() }
        }
        return view
    }

    fun input(context: Context, hint: String, multiline: Boolean = false): EditText {
        val p = palette(context)
        return EditText(context).apply {
            this.hint = hint
            setTextColor(p.text)
            setHintTextColor(p.muted)
            textSize = 14f
            setPadding(dp(context, 14f), dp(context, 11f), dp(context, 14f), dp(context, 11f))
            background = rounded(p.raised, dp(context, 14f), p.border, dp(context, 1f))
            if (multiline) {
                minLines = 3
                maxLines = 7
                gravity = Gravity.TOP or Gravity.START
            } else {
                minLines = 1
                maxLines = 1
            }
            setSingleLine(!multiline)
        }
    }

    fun space(context: Context, heightDp: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(context, heightDp.toFloat()))
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(palette(context).border)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1f))
    }

    fun section(context: Context, title: String): TextView = text(context, title, 18f, palette(context).text, true).apply {
        setPadding(0, dp(context, 8f), 0, dp(context, 10f))
    }

    fun row(context: Context, gravity: Int = Gravity.CENTER_VERTICAL): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        this.gravity = gravity
    }
}
