package ma.zrari.ridelog

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Calendar
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var route: Polyline
    private lateinit var dot: Marker
    private lateinit var gpsText: TextView
    private lateinit var distText: TextView
    private lateinit var startBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var recenterBtn: Button
    private lateinit var batteryBtn: Button
    private lateinit var historyList: LinearLayout
    private lateinit var statsBox: LinearLayout

    private lateinit var cTime: TextView
    private lateinit var cMoving: TextView
    private lateinit var cSpeed: TextView
    private lateinit var cAvg: TextView
    private lateinit var cMax: TextView
    private lateinit var cClimb: TextView

    private val io = Executors.newSingleThreadExecutor()
    private var follow = true
    private var zoomedIn = false
    private var drawnPoints = -1
    private var tab = "ride"
    private var startAfterPermission = false

    private val uiListener: () -> Unit = { refreshRide() }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res[Manifest.permission.ACCESS_FINE_LOCATION] == true || hasLocation()
        if (ok) {
            previewLocation()
            if (startAfterPermission) TrackingService.send(this, TrackingService.ACTION_START)
        } else {
            toast("Location permission is needed to track rides")
        }
        startAfterPermission = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupMap(this)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        map = findViewById(R.id.map)
        gpsText = findViewById(R.id.gps)
        distText = findViewById(R.id.dist)
        startBtn = findViewById(R.id.start)
        pauseBtn = findViewById(R.id.pause)
        stopBtn = findViewById(R.id.stop)
        recenterBtn = findViewById(R.id.recenter)
        batteryBtn = findViewById(R.id.battery)
        historyList = findViewById(R.id.historyList)
        statsBox = findViewById(R.id.statsBox)

        val r1 = findViewById<LinearLayout>(R.id.row1)
        val r2 = findViewById<LinearLayout>(R.id.row2)
        cTime = statCell(r1, "Time")
        cMoving = statCell(r1, "Moving time")
        cSpeed = statCell(r1, "Speed km/h")
        cAvg = statCell(r2, "Avg km/h")
        cMax = statCell(r2, "Max km/h")
        cClimb = statCell(r2, "Climb m")

        setupMapView()

        startBtn.setOnClickListener { startRide() }
        pauseBtn.setOnClickListener {
            TrackingService.send(
                this,
                if (Tracker.state == Tracker.St.PAUSED) TrackingService.ACTION_RESUME else TrackingService.ACTION_PAUSE
            )
        }
        stopBtn.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Finish ride?")
                .setMessage("${Fmt.km(Tracker.distM)} km in ${Fmt.dur(Tracker.elapsedMs())}")
                .setPositiveButton("Finish") { _, _ -> TrackingService.send(this, TrackingService.ACTION_STOP) }
                .setNegativeButton("Keep riding", null)
                .show()
        }
        recenterBtn.setOnClickListener {
            follow = true
            recenterBtn.visibility = View.GONE
            Tracker.lastFix?.let { map.controller.animateTo(GeoPoint(it.latitude, it.longitude)) }
        }
        batteryBtn.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        findViewById<Button>(R.id.tabRide).setOnClickListener { showTab("ride") }
        findViewById<Button>(R.id.tabHistory).setOnClickListener { showTab("history") }
        findViewById<Button>(R.id.tabStats).setOnClickListener { showTab("stats") }

        if (Tracker.state == Tracker.St.IDLE) io.execute { Db.get(this).finishOrphans() }
        if (!hasLocation()) askPermissions(false)
        showTab("ride")
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMapView() {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.controller.setZoom(3.0)
        map.controller.setCenter(GeoPoint(20.0, 0.0))

        route = Polyline(map).apply {
            outlinePaint.color = Color.parseColor("#FF5A1F")
            outlinePaint.strokeWidth = 12f
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
        }
        map.overlays.add(route)

        dot = Marker(map).apply {
            icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.dot)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            setOnMarkerClickListener { _, _ -> true }
        }

        map.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_MOVE && follow) {
                follow = false
                recenterBtn.visibility = View.VISIBLE
            }
            false
        }
    }

    override fun onStart() {
        super.onStart()
        Tracker.listen(uiListener)
        refreshRide()
    }

    override fun onStop() {
        Tracker.unlisten(uiListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        val pm = getSystemService(PowerManager::class.java)
        batteryBtn.visibility = if (pm.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE
        if (Tracker.state == Tracker.St.IDLE) previewLocation()
        if (tab == "history") loadHistory()
        if (tab == "stats") loadStats()
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    private fun hasLocation(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions(thenStart: Boolean) {
        startAfterPermission = thenStart
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        permLauncher.launch(perms.toTypedArray())
    }

    private fun startRide() {
        if (!hasLocation()) { askPermissions(true); return }
        follow = true
        zoomedIn = false
        drawnPoints = -1
        recenterBtn.visibility = View.GONE
        TrackingService.send(this, TrackingService.ACTION_START)
    }

    /** Shows where you are before a ride starts. */
    @SuppressLint("MissingPermission")
    private fun previewLocation() {
        if (!hasLocation()) return
        val client = LocationServices.getFusedLocationProviderClient(this)
        client.lastLocation.addOnSuccessListener { loc -> if (loc != null && Tracker.state == Tracker.St.IDLE) showFix(loc) }
        client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).addOnSuccessListener { loc ->
            if (loc != null && Tracker.state == Tracker.St.IDLE) showFix(loc)
        }
    }

    private fun showFix(loc: android.location.Location) {
        val gp = GeoPoint(loc.latitude, loc.longitude)
        dot.position = gp
        if (!map.overlays.contains(dot)) map.overlays.add(dot)
        if (!zoomedIn) {
            map.controller.setZoom(17.0)
            map.controller.setCenter(gp)
            zoomedIn = true
        } else if (follow) {
            map.controller.animateTo(gp)
        }
        gpsText.text = gpsLabel(loc)
        map.invalidate()
    }

    private fun gpsLabel(loc: android.location.Location?): String {
        if (loc == null || !loc.hasAccuracy()) return "Waiting for GPS…"
        val acc = loc.accuracy.toInt()
        return when {
            acc <= 8 -> "GPS excellent (±$acc m)"
            acc <= 15 -> "GPS good (±$acc m)"
            acc <= 20 -> "GPS fair (±$acc m)"
            else -> "GPS weak (±$acc m): points are skipped until it improves"
        }
    }

    private fun refreshRide() {
        val st = Tracker.state
        if (Tracker.lastFinished != -1L) {
            val id = Tracker.lastFinished
            Tracker.lastFinished = -1L
            route.setPoints(ArrayList())
            drawnPoints = -1
            if (id > 0) startActivity(Intent(this, RideDetailActivity::class.java).putExtra("id", id))
            else toast("Ride was too short to save")
        }

        distText.text = Fmt.km(Tracker.distM)
        cTime.text = Fmt.dur(Tracker.elapsedMs())
        cMoving.text = Fmt.dur(Tracker.movingMs)
        cSpeed.text = if (st == Tracker.St.RECORDING) Fmt.kmh(Tracker.curKmh) else "–"
        cAvg.text = Fmt.kmh(Tracker.avgKmh())
        cMax.text = Fmt.kmh(Tracker.maxKmh)
        cClimb.text = Tracker.gainM.toInt().toString()

        when (st) {
            Tracker.St.IDLE -> {
                startBtn.visibility = View.VISIBLE
                pauseBtn.visibility = View.GONE
                stopBtn.visibility = View.GONE
            }
            Tracker.St.RECORDING, Tracker.St.PAUSED -> {
                startBtn.visibility = View.GONE
                pauseBtn.visibility = View.VISIBLE
                stopBtn.visibility = View.VISIBLE
                pauseBtn.text = if (st == Tracker.St.PAUSED) "Resume" else "Pause"
            }
        }

        if (st != Tracker.St.IDLE) {
            if (Tracker.path.size != drawnPoints) {
                route.setPoints(ArrayList(Tracker.path))
                drawnPoints = Tracker.path.size
            }
            val fix = Tracker.lastFix
            if (fix != null) {
                showFix(fix)
                if (st == Tracker.St.PAUSED) gpsText.text = "Paused · " + gpsLabel(fix)
            } else {
                gpsText.text = "Waiting for GPS… (stand outside with a clear view of the sky)"
            }
        }
        map.invalidate()
    }

    private fun showTab(t: String) {
        tab = t
        findViewById<View>(R.id.rideTab).visibility = if (t == "ride") View.VISIBLE else View.GONE
        findViewById<View>(R.id.historyTab).visibility = if (t == "history") View.VISIBLE else View.GONE
        findViewById<View>(R.id.statsTab).visibility = if (t == "stats") View.VISIBLE else View.GONE
        val ids = mapOf("ride" to R.id.tabRide, "history" to R.id.tabHistory, "stats" to R.id.tabStats)
        for ((k, id) in ids) {
            val b = findViewById<Button>(id)
            b.alpha = if (k == t) 1f else 0.55f
            b.setTextColor(if (k == t) ContextCompat.getColor(this, R.color.accent) else gpsText.currentTextColor)
        }
        if (t == "history") loadHistory()
        if (t == "stats") loadStats()
    }

    // ---------- History ----------

    private fun loadHistory() {
        io.execute {
            val rides = Db.get(this).rides()
            runOnUiThread { renderHistory(rides) }
        }
    }

    private fun renderHistory(rides: List<Ride>) {
        historyList.removeAllViews()
        heading(historyList, "Your rides", 4)
        if (rides.isEmpty()) {
            note(historyList, "No rides yet. Go to Ride and tap Start ride.")
            return
        }
        val selectable = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }
        var month = ""
        for (r in rides) {
            val m = Fmt.month(r.start)
            if (m != month) {
                month = m
                val monthStart = Periods.monthStart(r.start).timeInMillis
                val cal = Periods.monthStart(r.start).apply { add(Calendar.MONTH, 1) }
                val total = rides.filter { it.start >= monthStart && it.start < cal.timeInMillis }.sumOf { it.distM }
                heading(historyList, "$m · ${Fmt.km1(total)} km", 18).textSize = 16f
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setBackgroundResource(selectable.resourceId)
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, RideDetailActivity::class.java).putExtra("id", r.id))
                }
            }
            item.addView(TextView(this).apply {
                text = "${Fmt.km(r.distM)} km"
                textSize = 20f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            item.addView(TextView(this).apply {
                text = "${Fmt.dateTime(r.start)}\n${Fmt.dur(r.movingMs)} moving · avg ${Fmt.kmh(r.avgKmh)} · max ${Fmt.kmh(r.maxKmh)} km/h · ${r.gainM.toInt()} m climb"
                textSize = 14f
                alpha = 0.75f
            })
            historyList.addView(item)
        }
    }

    // ---------- Stats ----------

    private fun loadStats() {
        io.execute {
            val rides = Db.get(this).rides()
            runOnUiThread { renderStats(rides) }
        }
    }

    private fun renderStats(rides: List<Ride>) {
        val box = statsBox
        box.removeAllViews()
        val now = System.currentTimeMillis()
        val prefs = getSharedPreferences("app", MODE_PRIVATE)

        fun sum(from: Long, to: Long = Long.MAX_VALUE) = rides.filter { it.start in from until to }

        heading(box, "Totals", 4)
        val periods = listOf(
            "This week" to Periods.weekStart(now).timeInMillis,
            "This month" to Periods.monthStart(now).timeInMillis,
            "This year" to Periods.yearStart(now).timeInMillis
        )
        for ((label, from) in periods) {
            val rs = sum(from)
            note(box, label).setPadding(0, dp(10), 0, 0)
            val row = row(box)
            statCell(row, "km", big = true).text = Fmt.km1(rs.sumOf { it.distM })
            statCell(row, "rides").text = rs.size.toString()
            statCell(row, "moving").text = Fmt.hm(rs.sumOf { it.movingMs })
            statCell(row, "climb m").text = rs.sumOf { it.gainM }.toInt().toString()
        }

        // Yearly goal
        heading(box, "Yearly goal")
        val goal = prefs.getInt("goal", 0)
        val yearKm = sum(Periods.yearStart(now).timeInMillis).sumOf { it.distM } / 1000.0
        if (goal > 0) {
            val cal = Calendar.getInstance()
            val frac = cal.get(Calendar.DAY_OF_YEAR).toDouble() / cal.getActualMaximum(Calendar.DAY_OF_YEAR)
            val expected = goal * frac
            note(box, String.format(java.util.Locale.US, "%.0f of %d km (%.0f%%)", yearKm, goal, yearKm / goal * 100))
            box.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (yearKm / goal * 1000).toInt().coerceIn(0, 1000)
            })
            val diff = yearKm - expected
            note(
                box,
                if (diff >= 0) String.format(java.util.Locale.US, "Ahead of pace by %.0f km", diff)
                else String.format(java.util.Locale.US, "Behind pace by %.0f km. That's %.0f km a week to catch up.", -diff,
                    (goal - yearKm) / maxOf(1.0, (1 - frac) * 52))
            )
        } else {
            note(box, "No goal set yet.")
        }
        box.addView(Button(this).apply {
            text = if (goal > 0) "Change goal" else "Set a yearly goal"
            setOnClickListener { editGoal(goal) }
        })

        // Last 12 weeks
        heading(box, "Last 12 weeks (km)")
        val weeks = ArrayList<Pair<String, Float>>()
        for (i in 11 downTo 0) {
            val s = Periods.weekStart(now).apply { add(Calendar.DAY_OF_YEAR, -7 * i) }
            val e = (s.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 7) }
            val km = sum(s.timeInMillis, e.timeInMillis).sumOf { it.distM } / 1000.0
            weeks.add(Fmt.dayMonth(s.timeInMillis) to km.toFloat())
        }
        box.addView(ChartView(this).apply { bars = weeks })

        // Months of this year
        val year = Calendar.getInstance().get(Calendar.YEAR)
        heading(box, "$year by month (km)")
        val letters = "JFMAMJJASOND"
        val months = ArrayList<Pair<String, Float>>()
        for (m in 0 until 12) {
            val s = Calendar.getInstance().apply { clear(); set(year, m, 1) }
            val e = (s.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
            months.add(letters[m].toString() to (sum(s.timeInMillis, e.timeInMillis).sumOf { it.distM } / 1000.0).toFloat())
        }
        box.addView(ChartView(this).apply { bars = months })

        // Records
        heading(box, "All time")
        val r1 = row(box)
        statCell(r1, "km", big = true).text = Fmt.km1(rides.sumOf { it.distM })
        statCell(r1, "rides").text = rides.size.toString()
        statCell(r1, "moving").text = Fmt.hm(rides.sumOf { it.movingMs })
        if (rides.isNotEmpty()) {
            val longest = rides.maxByOrNull { it.distM }!!
            val fastest = rides.filter { it.distM >= 5000 }.maxByOrNull { it.avgKmh }
            val top = rides.maxByOrNull { it.maxKmh }!!
            val climb = rides.maxByOrNull { it.gainM }!!
            heading(box, "Records")
            note(box, "Longest ride: ${Fmt.km1(longest.distM)} km (${Fmt.dateTime(longest.start)})")
            if (fastest != null) note(box, "Fastest average (5 km+): ${Fmt.kmh(fastest.avgKmh)} km/h")
            note(box, "Top speed: ${Fmt.kmh(top.maxKmh)} km/h")
            note(box, "Biggest climb: ${climb.gainM.toInt()} m")
        }

        // Settings
        heading(box, "Settings")
        box.addView(CheckBox(this).apply {
            text = "Voice update every km (distance, time, average)"
            isChecked = prefs.getBoolean("voice", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("voice", on).apply() }
        })
        note(box, "Tip: if tracking stops when the screen is off, allow the app to run in the background (button on the Ride screen) and set battery to Unrestricted in the app's settings.")
    }

    private fun editGoal(current: Int) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "e.g. 3000"
            if (current > 0) setText(current.toString())
        }
        val wrap = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("Yearly goal (km)")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                val v = input.text.toString().toIntOrNull() ?: 0
                getSharedPreferences("app", MODE_PRIVATE).edit().putInt("goal", v).apply()
                loadStats()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
