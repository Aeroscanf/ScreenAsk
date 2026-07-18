package com.screenask.assistant.overlay

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.BulletSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

internal object MarkdownTextRenderer {
    fun render(markdown: String): CharSequence {
        val output = SpannableStringBuilder()
        var inCodeBlock = false
        markdown.lineSequence().forEach { line ->
            if (line.trimStart().startsWith("```")) {
                inCodeBlock = !inCodeBlock
                return@forEach
            }
            val start = output.length
            when {
                inCodeBlock -> {
                    output.append(line).append('\n')
                    output.setSpan(TypefaceSpan(Typeface.MONOSPACE), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    output.setSpan(BackgroundColorSpan(0x142A8F8A), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.startsWith("### ") -> appendHeading(output, line.removePrefix("### "), 1.05f)
                line.startsWith("## ") -> appendHeading(output, line.removePrefix("## "), 1.14f)
                line.startsWith("# ") -> appendHeading(output, line.removePrefix("# "), 1.24f)
                line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> {
                    val textStart = output.length
                    output.append("  ")
                    appendInline(output, line.trimStart().drop(2))
                    output.append('\n')
                    output.setSpan(BulletSpan(12), textStart, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.trimStart().startsWith("> ") -> {
                    output.append("  ")
                    val quoteStart = output.length
                    appendInline(output, line.trimStart().drop(2))
                    output.append('\n')
                    output.setSpan(ForegroundColorSpan(0xFF5D6E70.toInt()), quoteStart, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> {
                    appendInline(output, line)
                    output.append('\n')
                }
            }
        }
        if (output.isNotEmpty() && output[output.length - 1] == '\n') {
            output.delete(output.length - 1, output.length)
        }
        return output
    }

    private fun appendHeading(output: SpannableStringBuilder, text: String, scale: Float) {
        val start = output.length
        appendInline(output, text)
        output.append('\n')
        output.setSpan(StyleSpan(Typeface.BOLD), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        output.setSpan(RelativeSizeSpan(scale), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun appendInline(output: SpannableStringBuilder, source: String) {
        var cursor = 0
        val matcher = BOLD_PATTERN.findAll(source).iterator()
        while (matcher.hasNext()) {
            val match = matcher.next()
            output.append(source.substring(cursor, match.range.first))
            val start = output.length
            output.append(match.groupValues[1])
            output.setSpan(StyleSpan(Typeface.BOLD), start, output.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            cursor = match.range.last + 1
        }
        if (cursor < source.length) output.append(source.substring(cursor))
    }

    private val BOLD_PATTERN = Regex("\\*\\*(.+?)\\*\\*")
}
