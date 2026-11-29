package ws.pomelo.swiftrecorder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.log10
import kotlin.math.max

/** Scrolling bar waveform; feed it MediaRecorder.getMaxAmplitude() values via [addAmplitude]. */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val barWidth = 3f * density
    private val barGap = 3f * density
    private val minBarHeight = 3f * density
    private val levels = ArrayDeque<Float>()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformView, androidx.appcompat.R.attr.colorPrimary)
        strokeWidth = barWidth
        strokeCap = Paint.Cap.ROUND
    }

    private val capacity: Int
        get() = max(1, (width / (barWidth + barGap)).toInt())

    /** [amplitude] is a raw 0..32767 peak; converted to a 0..1 level on a ~50 dB scale. */
    fun addAmplitude(amplitude: Int) {
        val level = if (amplitude <= 0) 0f else {
            val db = 20 * log10(amplitude / 32767f)
            ((db + 50f) / 50f).coerceIn(0f, 1f)
        }
        levels.addLast(level)
        while (levels.size > capacity) levels.removeFirst()
        invalidate()
    }

    fun clear() {
        levels.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val centerY = height / 2f
        val maxHalf = (height - barWidth) / 2f
        val step = barWidth + barGap
        val slots = capacity
        // Newest bar on the right; empty slots render as dim dots so the track is visible.
        for (i in 0 until slots) {
            val idx = levels.size - slots + i
            val level = if (idx >= 0) levels[idx] else 0f
            val half = max(minBarHeight / 2f, level * maxHalf)
            paint.alpha = if (idx >= 0) 255 else 70
            val x = width - (slots - i) * step + step / 2f
            canvas.drawLine(x, centerY - half, x, centerY + half, paint)
        }
    }
}
