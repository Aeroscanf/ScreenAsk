package com.screenask.assistant.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.overlay.OverlayService
import com.screenask.assistant.ui.ScreenAskUi

/** A transparent, user-initiated bridge to Android's required MediaProjection consent dialog. */
class CapturePermissionActivity : AppCompatActivity() {
    private var sessionWaitCancel: (() -> Unit)? = null
    private var consentLaunched = false

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val resultData = result.data
            if (result.resultCode != Activity.RESULT_OK || resultData == null) {
                finishWithFailure("你取消了屏幕捕获授权。需要授权后才能读取当前页面。")
                return@registerForActivityResult
            }

            sessionWaitCancel?.invoke()
            sessionWaitCancel = CaptureSessionBus.awaitActive(SESSION_READY_TIMEOUT_MS) { state ->
                if (state == CaptureSessionState.ACTIVE) {
                    resumeRequestedAction()
                } else {
                    finishWithFailure("屏幕捕获会话没有成功启动，请重新授权后再试。")
                }
            }
            ScreenCaptureService.startPersistentSession(
                context = applicationContext,
                resultCode = result.resultCode,
                resultData = resultData,
                captureImmediately = false
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenAskUi.install(this)
        overridePendingTransition(0, 0)
        if (ScreenCaptureService.hasPersistentSession()) {
            resumeRequestedAction()
        } else if (savedInstanceState == null) {
            requestProjectionConsent()
        }
    }

    override fun onDestroy() {
        sessionWaitCancel?.invoke()
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun requestProjectionConsent() {
        if (consentLaunched) return
        consentLaunched = true
        val manager = getSystemService(MediaProjectionManager::class.java)
        val consentIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        projectionLauncher.launch(consentIntent)
    }

    private fun resumeRequestedAction() {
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

    private fun finishWithFailure(message: String) {
        if (intent.getStringExtra(EXTRA_RESUME_ACTION) == RESUME_RUN_OPERATION) {
            OverlayService.showError(applicationContext, "屏幕捕获未开启", message)
        }
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    companion object {
        private const val SESSION_READY_TIMEOUT_MS = 3_500L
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
            Intent(context, CapturePermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
