package ma.zrari.ridelog

import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

class RideDetailActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var box: LinearLayout
    private val io = Executors.newSingleThreadExecutor()
    private var rideId = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupMap(this)
        setContentView(R.layout.activity_detail)
        val root = findViewById<android.view.View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        map = findViewById(R.id.map)
        box = findViewById(R.id.box)
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.controller.setZoom(3.0)

        rideId = intent.getLongExtra("id", -1L)
        io.execute {
            val db = Db.get(this)
            val ride = db.ride(rideId)
            val pts = db.points(rideId)
            runOnUiThread { if (ride == null) finish() else show(ride, pts) }
        }
    }

    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { map.onPause(); super.onPause() }

    private fun show(r: Ride, pts: List<Pt>) {
        // Route
        val geo = pts.map { GeoPoint(it.lat, it.lon) }
        if (geo.isNotEmpty()) {
            val line = Polyline(map).apply {
                outlinePaint.color = Color.parseColor("#FF5A1F")
                outlinePaint.strokeWidth = 10f
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                setPoints(geo)
            }
            map.overlays.add(line)
            map.overlays.add(pin(geo.first(), R.drawable.start_dot))
            map.overlays.add(pin(geo.last(), R.drawable.end_dot))
            if (geo.size > 1) {
                val bb = BoundingBox.fromGeoPoints(geo)
                if (map.isLaidOut && map.width > 0) map.zoomToBoundingBox(bb, false, dp(48))
                else map.addOnFirstLayoutListener { _, _, _, _, _ -> map.zoomToBoundingBox(bb, false, dp(48)) }
            } else {
                map.controller.setZoom(16.0)
                map.controller.setCenter(geo.first())
            }
            map.invalidate()
        }

        // Stats
        heading(box, "${Fmt.km(r.distM)} km", 0).textSize = 34f
        note(box, Fmt.dateTime(r.start))
        val r1 = row(box)
        statCell(r1, "Moving time").text = Fmt.dur(r.movingMs)
        statCell(r1, "Total time").text = Fmt.dur(r.elapsedMs)
        statCell(r1, "Climb m").text = r.gainM.toInt().toString()
        val r2 = row(box)
        statCell(r2, "Avg km/h").text = Fmt.kmh(r.avgKmh)
        statCell(r2, "Max km/h").text = Fmt.kmh(r.maxKmh)
        val overall = if (r.elapsedMs > 0) r.distM / (r.elapsedMs / 1000.0) * 3.6 else 0.0
        statCell(r2, "Avg incl. stops").text = Fmt.kmh(overall)

        // Speed graph
        if (pts.size > 2) {
            heading(box, "Speed (km/h)")
            val stride = maxOf(1, pts.size / 300)
            val sampled = pts.filterIndexed { i, _ -> i % stride == 0 }.map { it.kmh.toFloat() }
            // Light smoothing so the graph reads well
            val smooth = FloatArray(sampled.size) { i ->
                val a = maxOf(0, i - 2); val b = minOf(sampled.size - 1, i + 2)
                var s = 0f
                for (k in a..b) s += sampled[k]
                s / (b - a + 1)
            }
            box.addView(ChartView(this).apply { unit = "km/h"; line = smooth })
        }

        // Actions
        heading(box, "Share & manage")
        box.addView(Button(this).apply {
            text = "Export GPX (Strava, Komoot, Garmin…)"
            setOnClickListener { exportGpx(r, pts) }
        })
        box.addView(Button(this).apply {
            text = "Delete ride"
            setOnClickListener {
                AlertDialog.Builder(this@RideDetailActivity)
                    .setTitle("Delete this ride?")
                    .setMessage("This can't be undone.")
                    .setPositiveButton("Delete") { _, _ ->
                        io.execute { Db.get(this@RideDetailActivity).delete(r.id); runOnUiThread { finish() } }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        })
    }

    private fun pin(p: GeoPoint, res: Int): Marker = Marker(map).apply {
        position = p
        icon = ContextCompat.getDrawable(this@RideDetailActivity, res)
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        setOnMarkerClickListener { _, _ -> true }
    }

    private fun exportGpx(r: Ride, pts: List<Pt>) {
        if (pts.isEmpty()) { Toast.makeText(this, "No GPS points in this ride", Toast.LENGTH_SHORT).show(); return }
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val name = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date(r.start))
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Ride Log\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("<metadata><time>").append(iso.format(Date(r.start))).append("</time></metadata>\n")
        sb.append("<trk><name>Ride ").append(name).append("</name><type>cycling</type><trkseg>\n")
        for (p in pts) {
            sb.append(String.format(Locale.US, "<trkpt lat=\"%.7f\" lon=\"%.7f\"><ele>%.1f</ele><time>%s</time></trkpt>\n",
                p.lat, p.lon, p.alt, iso.format(Date(p.t))))
        }
        sb.append("</trkseg></trk>\n</gpx>\n")
        val dir = File(cacheDir, "gpx").apply { mkdirs() }
        val file = File(dir, "ride_$name.gpx")
        file.writeText(sb.toString())
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Export ride"))
    }
}
