package ma.zrari.ridelog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale
import java.util.concurrent.Executors

class TrackingService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "ride"
        private const val NOTIF_ID = 7

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, TrackingService::class.java).setAction(action)
            if (action == ACTION_START) ContextCompat.startForegroundService(ctx, i) else ctx.startService(i)
        }
    }

    private lateinit var fused: FusedLocationProviderClient
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var nextKm = 1
    private var lastSave = 0L
    private var ticks = 0

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (l in result.locations) onLoc(l)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            Tracker.notifyUi()
            if (++ticks % 5 == 0) updateNotif()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        fused = LocationServices.getFusedLocationProviderClient(this)
        val ch = NotificationChannel(CHANNEL, "Ride recording", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_PAUSE -> { Tracker.pause(); save(); updateNotif(); Tracker.notifyUi() }
            ACTION_RESUME -> { Tracker.resume(); updateNotif(); Tracker.notifyUi() }
            ACTION_STOP -> finishRide()
            else -> if (Tracker.state == Tracker.St.IDLE) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        startFg()
        if (Tracker.state != Tracker.St.IDLE) return
        val now = System.currentTimeMillis()
        val id = Db.get(this).startRide(now)
        Tracker.start(id, now)
        nextKm = 1
        lastSave = now

        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(1000L)
            .setWaitForAccurateLocation(true)
            .build()
        try {
            fused.requestLocationUpdates(req, callback, Looper.getMainLooper())
        } catch (e: SecurityException) {
            finishRide()
            return
        }

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RideLog::ride").apply {
            setReferenceCounted(false)
            acquire(12L * 3600 * 1000)
        }

        if (getSharedPreferences("app", MODE_PRIVATE).getBoolean("voice", true)) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.setLanguage(Locale.UK)
                    ttsReady = true
                }
            }
        }
        handler.post(ticker)
        Tracker.notifyUi()
    }

    private fun startFg() {
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotif(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
    }

    private fun onLoc(l: Location) {
        val p = Tracker.onLocation(l)
        val id = Tracker.rideId
        if (p != null) io.execute { Db.get(this).addPoint(id, p) }
        val now = System.currentTimeMillis()
        if (now - lastSave > 10_000) save()
        if (Tracker.distM >= nextKm * 1000.0) {
            announce()
            nextKm = (Tracker.distM / 1000).toInt() + 1
        }
    }

    private fun announce() {
        if (!ttsReady) return
        val km = (Tracker.distM / 1000).toInt()
        val mins = Tracker.elapsedMs() / 60000
        val avg = Tracker.avgKmh().toInt()
        val text = "$km kilometre${if (km == 1) "" else "s"}. $mins minutes. Average $avg kilometres per hour."
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "km$km")
    }

    private fun save() {
        if (Tracker.state == Tracker.St.IDLE) return
        lastSave = System.currentTimeMillis()
        val id = Tracker.rideId
        val d = Tracker.distM
        val m = Tracker.movingMs
        val e = Tracker.elapsedMs()
        val mx = Tracker.maxKmh
        val g = Tracker.gainM
        io.execute { Db.get(this).updateRide(id, d, m, e, mx, g, 0L) }
    }

    private fun finishRide() {
        fused.removeLocationUpdates(callback)
        handler.removeCallbacks(ticker)
        if (Tracker.state != Tracker.St.IDLE) {
            val id = Tracker.rideId
            val d = Tracker.distM
            val m = Tracker.movingMs
            val e = Tracker.elapsedMs()
            val mx = Tracker.maxKmh
            val g = Tracker.gainM
            Tracker.stop()
            val end = System.currentTimeMillis()
            io.execute {
                val db = Db.get(this)
                val kept = d >= 30.0
                if (kept) db.updateRide(id, d, m, e, mx, g, end) else db.delete(id)
                handler.post {
                    Tracker.lastFinished = if (kept) id else -2L
                    Tracker.notifyUi()
                }
            }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        tts?.shutdown()
        tts = null
        ttsReady = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        fused.removeLocationUpdates(callback)
        wakeLock?.let { if (it.isHeld) it.release() }
        tts?.shutdown()
        super.onDestroy()
    }

    private fun updateNotif() {
        if (Tracker.state == Tracker.St.IDLE) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif())
    }

    private fun buildNotif(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags
        )
        val paused = Tracker.state == Tracker.St.PAUSED
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, TrackingService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE), flags
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, TrackingService::class.java).setAction(ACTION_STOP), flags
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bike)
            .setContentTitle(if (paused) "Ride paused" else "Recording ride")
            .setContentText("${Fmt.km(Tracker.distM)} km · ${Fmt.dur(Tracker.elapsedMs())} · avg ${Fmt.kmh(Tracker.avgKmh())} km/h")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, if (paused) "Resume" else "Pause", toggle)
            .addAction(0, "Finish", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
