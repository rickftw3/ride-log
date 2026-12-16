package ma.zrari.ridelog

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import org.osmdroid.config.Configuration
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Fmt {
    fun km(m: Double): String = String.format(Locale.US, if (m < 100_000) "%.2f" else "%.1f", m / 1000.0)
    fun km1(m: Double): String = String.format(Locale.US, "%.1f", m / 1000.0)
    fun kmh(v: Double): String = String.format(Locale.US, "%.1f", v)

    fun dur(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }

    fun hm(ms: Long): String {
        val mins = ms / 60000
        return if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
    }

    fun dateTime(t: Long): String = SimpleDateFormat("EEE d MMM yyyy · HH:mm", Locale.ENGLISH).format(Date(t))
    fun month(t: Long): String = SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(Date(t))
    fun dayMonth(t: Long): String = SimpleDateFormat("d/M", Locale.ENGLISH).format(Date(t))
}

object Periods {
    fun startOfDay(t: Long): Calendar = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    /** Weeks start on Monday. */
    fun weekStart(t: Long): Calendar = startOfDay(t).apply {
        val back = (get(Calendar.DAY_OF_WEEK) + 5) % 7
        add(Calendar.DAY_OF_YEAR, -back)
    }

    fun monthStart(t: Long): Calendar = startOfDay(t).apply { set(Calendar.DAY_OF_MONTH, 1) }
    fun yearStart(t: Long): Calendar = startOfDay(t).apply { set(Calendar.DAY_OF_YEAR, 1) }
}

fun setupMap(ctx: Context) {
    Configuration.getInstance().apply {
        userAgentValue = ctx.packageName
        osmdroidBasePath = File(ctx.filesDir, "osmdroid")
        osmdroidTileCache = File(ctx.cacheDir, "osm-tiles")
    }
}

fun Context.dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

/** Adds a "value over label" stat cell to a horizontal row and returns the value view. */
fun Context.statCell(row: LinearLayout, label: String, big: Boolean = false): TextView {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(0, dp(6), dp(6), dp(6))
    }
    val value = TextView(this).apply {
        textSize = if (big) 26f else 20f
        setTypeface(typeface, Typeface.BOLD)
        text = "–"
    }
    val lab = TextView(this).apply {
        textSize = 12f
        alpha = 0.65f
        text = label
    }
    box.addView(value)
    box.addView(lab)
    row.addView(box)
    return value
}

fun Context.row(parent: LinearLayout): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    parent.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
}

fun Context.heading(parent: LinearLayout, text: String, top: Int = 24): TextView = TextView(this).apply {
    this.text = text
    textSize = 20f
    setTypeface(typeface, Typeface.BOLD)
    setPadding(0, dp(top), 0, dp(6))
    parent.addView(this)
}

fun Context.note(parent: LinearLayout, text: String): TextView = TextView(this).apply {
    this.text = text
    textSize = 14f
    alpha = 0.7f
    setPadding(0, dp(2), 0, dp(2))
    parent.addView(this)
}
