package com.screenask.assistant.overlay

import android.view.View
import android.widget.Button
import android.widget.TextView
import com.screenask.assistant.ui.ScreenAskUi

internal class OverlayPanelRenderer(
    private val header: TextView,
    private val subtitle: TextView,
    private val resultContainer: View,
    private val resultContent: TextView,
    private val copyButton: Button,
    private val headerLabel: String,
    private val idleLabel: String,
    private val successLabel: String
) {
    fun render(state: AssistUiState) {
        header.text = headerLabel
        when (state) {
            AssistUiState.Idle -> {
                hideResult()
                setStatus(idleLabel, ScreenAskUi.Tone.Neutral)
            }
            is AssistUiState.Capturing -> {
                hideResult()
                setStatus(state.message, ScreenAskUi.Tone.Working)
            }
            is AssistUiState.Recognizing -> {
                hideResult()
                setStatus(state.message, ScreenAskUi.Tone.Working)
            }
            is AssistUiState.Thinking -> {
                hideResult()
                setStatus(state.message, ScreenAskUi.Tone.Working)
            }
            is AssistUiState.SelectingRegion -> {
                hideResult()
                setStatus(state.message, ScreenAskUi.Tone.Working)
            }
            is AssistUiState.Streaming -> {
                setStatus(state.message, ScreenAskUi.Tone.Working)
                showContent(state.content.ifBlank { "正在生成回答..." }, markdown = false)
            }
            is AssistUiState.Success -> {
                setStatus(successLabel, ScreenAskUi.Tone.Success)
                showContent(state.content, markdown = true)
            }
            is AssistUiState.Error -> {
                setStatus(state.message, ScreenAskUi.Tone.Danger)
                showContent(state.content.ifBlank { state.message }, markdown = true)
            }
            is AssistUiState.Cancelled -> {
                hideResult()
                setStatus(state.message, ScreenAskUi.Tone.Neutral)
            }
        }
    }

    fun setStatus(message: String, tone: ScreenAskUi.Tone) {
        subtitle.text = message
        ScreenAskUi.applyTone(subtitle, tone)
    }

    fun hideResult() {
        resultContainer.visibility = View.GONE
    }

    fun clearResult() {
        resultContent.text = ""
        copyButton.isEnabled = false
        hideResult()
    }

    private fun showContent(content: String, markdown: Boolean) {
        resultContent.text = if (markdown) MarkdownTextRenderer.render(content) else content
        copyButton.isEnabled = content.isNotBlank()
        resultContainer.visibility = View.VISIBLE
    }
}
