package com.screenask.assistant.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.screenask.assistant.R
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.capture.AccessibilitySetupActivity
import com.screenask.assistant.capture.CapturePreparation
import com.screenask.assistant.capture.ScreenCaptureGateway
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.network.ScreenAskApiClient
import com.screenask.assistant.ui.ScreenAskUi
import java.util.concurrent.atomic.AtomicBoolean

class OverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var preferences: AppPreferences
    private lateinit var apiClient: ScreenAskApiClient
    private val mainHandler = Handler(Looper.getMainLooper())
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelHeaderText: TextView? = null
    private var panelSubtitleText: TextView? = null
    private var actionButtonsContainer: View? = null
    private var operationCenterContainer: View? = null
    private var resultActionCenterSection: View? = null
    private var composerContainer: View? = null
    private var promptInput: EditText? = null
    private var resultContainer: View? = null
    private var resultContentText: TextView? = null
    private var copyResultButton: Button? = null
    private var enableCaptureButton: Button? = null
    private var stopButton: View? = null
    private var retryButton: Button? = null
    private var shareButton: Button? = null
    private var refreshButton: Button? = null
    private var continueButton: Button? = null
    private var panelRenderer: OverlayPanelRenderer? = null
    private var composerOperation: AssistOperation = AssistOperation.ASK
    private var composerUsesSession = false
    private var lastOperation: AssistOperation = AssistOperation.ASK
    private var lastPrompt: String = ""
    private var autoExpandWhenResultReady = false
    private var panelExpanded = false
    private var panelPositionFraction: OverlayPanelPositionFraction? = null
    private var operationCenterReturnSurface = PanelSurface.ACTIONS
    private var lastAssistUiState: AssistUiState = AssistUiState.Idle
    private var bubbleTouchable = true
    private var panelTouchable = false
    private var panelFocusable = false

    private val overlayCallbacks = object : OverlayAssistCoordinator.UiCallbacks {
        override fun onState(state: AssistUiState) {
            mainHandler.post {
                lastAssistUiState = state
                panelRenderer?.render(state)
                syncProcessingControls(state)
            }
        }
        override fun onOcrStarted() { mainHandler.post { expandPanelForProcessing() } }
        override fun onFinished() {
            mainHandler.post {
                if (lastAssistUiState is AssistUiState.Cancelled &&
                    panelView?.visibility != View.VISIBLE && bubbleView?.visibility != View.VISIBLE
                ) {
                    autoExpandWhenResultReady = false
                    setPanelExpanded(false)
                    setBubbleWindowState(visible = true, touchable = true)
                    setPanelWindowState(visible = false, touchable = false, focusable = false)
                }
            }
        }
    }

    private enum class PanelSurface {
        ACTIONS,
        COMPOSER,
        RESULT
    }

    private data class OperationCenterItem(
        val iconRes: Int,
        val label: String,
        val description: String,
        val action: () -> Unit
    )

    override fun onCreate() {
        super.onCreate()
        ScreenAskUi.install(this)
        activeInstance = this
        preferences = AppPreferences(this)
        apiClient = ScreenAskApiClient(preferences)
        panelPositionFraction = preferences.getOverlayPanelHorizontalFraction()?.let { horizontal ->
            OverlayPanelPositionFraction(
                horizontal = horizontal,
                vertical = preferences.getOverlayPanelVerticalFraction() ?: 0f
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ScreenAskUi.install(this)
        if (::windowManager.isInitialized) {
            mainHandler.post { repositionPanelForVisibility() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                START_NOT_STICKY
            }

            ACTION_START, ACTION_REVEAL_OVERLAY, ACTION_RUN_OPERATION, ACTION_RUN_TEXT_OPERATION, ACTION_RUN_IMAGE_OPERATION, ACTION_SHOW_RESULT, ACTION_SHOW_ERROR, null -> {
                if (!Settings.canDrawOverlays(this)) {
                    showToast(getString(R.string.action_open_overlay_settings))
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    startAsForeground()
                    showOverlayIfNeeded()
                    when (intent?.action) {
                        ACTION_REVEAL_OVERLAY -> {
                            revealOverlayUi()
                        }

                        ACTION_RUN_OPERATION -> {
                            revealOverlayUi()
                            parseRequestedOperation(intent)?.let { operation ->
                                val prompt = intent.getStringExtra(EXTRA_USER_PROMPT).orEmpty()
                                runOverlayOperation(operation, prompt)
                            }
                        }

                        ACTION_RUN_TEXT_OPERATION -> {
                            revealOverlayUi()
                            parseRequestedOperation(intent)?.let { operation ->
                                runSelectedTextOperation(
                                    operation = operation,
                                    prompt = intent.getStringExtra(EXTRA_USER_PROMPT).orEmpty(),
                                    selectedText = intent.getStringExtra(EXTRA_SELECTED_TEXT).orEmpty()
                                )
                            }
                        }

                        ACTION_RUN_IMAGE_OPERATION -> {
                            revealOverlayUi()
                            parseRequestedOperation(intent)?.let { operation ->
                                intent.getStringExtra(EXTRA_IMAGE_URI)?.let { uriValue ->
                                    runSharedImageOperation(
                                        operation = operation,
                                        prompt = intent.getStringExtra(EXTRA_USER_PROMPT).orEmpty(),
                                        imageUri = Uri.parse(uriValue)
                                    )
                                }
                            }
                        }

                        ACTION_SHOW_RESULT -> {
                            autoExpandWhenResultReady = true
                            showResult(
                                intent.getStringExtra(EXTRA_RESULT_TITLE).orEmpty(),
                                intent.getStringExtra(EXTRA_RESULT_SUMMARY).orEmpty(),
                                intent.getStringExtra(EXTRA_RESULT_CONTENT).orEmpty()
                            )
                        }

                        ACTION_SHOW_ERROR -> {
                            autoExpandWhenResultReady = true
                            showResult(
                                "出错了",
                                intent.getStringExtra(EXTRA_RESULT_SUMMARY).orEmpty(),
                                intent.getStringExtra(EXTRA_RESULT_CONTENT).orEmpty()
                            )
                            setPanelStatus("本次操作失败", ScreenAskUi.Tone.Danger)
                        }
                    }
                } catch (error: Exception) {
                    showToast("无法启动悬浮窗：${error.message}")
                    stopSelf()
                }
                START_NOT_STICKY
            }

            else -> START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) activeInstance = null
        OverlayAssistCoordinator.detachUi(overlayCallbacks)
        OverlayAssistCoordinator.cancelAndClearSession()
        removeOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun startAsForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL_ID, "屏问悬浮助手", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_screenask_mark)
            .setContentTitle("屏问悬浮窗")
            .setContentText("悬浮窗运行中")
            .setContentIntent(createFallbackPendingIntent())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showOverlayIfNeeded() {
        if (bubbleView != null) return
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        val density = metrics.density
        val margin = safeHorizontalMargin()
        val bubbleSize = (52 * density).toInt()
        val panelWidth = (metrics.widthPixels - (24 * density).toInt())
            .coerceAtLeast((300 * density).toInt())
            .coerceAtMost((520 * density).toInt())
            .coerceAtMost(metrics.widthPixels - margin * 2)
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        bubbleParams = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (metrics.widthPixels - bubbleSize - margin).coerceAtLeast(margin)
            y = defaultBubbleY(metrics.heightPixels, bubbleSize)
        }
        applySavedBubblePosition(bubbleParams!!)

        panelParams = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            val initial = OverlayPanelPositioner.defaultPosition(panelWidth, 1, panelSafeArea())
            gravity = Gravity.TOP or Gravity.START
            x = initial.x
            y = initial.y
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val bubble = createBubbleView()
        val panel = createPanelView().apply { visibility = View.GONE }
        panelRenderer = OverlayPanelRenderer(
            header = requireNotNull(panelHeaderText),
            subtitle = requireNotNull(panelSubtitleText),
            resultContainer = requireNotNull(resultContainer),
            resultContent = requireNotNull(resultContentText),
            copyButton = requireNotNull(copyResultButton),
            headerLabel = getString(R.string.overlay_header),
            idleLabel = getString(R.string.overlay_subtitle),
            successLabel = getString(R.string.overlay_result_ready)
        )
        bubbleView = bubble
        panelView = panel
        panelExpanded = false
        windowManager.addView(bubble, bubbleParams!!)
        windowManager.addView(panel, panelParams!!)
        clampBubbleToSafeArea()
        setBubbleWindowState(visible = true, touchable = true)
        setPanelWindowState(visible = false, touchable = false, focusable = false)
        mainHandler.post { repositionPanelForVisibility() }
        OverlayAssistCoordinator.attachUi(overlayCallbacks)
    }

    private fun createBubbleView(): View {
        val dp = resources.displayMetrics.density
        val size = (52 * dp).toInt()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        return ImageView(this).apply {
            contentDescription = "屏问"
            setImageResource(R.drawable.ic_screenask_mark)
            imageTintList = ColorStateList.valueOf(ScreenAskUi.FloatingMark)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding((13 * dp).toInt(), (13 * dp).toInt(), (13 * dp).toInt(), (13 * dp).toInt())
            background = ScreenAskUi.background(
                this@OverlayService,
                ScreenAskUi.FloatingSurface,
                999,
                ScreenAskUi.FloatingBorder,
                1,
                GradientDrawable.OVAL
            )
            elevation = 8 * dp
            isClickable = true
            isFocusable = true
            setOnClickListener { togglePanel() }
            setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var moved = false
            private var pointerId = MotionEvent.INVALID_POINTER_ID

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val params = bubbleParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        moved = false
                        pointerId = event.getPointerId(0)
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val pointerIndex = event.findPointerIndex(pointerId)
                        if (pointerIndex < 0) return true
                        val dx = (event.getRawX(pointerIndex) - initialTouchX).toInt()
                        val dy = (event.getRawY(pointerIndex) - initialTouchY).toInt()
                        if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) moved = true
                        params.x = initialX + dx
                        params.y = initialY + dy
                        clampBubbleToSafeArea(params)
                        windowManager.updateViewLayout(v, params)
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (!moved) v.performClick()
                        else snapAndPersistBubble(params)
                        pointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        if (moved) snapAndPersistBubble(params)
                        pointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }
                }
                return false
            }
        })
        }
    }
    private fun createPanelView(): View {
        val dp = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (14 * dp).toInt()
            minimumWidth = (280 * dp).toInt()
            setPadding(padding, padding, padding, padding)
            background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.Surface, 8, ScreenAskUi.Border)
            elevation = 18 * dp

            val dragHandle = View(this@OverlayService).apply {
                contentDescription = "拖动面板"
                background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.Border, 999)
                layoutParams = LinearLayout.LayoutParams((34 * dp).toInt(), (4 * dp).toInt()).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = (12 * dp).toInt()
                }
            }
            addView(dragHandle)

            val headerRow = LinearLayout(this@OverlayService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            headerRow.addView(ImageView(this@OverlayService).apply {
                setImageResource(R.drawable.ic_screenask_mark)
                imageTintList = ColorStateList.valueOf(ScreenAskUi.Accent)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
                background = ScreenAskUi.background(
                    this@OverlayService,
                    ScreenAskUi.PrimarySoft,
                    999,
                    ScreenAskUi.Border,
                    1,
                    GradientDrawable.OVAL
                )
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply {
                    marginEnd = (10 * dp).toInt()
                }
            })
            val titleColumn = LinearLayout(this@OverlayService).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val headerText = TextView(this@OverlayService).apply {
                text = getString(R.string.overlay_header)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ScreenAskUi.Ink)
            }
            panelHeaderText = headerText
            titleColumn.addView(headerText)
            titleColumn.addView(TextView(this@OverlayService).apply {
                text = "屏幕理解工具"
                textSize = 12f
                setTextColor(ScreenAskUi.Muted)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * dp).toInt() }
            })
            headerRow.addView(titleColumn)
            headerRow.addView(createIconButton(
                R.drawable.ic_overlay_stop,
                "停止当前操作",
                ScreenAskUi.Danger
            ) {
                stopAndClearCurrentSession()
            }.also {
                it.visibility = View.GONE
                stopButton = it
            })
            headerRow.addView(createIconButton(
                R.drawable.ic_overlay_chevron_down,
                "收起面板",
                ScreenAskUi.Muted
            ) { collapsePanel() })
            headerRow.addView(createIconButton(
                R.drawable.ic_overlay_more,
                "更多操作",
                ScreenAskUi.Muted
            ) { toggleOperationCenter() })
            addView(headerRow)
            attachPanelDrag(dragHandle)
            attachPanelDrag(titleColumn)

            val subtitleText = TextView(this@OverlayService).apply {
                text = getString(R.string.overlay_subtitle)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ScreenAskUi.Muted)
                setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.SurfaceSoft, 8, ScreenAskUi.Border)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (12 * dp).toInt()
                    bottomMargin = (12 * dp).toInt()
                }
            }
            panelSubtitleText = subtitleText
            addView(subtitleText)

            composerContainer = LinearLayout(this@OverlayService).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (12 * dp).toInt()
                }
                val input = EditText(this@OverlayService).apply {
                    minLines = 2
                    maxLines = 5
                    textSize = 15f
                    gravity = Gravity.TOP or Gravity.START
                    isSingleLine = false
                    setHorizontallyScrolling(false)
                    setTextColor(ScreenAskUi.Ink)
                    setHintTextColor(ScreenAskUi.Subtle)
                    background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.SurfaceSoft, 8, ScreenAskUi.Border)
                    setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = (8 * dp).toInt()
                    }
                }
                promptInput = input
                val row = LinearLayout(this@OverlayService).apply { orientation = LinearLayout.HORIZONTAL }
                val submit = createPanelButton("提交", true) {
                    val prompt = promptInput?.text?.toString()?.trim().orEmpty()
                    if (composerOperation == AssistOperation.ASK && prompt.isBlank()) {
                        promptInput?.error = getString(R.string.overlay_ask_hint)
                        return@createPanelButton
                    }
                    promptInput?.error = null
                    preferences.saveOverlayDraftPrompt(prompt)
                    hideComposer()
                    if (composerUsesSession) {
                        runFollowUpOperation(prompt)
                    } else {
                        runOverlayOperation(composerOperation, prompt)
                    }
                }
                submit.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (4 * dp).toInt() }
                val cancel = createPanelButton(getString(R.string.action_cancel), false) { hideComposer() }
                cancel.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (4 * dp).toInt() }
                row.addView(submit)
                row.addView(cancel)
                addView(input)
                addView(row)
            }
            addView(composerContainer)
            addActionButtons(this)
            val operationCenter = createOperationCenter().apply { visibility = View.GONE }
            operationCenterContainer = operationCenter
            addView(operationCenter)
            val resultView = createResultContainer().apply { visibility = View.GONE }
            resultContainer = resultView
            addView(resultView)
        }
    }

    private fun addActionButtons(container: LinearLayout) {
        val dp = resources.displayMetrics.density
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val primaryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val ask = createPanelButton("提问", true) { openComposer(AssistOperation.ASK) }.apply {
            textSize = 15f
            setOnLongClickListener {
                runOverlayOperation(AssistOperation.ASK, captureScope = CaptureScope.REGION)
                true
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (4 * dp).toInt()
            }
        }
        val translate = createPanelButton("翻译", false) {
            runOverlayOperation(AssistOperation.TRANSLATE)
        }.apply {
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (4 * dp).toInt()
            }
        }
        primaryRow.addView(ask)
        primaryRow.addView(translate)
        actions.addView(primaryRow)

        listOf(
            AssistOperation.SUMMARIZE to "总结",
            AssistOperation.EXTRACT_KEY_POINTS to "关键点",
            AssistOperation.SIMPLIFY to "简化",
            AssistOperation.QUIZ_ANALYZE to "题目"
        ).chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * dp).toInt() }
            }
            pair.forEachIndexed { index, (operation, label) ->
                row.addView(createPanelButton(label, false) {
                    runOverlayOperation(operation)
                }.apply {
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index == 0) marginEnd = (4 * dp).toInt() else marginStart = (4 * dp).toInt()
                    }
                })
            }
            actions.addView(row)
        }
        actionButtonsContainer = actions
        container.addView(actions)
    }

    private fun createOperationCenter(): View {
        val dp = resources.displayMetrics.density
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@OverlayService).apply {
                text = "操作中心"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ScreenAskUi.Ink)
            })
            addView(TextView(this@OverlayService).apply {
                text = "选择要处理的屏幕内容"
                textSize = 12f
                setTextColor(ScreenAskUi.Muted)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * dp).toInt() }
            })
        })
        heading.addView(createIconButton(
            R.drawable.ic_overlay_chevron_down,
            "返回功能面板",
            ScreenAskUi.Muted
        ) { hideOperationCenter() })
        content.addView(heading)

        val resultActions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        resultActions.addView(TextView(this).apply {
            text = "结果操作"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Subtle)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt() }
        })
        val resultItems = listOf(
            OperationCenterItem(R.drawable.ic_overlay_refresh, "刷新画面", "重新截取当前屏幕",) {
                hideOperationCenter(restore = false)
                refreshScreen()
            },
            OperationCenterItem(R.drawable.ic_overlay_retry, "重试操作", "重新执行上一次操作",) {
                hideOperationCenter(restore = false)
                retryLastOperation()
            },
            OperationCenterItem(R.drawable.ic_overlay_continue, "继续生成", "从中断处继续回答",) {
                hideOperationCenter(restore = false)
                runFollowUpOperation("请从上一段中断处继续生成，不要重复已有内容。")
            },
            OperationCenterItem(R.drawable.ic_overlay_share, "分享结果", "发送到其他应用",) {
                hideOperationCenter()
                shareResult()
            }
        )
        resultItems.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (10 * dp).toInt() }
            }
            pair.forEachIndexed { index, item ->
                row.addView(createOperationCenterTile(item).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index == 0) marginEnd = (5 * dp).toInt() else marginStart = (5 * dp).toInt()
                    }
                })
            }
            resultActions.addView(row)
        }
        resultActions.addView(createOperationCenterManagementRow(
            R.drawable.ic_overlay_chevron_down,
            "收起面板",
            "只保留悬浮球入口"
        ) {
            hideOperationCenter(restore = false)
            collapsePanel()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * dp).toInt() }
        })
        resultActionCenterSection = resultActions
        content.addView(resultActions)

        val items = listOf(
            OperationCenterItem(R.drawable.ic_overlay_summarize, "总结", "提炼当前画面",) {
                hideOperationCenter(restore = false)
                runOverlayOperation(AssistOperation.SUMMARIZE)
            },
            OperationCenterItem(R.drawable.ic_overlay_key_points, "关键点", "只保留重点",) {
                hideOperationCenter(restore = false)
                runOverlayOperation(AssistOperation.EXTRACT_KEY_POINTS)
            },
            OperationCenterItem(R.drawable.ic_overlay_simplify, "简化", "通俗解释内容",) {
                hideOperationCenter(restore = false)
                runOverlayOperation(AssistOperation.SIMPLIFY)
            },
            OperationCenterItem(R.drawable.ic_overlay_quiz, "题目解析", "分析并给出答案",) {
                hideOperationCenter(restore = false)
                runOverlayOperation(AssistOperation.QUIZ_ANALYZE)
            },
            OperationCenterItem(R.drawable.ic_overlay_region_ask, "框选提问", "只分析所选区域",) {
                hideOperationCenter(restore = false)
                runOverlayOperation(AssistOperation.ASK, captureScope = CaptureScope.REGION)
            },
            OperationCenterItem(R.drawable.ic_overlay_region_translate, "框选翻译", "翻译所选区域",) {
                hideOperationCenter(restore = false)
                runOverlayOperation(AssistOperation.TRANSLATE, captureScope = CaptureScope.REGION)
            }
        )
        items.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (10 * dp).toInt() }
            }
            pair.forEachIndexed { index, item ->
                row.addView(createOperationCenterTile(item).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index == 0) marginEnd = (5 * dp).toInt() else marginStart = (5 * dp).toInt()
                    }
                })
            }
            content.addView(row)
        }

        content.addView(TextView(this).apply {
            text = "管理"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ScreenAskUi.Subtle)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (18 * dp).toInt() }
        })
        content.addView(createOperationCenterManagementRow(
            R.drawable.ic_overlay_clear,
            "清除当前会话",
            "删除本次屏幕上下文"
        ) {
            OverlayAssistCoordinator.clearSession()
            hideOperationCenter()
            showToast("已清除当前屏幕上下文")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        })
        content.addView(createOperationCenterManagementRow(
            R.drawable.ic_overlay_close,
            "关闭悬浮入口",
            "结束本次悬浮服务",
            isDanger = true
        ) {
            stop(this@OverlayService)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        })

        return ScrollView(this).apply {
            isFillViewport = true
            background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.SurfaceSoft, 8, ScreenAskUi.Border)
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = (12 * dp).toInt() }
            addView(content)
        }
    }

    private fun createOperationCenterTile(item: OperationCenterItem): View {
        val dp = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = (84 * dp).toInt()
            isClickable = true
            isFocusable = true
            contentDescription = item.label
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.Surface, 8, ScreenAskUi.Border)
            addView(ImageView(this@OverlayService).apply {
                setImageResource(item.iconRes)
                imageTintList = ColorStateList.valueOf(ScreenAskUi.Primary)
                background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.PrimarySoft, 8)
                scaleType = ImageView.ScaleType.CENTER
                layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt()).apply {
                    bottomMargin = (7 * dp).toInt()
                }
            })
            addView(TextView(this@OverlayService).apply {
                text = item.label
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ScreenAskUi.Ink)
            })
            addView(TextView(this@OverlayService).apply {
                text = item.description
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ScreenAskUi.Muted)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * dp).toInt() }
            })
            setOnClickListener { item.action() }
        }
    }

    private fun createOperationCenterManagementRow(
        iconRes: Int,
        label: String,
        description: String,
        isDanger: Boolean = false,
        onClick: () -> Unit
    ): View {
        val dp = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (56 * dp).toInt()
            isClickable = true
            isFocusable = true
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            background = ScreenAskUi.background(
                this@OverlayService,
                if (isDanger) ScreenAskUi.DangerSoft else ScreenAskUi.Surface,
                8,
                if (isDanger) null else ScreenAskUi.Border
            )
            addView(ImageView(this@OverlayService).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (isDanger) ScreenAskUi.Danger else ScreenAskUi.Muted)
                scaleType = ImageView.ScaleType.CENTER
                layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt()).apply {
                    marginEnd = (10 * dp).toInt()
                }
            })
            addView(LinearLayout(this@OverlayService).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@OverlayService).apply {
                    text = label
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(if (isDanger) ScreenAskUi.Danger else ScreenAskUi.Ink)
                })
                addView(TextView(this@OverlayService).apply {
                    text = description
                    textSize = 11f
                    setTextColor(if (isDanger) ScreenAskUi.Danger else ScreenAskUi.Muted)
                })
            })
            setOnClickListener { onClick() }
        }
    }

    private fun toggleOperationCenter(surface: PanelSurface = currentPanelSurface()) {
        if (operationCenterContainer?.visibility == View.VISIBLE) {
            hideOperationCenter()
        } else {
            showOperationCenter(surface)
        }
    }

    private fun showOperationCenter(surface: PanelSurface) {
        hideKeyboard()
        operationCenterReturnSurface = surface
        actionButtonsContainer?.visibility = View.GONE
        composerContainer?.visibility = View.GONE
        resultContainer?.visibility = View.GONE
        resultActionCenterSection?.visibility = if (surface == PanelSurface.RESULT) View.VISIBLE else View.GONE
        operationCenterContainer?.visibility = View.VISIBLE
        setPanelFocusable(false)
        setPanelExpanded(true)
        setPanelWindowState(visible = true, touchable = true, focusable = false)
        repositionPanelForVisibility()
    }

    private fun hideOperationCenter(restore: Boolean = true) {
        if (operationCenterContainer?.visibility != View.VISIBLE) return
        operationCenterContainer?.visibility = View.GONE
        resultActionCenterSection?.visibility = View.GONE
        if (!restore) return
        when (operationCenterReturnSurface) {
            PanelSurface.ACTIONS -> {
                actionButtonsContainer?.visibility = View.VISIBLE
                setPanelExpanded(false)
            }

            PanelSurface.COMPOSER -> {
                composerContainer?.visibility = View.VISIBLE
                setPanelExpanded(false)
            }

            PanelSurface.RESULT -> {
                resultContainer?.visibility = View.VISIBLE
                setPanelExpanded(true)
            }
        }
        setPanelWindowState(visible = true, touchable = true, focusable = false)
        repositionPanelForVisibility()
    }

    private fun currentPanelSurface(): PanelSurface = when {
        resultContainer?.visibility == View.VISIBLE -> PanelSurface.RESULT
        composerContainer?.visibility == View.VISIBLE -> PanelSurface.COMPOSER
        else -> PanelSurface.ACTIONS
    }

    private fun createPanelButton(label: String, isPrimary: Boolean, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.button(
            this,
            label,
            if (isPrimary) ScreenAskUi.ButtonStyle.Primary else ScreenAskUi.ButtonStyle.Secondary,
            onClick
        ).apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (8 * dp).toInt() }
        }
    }

    private fun createIconButton(
        drawableRes: Int,
        description: String,
        tint: Int,
        onClick: () -> Unit
    ): ImageButton {
        val dp = resources.displayMetrics.density
        val isDanger = tint == ScreenAskUi.Danger
        return ImageButton(this).apply {
            contentDescription = description
            setImageResource(drawableRes)
            imageTintList = ColorStateList.valueOf(tint)
            background = ScreenAskUi.background(
                this@OverlayService,
                if (isDanger) ScreenAskUi.DangerSoft else ScreenAskUi.SurfaceSoft,
                8,
                if (isDanger) null else ScreenAskUi.Border
            )
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()).apply {
                marginStart = (4 * dp).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createSmallButton(label: String, isDanger: Boolean = false, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return ScreenAskUi.button(
            this,
            label,
            if (isDanger) ScreenAskUi.ButtonStyle.Danger else ScreenAskUi.ButtonStyle.Quiet,
            onClick
        ).apply {
            textSize = 12f
            minHeight = (34 * dp).toInt()
            minimumHeight = (34 * dp).toInt()
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
        }
    }

    private fun createResultContainer(): View {
        val dp = resources.displayMetrics.density
        val contentText = TextView(this).apply {
            textSize = 15f
            setTextColor(ScreenAskUi.Ink)
            setLineSpacing(6 * dp, 1.04f)
            setTextIsSelectable(true)
            setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
        }
        resultContentText = contentText
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            background = ScreenAskUi.background(this@OverlayService, ScreenAskUi.SurfaceSoft, 14, ScreenAskUi.Border)
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            isFillViewport = true
            addView(contentText)
        }
        val enableCapture = createPanelButton("开启清晰截图", true) {
            startActivity(AccessibilitySetupActivity.createOnboardingIntent(this))
        }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * dp).toInt() }
        }
        enableCaptureButton = enableCapture
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * dp).toInt() }
        }
        val copyButton = createSmallButton(getString(R.string.action_copy_result)) { copyResultToClipboard() }
        copyResultButton = copyButton
        val followUp = createSmallButton("继续提问") { openComposer(AssistOperation.ASK, reuseSession = true) }
        val more = createSmallButton("更多") { toggleOperationCenter(PanelSurface.RESULT) }
        copyButton.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (5 * dp).toInt() }
        followUp.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = (5 * dp).toInt()
            marginEnd = (5 * dp).toInt()
        }
        more.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (5 * dp).toInt() }
        row.addView(copyButton)
        row.addView(followUp)
        row.addView(more)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = (16 * dp).toInt() }
            addView(ScreenAskUi.divider(this@OverlayService).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt()).apply { bottomMargin = (12 * dp).toInt() }
            })
            addView(scroll)
            addView(enableCapture)
            addView(row)
        }
    }

    private fun togglePanel() {
        if (panelView?.visibility == View.VISIBLE) {
            collapsePanel()
        } else {
            setPanelExpanded(panelExpanded && resultContainer?.visibility == View.VISIBLE)
            setPanelWindowState(visible = true, touchable = true, focusable = false)
            repositionPanelForVisibility()
        }
    }

    private fun collapsePanel() {
        hideOperationCenter()
        hideKeyboard()
        setPanelWindowState(visible = false, touchable = false, focusable = false)
    }

    private fun openComposer(operation: AssistOperation, reuseSession: Boolean = false) {
        hideOperationCenter(restore = false)
        panelRenderer?.hideResult()
        setPanelExpanded(false)
        composerOperation = operation
        composerUsesSession = reuseSession && OverlayAssistCoordinator.hasReusableSession()
        panelHeaderText?.text = getString(R.string.overlay_header)
        setPanelStatus(
            if (composerUsesSession) "将沿用上一张屏幕继续提问" else helperTextFor(operation),
            ScreenAskUi.Tone.Neutral
        )
        actionButtonsContainer?.visibility = View.GONE
        composerContainer?.visibility = View.VISIBLE
        promptInput?.hint = hintTextFor(operation)
        promptInput?.error = null
        promptInput?.setText(if (operation == AssistOperation.ASK) preferences.getOverlayDraftPrompt() else "")
        promptInput?.setSelection(promptInput?.text?.length ?: 0)
        setPanelWindowState(visible = true, touchable = true, focusable = true)
        promptInput?.requestFocus()
        showKeyboard()
        repositionPanelForVisibility()
    }

    private fun hideComposer() {
        composerContainer?.visibility = View.GONE
        actionButtonsContainer?.visibility = View.VISIBLE
        promptInput?.error = null
        composerUsesSession = false
        hideKeyboard()
        setPanelFocusable(false)
        if (resultContainer?.visibility != View.VISIBLE) {
            setPanelExpanded(false)
            setPanelStatus(getString(R.string.overlay_subtitle), ScreenAskUi.Tone.Neutral)
        }
    }

    private fun setPanelStatus(message: String, tone: ScreenAskUi.Tone) {
        panelRenderer?.setStatus(message, tone)
    }

    private fun runOverlayOperation(
        operation: AssistOperation,
        customPrompt: String = "",
        captureScope: CaptureScope = CaptureScope.FULL_SCREEN
    ) {
        Log.d(PERF_TAG, "tap operation=$operation")
        hideOperationCenter(restore = false)
        OverlayAssistCoordinator.resetUiState()
        autoExpandWhenResultReady = true
        hideResult(false)
        panelHeaderText?.text = getString(R.string.overlay_header)
        setPanelStatus("正在准备截图...", ScreenAskUi.Tone.Working)
        val resolvedPrompt = customPrompt.ifBlank { defaultPromptFor(operation) }
        lastOperation = operation
        lastPrompt = resolvedPrompt
        try {
            val status = apiClient.getConfigStatusForOperation(operation)
            if (!status.configured) {
                showResult("出错了", "未找到模型配置", "请先前往设置页保存可用的模型配置。")
                setPanelStatus("请先完成模型配置", ScreenAskUi.Tone.Warning)
                return
            }
            Log.d(PERF_TAG, "config ok operation=$operation model=${status.model.orEmpty()}")

            if (!ScreenCaptureGateway.isAccessibilityCaptureReady(this)) {
                setPanelStatus("需要开启清晰截图...", ScreenAskUi.Tone.Warning)
                startActivity(
                    AccessibilitySetupActivity.createOperationIntent(
                        context = this,
                        operation = operation,
                        prompt = resolvedPrompt
                    )
                )
                return
            }

            OverlayAssistCoordinator.startCaptureFlow(
                context = applicationContext,
                operation = operation,
                userPrompt = resolvedPrompt,
                prepareCapture = CapturePreparation { onReady -> prepareOverlayForCapture(onReady) },
                captureScope = captureScope
            )
        } catch (error: Exception) {
            showResult("出错了", "准备失败", error.message.orEmpty())
            setPanelStatus("本次操作失败", ScreenAskUi.Tone.Danger)
        }
    }

    private fun runSelectedTextOperation(
        operation: AssistOperation,
        prompt: String,
        selectedText: String
    ) {
        val text = selectedText.trim()
        if (text.isBlank()) {
            showResult("出错了", "没有可分析的文本", "请重新选择一段文字后再试。")
            return
        }
        OverlayAssistCoordinator.resetUiState()
        autoExpandWhenResultReady = true
        hideResult(false)
        lastOperation = operation
        lastPrompt = prompt.ifBlank { defaultPromptFor(operation) }
        val status = apiClient.getConfigStatusForOperation(operation)
        if (!status.configured) {
            showResult("出错了", "未找到模型配置", "请先前往设置页保存或绑定可用的模型配置。")
            setPanelStatus("请先完成模型配置", ScreenAskUi.Tone.Warning)
            return
        }
        setPanelStatus("正在分析选中文本...", ScreenAskUi.Tone.Working)
        OverlayAssistCoordinator.startTextFlow(applicationContext, operation, prompt, text)
    }

    private fun runSharedImageOperation(
        operation: AssistOperation,
        prompt: String,
        imageUri: Uri
    ) {
        OverlayAssistCoordinator.resetUiState()
        autoExpandWhenResultReady = true
        hideResult(false)
        lastOperation = operation
        lastPrompt = prompt.ifBlank { defaultPromptFor(operation) }
        val status = apiClient.getConfigStatusForOperation(operation)
        if (!status.configured) {
            showResult("出错了", "未找到模型配置", "请先前往设置页保存或绑定可用的模型配置。")
            setPanelStatus("请先完成模型配置", ScreenAskUi.Tone.Warning)
            return
        }
        setPanelStatus("正在读取共享图片...", ScreenAskUi.Tone.Working)
        OverlayAssistCoordinator.startImageFlow(applicationContext, operation, prompt, imageUri)
    }

    private fun runFollowUpOperation(prompt: String) {
        val resolvedPrompt = prompt.ifBlank { return }
        if (!OverlayAssistCoordinator.hasReusableSession()) {
            showResult("上下文已失效", "请刷新画面后重新提问。", "屏幕上下文只保存在内存中，服务重启或超过一段时间后会自动清除。")
            return
        }
        lastOperation = AssistOperation.ASK
        lastPrompt = resolvedPrompt
        autoExpandWhenResultReady = true
        hideResult(false)
        setPanelStatus("正在沿用当前画面...", ScreenAskUi.Tone.Working)
        OverlayAssistCoordinator.startFollowUpFlow(applicationContext, resolvedPrompt)
    }

    private fun expandPanelForProcessing() {
        setPanelExpanded(false)
        setBubbleWindowState(visible = true, touchable = true)
        setPanelWindowState(visible = true, touchable = true, focusable = false)
        repositionPanelForVisibility()
    }

    private fun prepareOverlayForCapture(onReady: () -> Unit) {
        val wasVisible = panelView?.visibility == View.VISIBLE || bubbleView?.visibility == View.VISIBLE
        val settled = AtomicBoolean(false)
        fun completePreparation() {
            if (!settled.compareAndSet(false, true) || activeInstance !== this) return
            Log.d(PERF_TAG, "overlay settled")
            onReady()
        }

        Log.d(PERF_TAG, "overlay hide requested")
        hideOperationCenter(restore = false)
        hideKeyboard()
        setPanelWindowState(visible = false, touchable = false, focusable = false)
        setBubbleWindowState(visible = false, touchable = false)
        if (!wasVisible) {
            completePreparation()
            return
        }
        Choreographer.getInstance().postFrameCallback {
            Choreographer.getInstance().postFrameCallback {
                mainHandler.postDelayed(
                    { completePreparation() },
                    OVERLAY_HIDE_SETTLE_DELAY_MS
                )
            }
        }
    }

    private fun showStreamingResult(title: String, content: String) {
        hideOperationCenter(restore = false)
        val displayContent = content.ifBlank { "正在生成回答..." }
        setBubbleWindowState(visible = true, touchable = true)
        composerContainer?.visibility = View.GONE
        actionButtonsContainer?.visibility = View.GONE
        hideKeyboard()
        setPanelFocusable(false)
        setPanelExpanded(true)
        panelRenderer?.render(AssistUiState.Streaming(title, displayContent))
        if (autoExpandWhenResultReady) {
            setPanelWindowState(visible = true, touchable = true, focusable = false)
            repositionPanelForVisibility()
        }
    }

    private fun showResult(
        title: String,
        summary: String,
        content: String,
        canContinue: Boolean = false
    ) {
        hideOperationCenter(restore = false)
        val displayContent = content.ifBlank { summary.ifBlank { title } }
        val failed = title.contains("错") ||
            title.contains("失败") ||
            displayContent.startsWith("模型请求失败")
        val needsCapturePermission = failed && (
            summary.contains("清晰截图") ||
                displayContent.contains("清晰截图") ||
                displayContent.contains("无障碍")
            )
        setBubbleWindowState(visible = true, touchable = true)
        composerContainer?.visibility = View.GONE
        actionButtonsContainer?.visibility = View.GONE
        hideKeyboard()
        setPanelFocusable(false)
        setPanelExpanded(true)
        panelRenderer?.render(
            if (failed) AssistUiState.Error("本次操作失败", displayContent)
            else AssistUiState.Success(displayContent)
        )
        retryButton?.visibility = if (failed) View.VISIBLE else View.GONE
        shareButton?.visibility = if (failed) View.GONE else View.VISIBLE
        refreshButton?.visibility = View.VISIBLE
        continueButton?.visibility = if (!failed && canContinue) View.VISIBLE else View.GONE
        enableCaptureButton?.visibility = if (needsCapturePermission) View.VISIBLE else View.GONE
        if (autoExpandWhenResultReady) {
            setPanelWindowState(visible = true, touchable = true, focusable = false)
            repositionPanelForVisibility()
        } else if (panelView?.visibility != View.VISIBLE) {
            setPanelWindowState(visible = false, touchable = false, focusable = false)
        }
        autoExpandWhenResultReady = false
        showToast(if (failed) "本次操作失败" else "结果已生成")
    }

    private fun hideResult(resetSubtitle: Boolean = true) {
        panelRenderer?.hideResult()
        if (composerContainer?.visibility != View.VISIBLE) {
            actionButtonsContainer?.visibility = View.VISIBLE
        }
        setPanelExpanded(false)
        if (resetSubtitle) {
            setPanelStatus(getString(R.string.overlay_subtitle), ScreenAskUi.Tone.Neutral)
        }
    }

    private fun stopAndClearCurrentSession() {
        OverlayAssistCoordinator.cancelAndClearSession()
        autoExpandWhenResultReady = false
        lastOperation = AssistOperation.ASK
        lastPrompt = ""
        composerUsesSession = false
        operationCenterReturnSurface = PanelSurface.ACTIONS

        hideOperationCenter(restore = false)
        operationCenterContainer?.visibility = View.GONE
        resultActionCenterSection?.visibility = View.GONE
        composerContainer?.visibility = View.GONE
        actionButtonsContainer?.visibility = View.VISIBLE
        hideKeyboard()
        setPanelFocusable(false)
        panelRenderer?.clearResult()

        retryButton?.visibility = View.GONE
        shareButton?.visibility = View.GONE
        refreshButton?.visibility = View.GONE
        continueButton?.visibility = View.GONE
        enableCaptureButton?.visibility = View.GONE

        setPanelExpanded(false)
        setBubbleWindowState(visible = true, touchable = true)
        setPanelWindowState(visible = true, touchable = true, focusable = false)

        val state = AssistUiState.Cancelled("已停止并清空会话")
        lastAssistUiState = state
        panelRenderer?.render(state)
        syncProcessingControls(state)
        showToast("已停止并清空会话")
    }

    private fun copyResultToClipboard() {
        val text = resultContentText?.text?.toString().orEmpty().trim()
        if (text.isBlank()) {
            showToast("没有可复制的结果")
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("screenask-overlay-result", text))
        showToast("结果已复制")
    }

    private fun shareResult() {
        val text = resultContentText?.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            showToast("没有可分享的结果")
            return
        }
        startActivity(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    private fun retryLastOperation() {
        if (OverlayAssistCoordinator.hasReusableSession() && lastOperation == AssistOperation.ASK && lastPrompt.isNotBlank()) {
            runFollowUpOperation(lastPrompt)
        } else {
            runOverlayOperation(lastOperation, lastPrompt)
        }
    }

    private fun refreshScreen() {
        OverlayAssistCoordinator.clearSession()
        runOverlayOperation(lastOperation, lastPrompt)
    }

    private fun syncProcessingControls(state: AssistUiState) {
        val processing = state is AssistUiState.Capturing ||
            state is AssistUiState.Recognizing ||
            state is AssistUiState.Thinking ||
            state is AssistUiState.Streaming ||
            state is AssistUiState.SelectingRegion
        stopButton?.visibility = if (processing) View.VISIBLE else View.GONE
        if (processing) {
            retryButton?.visibility = View.GONE
            shareButton?.visibility = View.GONE
            continueButton?.visibility = View.GONE
        }
    }

    private fun setPanelFocusable(focusable: Boolean) {
        panelFocusable = focusable
        panelTouchable = panelView?.visibility == View.VISIBLE
        applyPanelWindowFlags()
    }

    private fun showKeyboard() {
        val input = promptInput ?: return
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        input.post {
            input.requestFocus()
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        val input = promptInput ?: return
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    private fun helperTextFor(operation: AssistOperation): String = when (operation) {
        AssistOperation.ASK -> getString(R.string.overlay_ask_helper)
        AssistOperation.TRANSLATE -> getString(R.string.overlay_translate_helper)
        else -> getString(R.string.overlay_subtitle)
    }

    private fun hintTextFor(operation: AssistOperation): String = when (operation) {
        AssistOperation.ASK -> getString(R.string.overlay_ask_hint)
        AssistOperation.TRANSLATE -> getString(R.string.overlay_translate_hint)
        else -> ""
    }

    private fun defaultPromptFor(operation: AssistOperation): String = when (operation) {
        AssistOperation.ASK -> "请根据当前屏幕内容回答用户问题。"
        AssistOperation.TRANSLATE -> "请将当前屏幕内容翻译成${preferences.getTranslationTargetLanguage()}。"
        AssistOperation.QUIZ_ANALYZE -> "请解析屏幕中的题目并给出答案。"
        AssistOperation.SUMMARIZE -> "请总结当前屏幕中的关键信息。"
        AssistOperation.SIMPLIFY -> "请用更简单的语言解释当前屏幕内容。"
        AssistOperation.EXTRACT_KEY_POINTS -> "请提取当前屏幕内容的关键点。"
    }

    private fun repositionPanelForVisibility() {
        val panel = panelView ?: return
        val params = panelParams ?: return
        val (panelWidth, panelHeight) = panelSizeForPositioning(panel, params)
        val safeArea = panelSafeArea()
        val fraction = panelPositionFraction ?: OverlayPanelPositioner.toFraction(
            position = OverlayPanelPositioner.defaultPosition(panelWidth, panelHeight, safeArea),
            panelWidth = panelWidth,
            panelHeight = panelHeight,
            safeArea = safeArea
        ).also { panelPositionFraction = it }
        val position = OverlayPanelPositioner.fromFraction(
            fraction = fraction,
            panelWidth = panelWidth,
            panelHeight = panelHeight,
            safeArea = safeArea
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = position.x
        params.y = position.y
        runCatching { windowManager.updateViewLayout(panel, params) }
    }

    private fun setPanelExpanded(expanded: Boolean) {
        panelExpanded = expanded
        val params = panelParams ?: return
        if (expanded) {
            val safeArea = panelSafeArea()
            val availableHeight = (safeArea.bottom - safeArea.top).coerceAtLeast(1)
            val preferredHeight = (availableHeight * 0.72f).toInt()
            params.height = preferredHeight
                .coerceAtLeast((360 * resources.displayMetrics.density).toInt())
                .coerceAtMost(availableHeight)
        } else {
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
        }
        repositionPanelForVisibility()
    }

    private fun setBubbleWindowState(visible: Boolean, touchable: Boolean) {
        bubbleTouchable = touchable
        if (visible) {
            clampBubbleToSafeArea()
        }
        bubbleView?.visibility = if (visible) View.VISIBLE else View.GONE
        applyBubbleWindowFlags()
    }

    private fun setPanelWindowState(visible: Boolean, touchable: Boolean, focusable: Boolean) {
        panelTouchable = touchable
        panelFocusable = focusable
        val panel = panelView
        panel?.visibility = if (visible) View.VISIBLE else View.GONE
        applyPanelWindowFlags()
        if (visible) {
            panel?.post {
                if (panelView === panel) repositionPanelForVisibility()
            }
        }
    }

    private fun attachPanelDrag(target: View) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        target.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var moved = false
            private var pointerId = MotionEvent.INVALID_POINTER_ID

            override fun onTouch(view: View, event: MotionEvent): Boolean {
                val params = panelParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        moved = false
                        pointerId = event.getPointerId(0)
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val pointerIndex = event.findPointerIndex(pointerId)
                        if (pointerIndex < 0) return true
                        val dx = (event.getRawX(pointerIndex) - initialTouchX).toInt()
                        val dy = (event.getRawY(pointerIndex) - initialTouchY).toInt()
                        if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) moved = true
                        val panel = panelView ?: return true
                        val (panelWidth, panelHeight) = panelSizeForPositioning(panel, params)
                        val position = OverlayPanelPositioner.clamp(
                            x = initialX + dx,
                            y = initialY + dy,
                            panelWidth = panelWidth,
                            panelHeight = panelHeight,
                            safeArea = panelSafeArea()
                        )
                        params.x = position.x
                        params.y = position.y
                        runCatching { windowManager.updateViewLayout(panel, params) }
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (moved) persistPanelPosition(params)
                        else view.performClick()
                        pointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        if (moved) persistPanelPosition(params)
                        pointerId = MotionEvent.INVALID_POINTER_ID
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun persistPanelPosition(params: WindowManager.LayoutParams) {
        val panel = panelView ?: return
        val (panelWidth, panelHeight) = panelSizeForPositioning(panel, params)
        val fraction = OverlayPanelPositioner.toFraction(
            position = OverlayPanelPosition(params.x, params.y),
            panelWidth = panelWidth,
            panelHeight = panelHeight,
            safeArea = panelSafeArea()
        )
        panelPositionFraction = fraction
        preferences.saveOverlayPanelPosition(fraction.horizontal, fraction.vertical)
    }

    private fun panelSizeForPositioning(
        panel: View,
        params: WindowManager.LayoutParams
    ): Pair<Int, Int> =
        (if (panel.width > 0) panel.width else params.width.coerceAtLeast(1)) to
            (if (params.height > 0) params.height else panel.height.coerceAtLeast(1))

    private fun panelSafeArea(): PanelSafeArea {
        val metrics = windowManager.currentWindowMetrics
        val systemInsets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val margin = ScreenAskUi.dp(this, 12)
        return PanelSafeArea(
            left = systemInsets.left + margin,
            top = systemInsets.top + margin,
            right = (metrics.bounds.width() - systemInsets.right - margin).coerceAtLeast(systemInsets.left + margin),
            bottom = (metrics.bounds.height() - systemInsets.bottom - margin).coerceAtLeast(systemInsets.top + margin)
        )
    }

    private fun applyBubbleWindowFlags() {
        val bubble = bubbleView ?: return
        val params = bubbleParams ?: return
        val newFlags =
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                (if (!bubbleTouchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        if (params.flags == newFlags) return
        params.flags = newFlags
        runCatching { windowManager.updateViewLayout(bubble, params) }
    }

    private fun applyPanelWindowFlags() {
        val panel = panelView ?: return
        val params = panelParams ?: return
        val newFlags =
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                (if (!panelFocusable) WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE else 0) or
                (if (!panelTouchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        if (params.flags == newFlags) return
        params.flags = newFlags
        runCatching { windowManager.updateViewLayout(panel, params) }
    }

    private fun removeOverlay() {
        panelView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        bubbleView = null
        panelHeaderText = null
        panelSubtitleText = null
        actionButtonsContainer = null
        operationCenterContainer = null
        resultActionCenterSection = null
        composerContainer = null
        promptInput = null
        resultContainer = null
        resultContentText = null
        copyResultButton = null
        enableCaptureButton = null
        panelRenderer = null
        panelExpanded = false
        operationCenterReturnSurface = PanelSurface.ACTIONS
        bubbleTouchable = true
        panelTouchable = false
        panelFocusable = false
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun revealOverlayUi() {
        setBubbleWindowState(visible = true, touchable = true)
        setPanelWindowState(visible = false, touchable = false, focusable = false)
        repositionPanelForVisibility()
    }

    private fun createFallbackPendingIntent(): PendingIntent {
        val flags =
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(
            this,
            1,
            OverlayActionActivity.createFallbackIntent(this),
            flags
        )
    }

    private fun parseRequestedOperation(intent: Intent): AssistOperation? {
        val operationName = intent.getStringExtra(EXTRA_OPERATION_NAME).orEmpty()
        return AssistOperation.entries.firstOrNull { it.name == operationName }
    }

    private fun clampBubbleToSafeArea() {
        bubbleParams?.let(::clampBubbleToSafeArea)
    }

    private fun clampBubbleToSafeArea(params: WindowManager.LayoutParams) {
        val metrics = resources.displayMetrics
        val minX = safeHorizontalMargin()
        val minY = safeTopMargin()
        val maxX = (metrics.widthPixels - params.width - minX).coerceAtLeast(minX)
        val maxY = (metrics.heightPixels - params.height - safeBottomMargin()).coerceAtLeast(minY)
        params.x = params.x.coerceIn(minX, maxX)
        params.y = params.y.coerceIn(minY, maxY)
    }

    private fun applySavedBubblePosition(params: WindowManager.LayoutParams) {
        val onRight = preferences.getOverlayBubbleOnRight() ?: return
        val fraction = preferences.getOverlayBubbleVerticalFraction() ?: return
        val metrics = resources.displayMetrics
        val minX = safeHorizontalMargin()
        val maxX = (metrics.widthPixels - params.width - minX).coerceAtLeast(minX)
        val minY = safeTopMargin()
        val maxY = (metrics.heightPixels - params.height - safeBottomMargin()).coerceAtLeast(minY)
        params.x = if (onRight) maxX else minX
        params.y = (minY + ((maxY - minY) * fraction)).toInt()
        clampBubbleToSafeArea(params)
    }

    private fun snapAndPersistBubble(params: WindowManager.LayoutParams) {
        val bubble = bubbleView ?: return
        val metrics = resources.displayMetrics
        val minX = safeHorizontalMargin()
        val maxX = (metrics.widthPixels - params.width - minX).coerceAtLeast(minX)
        val onRight = params.x + params.width / 2 >= metrics.widthPixels / 2
        params.x = if (onRight) maxX else minX
        clampBubbleToSafeArea(params)
        runCatching { windowManager.updateViewLayout(bubble, params) }

        val minY = safeTopMargin()
        val maxY = (metrics.heightPixels - params.height - safeBottomMargin()).coerceAtLeast(minY)
        val fraction = if (maxY == minY) 0f else (params.y - minY).toFloat() / (maxY - minY)
        preferences.saveOverlayBubblePosition(onRight, fraction)
    }

    private fun defaultBubbleY(screenHeight: Int, bubbleSize: Int): Int {
        val preferred = (screenHeight * 0.32f).toInt()
        val minY = safeTopMargin()
        val maxY = (screenHeight - bubbleSize - safeBottomMargin()).coerceAtLeast(minY)
        return preferred.coerceIn(minY, maxY)
    }

    private fun safeHorizontalMargin(): Int = (24 * resources.displayMetrics.density).toInt()

    private fun safeTopMargin(): Int = (64 * resources.displayMetrics.density).toInt()

    private fun safeBottomMargin(): Int = (96 * resources.displayMetrics.density).toInt()

    companion object {
        private const val PERF_TAG = "ScreenAskPerf"
        private const val OVERLAY_HIDE_SETTLE_DELAY_MS = 32L
        private const val NOTIFICATION_CHANNEL_ID = "screenask_overlay"
        private const val NOTIFICATION_ID = 1201
        @Volatile private var activeInstance: OverlayService? = null
        const val ACTION_START = "com.screenask.assistant.overlay.START"
        const val ACTION_STOP = "com.screenask.assistant.overlay.STOP"
        const val ACTION_REVEAL_OVERLAY = "com.screenask.assistant.overlay.REVEAL_OVERLAY"
        const val ACTION_RUN_OPERATION = "com.screenask.assistant.overlay.RUN_OPERATION"
        const val ACTION_RUN_TEXT_OPERATION = "com.screenask.assistant.overlay.RUN_TEXT_OPERATION"
        const val ACTION_RUN_IMAGE_OPERATION = "com.screenask.assistant.overlay.RUN_IMAGE_OPERATION"
        const val ACTION_SHOW_RESULT = "com.screenask.assistant.overlay.SHOW_RESULT"
        const val ACTION_SHOW_ERROR = "com.screenask.assistant.overlay.SHOW_ERROR"
        private const val EXTRA_OPERATION_NAME = "extra_operation_name"
        private const val EXTRA_USER_PROMPT = "extra_user_prompt"
        private const val EXTRA_SELECTED_TEXT = "extra_selected_text"
        private const val EXTRA_IMAGE_URI = "extra_image_uri"
        private const val EXTRA_RESULT_TITLE = "extra_result_title"
        private const val EXTRA_RESULT_SUMMARY = "extra_result_summary"
        private const val EXTRA_RESULT_CONTENT = "extra_result_content"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, OverlayService::class.java).apply { action = ACTION_START })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, OverlayService::class.java).apply { action = ACTION_STOP })
        }

        fun revealOverlay(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OverlayService::class.java).apply { action = ACTION_REVEAL_OVERLAY }
            )
        }

        fun runOperation(context: Context, operation: AssistOperation, userPrompt: String = "") {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OverlayService::class.java).apply {
                    action = ACTION_RUN_OPERATION
                    putExtra(EXTRA_OPERATION_NAME, operation.name)
                    putExtra(EXTRA_USER_PROMPT, userPrompt)
                }
            )
        }

        fun runTextOperation(
            context: Context,
            operation: AssistOperation,
            selectedText: String,
            userPrompt: String = ""
        ) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OverlayService::class.java).apply {
                    action = ACTION_RUN_TEXT_OPERATION
                    putExtra(EXTRA_OPERATION_NAME, operation.name)
                    putExtra(EXTRA_SELECTED_TEXT, selectedText)
                    putExtra(EXTRA_USER_PROMPT, userPrompt)
                }
            )
        }

        fun runImageOperation(
            context: Context,
            operation: AssistOperation,
            imageUri: Uri,
            userPrompt: String = ""
        ) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, OverlayService::class.java).apply {
                    action = ACTION_RUN_IMAGE_OPERATION
                    putExtra(EXTRA_OPERATION_NAME, operation.name)
                    putExtra(EXTRA_IMAGE_URI, imageUri.toString())
                    putExtra(EXTRA_USER_PROMPT, userPrompt)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        }

        fun showSource(context: Context, sourceLabel: String, requestToken: Int? = null) {
            activeInstance?.let { service ->
                service.mainHandler.post {
                    if (requestToken != null && !OverlayAssistCoordinator.isRequestCurrent(requestToken)) return@post
                    service.setPanelStatus(sourceLabel, ScreenAskUi.Tone.Neutral)
                }
            }
        }

        fun isRunning(): Boolean = activeInstance != null

        fun showResult(
            context: Context,
            title: String,
            summary: String,
            content: String,
            canContinue: Boolean = false,
            requestToken: Int? = null
        ) {
            activeInstance?.let { service ->
                service.mainHandler.post {
                    if (requestToken != null && !OverlayAssistCoordinator.isRequestCurrent(requestToken)) return@post
                    service.autoExpandWhenResultReady = true
                    service.showResult(title, summary, content, canContinue)
                }
                return
            }
            if (requestToken != null && !OverlayAssistCoordinator.isRequestCurrent(requestToken)) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_SHOW_RESULT
                putExtra(EXTRA_RESULT_TITLE, title)
                putExtra(EXTRA_RESULT_SUMMARY, summary)
                putExtra(EXTRA_RESULT_CONTENT, content)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }.getOrElse { context.startService(intent) }
        }

        fun showStreamingResult(
            context: Context,
            title: String,
            content: String,
            requestToken: Int? = null
        ) {
            activeInstance?.let { service ->
                service.mainHandler.post {
                    if (requestToken != null && !OverlayAssistCoordinator.isRequestCurrent(requestToken)) return@post
                    service.showStreamingResult(title, content)
                }
            }
        }

        fun showError(
            context: Context,
            summary: String,
            content: String = "",
            requestToken: Int? = null
        ) {
            activeInstance?.let { service ->
                service.mainHandler.post {
                    if (requestToken != null && !OverlayAssistCoordinator.isRequestCurrent(requestToken)) return@post
                    service.autoExpandWhenResultReady = true
                    service.showResult("出错了", summary, content)
                    service.setPanelStatus("本次操作失败", ScreenAskUi.Tone.Danger)
                }
                return
            }
            if (requestToken != null && !OverlayAssistCoordinator.isRequestCurrent(requestToken)) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_SHOW_ERROR
                putExtra(EXTRA_RESULT_SUMMARY, summary)
                putExtra(EXTRA_RESULT_CONTENT, content)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }.getOrElse { context.startService(intent) }
        }
    }
}
