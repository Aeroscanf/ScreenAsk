package com.screenask.assistant.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.capture.CaptureAvailability
import com.screenask.assistant.capture.ScreenCaptureGateway
import com.screenask.assistant.capture.ScreenAskAccessibilityService
import com.screenask.assistant.ui.ScreenAskUi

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
        OverlayService.revealOverlay(applicationContext)
        refreshStatus()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun showFallbackControls() {
        OverlayService.revealOverlay(applicationContext)
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                if (controlsCard?.visibility != View.VISIBLE) {
                    controlsCard?.visibility = View.VISIBLE
                }
            }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt())
            background = ScreenAskUi.background(this@OverlayActionActivity, ScreenAskUi.Surface, 18, ScreenAskUi.Border)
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

        val title = TextView(this).apply {
            text = "无障碍截图入口"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
        }

        val summary = TextView(this).apply {
            text = "当悬浮球被全屏图片或系统界面挡住时，可以在这里直接提问、翻译，或重新显示悬浮球。"
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        }

        statusText = TextView(this).apply {
            textSize = 13f
            setTextColor(ScreenAskUi.Subtle)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }

        val askButton = createButton("提问", true) {
            if (!ensureAccessibilityReady()) {
                return@createButton
            }
            statusText?.text = "正在分析当前全屏图片..."
            hideControlsForOverlay()
            OverlayService.runOperation(applicationContext, AssistOperation.ASK)
        }

        val translateButton = createButton("翻译", false) {
            if (!ensureAccessibilityReady()) {
                return@createButton
            }
            statusText?.text = "正在翻译当前全屏图片..."
            hideControlsForOverlay()
            OverlayService.runOperation(applicationContext, AssistOperation.TRANSLATE)
        }

        val revealButton = createButton("显示悬浮球", false) {
            OverlayService.revealOverlay(applicationContext)
            statusText?.text = "悬浮球已重新显示；如果仍看不到，可继续使用本入口。"
            hideControlsForOverlay()
        }

        val accessibilityButton = createButton("无障碍截图设置", false) {
            openAccessibilitySettings()
        }

        val composerButton = createButton("打开操作页", false) {
            startActivity(OverlayComposerActivity.createIntent(this))
        }

        val closeButton = createButton("关闭入口", false) {
            finishActivity()
        }

        card.addView(title)
        card.addView(summary)
        card.addView(statusText)
        card.addView(askButton)
        card.addView(translateButton)
        card.addView(revealButton)
        card.addView(accessibilityButton)
        card.addView(composerButton)
        card.addView(closeButton)

        root.addView(card)
        setContentView(root)
        refreshStatus()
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
            ).apply { topMargin = (12 * dp).toInt() }
        }
    }

    private fun ensureAccessibilityReady(): Boolean {
        if (ScreenCaptureGateway.isAccessibilityCaptureReady(this)) {
            if (ScreenAskAccessibilityService.availability(this) == CaptureAvailability.ENABLED_CONNECTING) {
                statusText?.text = "无障碍服务已开启，正在自动连接..."
            }
            return true
        }
        statusText?.text = "请先在系统无障碍设置中开启“屏问”，再分析当前屏幕。"
        openAccessibilitySettings()
        return false
    }

    private fun refreshStatus() {
        statusText?.text = when (ScreenAskAccessibilityService.availability(this)) {
            CaptureAvailability.CONNECTED -> "无障碍截图服务已连接，可直接提问、翻译或显示悬浮球。"
            CaptureAvailability.ENABLED_CONNECTING -> "无障碍服务已在系统中开启，屏问正在自动连接。"
            CaptureAvailability.DISABLED -> "当前还没有开启无障碍截图服务，请先点“无障碍截图设置”。"
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun hideControlsForOverlay() {
        controlsCard?.visibility = View.GONE
    }

    private fun finishActivity() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            finishAndRemoveTask()
        } else {
            finish()
        }
    }

    companion object {
        private const val ACTION_OPEN_CONTROLS =
            "com.screenask.assistant.overlay.action.OPEN_CONTROLS"

        fun createIntent(
            context: Context,
            operation: AssistOperation? = null,
            userPrompt: String? = null,
            requestCaptureAfterGrant: Boolean = false
        ): Intent {
            return Intent(context, OverlayActionActivity::class.java).apply {
                if (operation != null) {
                    putExtra("extra_operation", operation.name)
                }
                if (!userPrompt.isNullOrBlank()) {
                    putExtra("extra_user_prompt", userPrompt)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun createFallbackIntent(context: Context): Intent {
            return Intent(context, OverlayActionActivity::class.java).apply {
                action = ACTION_OPEN_CONTROLS
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
