package com.screenask.assistant.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.screenask.assistant.ui.ScreenAskUi
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object RegionSelectionOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeController: Controller? = null

    fun show(context: Context, bitmap: Bitmap, callback: (Result<Bitmap>) -> Unit) {
        mainHandler.post {
            activeController?.cancel()
            Controller(context.applicationContext, bitmap, callback).also {
                activeController = it
                it.show()
            }
        }
    }

    fun dismiss() {
        mainHandler.post { activeController?.cancel() }
    }

    private class Controller(
        private val context: Context,
        private val sourceBitmap: Bitmap,
        private val callback: (Result<Bitmap>) -> Unit
    ) {
        private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val completed = AtomicBoolean(false)
        private lateinit var root: FrameLayout
        private lateinit var selectionView: SelectionView

        fun show() {
            root = FrameLayout(context).apply {
                setBackgroundColor(Color.BLACK)
            }
            selectionView = SelectionView(context, sourceBitmap)
            root.addView(
                selectionView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            root.addView(createControls(), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(16)
                rightMargin = dp(16)
                bottomMargin = dp(28)
            })
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            runCatching { windowManager.addView(root, params) }
                .onFailure { finish(Result.failure(it)) }
        }

        fun cancel() {
            finish(Result.failure(RegionSelectionCancelledException()))
        }

        private fun createControls(): View {
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = ScreenAskUi.background(context, ScreenAskUi.Surface, 14, ScreenAskUi.Border)
                val cancel = button("取消") { cancel() }
                val full = button("全屏") { selectionView.selectFullBitmap() }
                val confirm = button("确认选区", primary = true) {
                    val cropped = runCatching {
                        val rect = selectionView.sourceSelectionRect()
                        Bitmap.createBitmap(sourceBitmap, rect.left, rect.top, rect.width(), rect.height())
                    }
                    finish(cropped)
                }
                listOf(cancel, full, confirm).forEachIndexed { index, button ->
                    button.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index > 0) marginStart = dp(6)
                    }
                    addView(button)
                }
            }
        }

        private fun button(label: String, primary: Boolean = false, onClick: () -> Unit): Button {
            return ScreenAskUi.button(
                context,
                label,
                if (primary) ScreenAskUi.ButtonStyle.Primary else ScreenAskUi.ButtonStyle.Secondary,
                onClick
            ).apply { textSize = 13f }
        }

        private fun finish(result: Result<Bitmap>) {
            if (!completed.compareAndSet(false, true)) return
            runCatching {
                if (::root.isInitialized) windowManager.removeViewImmediate(root)
            }
            if (!sourceBitmap.isRecycled) sourceBitmap.recycle()
            if (activeController === this) activeController = null
            callback(result)
        }

        private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
    }

    private class SelectionView(context: Context, private val bitmap: Bitmap) : View(context) {
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dimPaint = Paint().apply { color = 0x9A000000.toInt() }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF19A7A0.toInt() }
        private val displayRect = RectF()
        private val selection = RectF()
        private var dragging: DragTarget = DragTarget.NONE
        private var lastX = 0f
        private var lastY = 0f
        private val minSelection = dp(48).toFloat()
        private val touchRadius = dp(32).toFloat()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val scale = min(w.toFloat() / bitmap.width, h.toFloat() / bitmap.height)
            val drawWidth = bitmap.width * scale
            val drawHeight = bitmap.height * scale
            displayRect.set((w - drawWidth) / 2f, (h - drawHeight) / 2f, (w + drawWidth) / 2f, (h + drawHeight) / 2f)
            selectFullBitmap()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bitmap, null, displayRect, bitmapPaint)
            canvas.drawRect(displayRect.left, displayRect.top, displayRect.right, selection.top, dimPaint)
            canvas.drawRect(displayRect.left, selection.bottom, displayRect.right, displayRect.bottom, dimPaint)
            canvas.drawRect(displayRect.left, selection.top, selection.left, selection.bottom, dimPaint)
            canvas.drawRect(selection.right, selection.top, displayRect.right, selection.bottom, dimPaint)
            canvas.drawRect(selection, borderPaint)
            drawHandle(canvas, selection.left, selection.top)
            drawHandle(canvas, selection.right, selection.top)
            drawHandle(canvas, selection.left, selection.bottom)
            drawHandle(canvas, selection.right, selection.bottom)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = hitTarget(event.x, event.y)
                    if (dragging == DragTarget.NONE) return false
                    lastX = event.x
                    lastY = event.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging == DragTarget.NONE) return false
                    updateSelection(event.x, event.y)
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = DragTarget.NONE
                    performClick()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        fun selectFullBitmap() {
            if (!displayRect.isEmpty) {
                selection.set(displayRect)
                invalidate()
            }
        }

        fun sourceSelectionRect(): Rect {
            val scaleX = bitmap.width / displayRect.width()
            val scaleY = bitmap.height / displayRect.height()
            val left = ((selection.left - displayRect.left) * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
            val top = ((selection.top - displayRect.top) * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
            val right = ((selection.right - displayRect.left) * scaleX).roundToInt().coerceIn(left + 1, bitmap.width)
            val bottom = ((selection.bottom - displayRect.top) * scaleY).roundToInt().coerceIn(top + 1, bitmap.height)
            return Rect(left, top, right, bottom)
        }

        private fun updateSelection(x: Float, y: Float) {
            val clampedX = x.coerceIn(displayRect.left, displayRect.right)
            val clampedY = y.coerceIn(displayRect.top, displayRect.bottom)
            when (dragging) {
                DragTarget.MOVE -> {
                    val dx = clampedX - lastX
                    val dy = clampedY - lastY
                    selection.offset(dx, dy)
                    if (selection.left < displayRect.left) selection.offset(displayRect.left - selection.left, 0f)
                    if (selection.right > displayRect.right) selection.offset(displayRect.right - selection.right, 0f)
                    if (selection.top < displayRect.top) selection.offset(0f, displayRect.top - selection.top)
                    if (selection.bottom > displayRect.bottom) selection.offset(0f, displayRect.bottom - selection.bottom)
                }
                DragTarget.TOP_LEFT -> selection.set(
                    min(clampedX, selection.right - minSelection),
                    min(clampedY, selection.bottom - minSelection),
                    selection.right,
                    selection.bottom
                )
                DragTarget.TOP_RIGHT -> selection.set(
                    selection.left,
                    min(clampedY, selection.bottom - minSelection),
                    max(clampedX, selection.left + minSelection),
                    selection.bottom
                )
                DragTarget.BOTTOM_LEFT -> selection.set(
                    min(clampedX, selection.right - minSelection),
                    selection.top,
                    selection.right,
                    max(clampedY, selection.top + minSelection)
                )
                DragTarget.BOTTOM_RIGHT -> selection.set(
                    selection.left,
                    selection.top,
                    max(clampedX, selection.left + minSelection),
                    max(clampedY, selection.top + minSelection)
                )
                DragTarget.NONE -> Unit
            }
            selection.left = selection.left.coerceIn(displayRect.left, displayRect.right - minSelection)
            selection.top = selection.top.coerceIn(displayRect.top, displayRect.bottom - minSelection)
            selection.right = selection.right.coerceIn(selection.left + minSelection, displayRect.right)
            selection.bottom = selection.bottom.coerceIn(selection.top + minSelection, displayRect.bottom)
        }

        private fun hitTarget(x: Float, y: Float): DragTarget {
            fun near(px: Float, py: Float): Boolean = abs(x - px) <= touchRadius && abs(y - py) <= touchRadius
            return when {
                near(selection.left, selection.top) -> DragTarget.TOP_LEFT
                near(selection.right, selection.top) -> DragTarget.TOP_RIGHT
                near(selection.left, selection.bottom) -> DragTarget.BOTTOM_LEFT
                near(selection.right, selection.bottom) -> DragTarget.BOTTOM_RIGHT
                selection.contains(x, y) -> DragTarget.MOVE
                else -> DragTarget.NONE
            }
        }

        private fun drawHandle(canvas: Canvas, x: Float, y: Float) {
            canvas.drawCircle(x, y, dp(7).toFloat(), handlePaint)
        }

        private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

        private enum class DragTarget {
            NONE,
            MOVE,
            TOP_LEFT,
            TOP_RIGHT,
            BOTTOM_LEFT,
            BOTTOM_RIGHT
        }
    }
}

class RegionSelectionCancelledException : IllegalStateException("已取消区域选择")
