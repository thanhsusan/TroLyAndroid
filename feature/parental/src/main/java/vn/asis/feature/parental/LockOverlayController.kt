package vn.asis.feature.parental

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import vn.asis.core.common.AsisLog
import vn.asis.core.data.SecretStore

class LockOverlayController(
    private val context: Context,
    private val secretStore: SecretStore,
    private val scope: CoroutineScope,
    private val onParentUnlocked: suspend () -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _isManualLock = MutableStateFlow(false)
    val isManualLock: StateFlow<Boolean> = _isManualLock.asStateFlow()

    private var rootView: FrameLayout? = null
    private var timerTextView: TextView? = null
    private var pinOverlayCard: LinearLayout? = null
    private var pinDotsView: TextView? = null
    private var pinErrorView: TextView? = null

    private var countdownJob: Job? = null
    private var enteredPin = StringBuilder()
    private var failedAttempts = 0
    private var lockoutUntilMs = 0L

    private var titleTapCount = 0
    private var lastTitleTapMs = 0L

    fun show(breakDurationSeconds: Int, manual: Boolean = false) {
        mainHandler.post {
            if (rootView != null) {
                if (manual) _isManualLock.value = true
                return@post
            }
            val totalSeconds = breakDurationSeconds.coerceAtLeast(10)
            val view = buildRootView()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            )

            try {
                windowManager.addView(view, params)
                rootView = view
                _isLocked.value = true
                _isManualLock.value = manual
                startCountdown(totalSeconds)
                AsisLog.i("LockOverlay shown for ${totalSeconds}s manual=$manual")
            } catch (t: Throwable) {
                AsisLog.e("Failed to show LockOverlay", t)
            }
        }
    }

    fun dismiss() {
        mainHandler.post { dismissImmediate() }
    }

    private fun dismissImmediate() {
        countdownJob?.cancel()
        countdownJob = null
        mainHandler.removeCallbacksAndMessages(null)
        enteredPin.clear()
        val view = rootView
        rootView = null
        timerTextView = null
        pinOverlayCard = null
        pinDotsView = null
        pinErrorView = null
        _isLocked.value = false
        _isManualLock.value = false

        if (view != null) {
            try {
                windowManager.removeView(view)
                AsisLog.i("LockOverlay dismissed")
            } catch (_: Throwable) {
            }
        }
    }

    private fun startCountdown(totalSeconds: Int) {
        countdownJob?.cancel()
        countdownJob = scope.launch {
            var remaining = totalSeconds
            while (remaining > 0) {
                val min = remaining / 60
                val sec = remaining % 60
                val formatted = String.format("%02d:%02d", min, sec)
                mainHandler.post { timerTextView?.text = formatted }
                delay(1000L)
                remaining--
            }
            mainHandler.post { dismissImmediate() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRootView(): FrameLayout {
        val root = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.parseColor("#F21B262C"))
            isFocusableInTouchMode = true
            requestFocus()
        }

        val centerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = (28 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val badge = TextView(context).apply {
            text = "ASIS"
            setTextColor(Color.parseColor("#FFB74D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2A3B47"))
                setStroke((2 * density).toInt().coerceAtLeast(1), Color.parseColor("#FFB74D"))
            }
            val size = (78 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                bottomMargin = (20 * density).toInt()
            }
        }

        val titleView = TextView(context).apply {
            text = "Hết giờ chơi rồi, nghỉ mắt thôi!"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val tapTrigger: (View) -> Unit = {
            val now = System.currentTimeMillis()
            if (now - lastTitleTapMs > 2500L) {
                titleTapCount = 1
            } else {
                titleTapCount++
            }
            lastTitleTapMs = now
            if (titleTapCount >= 5) {
                titleTapCount = 0
                openPinPad()
            }
        }
        badge.setOnClickListener(tapTrigger)
        titleView.setOnClickListener(tapTrigger)

        val subtitle = TextView(context).apply {
            text = "Hãy chớp mắt, nhìn ra xa 6 mét và thư giãn đôi mắt nhé."
            setTextColor(Color.parseColor("#CFD8DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * density).toInt()
                bottomMargin = (28 * density).toInt()
            }
        }

        val timer = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.parseColor("#FFE082"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 58f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }.also { timerTextView = it }

        val hint = TextView(context).apply {
            text = "Màn hình sẽ tự mở lại khi hết giờ nghỉ"
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (22 * density).toInt()
            }
        }

        centerCol.addView(badge)
        centerCol.addView(titleView)
        centerCol.addView(subtitle)
        centerCol.addView(timer)
        centerCol.addView(hint)

        val centerParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        root.addView(centerCol, centerParams)

        // Hidden long-press corner (3s) at top-right for parents
        val hiddenCorner = View(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        val holdRunnable = Runnable { openPinPad() }
        hiddenCorner.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mainHandler.postDelayed(holdRunnable, 3000L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(holdRunnable)
                    true
                }
                else -> false
            }
        }
        val cornerSize = (96 * density).toInt()
        root.addView(
            hiddenCorner,
            FrameLayout.LayoutParams(cornerSize, cornerSize, Gravity.TOP or Gravity.END)
        )

        val pinCard = buildPinCard().apply { visibility = View.GONE }.also { pinOverlayCard = it }
        val cardParams = FrameLayout.LayoutParams(
            (320 * density).toInt(),
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        root.addView(pinCard, cardParams)

        return root
    }

    private fun buildPinCard(): LinearLayout {
        val pad = (20 * density).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 20 * density
            }
            elevation = 12 * density
        }

        val header = TextView(context).apply {
            text = "Mở khóa Phụ huynh"
            setTextColor(Color.parseColor("#263238"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
        }

        val dots = TextView(context).apply {
            text = "○  ○  ○  ○"
            setTextColor(Color.parseColor("#EF6C00"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * density).toInt()
                bottomMargin = (6 * density).toInt()
            }
        }.also { pinDotsView = it }

        val err = TextView(context).apply {
            text = ""
            setTextColor(Color.parseColor("#C62828"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }.also { pinErrorView = it }

        val grid = GridLayout(context).apply {
            columnCount = 3
            rowCount = 4
        }

        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "Đóng", "0", "Xóa")
        val btnW = (82 * density).toInt()
        val btnH = (52 * density).toInt()
        val margin = (4 * density).toInt()

        keys.forEach { label ->
            val btn = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(if (label == "Đóng") Color.parseColor("#546E7A") else Color.parseColor("#263238"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length > 1) 14f else 20f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F5F5F5"))
                    cornerRadius = 12 * density
                }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = btnW
                    height = btnH
                    setMargins(margin, margin, margin, margin)
                }
                setOnClickListener { onKeypadClick(label) }
            }
            grid.addView(btn)
        }

        card.addView(header)
        card.addView(dots)
        card.addView(err)
        card.addView(grid)
        return card
    }

    private fun openPinPad() {
        enteredPin.clear()
        refreshPinDots()
        pinOverlayCard?.visibility = View.VISIBLE
        scope.launch {
            val hasPin = secretStore.hasPin()
            mainHandler.post {
                pinErrorView?.text = if (hasPin) "" else "Chưa đặt PIN riêng — mặc định là 0000"
            }
        }
    }

    private fun onKeypadClick(label: String) {
        when (label) {
            "Đóng" -> {
                enteredPin.clear()
                pinOverlayCard?.visibility = View.GONE
            }
            "Xóa" -> {
                if (enteredPin.isNotEmpty()) {
                    enteredPin.deleteCharAt(enteredPin.length - 1)
                    refreshPinDots()
                }
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now < lockoutUntilMs) {
                    val left = ((lockoutUntilMs - now) / 1000L).coerceAtLeast(1)
                    pinErrorView?.text = "Thử sai quá nhiều lần, đợi ${left}s"
                    return
                }
                if (enteredPin.length < 4) {
                    enteredPin.append(label)
                    refreshPinDots()
                    if (enteredPin.length == 4) {
                        val candidate = enteredPin.toString()
                        verifyAndUnlock(candidate)
                    }
                }
            }
        }
    }

    private fun verifyAndUnlock(candidate: String) {
        scope.launch {
            val hasPin = secretStore.hasPin()
            val ok = if (hasPin) secretStore.verifyPin(candidate) else candidate == "0000"
            if (ok) {
                failedAttempts = 0
                lockoutUntilMs = 0L
                onParentUnlocked()
                dismiss()
            } else {
                failedAttempts++
                if (failedAttempts >= 5) {
                    lockoutUntilMs = System.currentTimeMillis() + 60_000L
                    failedAttempts = 0
                }
                mainHandler.post {
                    enteredPin.clear()
                    refreshPinDots()
                    pinErrorView?.text = if (lockoutUntilMs > System.currentTimeMillis()) {
                        "Sai 5 lần, tạm khóa nhập 60 giây"
                    } else {
                        "Mã PIN chưa đúng ($failedAttempts/5)"
                    }
                }
            }
        }
    }

    private fun refreshPinDots() {
        val len = enteredPin.length
        pinDotsView?.text = (0 until 4).joinToString("  ") { idx ->
            if (idx < len) "●" else "○"
        }
    }
}
