package app.migmig.vpn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/** The MigMig title, in the colors of the current [Look]. Its pulse races while connecting, beats once more when connected, and then rests. */
class TitleView(context: Context) : View(context) {
    private val word = context.getDrawable(R.drawable.title)!!.mutate()
    private val line = context.getDrawable(R.drawable.title_line)!!.mutate()
    private val wind = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var start = 0L

    var racing = false
        set(v) {
            if (field == v) return
            field = v
            start = SystemClock.uptimeMillis()
            invalidate()
        }

    fun paint(look: Look) {
        word.setTint(look.letters)
        line.setTint(look.lines)
        wind.color = look.lines
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(word.intrinsicWidth, word.intrinsicHeight)

    override fun onDraw(c: Canvas) {
        val t = SystemClock.uptimeMillis() - start
        val k = width / W
        val beating = racing || start > 0 && t < BEAT_MS
        val p = (t % BEAT_MS) / BEAT_MS.toFloat()
        // Two knocks, the second one softer, like a heart.
        val beat = if (!beating) 0f else knock(p, 0f, 0.26f) + 0.55f * knock(p, 0.28f, 0.26f)
        val s = 1 + 0.055f * beat
        c.save()
        c.scale(s, s, width * 0.55f, height * 0.62f)
        word.setBounds(0, 0, width, height)
        word.draw(c)
        c.restore()
        line.setBounds(0, 0, width, height)
        line.draw(c)

        for ((i, w) in WIND.withIndex()) {
            val f = if (racing) (t / 520f + i * 0.37f) % 1f else 0f
            val x = w[0] + if (racing) 12 - 24 * f else 0f
            wind.alpha = if (racing) (255 * sin(f * PI)).toInt() else 255
            path.rewind()
            path.moveTo((x + w[2]) * k, (w[1] - 1.75f) * k)
            path.lineTo(x * k, w[1] * k)
            path.lineTo((x + w[2]) * k, (w[1] + 1.75f) * k)
            path.close()
            c.drawPath(path, wind)
        }
        if (beating && isShown) postInvalidateOnAnimation()
    }

    private fun knock(p: Float, from: Float, length: Float): Float {
        val x = (p - from) / length
        return if (x <= 0 || x >= 1) 0f else sin(x * PI).toFloat()
    }

    private companion object {
        const val W = 251f
        const val BEAT_MS = 720L
        /** x, y and length of the wind lines, in the drawing's own units. */
        val WIND = arrayOf(floatArrayOf(12f, 18f, 36f), floatArrayOf(4f, 32f, 44f), floatArrayOf(16f, 45f, 30f))
    }
}
