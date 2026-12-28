package app.migmig.vpn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.pow

/**
 * The bird's stage. Empty until the user taps "connect". Then the bird comes running from far away and
 * keeps running until the VPN is really connected. Only then it stops, and the green circle closes
 * around it. Frames are read one at a time into the same memory, and at rest nothing is redrawn.
 */
class ConnectButton(context: Context) : View(context) {
    enum class Mode { EMPTY, RUN, WAIT, ON }

    private val d = resources.displayMetrics.density
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6 * d
        strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.go)
    }
    private val area = RectF()
    private var bitmap: Bitmap? = null
    private var loaded = -1
    private var mode: Mode? = null

    private var way = 0f // 0: at the horizon, 1: in front of the user
    private var alpha = 0f
    private var runMs = 0L
    private var stopMs = 0L // time since the bird stopped, for the smile and the circle
    private var last = 0L

    fun show(next: Mode) {
        if (mode == next) return
        val first = mode == null
        if (next == Mode.RUN && (mode == Mode.EMPTY || first)) way = 0f
        if (next != Mode.ON) stopMs = 0
        // Opened while already connected: show the last picture, not the whole story again.
        if (first && next == Mode.ON) stopMs = LONG_AGO
        if (first && next != Mode.RUN || next == Mode.WAIT) way = 1f
        if (next != Mode.EMPTY) alpha = 1f
        mode = next
        last = 0
        invalidate()
    }

    private fun load(n: Int) {
        if (n == loaded) return
        val o = BitmapFactory.Options().apply {
            inScaled = false
            inMutable = true
            inSampleSize = 1
            inBitmap = bitmap
        }
        bitmap = BitmapFactory.decodeResource(resources, FRAMES[n - FIRST], o)?.apply { setHasMipMap(true) }
        loaded = n
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0L else (now - last).coerceAtMost(120)
        last = now
        var next = 0L // milliseconds until the next picture, 0: nothing moves any more
        val n: Int
        when (mode) {
            Mode.RUN, Mode.ON -> {
                // A fast connection is never held back: the bird simply sprints the rest of the way.
                way = (way + dt / if (mode == Mode.ON) SPRINT_MS else APPROACH_MS).coerceAtMost(1f)
                runMs += dt
                if (mode == Mode.ON && way >= 1f) {
                    stopMs += dt
                    val i = (stopMs / STEP).toInt().coerceAtMost(STOP.size - 1)
                    n = STOP[i]
                    if (i < STOP.size - 1) next = 1
                } else {
                    n = RUN[(runMs / STEP % RUN.size).toInt()]
                    next = 1
                }
            }
            Mode.WAIT -> n = STAND
            else -> { // the bird fades away
                alpha -= dt / 220f
                if (alpha <= 0f || loaded < 0) return
                n = loaded
                next = 1
            }
        }
        load(n)

        // Simple perspective: size and distance from the vanishing point grow together.
        val near = 1 - (1 - way).pow(1.35f)
        val s = 1 / (1 + 11 * (1 - near))
        val size = height.toFloat()
        val farX = width * 0.10f
        val farY = size * 0.42f
        val x = farX + (width / 2f - farX) * s
        val feet = farY + (size * FEET - farY) * s
        val top = feet - size * FEET * s
        area.set(x - size / 2 * s, top, x + size / 2 * s, top + size * s)
        picture.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        bitmap?.let { c.drawBitmap(it, null, area, picture) }

        if (mode == Mode.ON && way >= 1f) {
            val sweep = ((stopMs - RING_AFTER) / RING_MS).coerceIn(0f, 1f)
            val edge = ring.strokeWidth / 2 + 1
            area.set((width - size) / 2 + edge, edge, (width + size) / 2 - edge, size - edge)
            if (sweep > 0f) c.drawArc(area, -90f, 360 * (1 - (1 - sweep).pow(3)), false, ring)
        }
        if (next > 0 && isShown) postInvalidateOnAnimation()
    }

    private companion object {
        const val STEP = 100L // the animation was drawn at 10 pictures a second
        const val LONG_AGO = 60_000L
        const val APPROACH_MS = 2_000f
        const val SPRINT_MS = 650f
        const val RING_AFTER = 350L
        const val RING_MS = 600f
        const val FEET = 0.87f // where the ground is in every picture
        const val FIRST = 4
        const val STAND = 13
        val RUN = (4..11).toList()
        val STOP = (12..29).toList()
        val FRAMES = intArrayOf(
            R.drawable.bird_04, R.drawable.bird_05, R.drawable.bird_06, R.drawable.bird_07,
            R.drawable.bird_08, R.drawable.bird_09, R.drawable.bird_10, R.drawable.bird_11,
            R.drawable.bird_12, R.drawable.bird_13, R.drawable.bird_14, R.drawable.bird_15,
            R.drawable.bird_16, R.drawable.bird_17, R.drawable.bird_18, R.drawable.bird_19,
            R.drawable.bird_20, R.drawable.bird_21, R.drawable.bird_22, R.drawable.bird_23,
            R.drawable.bird_24, R.drawable.bird_25, R.drawable.bird_26, R.drawable.bird_27,
            R.drawable.bird_28, R.drawable.bird_29,
        )
    }
}
