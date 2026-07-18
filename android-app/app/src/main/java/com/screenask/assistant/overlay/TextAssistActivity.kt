package com.screenask.assistant.overlay

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.ui.ScreenAskUi

/** Handles Android's selected-text and share-text entry points without taking a screenshot. */
class TextAssistActivity : AppCompatActivity() {
    private var selectedText: String = ""
    private lateinit var promptInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        selectedText = extractIncomingText(intent)
        if (selectedText.isBlank()) {
            Toast.makeText(this, "没有收到可分析的文本。", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val dp = resources.displayMetrics.density
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ScreenAskUi.Page)
            setPadding((20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
        }
        content.addView(TextView(this).apply {
            text = "屏问文本助手"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
        })
        content.addView(TextView(this).apply {
            text = "选中的文本只在本次内存会话中使用，不会保存到历史记录。"
            textSize = 13f
            setTextColor(ScreenAskUi.Muted)
            setPadding(0, (6 * dp).toInt(), 0, (14 * dp).toInt())
        })
        content.addView(TextView(this).apply {
            text = selectedText.take(MAX_PREVIEW_LENGTH) + if (selectedText.length > MAX_PREVIEW_LENGTH) "\n..." else ""
            textSize = 15f
            setTextColor(ScreenAskUi.Ink)
            setLineSpacing(5f, 1f)
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            background = ScreenAskUi.background(this@TextAssistActivity, ScreenAskUi.Surface, 12, ScreenAskUi.Border)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        })
        promptInput = ScreenAskUi.input(
            this,
            "可选：你想问什么？",
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        ).apply {
            minLines = 2
            maxLines = 5
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }
        content.addView(promptInput)
        content.addView(actionRow(dp))
        content.addView(ScreenAskUi.button(this, "取消", ScreenAskUi.ButtonStyle.Secondary) { finish() })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(ScreenAskUi.Page)
            addView(content)
        })
    }

    private fun actionRow(dp: Float): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val buttons = listOf(
            ScreenAskUi.button(this@TextAssistActivity, "Ask", ScreenAskUi.ButtonStyle.Primary) { dispatch(AssistOperation.ASK) },
            ScreenAskUi.button(this@TextAssistActivity, "翻译", ScreenAskUi.ButtonStyle.Secondary) { dispatch(AssistOperation.TRANSLATE) },
            ScreenAskUi.button(this@TextAssistActivity, "总结", ScreenAskUi.ButtonStyle.Secondary) { dispatch(AssistOperation.SUMMARIZE) }
        )
        buttons.forEachIndexed { index, button ->
            button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = (8 * dp).toInt()
                bottomMargin = (12 * dp).toInt()
            }
            addView(button)
        }
    }

    private fun dispatch(operation: AssistOperation) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先允许屏问显示悬浮窗。", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        OverlayService.runTextOperation(
            context = applicationContext,
            operation = operation,
            selectedText = selectedText,
            userPrompt = promptInput.text.toString().trim()
        )
        finish()
    }

    private fun extractIncomingText(intent: Intent): String {
        return SelectedTextInput.resolve(
            intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT),
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        )
    }

    companion object {
        private const val MAX_PREVIEW_LENGTH = 3_000
    }
}
