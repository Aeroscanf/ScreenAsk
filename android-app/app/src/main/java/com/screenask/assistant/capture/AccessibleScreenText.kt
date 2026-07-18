package com.screenask.assistant.capture

import android.graphics.Rect
import com.screenask.assistant.ai.AssistOperation
import kotlin.math.abs

data class AccessibleTextNode(
    val text: String,
    val bounds: Rect
)

data class AccessibleScreenText(
    val packageName: String?,
    val windowId: Int?,
    val text: String,
    val nodes: Int
)

object AccessibleTextQuality {
    private const val MIN_GENERAL_CHARS = 40
    private const val MIN_GENERAL_NODES = 3
    private const val MIN_SINGLE_BLOCK_CHARS = 80
    private const val MIN_QUIZ_CHARS = 80

    fun normalize(nodes: List<AccessibleTextNode>, maxChars: Int = 20_000): String {
        val seen = linkedSetOf<String>()
        val sorted = nodes.sortedWith(
            compareBy<AccessibleTextNode> { it.bounds.top / 20 }
                .thenBy { it.bounds.left }
                .thenBy { it.bounds.bottom }
        )
        return buildString {
            sorted.forEach { node ->
                val value = node.text.replace(Regex("\\s+"), " ").trim()
                if (value.isBlank() || !seen.add(value)) return@forEach
                if (isNotEmpty()) append('\n')
                append(value)
                if (length >= maxChars) {
                    setLength(maxChars)
                    return@buildString
                }
            }
        }
    }

    fun isUsable(
        text: String,
        nodes: Int,
        operation: AssistOperation,
        userPrompt: String
    ): Boolean {
        if (requiresVisualContext(userPrompt)) return false
        val meaningfulChars = text.count { it.isLetterOrDigit() || isCjk(it) }
        if (operation == AssistOperation.QUIZ_ANALYZE) {
            return meaningfulChars >= MIN_QUIZ_CHARS || hasQuizStructure(text)
        }
        return (nodes >= MIN_GENERAL_NODES && meaningfulChars >= MIN_GENERAL_CHARS) ||
            meaningfulChars >= MIN_SINGLE_BLOCK_CHARS
    }

    fun requiresVisualContext(prompt: String): Boolean {
        val normalized = prompt.lowercase()
        return VISUAL_TERMS.any(normalized::contains)
    }

    private fun hasQuizStructure(text: String): Boolean {
        val normalized = text.lowercase()
        return listOf("a.", "a、", "a ").any(normalized::contains) &&
            listOf("b.", "b、", "b ").any(normalized::contains)
    }

    private fun isCjk(char: Char): Boolean = char.code in 0x4E00..0x9FFF

    private val VISUAL_TERMS = listOf(
        "图片", "图像", "图表", "曲线", "截图", "颜色", "图标", "布局", "位置",
        "image", "photo", "chart", "graph", "color", "icon", "layout", "where"
    )
}
