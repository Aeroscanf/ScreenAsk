package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation

object OcrTextCompactor {
    fun compact(rawText: String, operation: AssistOperation): String {
        val maxLength = maxChars(operation)
        val uniqueLines = LinkedHashSet<String>()
        rawText.lineSequence()
            .map { it.trim().replace(WHITESPACE_REGEX, " ").trim() }
            .filter { it.isNotBlank() }
            .forEach(uniqueLines::add)

        val compacted = StringBuilder()
        for (line in uniqueLines) {
            val separatorLength = if (compacted.isEmpty()) 0 else 1
            if (compacted.length + separatorLength + line.length > maxLength) {
                val remaining = maxLength - compacted.length - separatorLength
                if (remaining > MIN_TRUNCATED_LINE_CHARS) {
                    if (separatorLength > 0) compacted.append('\n')
                    compacted.append(line.take(remaining))
                }
                break
            }
            if (separatorLength > 0) compacted.append('\n')
            compacted.append(line)
        }
        return compacted.toString()
    }

    private fun maxChars(operation: AssistOperation): Int = when (operation) {
        AssistOperation.TRANSLATE -> 7000
        AssistOperation.QUIZ_ANALYZE -> 6000
        AssistOperation.SUMMARIZE, AssistOperation.SIMPLIFY -> 5000
        AssistOperation.EXTRACT_KEY_POINTS, AssistOperation.ASK -> 4200
    }

    private const val MIN_TRUNCATED_LINE_CHARS = 12
    private val WHITESPACE_REGEX = Regex("\\s+")
}
