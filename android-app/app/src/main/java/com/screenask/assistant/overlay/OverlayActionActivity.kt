package com.screenask.assistant.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.capture.AccessibilitySetupActivity
import com.screenask.assistant.capture.ScreenCaptureGateway
import com.screenask.assistant.ui.ScreenAskUi

/** A visible fallback when a notification or quick setting opens ScreenAsk directly. */
class OverlayActionActivity : AppCompatActivity() {
    private var controlsCard: View? = null
    private var statusText: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)
        overridePendingTransition(0, 0)
        showFallbackControls()
    }

    override fun onResume() {
        super.onResume()
        if (OverlayService.isRunning()) OverlayService.revealOverlay(applicationContext)
        refreshStatus()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun showFallbackControls() {
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { controlsCard?.visibility = View.VISIBLE }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt())
            background = ScreenAskUi.background(this@OverlayActionActivity, ScreenAskUi.Surface, 8, ScreenAskUi.Border)
            elevation = 16 * dp
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                val margin = (20 * dp).toInt()
                leftMargin = margin
                rightMargin = margin
                bottomMargin = (32 * dp).toInt()
            }
            setOnClickListener { }
        }
        controlsCard = card
        card.addView(TextView(this).apply {
            text = "屏幕操作"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
        })
        card.addView(TextView(this).apply {
            text = "可直接提问、翻译，或重新显示悬浮入口。"
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        })
        statusText = TextView(this).apply {
            textSize = 13f
            setTextColor(ScreenAskUi.Subtle)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }
        card.addView(requireNotNull(statusText))
        card.addView(createButton("提问", true) { runOperation(AssistOperation.ASK) })
        card.addView(createButton("翻译", false) { runOperation(AssistOperation.TRANSLATE) })
        card.addView(createButton("开启清晰截图", false) {
            startActivity(AccessibilitySetupActivity.createOnboardingIntent(this))
        })
        card.addView(createButton("显示悬浮 Logo", false) {
            OverlayService.revealOverlay(applicationContext)
            statusText?.text = "悬浮入口已显示。"
            controlsCard?.visibility = View.GONE
        })
        card.addView(createButton("打开操作页", false) {
            startActivity(OverlayComposerActivity.createIntent(this))
        })
        card.addView(createButton("关闭入口", false) { finishActivity() })
        root.addView(card)
        setContentView(root)
        refreshStatus()
    }

    private fun createButton(label: String, primary: Boolean, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.button(
            this,
            label,
            if (primary) ScreenAskUi.ButtonStyle.Primary else ScreenAskUi.ButtonStyle.Secondary,
            onClick
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }
    }

    private fun runOperation(operation: AssistOperation) {
        if (!ScreenCaptureGateway.isAccessibilityCaptureReady(this)) {
            statusText?.text = "请先在系统无障碍页面中开启“屏问”。"
            startActivity(AccessibilitySetupActivity.createOperationIntent(this, operation, ""))
            return
        }
        statusText?.text = "正在读取当前屏幕..."
        controlsCard?.visibility = View.GONE
        OverlayService.runOperation(applicationContext, operation)
    }

    private fun refreshStatus() {
        statusText?.text = if (ScreenCaptureGateway.isAccessibilityCaptureReady(this)) {
            "清晰截图服务已开启，可直接执行操作。"
        } else {
            "尚未开启清晰截图。第一次在系统无障碍页面开启“屏问”即可。"
        }
    }

    private fun finishActivity() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) finishAndRemoveTask() else finish()
    }

    companion object {
        private const val ACTION_OPEN_CONTROLS = "com.screenask.assistant.overlay.action.OPEN_CONTROLS"

        fun createIntent(
            context: Context,
            operation: AssistOperation? = null,
            userPrompt: String? = null,
            requestCaptureAfterGrant: Boolean = false
        ): Intent = Intent(context, OverlayActionActivity::class.java).apply {
            operation?.let { putExtra("extra_operation", it.name) }
            userPrompt?.takeIf { it.isNotBlank() }?.let { putExtra("extra_user_prompt", it) }
            putExtra("extra_request_capture_after_grant", requestCaptureAfterGrant)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun createFallbackIntent(context: Context): Intent =
            Intent(context, OverlayActionActivity::class.java).apply {
                action = ACTION_OPEN_CONTROLS
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}
