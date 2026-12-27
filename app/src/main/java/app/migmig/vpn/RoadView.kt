package app.migmig.vpn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** The lane line behind the button. It moves only while connecting, so it costs no battery at rest. */
class RoadView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val dash = 34 * d
    private val gap = 26 * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 7 * d
        strokeCap = Paint.Cap.BUTT
    }
    private var offset = 0f
    private var last = 0L
    private var speed = 0f

    var lineColor: Int
        get() = paint.color
        set(v) {
            paint.color = v
            invalidate()
        }

    var moving = false
        set(v) {
            if (field == v) return
            field = v
            if (speed == 0f) last = 0
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        if (moving || speed > 0f) {
            val now = System.nanoTime()
            if (last != 0L) {
                val dt = minOf((now - last) / 1e9f, 0.05f)
                // Speeds up and brakes softly, like a car.
                speed = (speed + (if (moving) 500 else -650) * dt).coerceIn(0f, 420f)
                offset = (offset + speed * d * dt) % (dash + gap)
            }
            last = now
        }
        var y = offset - dash - gap
        while (y < height) {
            c.drawLine(width / 2f, y, width / 2f, y + dash, paint)
            y += dash + gap
        }
        if ((moving || speed > 0f) && isShown) postInvalidateOnAnimation()
    }
}
