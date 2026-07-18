package com.screenask.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.screenask.assistant.capture.CapturePermissionActivity
import com.screenask.assistant.capture.ScreenCaptureGateway
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.overlay.OverlayService
import com.screenask.assistant.settings.SettingsActivity
import com.screenask.assistant.ui.ScreenAskUi

class MainActivity : AppCompatActivity() {
    private lateinit var preferences: AppPreferences
    private lateinit var modelRow: StatusRow
    private lateinit var captureRow: StatusRow
    private lateinit var overlayRow: StatusRow
    private lateinit var primaryAction: Button
    private lateinit var noticeText: TextView
    private var startAfterNotificationPermission = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                updateNotice("通知权限未开启。屏幕捕获仍可使用，但系统可能更容易停止后台会话。")
            }
            if (startAfterNotificationPermission) {
                startAfterNotificationPermission = false
                beginOverlayStart()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)
        preferences = AppPreferences(this)
        if (preferences.shouldShowOnboarding()) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        buildHome()
    }

    override fun onResume() {
        super.onResume()
        if (::primaryAction.isInitialized) renderHome()
    }

    private fun buildHome() {
        val dp = resources.displayMetrics.density
        val content = ScreenAskUi.pageContainer(this, 20).apply {
            setPadding((20 * dp).toInt(), (28 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
        }
        content.addView(ScreenAskUi.title(this, "屏问", 30f))
        content.addView(ScreenAskUi.body(this, "在任何页面快速提问、翻译或总结。", 15f).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt(); bottomMargin = (28 * dp).toInt() }
        })

        content.addView(ScreenAskUi.sectionTitle(this, "准备情况").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * dp).toInt() }
        })
        modelRow = createStatusRow("模型连接")
        captureRow = createStatusRow("屏幕捕获")
        overlayRow = createStatusRow("悬浮入口")
        content.addView(modelRow.container)
        content.addView(ScreenAskUi.divider(this).apply { layoutParams = dividerParams() })
        content.addView(captureRow.container)
        content.addView(ScreenAskUi.divider(this).apply { layoutParams = dividerParams() })
        content.addView(overlayRow.container)

        primaryAction = ScreenAskUi.button(this, "显示悬浮入口", ScreenAskUi.ButtonStyle.Primary) {
            toggleOverlay()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (28 * dp).toInt() }
        }
        content.addView(primaryAction)
        content.addView(ScreenAskUi.button(this, "模型与高级设置", ScreenAskUi.ButtonStyle.Quiet) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        })

        noticeText = ScreenAskUi.body(this, "", 13f).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt() }
        }
        content.addView(noticeText)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(ScreenAskUi.Page)
            isFillViewport = true
            addView(content)
        })
        renderHome()
    }

    private fun renderHome() {
        val modelConfigured = preferences.isProviderConfigured()
        updateRow(
            row = modelRow,
            detail = if (modelConfigured) "模型配置已保存，可以直接使用。" else "还没有可用模型配置。",
            chipText = if (modelConfigured) "已配置" else "待配置",
            tone = if (modelConfigured) ScreenAskUi.Tone.Success else ScreenAskUi.Tone.Warning,
            actionText = if (modelConfigured) "设置" else "配置"
        ) { startActivity(Intent(this, SettingsActivity::class.java)) }

        val captureActive = ScreenCaptureGateway.isCaptureSessionActive()
        updateRow(
            row = captureRow,
            detail = if (captureActive) {
                "当前屏幕捕获会话已开启，连续操作不需要重复授权。"
            } else {
                "首次启动悬浮入口时，系统会请求一次屏幕捕获授权。"
            },
            chipText = if (captureActive) "已开启" else "未开启",
            tone = if (captureActive) ScreenAskUi.Tone.Success else ScreenAskUi.Tone.Neutral,
            actionText = if (captureActive) "说明" else "开启"
        ) {
            if (captureActive) {
                updateNotice("会话会在悬浮入口关闭、设备锁屏或系统停止投屏后结束。")
            } else if (modelConfigured && Settings.canDrawOverlays(this)) {
                startActivity(CapturePermissionActivity.createOnboardingIntent(this))
            } else {
                updateNotice("请先完成模型配置并允许悬浮窗。")
            }
        }

        val overlayRunning = OverlayService.isRunning()
        updateRow(
            row = overlayRow,
            detail = if (overlayRunning) "Logo 入口正在显示，单击打开操作面板，拖动可移动位置。" else "允许后可在其他 App 上显示轻量入口。",
            chipText = if (overlayRunning) "运行中" else "未显示",
            tone = if (overlayRunning) ScreenAskUi.Tone.Success else ScreenAskUi.Tone.Neutral,
            actionText = if (Settings.canDrawOverlays(this)) "管理" else "授权"
        ) {
            if (Settings.canDrawOverlays(this)) toggleOverlay() else openOverlaySettings()
        }

        primaryAction.text = if (overlayRunning) "关闭悬浮入口" else "显示悬浮入口"
        if (!::noticeText.isInitialized || noticeText.text.isNullOrBlank()) {
            noticeText.visibility = View.GONE
        }
    }

    private fun toggleOverlay() {
        if (OverlayService.isRunning()) {
            OverlayService.stop(this)
            updateNotice("悬浮入口和屏幕捕获会话已关闭。")
            renderHome()
            return
        }
        if (!preferences.isProviderConfigured()) {
            updateNotice("请先完成模型配置。")
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            updateNotice("需要先允许悬浮窗。")
            openOverlaySettings()
            return
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            startAfterNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        beginOverlayStart()
    }

    private fun beginOverlayStart() {
        if (ScreenCaptureGateway.isCaptureSessionActive()) {
            OverlayService.start(this)
            updateNotice("悬浮入口已显示。")
        } else {
            updateNotice("请在系统弹窗中允许屏幕捕获。")
            startActivity(CapturePermissionActivity.createStartOverlayIntent(this))
        }
    }

    private fun openOverlaySettings() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun createStatusRow(title: String): StatusRow {
        val dp = resources.displayMetrics.density
        val detail = ScreenAskUi.body(this, "", 13f)
        val chip = ScreenAskUi.chip(this, "检查中")
        val action = ScreenAskUi.button(this, "", ScreenAskUi.ButtonStyle.Quiet) {}
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 15f
                setTextColor(ScreenAskUi.Ink)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(chip)
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(top)
            addView(detail.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * dp).toInt() }
            })
        }
        val container = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
            addView(left)
            addView(action.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * dp).toInt() }
            })
        }
        return StatusRow(container, detail, chip, action)
    }

    private fun updateRow(
        row: StatusRow,
        detail: String,
        chipText: String,
        tone: ScreenAskUi.Tone,
        actionText: String,
        onClick: () -> Unit
    ) {
        row.detail.text = detail
        row.chip.text = chipText
        ScreenAskUi.applyTone(row.chip, tone)
        row.action.text = actionText
        row.action.setOnClickListener { onClick() }
    }

    private fun updateNotice(message: String) {
        if (!::noticeText.isInitialized) return
        noticeText.text = message
        noticeText.visibility = View.VISIBLE
    }

    private fun dividerParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        ScreenAskUi.dp(this, 1)
    )

    private data class StatusRow(
        val container: View,
        val detail: TextView,
        val chip: TextView,
        val action: Button
    )
}
