package com.screenask.assistant.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.overlay.OverlayService
import com.screenask.assistant.ui.ScreenAskUi

/** A short-lived bridge that returns the user to the requested ScreenAsk action after enabling access. */
class AccessibilitySetupActivity : AppCompatActivity() {
    private var settingsOpened = false
    private var leftForSettings = false
    private var completionStarted = false
    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        resumeOrReport()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)
        overridePendingTransition(0, 0)
        if (ScreenAskAccessibilityService.isEnabledOrConnecting(applicationContext)) {
            awaitServiceAndResume()
        } else if (savedInstanceState == null) {
            settingsOpened = true
            settingsLauncher.launch(AccessibilityAccessLauncher.createIntent(this))
        }
    }

    override fun onPause() {
        if (settingsOpened) leftForSettings = true
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (settingsOpened && leftForSettings) {
            // Some vendor settings screens do not deliver an activity result reliably.
            settingsOpened = false
            window.decorView.postDelayed({ resumeOrReport() }, RETURN_CHECK_DELAY_MS)
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun resumeOrReport() {
        if (completionStarted) return
        completionStarted = true
        if (ScreenAskAccessibilityService.isEnabledOrConnecting(applicationContext)) {
            awaitServiceAndResume()
        } else {
            if (intent.getStringExtra(EXTRA_RESUME_ACTION) == RESUME_RUN_OPERATION) {
                OverlayService.showError(
                    applicationContext,
                    "清晰截图服务未开启",
                    "请在系统无障碍页面中找到“屏问”，开启后返回即可。Android 13 及以上的侧载应用若被拦截，请先在应用信息中允许受限设置。"
                )
            }
            setResult(Activity.RESULT_CANCELED)
            finish()
        }
    }

    private fun awaitServiceAndResume() {
        ScreenAskAccessibilityService.awaitConnection(applicationContext) { service ->
            if (service == null) {
                if (intent.getStringExtra(EXTRA_RESUME_ACTION) == RESUME_RUN_OPERATION) {
                    OverlayService.showError(
                        applicationContext,
                        "清晰截图服务正在连接",
                        "系统正在连接无障碍服务，请稍候两秒后重试；无需重新开启。"
                    )
                }
                setResult(Activity.RESULT_CANCELED)
                finish()
                return@awaitConnection
            }
            when (intent.getStringExtra(EXTRA_RESUME_ACTION)) {
                RESUME_START_OVERLAY -> OverlayService.start(applicationContext)
                RESUME_RUN_OPERATION -> {
                    val operation = AssistOperation.entries.firstOrNull {
                        it.name == intent.getStringExtra(EXTRA_OPERATION)
                    }
                    if (operation != null) {
                        OverlayService.runOperation(
                            context = applicationContext,
                            operation = operation,
                            userPrompt = intent.getStringExtra(EXTRA_PROMPT).orEmpty()
                        )
                    }
                }
            }
            setResult(Activity.RESULT_OK)
            finish()
        }
    }

    companion object {
        private const val RETURN_CHECK_DELAY_MS = 450L
        private const val EXTRA_RESUME_ACTION = "extra_resume_action"
        private const val EXTRA_OPERATION = "extra_operation"
        private const val EXTRA_PROMPT = "extra_prompt"
        private const val RESUME_START_OVERLAY = "start_overlay"
        private const val RESUME_RUN_OPERATION = "run_operation"

        fun createStartOverlayIntent(context: Context): Intent =
            baseIntent(context).putExtra(EXTRA_RESUME_ACTION, RESUME_START_OVERLAY)

        fun createOperationIntent(
            context: Context,
            operation: AssistOperation,
            prompt: String
        ): Intent = baseIntent(context).apply {
            putExtra(EXTRA_RESUME_ACTION, RESUME_RUN_OPERATION)
            putExtra(EXTRA_OPERATION, operation.name)
            putExtra(EXTRA_PROMPT, prompt)
        }

        fun createOnboardingIntent(context: Context): Intent = baseIntent(context)

        private fun baseIntent(context: Context): Intent =
            Intent(context, AccessibilitySetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
