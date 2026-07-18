package com.screenask.assistant

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.capture.CaptureAvailability
import com.screenask.assistant.capture.CaptureResultBus
import com.screenask.assistant.capture.ScreenCaptureService
import com.screenask.assistant.capture.ScreenAskAccessibilityService
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.data.LastOcrStore
import com.screenask.assistant.network.AssistRequest
import com.screenask.assistant.network.ScreenAskApiClient
import com.screenask.assistant.ocr.MlKitOcrEngine
import com.screenask.assistant.overlay.OverlayService
import com.screenask.assistant.result.ResultActivity
import com.screenask.assistant.settings.SettingsActivity
import com.screenask.assistant.ui.ScreenAskUi
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val ocrEngine = MlKitOcrEngine()

    private lateinit var preferences: AppPreferences
    private lateinit var apiClient: ScreenAskApiClient
    private lateinit var mediaProjectionManager: MediaProjectionManager

    private lateinit var modelRow: StatusRow
    private lateinit var captureRow: StatusRow
    private lateinit var overlayRow: StatusRow
    private lateinit var primaryAction: Button
    private lateinit var noticeText: TextView

    private var pendingOperation: AssistOperation? = null
    private var pendingPrompt = ""
    private var lastNotice = ""

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) updateNotice("通知权限未开启，悬浮窗仍可使用，但系统可能更容易停止后台服务。")
        }

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) {
                updateNotice("调试截图权限被取消。")
                pendingOperation = null
                return@registerForActivityResult
            }
            CaptureResultBus.listener = ::handleDebugCapture
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_CAPTURE
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            runCatching { ContextCompat.startForegroundService(this, serviceIntent) }
                .onSuccess { updateNotice("正在执行调试截图...") }
                .onFailure { error ->
                    pendingOperation = null
                    updateNotice("无法启动调试截图：${error.message}")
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

        apiClient = ScreenAskApiClient(preferences)
        mediaProjectionManager = getSystemService(MediaProjectionManager::class.java)
        buildHome()
    }

    override fun onResume() {
        super.onResume()
        if (::modelRow.isInitialized) renderHome()
    }

    override fun onDestroy() {
        CaptureResultBus.listener = null
        executor.shutdown()
        super.onDestroy()
    }

    private fun buildHome() {
        val dp = resources.displayMetrics.density
        val content = ScreenAskUi.pageContainer(this, 20).apply {
            setPadding((20 * dp).toInt(), (24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
        }

        content.addView(ScreenAskUi.title(this, "屏问", 30f))
        content.addView(ScreenAskUi.body(this, "在当前页面提问、翻译或总结。", 15f).apply {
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
        captureRow = createStatusRow("无障碍截图")
        overlayRow = createStatusRow("悬浮窗")
        content.addView(modelRow.container)
        content.addView(ScreenAskUi.divider(this).apply { layoutParams = dividerParams() })
        content.addView(captureRow.container)
        content.addView(ScreenAskUi.divider(this).apply { layoutParams = dividerParams() })
        content.addView(overlayRow.container)

        primaryAction = ScreenAskUi.button(this, "显示悬浮窗", ScreenAskUi.ButtonStyle.Primary) {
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
            ).apply { topMargin = (16 * dp).toInt() }
        }
        content.addView(noticeText)

        if (isDebuggable()) {
            content.addView(ScreenAskUi.button(this, "开发者工具", ScreenAskUi.ButtonStyle.Quiet) {
                showDebugTools()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (20 * dp).toInt() }
            })
        }

        setContentView(ScrollView(this).apply {
            setBackgroundColor(ScreenAskUi.Page)
            isFillViewport = true
            addView(content)
        })
        renderHome()
    }

    private fun dividerParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        ScreenAskUi.dp(this, 1)
    )

    private fun createStatusRow(title: String): StatusRow {
        val dp = resources.displayMetrics.density
        val detail = ScreenAskUi.body(this, "", 13f)
        val chip = ScreenAskUi.chip(this, "检查中")
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = title
                    textSize = 16f
                    setTextColor(ScreenAskUi.Ink)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(chip)
            })
            addView(detail.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (5 * dp).toInt() }
            })
        }
        val action = ScreenAskUi.button(this, "设置", ScreenAskUi.ButtonStyle.Quiet) { }.apply {
            minHeight = (40 * dp).toInt()
            minimumHeight = (40 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (10 * dp).toInt() }
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (16 * dp).toInt(), 0, (16 * dp).toInt())
            addView(left)
            addView(action)
        }
        return StatusRow(container, detail, chip, action)
    }

    private fun renderHome() {
        val modelReady = preferences.isProviderConfigured()
        updateRow(
            row = modelRow,
            detail = if (modelReady) {
                "${preferences.getProviderModel().ifBlank { "已保存模型" }} 已连接到本机配置"
            } else {
                "还没有保存模型服务、API Key 与模型名称"
            },
            chipText = if (modelReady) "已配置" else "待设置",
            tone = if (modelReady) ScreenAskUi.Tone.Success else ScreenAskUi.Tone.Warning,
            actionLabel = if (modelReady) "编辑" else "设置"
        ) { startActivity(Intent(this, SettingsActivity::class.java)) }

        when (ScreenAskAccessibilityService.availability(this)) {
            CaptureAvailability.CONNECTED -> updateRow(
                captureRow,
                "已连接。退出屏问后无需重新开启。",
                "已启用",
                ScreenAskUi.Tone.Success,
                "查看"
            ) { openAccessibilitySettings() }

            CaptureAvailability.ENABLED_CONNECTING -> updateRow(
                captureRow,
                "已在系统中开启，屏问正在自动连接。",
                "连接中",
                ScreenAskUi.Tone.Working,
                "刷新"
            ) { renderHome() }

            CaptureAvailability.DISABLED -> updateRow(
                captureRow,
                "首次使用需要在系统设置中开启一次。",
                "待开启",
                ScreenAskUi.Tone.Warning,
                "开启"
            ) { openAccessibilitySettings() }
        }

        val overlayGranted = Settings.canDrawOverlays(this)
        val overlayRunning = OverlayService.isRunning()
        updateRow(
            row = overlayRow,
            detail = when {
                overlayRunning -> "入口已显示在其他 App 上。"
                overlayGranted -> "权限已允许，可以随时显示入口。"
                else -> "需要允许屏问显示在其他 App 上。"
            },
            chipText = when {
                overlayRunning -> "已显示"
                overlayGranted -> "已允许"
                else -> "待允许"
            },
            tone = if (overlayGranted) ScreenAskUi.Tone.Success else ScreenAskUi.Tone.Warning,
            actionLabel = if (overlayGranted) "${if (overlayRunning) "关闭" else "显示"}" else "允许"
        ) {
            if (overlayGranted) toggleOverlay() else openOverlaySettings()
        }

        primaryAction.text = when {
            !overlayGranted -> "允许悬浮窗"
            overlayRunning -> "关闭悬浮窗"
            else -> "显示悬浮窗"
        }
        if (lastNotice.isBlank()) {
            updateNotice(
                if (modelReady && overlayGranted) "准备就绪。打开任意页面后点悬浮球即可开始。" else "完成上方准备后，就能在任意页面使用屏问。"
            )
        }
    }

    private fun updateRow(
        row: StatusRow,
        detail: String,
        chipText: String,
        tone: ScreenAskUi.Tone,
        actionLabel: String,
        action: () -> Unit
    ) {
        row.detail.text = detail
        row.chip.text = chipText
        ScreenAskUi.applyTone(row.chip, tone)
        row.action.text = actionLabel
        row.action.setOnClickListener { action() }
    }

    private fun toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            updateNotice("请先允许悬浮窗权限。")
            openOverlaySettings()
            return
        }
        if (OverlayService.isRunning()) {
            OverlayService.stop(this)
            updateNotice("悬浮窗已关闭。")
        } else {
            requestNotificationPermissionForOverlay()
            runCatching { OverlayService.start(this) }
                .onSuccess {
                    updateNotice(
                        when (ScreenAskAccessibilityService.availability(this)) {
                            CaptureAvailability.CONNECTED -> "悬浮窗已显示，可以开始提问。"
                            CaptureAvailability.ENABLED_CONNECTING -> "悬浮窗已显示，无障碍服务正在自动连接。"
                            CaptureAvailability.DISABLED -> "悬浮窗已显示。首次使用还需要开启无障碍截图。"
                        }
                    )
                }
                .onFailure { updateNotice("无法显示悬浮窗：${it.message}") }
        }
        renderHome()
    }

    private fun requestNotificationPermissionForOverlay() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun updateNotice(value: String) {
        lastNotice = value
        if (::noticeText.isInitialized) {
            noticeText.text = value
            noticeText.visibility = View.VISIBLE
        }
    }

    private fun openOverlaySettings() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun isDebuggable(): Boolean =
        applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun showDebugTools() {
        AlertDialog.Builder(this)
            .setTitle("开发者工具")
            .setItems(arrayOf("截取并查看 OCR", "总结当前屏幕", "解答屏幕题目")) { _, which ->
                when (which) {
                    0 -> launchDebugCapture(null, "")
                    1 -> launchDebugCapture(AssistOperation.SUMMARIZE, "请总结当前屏幕里的重点信息。")
                    else -> launchDebugCapture(AssistOperation.QUIZ_ANALYZE, "请分析屏幕上的题目，并给出详细解答。")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun launchDebugCapture(operation: AssistOperation?, prompt: String) {
        pendingOperation = operation
        pendingPrompt = prompt
        captureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
    }

    private fun handleDebugCapture(result: Result<Bitmap>) {
        runOnUiThread {
            result.onFailure { updateNotice("调试截图失败：${it.message}") }
            result.onSuccess { bitmap ->
                ocrEngine.recognize(bitmap) { ocrResult ->
                    bitmap.recycle()
                    runOnUiThread {
                        ocrResult.onFailure { updateNotice("调试 OCR 失败：${it.message}") }
                        ocrResult.onSuccess { recognized ->
                            LastOcrStore.result = recognized
                            pendingOperation?.let { operation ->
                                pendingOperation = null
                                submitDebugAssist(operation, pendingPrompt)
                            } ?: startActivity(
                                ResultActivity.createIntent(this, "OCR 结果", "调试截图文字", recognized.rawText)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun submitDebugAssist(operation: AssistOperation, prompt: String) {
        val ocr = LastOcrStore.result ?: run {
            updateNotice("没有可用的 OCR 结果。")
            return
        }
        executor.execute {
            runCatching {
                apiClient.assist(
                    AssistRequest(
                        operation = operation,
                        rawText = ocr.rawText,
                        scene = ocr.scene,
                        userPrompt = prompt,
                        translationTarget = preferences.getTranslationTargetLanguage()
                    )
                )
            }.onSuccess { result ->
                runOnUiThread {
                    startActivity(ResultActivity.createIntent(this, result.title, result.summary, result.content))
                }
            }.onFailure { error -> runOnUiThread { updateNotice("调试请求失败：${error.message}") } }
        }
    }

    private data class StatusRow(
        val container: LinearLayout,
        val detail: TextView,
        val chip: TextView,
        val action: Button
    )
}
