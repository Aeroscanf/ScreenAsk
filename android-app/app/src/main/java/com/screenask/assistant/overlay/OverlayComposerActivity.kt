package com.screenask.assistant.overlay

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.settings.SettingsActivity
import com.screenask.assistant.ui.ScreenAskUi

class OverlayComposerActivity : AppCompatActivity() {
    private lateinit var preferences: AppPreferences

    private lateinit var modeText: TextView
    private lateinit var helperText: TextView
    private lateinit var statusText: TextView
    private lateinit var promptInput: EditText
    private lateinit var runButton: Button

    private var selectedOperation: AssistOperation = AssistOperation.ASK

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)

        preferences = AppPreferences(this)
        val dp = resources.displayMetrics.density

        val title = TextView(this).apply {
            text = "ScreenAsk"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * dp).toInt() }
        }

        val subtitle = TextView(this).apply {
            text = "自定义分析指令"
            textSize = 15f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (24 * dp).toInt() }
        }

        modeText = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * dp).toInt() }
        }

        helperText = TextView(this).apply {
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }

        promptInput = EditText(this).apply {
            minLines = 4
            maxLines = 8
            setHorizontallyScrolling(false)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(preferences.getOverlayDraftPrompt())
            setSelection(text.length)
            setPadding((16*dp).toInt(), (16*dp).toInt(), (16*dp).toInt(), (16*dp).toInt())
            background = ScreenAskUi.background(this@OverlayComposerActivity, ScreenAskUi.Surface, 12, ScreenAskUi.Border)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (24 * dp).toInt() }
        }

        runButton = createButton("执行操作", true) { launchAssist() }

        val modeContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
            
            addView(createSmallModeButton("关于屏幕提问") { selectOperation(AssistOperation.ASK) })
            addView(createSmallModeButton("总结屏幕") { selectOperation(AssistOperation.SUMMARIZE) })
        }

        val settingsButton = createButton("打开设置", false) {
            startActivity(Intent(this@OverlayComposerActivity, SettingsActivity::class.java))
        }

        val cancelButton = createButton("关闭", false) { finish() }

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (16 * dp).toInt() }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ScreenAskUi.Page)
            val padding = (24 * dp).toInt()
            setPadding(padding, padding, padding, padding)
            
            addView(title)
            addView(subtitle)
            addView(modeContainer)
            addView(modeText)
            addView(helperText)
            addView(promptInput)
            addView(runButton)
            
            val rowLayout = LinearLayout(this@OverlayComposerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            settingsButton.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4*dp).toInt() }
            cancelButton.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (4*dp).toInt() }
            rowLayout.addView(settingsButton)
            rowLayout.addView(cancelButton)
            addView(rowLayout)
            
            addView(statusText)
        }

        setContentView(ScrollView(this).apply { 
            setBackgroundColor(ScreenAskUi.Page)
            addView(content) 
        })

        selectOperation(AssistOperation.ASK)
    }

    private fun createSmallModeButton(label: String, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.button(this, label, ScreenAskUi.ButtonStyle.Quiet, onClick).apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8*dp).toInt() }
        }
    }

    private fun createButton(label: String, isPrimary: Boolean, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.button(
            this,
            label,
            if (isPrimary) ScreenAskUi.ButtonStyle.Primary else ScreenAskUi.ButtonStyle.Secondary,
            onClick
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
    }

    private fun selectOperation(operation: AssistOperation) {
        selectedOperation = operation
        modeText.text = "当前模式: ${labelFor(operation)}"
        helperText.text = helperFor(operation)
        promptInput.hint = hintFor(operation)
        runButton.text = buttonLabelFor(operation)
        statusText.text = "点击执行后将截取屏幕并分析。"
    }

    private fun launchAssist() {
        val prompt = promptInput.text.toString().trim()
        if (selectedOperation == AssistOperation.ASK && prompt.isBlank()) {
            statusText.text = "请先输入您的问题。"
            return
        }

        preferences.saveOverlayDraftPrompt(prompt)
        OverlayAssistCoordinator.resetUiState()
        OverlayService.runOperation(
            this,
            selectedOperation,
            prompt.takeUnless { it.isBlank() }.orEmpty()
        )
        finish()
    }

    private fun labelFor(operation: AssistOperation): String {
        return when (operation) {
            AssistOperation.ASK -> "提问"
            AssistOperation.SUMMARIZE -> "总结"
            AssistOperation.TRANSLATE -> "翻译"
            AssistOperation.SIMPLIFY -> "简化"
            AssistOperation.EXTRACT_KEY_POINTS -> "提取关键点"
            AssistOperation.QUIZ_ANALYZE -> "题目解答"
        }
    }

    private fun hintFor(operation: AssistOperation): String {
        return when (operation) {
            AssistOperation.ASK -> "你想了解关于屏幕的什么内容？"
            AssistOperation.SUMMARIZE -> "总结的可选附加指令..."
            AssistOperation.TRANSLATE -> "翻译的可选附加指令..."
            AssistOperation.SIMPLIFY -> "简化的可选附加指令..."
            AssistOperation.EXTRACT_KEY_POINTS -> "提取关键点的可选附加指令..."
            AssistOperation.QUIZ_ANALYZE -> "题目解答的可选附加指令..."
        }
    }

    private fun helperFor(operation: AssistOperation): String {
        return when (operation) {
            AssistOperation.ASK -> "输入您的问题，ScreenAsk 将结合屏幕内容为您解答。"
            AssistOperation.SUMMARIZE -> "留空则使用默认指令对当前屏幕内容进行总结。"
            AssistOperation.TRANSLATE -> "留空则默认将当前屏幕内容翻译成中文。"
            AssistOperation.SIMPLIFY -> "留空则默认使用更简单的语言重写屏幕内容。"
            AssistOperation.EXTRACT_KEY_POINTS -> "留空则默认提取屏幕内容中最重要的关键点。"
            AssistOperation.QUIZ_ANALYZE -> "留空则默认解析屏幕上的题目并给出可能答案。"
        }
    }

    private fun buttonLabelFor(operation: AssistOperation): String {
        return when (operation) {
            AssistOperation.ASK -> "截屏并解答"
            AssistOperation.SUMMARIZE -> "截屏并总结"
            AssistOperation.TRANSLATE -> "截屏并翻译"
            AssistOperation.SIMPLIFY -> "截屏并简化"
            AssistOperation.EXTRACT_KEY_POINTS -> "截屏并提取"
            AssistOperation.QUIZ_ANALYZE -> "截屏并解答题目"
        }
    }

    companion object {
        fun createIntent(context: android.content.Context): Intent {
            return Intent(context, OverlayComposerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
