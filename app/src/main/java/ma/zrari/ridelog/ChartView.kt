package ma.zrari.ridelog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.max

/** Simple bar chart (labels + values) or line chart (speed over a ride). */
class ChartView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var bars: List<Pair<String, Float>> = emptyList()
        set(v) { field = v; invalidate() }

    var line: FloatArray? = null
        set(v) { field = v; invalidate() }

    var unit = ""

    private val accent = Color.parseColor("#FF5A1F")
    private val density = resources.displayMetrics.density
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent; style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent; alpha = 40 }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density; textAlign = Paint.Align.CENTER
    }
    private val gridPaint = Paint().apply { strokeWidth = 1f }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (170 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ink = currentInk()
        textPaint.color = ink
        gridPaint.color = ink
        gridPaint.alpha = 50
        val l = line
        if (l != null && l.size > 1) drawLine(canvas, l) else if (bars.isNotEmpty()) drawBars(canvas)
    }

    private fun currentInk(): Int {
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return if (night) Color.WHITE else Color.parseColor("#15202B")
    }

    private fun drawBars(c: Canvas) {
        val top = 18 * density
        val bottom = height - 18 * density
        val maxV = max(1f, bars.maxOf { it.second })
        val slot = width.toFloat() / bars.size
        val bw = slot * 0.62f
        c.drawLine(0f, bottom, width.toFloat(), bottom, gridPaint)
        bars.forEachIndexed { i, (label, v) ->
            val cx = slot * i + slot / 2
            val h = (bottom - top) * (v / maxV)
            if (v > 0f) {
                c.drawRoundRect(cx - bw / 2, bottom - h, cx + bw / 2, bottom, 3 * density, 3 * density, barPaint)
                val txt = if (v >= 100) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.0f", v)
                c.drawText(txt, cx, bottom - h - 4 * density, textPaint)
            }
            c.drawText(label, cx, height - 4 * density, textPaint)
        }
    }

    private fun drawLine(c: Canvas, v: FloatArray) {
        val top = 18 * density
        val bottom = height - 8 * density
        val maxV = max(1f, v.maxOrNull() ?: 1f)
        val step = width.toFloat() / (v.size - 1)
        val p = Path()
        v.forEachIndexed { i, s ->
            val x = i * step
            val y = bottom - (bottom - top) * (s / maxV)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        val fill = Path(p).apply { lineTo(width.toFloat(), bottom); lineTo(0f, bottom); close() }
        c.drawPath(fill, fillPaint)
        c.drawPath(p, linePaint)
        c.drawLine(0f, bottom, width.toFloat(), bottom, gridPaint)
        textPaint.textAlign = Paint.Align.LEFT
        c.drawText(String.format(Locale.US, "max %.1f %s", maxV, unit), 4 * density, 12 * density, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }
}
