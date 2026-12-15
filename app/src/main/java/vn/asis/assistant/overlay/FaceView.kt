package vn.asis.assistant.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.animation.LinearInterpolator
import vn.asis.core.common.Expression
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class FaceView(context: Context) : View(context) {

    private var expression: Expression = Expression.NORMAL
    private var preBlinkExpression: Expression = Expression.NORMAL
    private var inactive: Boolean = false

    private var eyeOpenness: Float = 1f
    private var speakPhase: Float = 0f
    private var listenPhase: Float = 0f
    private var thinkPhase: Float = 0f
    private var sleepPhase: Float = 0.35f
    private var remindPhase: Float = 0f
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var rmsNormalized: Float = 0f

    private var cachedShaderRadius: Float = -1f
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(48, 0, 0, 0)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private val eyeWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#263238")
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val darkStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#263238")
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 255, 112, 112)
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#263238")
    }
    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#29B6F6")
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#78909C")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#37474F")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val rectTmp = RectF()
    private val pathTmp = Path()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var blinkAnimator: ValueAnimator? = null
    private var modeAnimator: ValueAnimator? = null

    private val blinkRunnable = object : Runnable {
        override fun run() {
            val interactive = powerManager?.isInteractive ?: true
            if (interactive && isAttachedToWindow && !inactive && shouldAutoBlink(expression)) {
                triggerBlink()
            }
            scheduleNextBlink()
        }
    }

    fun setExpression(newExpression: Expression) {
        if (newExpression == Expression.BLINK) {
            if (expression != Expression.BLINK) {
                preBlinkExpression = expression
            }
            triggerBlink()
            return
        }
        if (expression == newExpression) return
        expression = newExpression
        preBlinkExpression = newExpression
        updateAnimators()
        invalidate()
    }

    fun setRmsLevel(db: Float) {
        val clamped = ((db + 2f) / 12f).coerceIn(0f, 1f)
        rmsNormalized = rmsNormalized * 0.7f + clamped * 0.3f
        if (expression == Expression.LISTENING && modeAnimator?.isRunning != true) {
            invalidate()
        }
    }

    fun setInactive(isInactive: Boolean) {
        if (inactive == isInactive) return
        inactive = isInactive
        updateAnimators()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimators()
        scheduleNextBlink()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mainHandler.removeCallbacks(blinkRunnable)
        blinkAnimator?.cancel()
        blinkAnimator = null
        modeAnimator?.cancel()
        modeAnimator = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedShaderRadius = -1f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) * 0.39f
        if (radius <= 0f) return

        val effective = if (inactive) Expression.SLEEPY else expression

        if (effective == Expression.LISTENING) {
            drawListeningWaves(canvas, cx, cy, radius)
        }

        // Soft drop shadow (keeps hardware acceleration active)
        canvas.drawCircle(cx, cy + radius * 0.08f, radius * 1.03f, shadowPaint)

        // Face gradient circle
        if (cachedShaderRadius != radius) {
            cachedShaderRadius = radius
            facePaint.shader = RadialGradient(
                cx - radius * 0.28f,
                cy - radius * 0.3f,
                radius * 1.45f,
                intArrayOf(
                    Color.parseColor("#FFE082"),
                    Color.parseColor("#FFB74D"),
                    Color.parseColor("#FB8C00")
                ),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, radius, facePaint)

        borderPaint.strokeWidth = (radius * 0.07f).coerceAtLeast(2f)
        canvas.drawCircle(cx, cy, radius, borderPaint)

        when (effective) {
            Expression.NORMAL, Expression.BLINK -> drawNormalFace(canvas, cx, cy, radius, eyeScale = 1f)
            Expression.HAPPY -> drawHappyFace(canvas, cx, cy, radius)
            Expression.LISTENING -> drawNormalFace(canvas, cx, cy, radius, eyeScale = 1.15f + rmsNormalized * 0.1f)
            Expression.THINKING -> drawThinkingFace(canvas, cx, cy, radius)
            Expression.SPEAKING -> drawSpeakingFace(canvas, cx, cy, radius)
            Expression.SLEEPY -> drawSleepyFace(canvas, cx, cy, radius)
            Expression.SAD -> drawSadFace(canvas, cx, cy, radius)
            Expression.REMINDING -> drawRemindingFace(canvas, cx, cy, radius)
        }

        if (inactive) {
            val badgeR = radius * 0.22f
            val bx = cx + radius * 0.68f
            val by = cy + radius * 0.68f
            canvas.drawCircle(bx, by, badgeR * 1.25f, eyeWhitePaint)
            canvas.drawCircle(bx, by, badgeR, badgePaint)
        }
    }

    private fun drawListeningWaves(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val stroke = radius * 0.06f
        wavePaint.strokeWidth = stroke
        for (i in 0..1) {
            val phase = (listenPhase + i * 0.5f) % 1f
            val waveR = radius * (1.03f + phase * (0.18f + rmsNormalized * 0.14f))
            val alpha = ((1f - phase) * (120 + rmsNormalized * 110)).toInt().coerceIn(0, 230)
            wavePaint.color = Color.argb(alpha, 255, 167, 38)
            canvas.drawCircle(cx, cy, waveR, wavePaint)
        }
    }

    private fun drawNormalFace(canvas: Canvas, cx: Float, cy: Float, r: Float, eyeScale: Float) {
        val eyeXOffset = r * 0.34f
        val eyeY = cy - r * 0.08f
        val eyeW = r * 0.16f * eyeScale
        val eyeH = r * 0.21f * eyeScale * eyeOpenness

        drawStandardEye(canvas, cx - eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = false)
        drawStandardEye(canvas, cx + eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = false)

        darkStrokePaint.strokeWidth = r * 0.085f
        rectTmp.set(cx - r * 0.25f, cy + r * 0.12f, cx + r * 0.25f, cy + r * 0.42f)
        canvas.drawArc(rectTmp, 20f, 140f, false, darkStrokePaint)
    }

    private fun drawHappyFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val eyeXOffset = r * 0.34f
        val eyeY = cy - r * 0.06f
        darkStrokePaint.strokeWidth = r * 0.09f

        // Happy "^ ^" arc eyes
        rectTmp.set(cx - eyeXOffset - r * 0.14f, eyeY - r * 0.1f, cx - eyeXOffset + r * 0.14f, eyeY + r * 0.14f)
        canvas.drawArc(rectTmp, 200f, 140f, false, darkStrokePaint)
        rectTmp.set(cx + eyeXOffset - r * 0.14f, eyeY - r * 0.1f, cx + eyeXOffset + r * 0.14f, eyeY + r * 0.14f)
        canvas.drawArc(rectTmp, 200f, 140f, false, darkStrokePaint)

        // Rosy cheeks
        canvas.drawCircle(cx - r * 0.52f, cy + r * 0.12f, r * 0.13f, blushPaint)
        canvas.drawCircle(cx + r * 0.52f, cy + r * 0.12f, r * 0.13f, blushPaint)

        // Big smile
        rectTmp.set(cx - r * 0.32f, cy + r * 0.08f, cx + r * 0.32f, cy + r * 0.5f)
        canvas.drawArc(rectTmp, 15f, 150f, false, darkStrokePaint)
    }

    private fun drawThinkingFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val eyeXOffset = r * 0.34f
        val eyeY = cy - r * 0.08f
        val eyeW = r * 0.17f
        val eyeH = r * 0.21f * eyeOpenness

        drawStandardEye(canvas, cx - eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = true)
        drawStandardEye(canvas, cx + eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = true)

        darkStrokePaint.strokeWidth = r * 0.08f
        canvas.drawLine(cx - r * 0.16f, cy + r * 0.32f, cx + r * 0.16f, cy + r * 0.29f, darkStrokePaint)

        // 3 bouncing dots above head
        val dotR = r * 0.07f
        for (i in 0..2) {
            val offsetPhase = ((thinkPhase - i * 0.55f) % 3f + 3f) % 3f
            val lift = if (offsetPhase < 1f) sin(offsetPhase * PI).toFloat() * r * 0.12f else 0f
            val dx = cx + (i - 1) * r * 0.22f
            val dy = cy - r * 0.65f - lift
            canvas.drawCircle(dx, dy, dotR, dotPaint)
        }
    }

    private fun drawSpeakingFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val eyeXOffset = r * 0.34f
        val eyeY = cy - r * 0.1f
        val eyeW = r * 0.16f
        val eyeH = r * 0.2f * eyeOpenness

        drawStandardEye(canvas, cx - eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = false)
        drawStandardEye(canvas, cx + eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = false)

        val openness = 0.25f + 0.75f * kotlin.math.abs(sin(speakPhase * PI)).toFloat()
        val mouthW = r * 0.24f
        val mouthH = r * (0.07f + 0.16f * openness)
        rectTmp.set(cx - mouthW, cy + r * 0.26f - mouthH, cx + mouthW, cy + r * 0.26f + mouthH)
        canvas.drawOval(rectTmp, darkPaint)
    }

    private fun drawSleepyFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val eyeXOffset = r * 0.34f
        val eyeY = cy - r * 0.04f
        darkStrokePaint.strokeWidth = r * 0.085f

        rectTmp.set(cx - eyeXOffset - r * 0.15f, eyeY - r * 0.08f, cx - eyeXOffset + r * 0.15f, eyeY + r * 0.12f)
        canvas.drawArc(rectTmp, 15f, 150f, false, darkStrokePaint)
        rectTmp.set(cx + eyeXOffset - r * 0.15f, eyeY - r * 0.08f, cx + eyeXOffset + r * 0.15f, eyeY + r * 0.12f)
        canvas.drawArc(rectTmp, 15f, 150f, false, darkStrokePaint)

        // Small round mouth
        canvas.drawCircle(cx, cy + r * 0.32f, r * 0.09f, darkPaint)

        // Drifting "z"
        textPaint.textSize = r * 0.34f
        textPaint.alpha = ((1f - sleepPhase) * 230).toInt().coerceIn(20, 230)
        canvas.drawText("z", cx + r * (0.45f + sleepPhase * 0.18f), cy - r * (0.42f + sleepPhase * 0.22f), textPaint)
        textPaint.alpha = 255
    }

    private fun drawSadFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val eyeXOffset = r * 0.34f
        val eyeY = cy - r * 0.04f
        val eyeW = r * 0.15f
        val eyeH = r * 0.16f

        drawStandardEye(canvas, cx - eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = false)
        drawStandardEye(canvas, cx + eyeXOffset, eyeY, eyeW, eyeH, lookUpRight = false)

        // Slanted worried eyebrows
        darkStrokePaint.strokeWidth = r * 0.07f
        canvas.drawLine(cx - eyeXOffset - r * 0.14f, eyeY - r * 0.2f, cx - eyeXOffset + r * 0.12f, eyeY - r * 0.28f, darkStrokePaint)
        canvas.drawLine(cx + eyeXOffset - r * 0.12f, eyeY - r * 0.28f, cx + eyeXOffset + r * 0.14f, eyeY - r * 0.2f, darkStrokePaint)

        // Sad frown
        rectTmp.set(cx - r * 0.24f, cy + r * 0.26f, cx + r * 0.24f, cy + r * 0.56f)
        canvas.drawArc(rectTmp, 200f, 140f, false, darkStrokePaint)
    }

    private fun drawRemindingFace(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        drawNormalFace(canvas, cx, cy, r, eyeScale = 1f)

        // Blinking blue eye-care droplet beside face
        val alpha = (110 + (remindPhase * 145)).toInt().coerceIn(0, 255)
        waterPaint.alpha = alpha
        val dropX = cx + r * 0.72f
        val dropY = cy - r * 0.42f
        val dropR = r * 0.14f
        pathTmp.reset()
        pathTmp.moveTo(dropX, dropY - dropR * 1.4f)
        pathTmp.quadTo(dropX + dropR * 1.2f, dropY + dropR * 0.3f, dropX, dropY + dropR)
        pathTmp.quadTo(dropX - dropR * 1.2f, dropY + dropR * 0.3f, dropX, dropY - dropR * 1.4f)
        pathTmp.close()
        canvas.drawPath(pathTmp, waterPaint)
    }

    private fun drawStandardEye(
        canvas: Canvas,
        ex: Float,
        ey: Float,
        ew: Float,
        eh: Float,
        lookUpRight: Boolean
    ) {
        rectTmp.set(ex - ew, ey - eh, ex + ew, ey + eh)
        canvas.drawOval(rectTmp, eyeWhitePaint)

        if (eh > ew * 0.35f) {
            val px = ex + if (lookUpRight) ew * 0.28f else 0f
            val py = ey - if (lookUpRight) eh * 0.25f else 0f
            val pr = min(ew, eh) * 0.65f
            canvas.drawCircle(px, py, pr, darkPaint)
            canvas.drawCircle(px - pr * 0.32f, py - pr * 0.32f, pr * 0.28f, eyeWhitePaint)
        }
    }

    private fun shouldAutoBlink(exp: Expression): Boolean {
        return exp == Expression.NORMAL ||
            exp == Expression.HAPPY ||
            exp == Expression.LISTENING ||
            exp == Expression.THINKING
    }

    private fun scheduleNextBlink() {
        mainHandler.removeCallbacks(blinkRunnable)
        val delay = Random.nextLong(3000L, 6000L)
        mainHandler.postDelayed(blinkRunnable, delay)
    }

    private fun triggerBlink() {
        if (blinkAnimator?.isRunning == true) return
        blinkAnimator = ValueAnimator.ofFloat(1f, 0.08f, 1f).apply {
            duration = 160L
            addUpdateListener {
                eyeOpenness = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    eyeOpenness = 1f
                    if (expression == Expression.BLINK) {
                        expression = preBlinkExpression
                    }
                    invalidate()
                }
            })
            start()
        }
    }

    private fun updateAnimators() {
        modeAnimator?.cancel()
        modeAnimator = null
        if (!isAttachedToWindow) return

        val effective = if (inactive) Expression.SLEEPY else expression
        modeAnimator = when (effective) {
            Expression.SPEAKING -> ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 180L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    speakPhase = it.animatedValue as Float
                    invalidate()
                }
            }
            Expression.LISTENING -> ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    listenPhase = it.animatedValue as Float
                    invalidate()
                }
            }
            Expression.THINKING -> ValueAnimator.ofFloat(0f, 3f).apply {
                duration = 900L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    thinkPhase = it.animatedValue as Float
                    invalidate()
                }
            }
            Expression.REMINDING -> ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 700L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener {
                    remindPhase = it.animatedValue as Float
                    invalidate()
                }
            }
            else -> {
                sleepPhase = 0.35f
                null
            }
        }?.also { it.start() }
    }
}
