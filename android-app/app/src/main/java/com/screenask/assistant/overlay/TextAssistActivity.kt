package com.screenask.assistant.overlay

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.ui.ScreenAskUi

/** Handles selected text and shared screenshots without requiring accessibility capture. */
class TextAssistActivity : AppCompatActivity() {
    private var selectedText = ""
    private var sharedImageUri: Uri? = null
    private lateinit var promptInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        sharedImageUri = extractIncomingImage(intent)
        selectedText = if (sharedImageUri == null) extractIncomingText(intent) else ""
        if (selectedText.isBlank() && sharedImageUri == null) {
            Toast.makeText(this, "没有收到可分析的文本或图片。", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        buildPage()
    }

    private fun buildPage() {
        val dp = resources.displayMetrics.density
        val isImage = sharedImageUri != null
        val content = ScreenAskUi.pageContainer(this, 20).apply {
            setPadding((20 * dp).toInt(), (24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
        }
        content.addView(TextView(this).apply {
            text = if (isImage) "屏问图片助手" else "屏问文本助手"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
        })
        content.addView(ScreenAskUi.body(
            this,
            if (isImage) "共享图片只在本次内存会话中读取，不会保存到历史记录。" else "选中的文本只在本次内存会话中使用，不会保存到历史记录。",
            13f
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt(); bottomMargin = (18 * dp).toInt() }
        })
        content.addView(if (isImage) createImagePreview(sharedImageUri!!) else createTextPreview(selectedText))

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
        content.addView(ScreenAskUi.button(this, "取消", ScreenAskUi.ButtonStyle.Quiet) { finish() })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(ScreenAskUi.Page)
            isFillViewport = true
            addView(content)
        })
    }

    private fun createTextPreview(text: String): TextView {
        val dp = resources.displayMetrics.density
        return TextView(this).apply {
            this.text = text.take(MAX_TEXT_PREVIEW_LENGTH) + if (text.length > MAX_TEXT_PREVIEW_LENGTH) "\n..." else ""
            textSize = 15f
            setTextColor(ScreenAskUi.Ink)
            setLineSpacing(5f, 1f)
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            background = ScreenAskUi.background(this@TextAssistActivity, ScreenAskUi.Surface, 8, ScreenAskUi.Border)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }
    }

    private fun createImagePreview(uri: Uri): ImageView {
        val dp = resources.displayMetrics.density
        return ImageView(this).apply {
            contentDescription = "待分析的共享图片"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            adjustViewBounds = true
            background = ScreenAskUi.background(this@TextAssistActivity, ScreenAskUi.Surface, 8, ScreenAskUi.Border)
            setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
            runCatching { setImageURI(uri) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (190 * dp).toInt()
            ).apply { bottomMargin = (16 * dp).toInt() }
        }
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
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val prompt = promptInput.text.toString().trim()
        val image = sharedImageUri
        if (image != null) {
            OverlayService.runImageOperation(applicationContext, operation, image, prompt)
        } else {
            OverlayService.runTextOperation(applicationContext, operation, selectedText, prompt)
        }
        finish()
    }

    private fun extractIncomingText(intent: Intent): String = SelectedTextInput.resolve(
        intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT),
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
    )

    @Suppress("DEPRECATION")
    private fun extractIncomingImage(intent: Intent): Uri? {
        if (intent.action != Intent.ACTION_SEND || !intent.type.orEmpty().startsWith("image/", ignoreCase = true)) {
            return null
        }
        val uri = (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            ?: intent.clipData?.getItemAt(0)?.uri
            ?: return null
        val mimeType = contentResolver.getType(uri).orEmpty()
        if (mimeType.isNotBlank() && !mimeType.startsWith("image/", ignoreCase = true)) return null
        val length = runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        return uri.takeIf { length < 0 || length <= MAX_SHARED_IMAGE_BYTES }
    }

    companion object {
        private const val MAX_TEXT_PREVIEW_LENGTH = 3_000
        private const val MAX_SHARED_IMAGE_BYTES = 15L * 1024L * 1024L
    }
}
