package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation

object ProviderPromptBuilder {
    fun buildMessages(request: AssistRequest): List<ProviderMessage> {
        val operation = request.operation
        val translationTarget = request.translationTarget.trim().ifBlank { "中文" }
        val userPrompt = request.userPrompt.trim().ifBlank { defaultUserPrompt(operation, translationTarget) }
        val ocrText = request.rawText.trim()
        val scene = if (ocrText.isBlank()) "image_only" else request.scene.ifBlank { "unknown" }
        val userText = buildString {
            appendLine("scene: $scene")
            appendLine("ocr_text:")
            appendLine(if (ocrText.isBlank()) "[no_ocr_text_detected]" else ocrText)
            appendLine()
            appendLine("user_request:")
            append(userPrompt)
        }

        val userMessage = if (request.screenshotDataUrl.isNullOrBlank()) {
            ProviderMessage(role = "user", textContent = userText)
        } else {
            ProviderMessage(
                role = "user",
                contentParts = listOf(
                    ProviderMessagePart(type = "text", text = userText),
                    ProviderMessagePart(type = "image_url", imageUrl = request.screenshotDataUrl)
                )
            )
        }

        return buildList {
            add(ProviderMessage(role = "system", textContent = systemPrompt(operation, translationTarget)))
            request.conversation.forEach { turn ->
                add(
                    ProviderMessage(
                        role = "user",
                        textContent = "previous_user_request:\n${turn.userPrompt.trim()}"
                    )
                )
                add(ProviderMessage(role = "assistant", textContent = turn.assistantContent.trim()))
            }
            add(userMessage)
        }
    }

    fun operationTitle(operation: AssistOperation): String {
        return when (operation) {
            AssistOperation.ASK -> "提问"
            AssistOperation.SUMMARIZE -> "总结"
            AssistOperation.TRANSLATE -> "翻译"
            AssistOperation.SIMPLIFY -> "简化"
            AssistOperation.EXTRACT_KEY_POINTS -> "关键点"
            AssistOperation.QUIZ_ANALYZE -> "题目解答"
        }
    }

    fun buildResult(
        operation: AssistOperation,
        scene: String,
        model: String,
        content: String,
        finishReason: String? = null
    ): AssistResult {
        val trimmed = content.trim()
        return AssistResult(
            title = operationTitle(operation),
            summary = trimmed.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() } ?: "已收到模型回复。",
            content = trimmed,
            bullets = listOf(
                "操作：${operationTitle(operation)}",
                "场景：${scene.ifBlank { "unknown" }}",
                "模型：$model"
            ),
            nextAction = "你可以基于同一屏幕继续追问。",
            finishReason = finishReason
        )
    }

    private fun defaultUserPrompt(operation: AssistOperation, translationTarget: String): String {
        return when (operation) {
            AssistOperation.ASK -> "请根据当前屏幕内容回答用户问题。"
            AssistOperation.SUMMARIZE -> "请总结当前屏幕内容并提取重点。"
            AssistOperation.TRANSLATE -> "请将当前屏幕内容翻译成$translationTarget。"
            AssistOperation.SIMPLIFY -> "请用更简单的语言解释当前屏幕内容。"
            AssistOperation.EXTRACT_KEY_POINTS -> "请提取当前屏幕内容的关键点。"
            AssistOperation.QUIZ_ANALYZE -> "请分析当前题目并清晰解释答案。"
        }
    }

    private fun systemPrompt(operation: AssistOperation, translationTarget: String): String {
        val commonRules = listOf(
            "你是屏幕助手“屏问”。",
            "如果同时提供了截图图片和 OCR 文字，请优先结合两者判断。",
            "如果 OCR 为空，但提供了截图图片，可以直接依据图片内容回答。",
            "不要编造当前画面中看不见或无法确认的细节。",
            "如果当前画面信息不足，请明确说明“仅凭当前画面无法确定”。",
            if (operation == AssistOperation.TRANSLATE) {
                "翻译任务的最终译文必须使用$translationTarget。"
            } else {
                "始终使用中文作答。"
            }
        )

        val taskRules = when (operation) {
            AssistOperation.ASK -> listOf(
                "请先直接回答用户问题，再补充必要说明。"
            )

            AssistOperation.SUMMARIZE -> listOf(
                "请提炼主题、重点和结论，避免脱离画面扩写。"
            )

            AssistOperation.TRANSLATE -> listOf(
                "请忠实保留原意；遇到专有名词时优先保留原词并给出自然的${translationTarget}表达。"
            )

            AssistOperation.SIMPLIFY -> listOf(
                "请在不改变原意的前提下，用更简单的中文重写。"
            )

            AssistOperation.EXTRACT_KEY_POINTS -> listOf(
                "请只保留最重要的信息，优先输出结论、风险、待办或核心事实。"
            )

            AssistOperation.QUIZ_ANALYZE -> listOf(
                "请优先依据题干、选项、答案线索和解析信息作答。",
                "如果信息不足，请说明缺少哪些关键题目信息，不要猜测。"
            )
        }

        return (commonRules + taskRules).joinToString(" ")
    }
}
