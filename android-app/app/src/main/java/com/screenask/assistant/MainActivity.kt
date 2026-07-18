package com.screenask.assistant

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.screenask.assistant.ai.AssistOperation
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

    private lateinit var preferences: AppPreferences
    private lateinit var apiClient: ScreenAskApiClient
    private lateinit var mediaProjectionManager: MediaProjectionManager

    private val ocrEngine = MlKitOcrEngine()

    private lateinit var statusText: TextView
    private lateinit var configText: TextView
    private lateinit var ocrPreviewText: TextView
    private lateinit var onboardingCard: LinearLayout
    private lateinit var onboardingSummaryText: TextView
    private lateinit var onboardingChecklistText: TextView

    private var pendingOperation: AssistOperation? = null
    private var pendingPrompt: String = ""
    private var configConfigured = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                updateStatus("通知权限未开启，前台服务可能不够稳定。")
            }
        }

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) {
                updateStatus("截图权限被拒绝。")
                pendingOperation = null
                updateOnboardingCard()
                return@registerForActivityResult
            }

            CaptureResultBus.listener = { captureResult ->
                handleCapturedBitmap(captureResult)
            }

            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_CAPTURE
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }

            try {
                ContextCompat.startForegroundService(this, serviceIntent)
                updateStatus("正在截取当前屏幕...")
            } catch (error: Exception) {
                updateStatus("无法启动截图：${error.message}")
                pendingOperation = null
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        preferences = AppPreferences(this)
        apiClient = ScreenAskApiClient(preferences)
        mediaProjectionManager = getSystemService(MediaProjectionManager::class.java)
        ensureNotificationPermissionIfNeeded()

        val dp = resources.displayMetrics.density

        val title = TextView(this).apply {
            text = "屏问"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * dp).toInt() }
        }

        val description = TextView(this).apply {
            text = "你的屏幕 AI 助手。当前版本直接从手机连接模型服务，不再依赖单独的后端服务器。"
            textSize = 15f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (24 * dp).toInt() }
        }

        val onboarding = createOnboardingCard()

        val sectionTitle1 = createSectionTitle("悬浮窗控制")
        val btnOverlaySettings = createButton("悬浮窗权限设置", false) {
            startActivity(createOverlaySettingsIntent())
        }
        val btnAccessibilitySettings = createButton("无障碍截图服务设置", false) {
            startActivity(createAccessibilitySettingsIntent())
        }
        val btnStartOverlay = createButton("开启悬浮窗", true) {
            if (!Settings.canDrawOverlays(this)) {
                updateStatus("请先授予悬浮窗权限。")
                startActivity(createOverlaySettingsIntent())
                return@createButton
            }
            try {
                OverlayService.start(this)
                updateStatus(
                    if (ScreenAskAccessibilityService.isReady(this)) {
                        "悬浮窗已开启，可以开始使用。"
                    } else {
                        "悬浮窗已开启。请继续开启无障碍截图服务。"
                    }
                )
            } catch (error: Exception) {
                updateStatus("无法开启悬浮窗：${error.message}")
            }
            updateOnboardingCard()
        }
        val btnStopOverlay = createButton("关闭悬浮窗", false) {
            OverlayService.stop(this)
            updateStatus("悬浮窗已关闭。")
            updateOnboardingCard()
        }

        val sectionTitle2 = createSectionTitle("快速功能")
        val btnCapture = createButton("截取当前屏幕", false) {
            launchDebugCapture(null, "")
        }
        val btnSummarize = createButton("总结当前屏幕", true) {
            launchDebugCapture(AssistOperation.SUMMARIZE, "请总结当前屏幕里的重点信息。")
        }
        val btnQuiz = createButton("解答屏幕题目", true) {
            launchDebugCapture(AssistOperation.QUIZ_ANALYZE, "请分析屏幕上的题目，并给出详细解答。")
        }
        val isDebuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!isDebuggable) {
            sectionTitle2.visibility = View.GONE
            btnCapture.visibility = View.GONE
            btnSummarize.visibility = View.GONE
            btnQuiz.visibility = View.GONE
        }

        val sectionTitle3 = createSectionTitle("模型设置")
        val btnAiSettings = createButton("配置模型直连", false) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        statusText = TextView(this).apply {
            text = "状态：待命"
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (16 * dp).toInt() }
        }

        configText = TextView(this).apply {
            text = "模型配置：未检测"
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
        }

        ocrPreviewText = TextView(this).apply {
            text = "最近一次 OCR 识别结果会显示在这里。"
            textSize = 13f
            setTextColor(ScreenAskUi.Subtle)
            movementMethod = ScrollingMovementMethod()
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            background = ScreenAskUi.background(this@MainActivity, ScreenAskUi.Surface, 12, ScreenAskUi.Border)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (120 * dp).toInt()
            ).apply { topMargin = (16 * dp).toInt() }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ScreenAskUi.Page)
            val padding = (24 * dp).toInt()
            setPadding(padding, padding, padding, padding)

            addView(title)
            addView(description)
            addView(onboarding)

            addView(sectionTitle1)
            addView(btnStartOverlay)
            addView(btnStopOverlay)
            addView(btnOverlaySettings)
            addView(btnAccessibilitySettings)

            addView(sectionTitle2)
            addView(btnSummarize)
            addView(btnQuiz)
            addView(btnCapture)

            addView(sectionTitle3)
            addView(btnAiSettings)

            addView(statusText)
            addView(configText)
            addView(ocrPreviewText)
        }

        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(ScreenAskUi.Page)
                addView(content)
            }
        )

        updateOnboardingCard()
    }

    private fun createSectionTitle(text: String): TextView {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.sectionTitle(this, text).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (16 * dp).toInt()
                bottomMargin = (12 * dp).toInt()
            }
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

    private fun createOnboardingCard(): LinearLayout {
        val dp = resources.displayMetrics.density

        val title = TextView(this).apply {
            text = "状态总览"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Ink)
        }

        onboardingSummaryText = TextView(this).apply {
            textSize = 14f
            setTextColor(ScreenAskUi.Muted)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        }

        onboardingChecklistText = TextView(this).apply {
            textSize = 13f
            setTextColor(ScreenAskUi.Ink)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }

        val tip = TextView(this).apply {
            text = "提示：现在是手机直连模型模式。模型域名必须能被当前手机或模拟器网络直接访问。"
            textSize = 12f
            setTextColor(ScreenAskUi.Subtle)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }

        val btnOverlay = createButton("去开启悬浮窗", true) {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(createOverlaySettingsIntent())
            } else {
                try {
                    OverlayService.start(this)
                    updateStatus("悬浮窗已开启。")
                } catch (error: Exception) {
                    updateStatus("无法开启悬浮窗：${error.message}")
                }
            }
        }

        val btnModel = createButton("去模型设置", false) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        val btnAccessibility = createButton("去开启无障碍截图服务", false) {
            startActivity(createAccessibilitySettingsIntent())
        }

        val btnDismiss = createButton("隐藏引导", false) {
            preferences.setOnboardingDismissed(true)
            updateOnboardingCard()
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            background = ScreenAskUi.background(this@MainActivity, ScreenAskUi.Surface, 16, ScreenAskUi.Border)
            elevation = (1 * dp)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (24 * dp).toInt() }
            addView(title)
            addView(onboardingSummaryText)
            addView(onboardingChecklistText)
            addView(tip)
            addView(btnOverlay)
            addView(btnAccessibility)
            addView(btnModel)
            addView(btnDismiss)
        }.also { onboardingCard = it }
    }

    override fun onResume() {
        super.onResume()
        updateOnboardingCard()
        refreshConfigStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        CaptureResultBus.listener = null
        executor.shutdown()
    }

    private fun refreshConfigStatus() {
        executor.execute {
            try {
                val status = apiClient.getConfigStatus()
                runOnUiThread {
                    configConfigured = status.configured
                    configText.text = if (status.configured) {
                        "模型配置：${status.model.orEmpty()}"
                    } else {
                        "模型配置：未设置"
                    }
                    updateOnboardingCard()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    configConfigured = false
                    configText.text = "模型配置错误：${error.message}"
                    updateOnboardingCard()
                }
            }
        }
    }

    private fun launchDebugCapture(operation: AssistOperation?, prompt: String) {
        val targetPackageName = ScreenAskAccessibilityService.active()
            ?.findBestTargetPackageName(applicationContext.packageName)
        if (preferences.isPackageBlocked(targetPackageName)) {
            updateStatus("已阻止从敏感应用读取屏幕内容：$targetPackageName")
            return
        }
        pendingOperation = operation
        pendingPrompt = prompt
        captureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
    }

    private fun handleCapturedBitmap(result: Result<Bitmap>) {
        runOnUiThread {
            result.onFailure { error ->
                updateStatus("截图失败：${error.message}")
            }

            result.onSuccess { bitmap ->
                updateStatus("正在识别屏幕文字...")
                ocrEngine.recognize(bitmap) { ocrResult ->
                    runOnUiThread {
                        ocrResult.onFailure { error ->
                            updateStatus("文字识别失败：${error.message}")
                        }
                        ocrResult.onSuccess { recognized ->
                            LastOcrStore.result = recognized
                            ocrPreviewText.text = recognized.rawText
                            updateStatus("文字识别完成。")

                            pendingOperation?.let { operation ->
                                submitAssist(operation, pendingPrompt)
                                pendingOperation = null
                            }
                        }
                    }
                }
            }
        }
    }

    private fun submitAssist(operation: AssistOperation, prompt: String) {
        val lastOcr = LastOcrStore.result
        val rawText = lastOcr?.rawText.orEmpty()
        if (rawText.isBlank()) {
            updateStatus("暂无可用的 OCR 结果，请先截图。")
            return
        }

        updateStatus("正在请求模型回答...")
        Toast.makeText(this, "正在分析，请稍候...", Toast.LENGTH_SHORT).show()

        executor.execute {
            try {
                val result = apiClient.assist(
                    AssistRequest(
                        operation = operation,
                        rawText = rawText,
                        scene = lastOcr?.scene ?: "unknown",
                        userPrompt = prompt,
                        translationTarget = preferences.getTranslationTargetLanguage()
                    )
                )

                runOnUiThread {
                    updateStatus("模型回答已返回。")
                    startActivity(
                        ResultActivity.createIntent(
                            this,
                            result.title,
                            result.summary,
                            buildString {
                                appendLine(result.content)
                                if (result.bullets.isNotEmpty()) {
                                    appendLine()
                                    appendLine("关键点")
                                    result.bullets.forEach { bullet ->
                                        appendLine("- $bullet")
                                    }
                                }
                            }
                        )
                    )
                }
            } catch (error: Exception) {
                runOnUiThread {
                    updateStatus("请求失败：${error.message}")
                }
            }
        }
    }

    private fun updateOnboardingCard() {
        if (!::onboardingCard.isInitialized) {
            return
        }

        if (preferences.isOnboardingDismissed()) {
            onboardingCard.visibility = View.GONE
            return
        }

        onboardingCard.visibility = View.VISIBLE

        val overlayGranted = Settings.canDrawOverlays(this)
        val accessibilityReady = ScreenAskAccessibilityService.isReady(this)
        val allReady = overlayGranted && accessibilityReady && configConfigured

        onboardingSummaryText.text = when {
            allReady -> "基础准备已经完成，可以直接开启悬浮窗开始使用。"
            else -> "建议先完成下面 3 步，Ask 和翻译会更快、更清晰。"
        }

        onboardingChecklistText.text = buildString {
            appendLine("${if (overlayGranted) "✓" else "○"} 第 1 步：授予悬浮窗权限")
            appendLine("${if (accessibilityReady) "✓" else "○"} 第 2 步：开启无障碍截图服务")
            append("${if (configConfigured) "✓" else "○"} 第 3 步：保存模型直连配置")
        }
    }

    private fun updateStatus(value: String) {
        statusText.text = "状态：$value"
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun createOverlaySettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
    }

    private fun createAccessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }
}
