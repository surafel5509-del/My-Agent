package com.myaiphone.app.ui

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/** Lightweight platform-only Markdown styling for chat messages and fenced code blocks. */
object MarkdownRenderer {
    fun render(source: String, palette: Palette): CharSequence {
        val text = SpannableStringBuilder(source)
        val codeBlocks = Regex("```[^\\n]*\\n([\\s\\S]*?)```")
        codeBlocks.findAll(source).toList().asReversed().forEach { match ->
            val start = match.range.first
            val end = match.range.last + 1
            val code = match.groupValues[1].trimEnd()
            text.replace(start, end, code)
            val spanEnd = start + code.length
            if (spanEnd > start) {
                text.setSpan(TypefaceSpan("monospace"), start, spanEnd, 0)
                text.setSpan(RelativeSizeSpan(0.9f), start, spanEnd, 0)
                text.setSpan(BackgroundColorSpan(palette.raised), start, spanEnd, 0)
            }
        }
        Regex("(?m)^#{1,4}\\s+.+$").findAll(text).forEach { match ->
            text.setSpan(StyleSpan(Typeface.BOLD), match.range.first, match.range.last + 1, 0)
            text.setSpan(RelativeSizeSpan(1.08f), match.range.first, match.range.last + 1, 0)
        }
        Regex("\\*\\*([^*]+)\\*\\*").findAll(text).forEach { match ->
            text.setSpan(StyleSpan(Typeface.BOLD), match.range.first, match.range.last + 1, 0)
        }
        Regex("`([^`]+)`").findAll(text).forEach { match ->
            text.setSpan(TypefaceSpan("monospace"), match.range.first, match.range.last + 1, 0)
            text.setSpan(ForegroundColorSpan(palette.accent), match.range.first, match.range.last + 1, 0)
        }
        Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)").findAll(text).forEach { match ->
            text.setSpan(StyleSpan(Typeface.ITALIC), match.range.first, match.range.last + 1, 0)
        }
        return text
    }
}
