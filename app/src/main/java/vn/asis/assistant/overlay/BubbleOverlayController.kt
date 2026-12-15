package vn.asis.assistant.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.asis.core.common.AsisLog
import vn.asis.core.common.Expression
import vn.asis.core.data.SettingsRepository
import kotlin.math.abs

class BubbleOverlayController(
    private val context: Context,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val onTap: () -> Unit,
    private val onCameraAsk: () -> Unit = {},
    private val onOpenSettings: () -> Unit,
    private val onStopAssistant: () -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val bubbleSizePx = (84 * density).toInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

    private val faceView = FaceView(context)
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleAdded = false
    private var hiddenTemporarily = false

    private var speechView: TextView? = null
    private var speechParams: WindowManager.LayoutParams? = null
    private var speechAdded = false
    private var lastShownText: String = ""
    private var lastMeasuredW: Int = -1
    private var lastMeasuredH: Int = -1
    private var lastSpeechPublishMs: Long = 0L
    private var pendingText: String? = null
    private var pendingAutoHideMs: Long? = null
    private val hideSpeechRunnable = Runnable { hideText() }
    private val flushSpeechRunnable = Runnable {
        val text = pendingText ?: return@Runnable
        val autoHide = pendingAutoHideMs
        pendingText = null
        applySpeechText(text, autoHide)
    }

    private var menuView: LinearLayout? = null
    private var menuAdded = false
    private val hideMenuRunnable = Runnable { dismissMenu() }

    private val restoreAfter30MinRunnable = Runnable {
        hiddenTemporarily = false
        show()
    }

    private var snapAnimator: ValueAnimator? = null

    init {
        setupTouchHandling()
    }

    fun isVisible(): Boolean = bubbleAdded

    fun show() {
        mainHandler.post {
            mainHandler.removeCallbacks(restoreAfter30MinRunnable)
            hiddenTemporarily = false
            if (bubbleAdded) return@post

            scope.launch {
                val savedX = settings.bubbleX.first()
                val savedY = settings.bubbleY.first()
                mainHandler.post {
                    if (bubbleAdded) return@post
                    val (screenW, screenH) = screenBounds()
                    val initX = if (savedX >= 0) savedX.coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
                    else (screenW - bubbleSizePx).coerceAtLeast(0)
                    val initY = if (savedY >= 0) savedY.coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
                    else (screenH / 3).coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))

                    val params = WindowManager.LayoutParams(
                        bubbleSizePx,
                        bubbleSizePx,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = initX
                        y = initY
                    }
                    bubbleParams = params
                    try {
                        windowManager.addView(faceView, params)
                        bubbleAdded = true
                    } catch (t: Throwable) {
                        AsisLog.e("Failed to add bubble overlay", t)
                    }
                }
            }
        }
    }

    fun hide() {
        mainHandler.post {
            dismissMenu()
            hideTextInternal()
            if (!bubbleAdded) return@post
            try {
                windowManager.removeView(faceView)
            } catch (t: IllegalArgumentException) {
                AsisLog.w("Bubble already removed", t)
            }
            bubbleAdded = false
        }
    }

    fun toggle() {
        if (bubbleAdded) hide() else show()
    }

    fun setExpression(expression: Expression) {
        mainHandler.post { faceView.setExpression(expression) }
    }

    fun setRms(db: Float) {
        mainHandler.post { faceView.setRmsLevel(db) }
    }

    fun setInactive(inactive: Boolean) {
        mainHandler.post { faceView.setInactive(inactive) }
    }

    fun showText(text: String, autoHideMs: Long? = 5000L) {
        mainHandler.post {
            if (!bubbleAdded) {
                mainHandler.removeCallbacks(flushSpeechRunnable)
                pendingText = null
                return@post
            }
            val now = android.os.SystemClock.uptimeMillis()
            val elapsed = now - lastSpeechPublishMs
            if (!speechAdded || autoHideMs != null || elapsed >= SPEECH_THROTTLE_MS) {
                mainHandler.removeCallbacks(flushSpeechRunnable)
                pendingText = null
                applySpeechText(text, autoHideMs)
            } else {
                pendingText = text
                pendingAutoHideMs = autoHideMs
                mainHandler.removeCallbacks(flushSpeechRunnable)
                mainHandler.postDelayed(flushSpeechRunnable, SPEECH_THROTTLE_MS - elapsed)
            }
        }
    }

    private fun applySpeechText(text: String, autoHideMs: Long?) {
        if (!bubbleAdded) return
        lastSpeechPublishMs = android.os.SystemClock.uptimeMillis()
        mainHandler.removeCallbacks(hideSpeechRunnable)

        if (speechAdded && text == lastShownText) {
            if (autoHideMs != null && autoHideMs > 0) {
                mainHandler.postDelayed(hideSpeechRunnable, autoHideMs)
            }
            return
        }
        lastShownText = text

        val view = speechView ?: createSpeechView().also { speechView = it }
        view.text = text

        val maxW = (320 * density).toInt()
        val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(maxW, android.view.View.MeasureSpec.AT_MOST)
        val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)

        val params = speechParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }.also { speechParams = it }

        val measuredW = view.measuredWidth
        val measuredH = view.measuredHeight

        try {
            if (!speechAdded) {
                updateSpeechPosition(params, measuredW, measuredH)
                windowManager.addView(view, params)
                speechAdded = true
                lastMeasuredW = measuredW
                lastMeasuredH = measuredH
            } else if (measuredW != lastMeasuredW || measuredH != lastMeasuredH) {
                updateSpeechPosition(params, measuredW, measuredH)
                windowManager.updateViewLayout(view, params)
                lastMeasuredW = measuredW
                lastMeasuredH = measuredH
            }
        } catch (t: Throwable) {
            AsisLog.w("Speech bubble update failed", t)
        }

        if (autoHideMs != null && autoHideMs > 0) {
            mainHandler.postDelayed(hideSpeechRunnable, autoHideMs)
        }
    }

    fun hideText() {
        mainHandler.post { hideTextInternal() }
    }

    fun onConfigurationChanged() {
        mainHandler.post {
            val params = bubbleParams ?: return@post
            if (!bubbleAdded) return@post
            val (screenW, screenH) = screenBounds()
            val clampedX = if (params.x + bubbleSizePx / 2 < screenW / 2) 0 else (screenW - bubbleSizePx).coerceAtLeast(0)
            val clampedY = params.y.coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(faceView, params)
                repositionSpeechIfVisible()
            } catch (_: Throwable) {
            }
        }
    }

    fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
        snapAnimator?.cancel()
        dismissMenuImmediate()
        hideTextInternal()
        if (bubbleAdded) {
            try {
                windowManager.removeView(faceView)
            } catch (_: Throwable) {
            }
            bubbleAdded = false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchHandling() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false

        val longPressRunnable = Runnable {
            longPressed = true
            showQuickMenu()
        }

        faceView.setOnTouchListener { _, event ->
            val params = bubbleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    longPressed = false
                    mainHandler.postDelayed(longPressRunnable, longPressTimeout)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                        dismissMenu()
                    }
                    if (dragging) {
                        val (screenW, screenH) = screenBounds()
                        params.x = (startX + dx).coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
                        params.y = (startY + dy).coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
                        try {
                            if (bubbleAdded) {
                                windowManager.updateViewLayout(faceView, params)
                                repositionSpeechIfVisible()
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        snapToNearestEdge(params)
                    } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapToNearestEdge(params: WindowManager.LayoutParams) {
        val (screenW, screenH) = screenBounds()
        val targetX = if (params.x + bubbleSizePx / 2 < screenW / 2) 0 else (screenW - bubbleSizePx).coerceAtLeast(0)
        val clampedY = params.y.coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
        params.y = clampedY
        val startX = params.x
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                params.x = it.animatedValue as Int
                try {
                    if (bubbleAdded) {
                        windowManager.updateViewLayout(faceView, params)
                        repositionSpeechIfVisible()
                    }
                } catch (_: Throwable) {
                }
            }
            start()
        }
        scope.launch {
            settings.setBubblePosition(targetX, clampedY)
        }
    }

    private fun createSpeechView(): TextView {
        val padH = (14 * density).toInt()
        val padV = (10 * density).toInt()
        val bg = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = 16 * density
            setStroke((1 * density).toInt().coerceAtLeast(1), Color.parseColor("#E0E0E0"))
        }
        return TextView(context).apply {
            background = bg
            setTextColor(Color.parseColor("#212121"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxWidth = (320 * density).toInt()
            setPadding(padH, padV, padH, padV)
            elevation = 6 * density
        }
    }

    private fun updateSpeechPosition(params: WindowManager.LayoutParams, width: Int, height: Int) {
        val bParams = bubbleParams ?: return
        val (screenW, screenH) = screenBounds()
        val margin = (8 * density).toInt()
        val bubbleOnRight = bParams.x + bubbleSizePx / 2 >= screenW / 2
        params.x = if (bubbleOnRight) {
            (bParams.x - width - margin).coerceAtLeast(margin)
        } else {
            (bParams.x + bubbleSizePx + margin).coerceAtMost((screenW - width - margin).coerceAtLeast(margin))
        }
        params.y = (bParams.y + (bubbleSizePx - height) / 2)
            .coerceIn(margin, (screenH - height - margin).coerceAtLeast(margin))
    }

    private fun repositionSpeechIfVisible() {
        val view = speechView ?: return
        val params = speechParams ?: return
        if (!speechAdded) return
        updateSpeechPosition(params, view.width.coerceAtLeast(view.measuredWidth), view.height.coerceAtLeast(view.measuredHeight))
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun hideTextInternal() {
        mainHandler.removeCallbacks(hideSpeechRunnable)
        mainHandler.removeCallbacks(flushSpeechRunnable)
        pendingText = null
        lastShownText = ""
        lastMeasuredW = -1
        lastMeasuredH = -1
        val view = speechView ?: return
        if (!speechAdded) return
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        }
        speechAdded = false
    }

    private fun showQuickMenu() {
        dismissMenuImmediate()
        val bParams = bubbleParams ?: return
        if (!bubbleAdded) return

        val pad = (8 * density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16 * density
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.parseColor("#E0E0E0"))
            }
            elevation = 8 * density
        }

        fun addItem(label: String, colorHex: String = "#212121", action: () -> Unit) {
            val tv = TextView(context).apply {
                text = label
                setTextColor(Color.parseColor(colorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
                setOnClickListener {
                    dismissMenu()
                    action()
                }
            }
            container.addView(tv)
        }

        addItem("📷 Hỏi qua Camera", "#1565C0") { onCameraAsk() }
        addItem("Cài đặt") { onOpenSettings() }
        addItem("Ẩn 30 phút") {
            hiddenTemporarily = true
            hide()
            mainHandler.postDelayed(restoreAfter30MinRunnable, 30 * 60 * 1000L)
        }
        addItem("Tắt trợ lý", "#C62828") { onStopAssistant() }

        container.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        )

        val (screenW, screenH) = screenBounds()
        val margin = (10 * density).toInt()
        val bubbleOnRight = bParams.x + bubbleSizePx / 2 >= screenW / 2
        val menuX = if (bubbleOnRight) {
            (bParams.x - container.measuredWidth - margin).coerceAtLeast(margin)
        } else {
            (bParams.x + bubbleSizePx + margin).coerceAtMost((screenW - container.measuredWidth - margin).coerceAtLeast(margin))
        }
        val menuY = bParams.y.coerceIn(margin, (screenH - container.measuredHeight - margin).coerceAtLeast(margin))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = menuX
            y = menuY
        }

        container.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                dismissMenu()
                true
            } else {
                false
            }
        }

        try {
            windowManager.addView(container, params)
            menuView = container
            menuAdded = true
            mainHandler.postDelayed(hideMenuRunnable, 6000L)
        } catch (t: Throwable) {
            AsisLog.w("Failed to show quick menu", t)
        }
    }

    private fun dismissMenu() {
        mainHandler.post { dismissMenuImmediate() }
    }

    private fun dismissMenuImmediate() {
        mainHandler.removeCallbacks(hideMenuRunnable)
        val view = menuView ?: return
        if (menuAdded) {
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
            menuAdded = false
        }
        menuView = null
    }

    @Suppress("DEPRECATION")
    private fun screenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    companion object {
        private const val SPEECH_THROTTLE_MS = 100L
    }
}
