package app.migmig.vpn

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.widget.Button

/** The one big button. Yellow: tap to go. Turning ring: working. Green ring: connected. */
class ConnectButton(context: Context) : View(context) {
    enum class Mode { READY, BUSY, ON }

    private val d = resources.displayMetrics.density
    private val asphalt = context.getColor(R.color.asphalt)
    private val lane = context.getColor(R.color.lane)
    private val go = context.getColor(R.color.go)
    private val line = context.getColor(R.color.line)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7 * d
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 25 * resources.displayMetrics.scaledDensity
    }
    private val chevrons = Path()
    private val evaluator = ArgbEvaluator()
    private var fillColor = lane
    private var ringColor = lane
    private var inkColor = asphalt
    private var change: ValueAnimator? = null
    private var mode: Mode? = null

    var label = ""
        set(v) {
            field = v
            contentDescription = v
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = true
    }

    fun show(next: Mode) {
        if (mode == next) return
        val first = mode == null
        mode = next
        val from = intArrayOf(fillColor, ringColor, inkColor)
        val to = when (next) {
            Mode.READY -> intArrayOf(lane, lane, asphalt)
            Mode.BUSY -> intArrayOf(asphalt, lane, line)
            Mode.ON -> intArrayOf(asphalt, go, line)
        }
        change?.cancel()
        change = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (first) 0 else 280
            addUpdateListener {
                val f = it.animatedValue as Float
                fillColor = evaluator.evaluate(f, from[0], to[0]) as Int
                ringColor = evaluator.evaluate(f, from[1], to[1]) as Int
                inkColor = evaluator.evaluate(f, from[2], to[2]) as Int
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val scale = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> 0.95f
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 1f
            else -> return super.onTouchEvent(e)
        }
        animate().scaleX(scale).scaleY(scale).setDuration(110).start()
        return super.onTouchEvent(e)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - ring.strokeWidth
        fill.color = fillColor
        c.drawCircle(cx, cy, r, fill)
        ring.color = ringColor
        if (mode == Mode.BUSY) {
            ring.alpha = 60
            c.drawCircle(cx, cy, r, ring)
            ring.alpha = 255
            val a = (android.os.SystemClock.uptimeMillis() % 1100) / 1100f * 360
            c.drawArc(cx - r, cy - r, cx + r, cy + r, a, 80f, false, ring)
            if (isShown) postInvalidateOnAnimation()
        } else {
            c.drawCircle(cx, cy, r, ring)
        }
        fill.color = inkColor
        chevron(c, cx - 27 * d, cy - 42 * d)
        chevron(c, cx - 3 * d, cy - 42 * d)
        text.color = inkColor
        // Shrinks the label when the phone uses very large fonts.
        val w = text.measureText(label)
        val fit = minOf(1f, 1.6f * r / maxOf(w, 1f))
        c.save()
        c.translate(cx, cy + 38 * d)
        c.scale(fit, fit)
        c.drawText(label, 0f, 0f, text)
        c.restore()
    }

    private fun chevron(c: Canvas, x: Float, y: Float) {
        val h = 40 * d
        chevrons.rewind()
        chevrons.moveTo(x, y)
        chevrons.lineTo(x + 13 * d, y)
        chevrons.lineTo(x + 30 * d, y + h / 2)
        chevrons.lineTo(x + 13 * d, y + h)
        chevrons.lineTo(x, y + h)
        chevrons.lineTo(x + 17 * d, y + h / 2)
        chevrons.close()
        c.drawPath(chevrons, fill)
    }
}
