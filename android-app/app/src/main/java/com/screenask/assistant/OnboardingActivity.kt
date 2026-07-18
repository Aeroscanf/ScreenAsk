package com.screenask.assistant

import android.content.Intent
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
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.capture.ScreenAskAccessibilityService
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.settings.SettingsActivity
import com.screenask.assistant.ui.ScreenAskUi

class OnboardingActivity : AppCompatActivity() {
    private lateinit var preferences: AppPreferences
    private lateinit var stepText: TextView
    private lateinit var titleText: TextView
    private lateinit var descriptionText: TextView
    private lateinit var detailText: TextView
    private lateinit var primaryButton: Button
    private lateinit var progressContainer: LinearLayout

    private var currentStep = STEP_MODEL
    private var settingsLaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)
        preferences = AppPreferences(this)
        currentStep = firstIncompleteStep()
        if (currentStep == STEP_DONE) {
            preferences.completeOnboarding()
            openHome()
            return
        }
        buildPage()
    }

    override fun onResume() {
        super.onResume()
        if (!::primaryButton.isInitialized || !settingsLaunched) return
        settingsLaunched = false
        advanceCompletedSteps()
        if (currentStep == STEP_DONE) {
            preferences.completeOnboarding()
            openHome()
        } else {
            renderStep()
        }
    }

    private fun buildPage() {
        val dp = resources.displayMetrics.density
        val content = ScreenAskUi.pageContainer(this, 24).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (36 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
        }
        stepText = ScreenAskUi.sectionTitle(this, "首次设置").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * dp).toInt() }
        }
        progressContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (36 * dp).toInt() }
        }
        titleText = ScreenAskUi.title(this, "", 28f)
        descriptionText = ScreenAskUi.body(this, "", 16f).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * dp).toInt() }
        }
        detailText = ScreenAskUi.body(this, "", 13f).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (22 * dp).toInt(); bottomMargin = (28 * dp).toInt() }
        }
        primaryButton = ScreenAskUi.button(this, "", ScreenAskUi.ButtonStyle.Primary) {
            handlePrimaryAction()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val skipButton = ScreenAskUi.button(this, "稍后设置", ScreenAskUi.ButtonStyle.Quiet) {
            preferences.skipOnboarding()
            openHome()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        }
        content.addView(stepText)
        content.addView(progressContainer)
        content.addView(titleText)
        content.addView(descriptionText)
        content.addView(detailText)
        content.addView(primaryButton)
        content.addView(skipButton)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(ScreenAskUi.Page)
            isFillViewport = true
            addView(content)
        })
        renderStep()
    }

    private fun renderStep() {
        val complete = isStepComplete(currentStep)
        stepText.text = "首次设置  ${currentStep + 1} / 3"
        renderProgress()
        when (currentStep) {
            STEP_MODEL -> {
                titleText.text = "连接模型"
                descriptionText.text = "屏问会直接连接你填写的模型服务，不经过额外服务器。"
                detailText.text = if (complete) {
                    "模型配置已保存。继续设置悬浮窗。"
                } else {
                    "填写 base URL、API Key 与模型名称。模型名称始终由你手动输入。"
                }
                primaryButton.text = if (complete) "继续" else "配置模型"
            }

            STEP_OVERLAY -> {
                titleText.text = "允许悬浮窗"
                descriptionText.text = "让屏问能在其他 App 上显示一个轻量入口与结果面板。"
                detailText.text = if (complete) {
                    "悬浮窗权限已允许。继续设置截图能力。"
                } else {
                    "系统设置中允许后，回到这里会自动继续。"
                }
                primaryButton.text = if (complete) "继续" else "打开系统设置"
            }

            STEP_ACCESSIBILITY -> {
                titleText.text = "开启无障碍截图"
                descriptionText.text = "这是屏问快速、清晰读取当前页面的主能力。"
                detailText.text = buildString {
                    append("只需开启一次。退出屏问后系统会保留这个选择，屏问会自动等待服务回连。")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        append("若从文件安装的 APK 被系统限制，请先到应用详情的更多设置中允许受限设置。")
                    }
                    if (complete) append(" 已开启，可以开始使用。")
                }
                primaryButton.text = if (complete) "完成" else "打开无障碍设置"
            }
        }
    }

    private fun renderProgress() {
        progressContainer.removeAllViews()
        val dp = resources.displayMetrics.density
        repeat(3) { index ->
            progressContainer.addView(View(this).apply {
                background = ScreenAskUi.background(
                    this@OnboardingActivity,
                    if (index <= currentStep) ScreenAskUi.Primary else ScreenAskUi.Border,
                    999
                )
                layoutParams = LinearLayout.LayoutParams(0, (4 * dp).toInt(), 1f).apply {
                    if (index > 0) marginStart = (6 * dp).toInt()
                }
            })
        }
    }

    private fun handlePrimaryAction() {
        if (isStepComplete(currentStep)) {
            currentStep += 1
            if (currentStep == STEP_DONE) {
                preferences.completeOnboarding()
                openHome()
            } else {
                renderStep()
            }
            return
        }
        settingsLaunched = true
        when (currentStep) {
            STEP_MODEL -> startActivity(Intent(this, SettingsActivity::class.java))
            STEP_OVERLAY -> startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            STEP_ACCESSIBILITY -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun advanceCompletedSteps() {
        while (currentStep < STEP_DONE && isStepComplete(currentStep)) currentStep += 1
    }

    private fun firstIncompleteStep(): Int = when {
        !isStepComplete(STEP_MODEL) -> STEP_MODEL
        !isStepComplete(STEP_OVERLAY) -> STEP_OVERLAY
        !isStepComplete(STEP_ACCESSIBILITY) -> STEP_ACCESSIBILITY
        else -> STEP_DONE
    }

    private fun isStepComplete(step: Int): Boolean = when (step) {
        STEP_MODEL -> preferences.isProviderConfigured()
        STEP_OVERLAY -> Settings.canDrawOverlays(this)
        STEP_ACCESSIBILITY -> ScreenAskAccessibilityService.isEnabledInSettings(this)
        else -> true
    }

    private fun openHome() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    companion object {
        private const val STEP_MODEL = 0
        private const val STEP_OVERLAY = 1
        private const val STEP_ACCESSIBILITY = 2
        private const val STEP_DONE = 3
    }
}
