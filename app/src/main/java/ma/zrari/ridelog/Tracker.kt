package ma.zrari.ridelog

import android.location.Location
import org.osmdroid.util.GeoPoint

/**
 * Live ride state, shared by the tracking service and the screen.
 * All calls happen on the main thread.
 *
 * Accuracy rules:
 *  - fixes worse than 20 m are ignored
 *  - jumps implying > 108 km/h are treated as GPS glitches and dropped
 *  - distance and moving time only count while actually moving (>= 3.6 km/h, median of 3 readings),
 *    so standing at a light doesn't add jitter kilometres
 *  - max speed uses the GPS Doppler speed, median-filtered, only from good fixes
 *  - climbing uses smoothed altitude with a 3 m threshold to ignore noise
 */
object Tracker {
    enum class St { IDLE, RECORDING, PAUSED }

    var state = St.IDLE; private set
    var rideId = -1L; private set
    var startTime = 0L; private set
    var distM = 0.0; private set
    var movingMs = 0L; private set
    var maxKmh = 0.0; private set
    var curKmh = 0.0; private set
    var gainM = 0.0; private set
    var lastFix: Location? = null; private set
    var lastFinished = -1L
    val path = ArrayList<GeoPoint>()

    private var pausedMs = 0L
    private var pauseStart = 0L
    private var lastLoc: Location? = null
    private var lastPoint: Location? = null
    private val speeds = ArrayDeque<Double>()
    private var altSmooth = Double.NaN
    private var altRef = Double.NaN

    private val listeners = LinkedHashSet<() -> Unit>()
    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    fun notifyUi() { for (l in listeners.toList()) l() }

    fun elapsedMs(now: Long = System.currentTimeMillis()): Long = when (state) {
        St.IDLE -> 0L
        St.RECORDING -> now - startTime - pausedMs
        St.PAUSED -> pauseStart - startTime - pausedMs
    }

    fun avgKmh(): Double = if (movingMs > 0) distM / (movingMs / 1000.0) * 3.6 else 0.0

    fun start(id: Long, t: Long) {
        rideId = id; startTime = t; distM = 0.0; movingMs = 0L; maxKmh = 0.0; curKmh = 0.0; gainM = 0.0
        pausedMs = 0L; pauseStart = 0L; lastLoc = null; lastPoint = null; speeds.clear()
        altSmooth = Double.NaN; altRef = Double.NaN; path.clear()
        state = St.RECORDING
    }

    fun pause() {
        if (state != St.RECORDING) return
        state = St.PAUSED
        pauseStart = System.currentTimeMillis()
        lastLoc = null
        speeds.clear()
        curKmh = 0.0
    }

    fun resume() {
        if (state != St.PAUSED) return
        pausedMs += System.currentTimeMillis() - pauseStart
        state = St.RECORDING
    }

    fun stop() {
        state = St.IDLE
        curKmh = 0.0
    }

    /** Feeds a GPS fix in. Returns a point to store in the ride, or null. */
    fun onLocation(loc: Location): Pt? {
        lastFix = loc
        if (state != St.RECORDING) return null
        if (!loc.hasAccuracy() || loc.accuracy > 20f) return null

        val prev = lastLoc
        if (prev == null) {
            lastLoc = loc
            lastPoint = loc
            path.add(GeoPoint(loc.latitude, loc.longitude))
            updateAlt(loc)
            return Pt(loc.time, loc.latitude, loc.longitude, if (loc.hasAltitude()) loc.altitude else 0.0, 0.0)
        }

        val dt = (loc.time - prev.time) / 1000.0
        if (dt <= 0.0) return null
        val d = prev.distanceTo(loc).toDouble()
        if (d / dt > 30.0) return null // impossible jump: GPS glitch
        lastLoc = loc

        val v = if (loc.hasSpeed()) loc.speed.toDouble() else d / dt
        speeds.addLast(v)
        while (speeds.size > 3) speeds.removeFirst()
        val vMed = speeds.sorted()[speeds.size / 2]
        curKmh = vMed * 3.6

        val moving = vMed >= 1.0
        if (!moving) return null

        distM += d
        movingMs += (dt * 1000).toLong()
        val speedOk = !loc.hasSpeedAccuracy() || loc.speedAccuracyMetersPerSecond <= 1.5f
        if (speedOk && loc.accuracy <= 12f && speeds.size == 3 && curKmh > maxKmh && curKmh < 100.0) maxKmh = curKmh
        updateAlt(loc)

        val lp = lastPoint
        if (lp == null || lp.distanceTo(loc) >= 3f) {
            lastPoint = loc
            path.add(GeoPoint(loc.latitude, loc.longitude))
            return Pt(loc.time, loc.latitude, loc.longitude, if (loc.hasAltitude()) loc.altitude else 0.0, curKmh)
        }
        return null
    }

    private fun updateAlt(loc: Location) {
        if (!loc.hasAltitude()) return
        val a = loc.altitude
        altSmooth = if (altSmooth.isNaN()) a else altSmooth + 0.15 * (a - altSmooth)
        if (altRef.isNaN()) {
            altRef = altSmooth
        } else if (altSmooth - altRef >= 3.0) {
            gainM += altSmooth - altRef
            altRef = altSmooth
        } else if (altRef - altSmooth >= 3.0) {
            altRef = altSmooth
        }
    }
}
