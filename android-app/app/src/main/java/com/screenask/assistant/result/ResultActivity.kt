package com.screenask.assistant.result

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ui.ScreenAskUi

class ResultActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)

        val dp = resources.displayMetrics.density

        val titleValue = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val summaryValue = intent.getStringExtra(EXTRA_SUMMARY).orEmpty()
        val contentValue = intent.getStringExtra(EXTRA_CONTENT).orEmpty()
        val displayContent = contentValue.ifBlank { summaryValue }

        val title = TextView(this).apply {
            text = titleValue.ifBlank { "分析结果" }
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }

        val contentCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ScreenAskUi.background(this@ResultActivity, ScreenAskUi.Surface, 14, ScreenAskUi.Border)
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (24 * dp).toInt() }

            val contentText = TextView(this@ResultActivity).apply {
                text = displayContent
                textSize = 15f
                setTextColor(ScreenAskUi.Ink)
                setLineSpacing(0f, 1.4f)
            }
            addView(contentText)
        }

        val copyButton = ScreenAskUi.button(this, "复制结果", ScreenAskUi.ButtonStyle.Primary) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText(
                    "screenask-result",
                    listOf(titleValue, displayContent)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                )
            )
            Toast.makeText(this@ResultActivity, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ScreenAskUi.Page)
            val padding = (24 * dp).toInt()
            setPadding(padding, padding, padding, padding)
            
            addView(title)
            addView(contentCard)
            addView(copyButton)
        }

        setContentView(ScrollView(this).apply { 
            setBackgroundColor(ScreenAskUi.Page)
            addView(container) 
        })
    }

    companion object {
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_SUMMARY = "extra_summary"
        private const val EXTRA_CONTENT = "extra_content"

        fun createIntent(
            context: Context,
            title: String,
            summary: String,
            content: String
        ): Intent {
            return Intent(context, ResultActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_SUMMARY, summary)
                .putExtra(EXTRA_CONTENT, content)
        }
    }
}
