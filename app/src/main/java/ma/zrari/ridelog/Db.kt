package ma.zrari.ridelog

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Ride(
    val id: Long,
    val start: Long,
    val end: Long,
    val distM: Double,
    val movingMs: Long,
    val elapsedMs: Long,
    val maxKmh: Double,
    val gainM: Double
) {
    val avgKmh: Double get() = if (movingMs > 0) distM / (movingMs / 1000.0) * 3.6 else 0.0
}

data class Pt(val t: Long, val lat: Double, val lon: Double, val alt: Double, val kmh: Double)

class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "rides.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE rides(id INTEGER PRIMARY KEY AUTOINCREMENT, start INTEGER, end_t INTEGER, dist REAL, moving INTEGER, elapsed INTEGER, maxkmh REAL, gain REAL)")
        db.execSQL("CREATE TABLE pts(ride INTEGER, t INTEGER, lat REAL, lon REAL, alt REAL, kmh REAL)")
        db.execSQL("CREATE INDEX pts_ride ON pts(ride)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun startRide(t: Long): Long {
        val v = ContentValues().apply {
            put("start", t); put("end_t", 0L); put("dist", 0.0); put("moving", 0L)
            put("elapsed", 0L); put("maxkmh", 0.0); put("gain", 0.0)
        }
        return writableDatabase.insert("rides", null, v)
    }

    fun updateRide(id: Long, distM: Double, movingMs: Long, elapsedMs: Long, maxKmh: Double, gainM: Double, end: Long) {
        val v = ContentValues().apply {
            put("dist", distM); put("moving", movingMs); put("elapsed", elapsedMs)
            put("maxkmh", maxKmh); put("gain", gainM); put("end_t", end)
        }
        writableDatabase.update("rides", v, "id=?", arrayOf(id.toString()))
    }

    fun addPoint(id: Long, p: Pt) {
        val v = ContentValues().apply {
            put("ride", id); put("t", p.t); put("lat", p.lat); put("lon", p.lon); put("alt", p.alt); put("kmh", p.kmh)
        }
        writableDatabase.insert("pts", null, v)
    }

    private fun readRides(where: String, args: Array<String>?): List<Ride> {
        val out = ArrayList<Ride>()
        readableDatabase.rawQuery(
            "SELECT id,start,end_t,dist,moving,elapsed,maxkmh,gain FROM rides WHERE $where ORDER BY start DESC", args
        ).use { c ->
            while (c.moveToNext()) {
                out.add(Ride(c.getLong(0), c.getLong(1), c.getLong(2), c.getDouble(3), c.getLong(4), c.getLong(5), c.getDouble(6), c.getDouble(7)))
            }
        }
        return out
    }

    fun rides(): List<Ride> = readRides("end_t>0", null)

    fun ride(id: Long): Ride? = readRides("id=?", arrayOf(id.toString())).firstOrNull()

    fun points(id: Long): List<Pt> {
        val out = ArrayList<Pt>()
        readableDatabase.rawQuery("SELECT t,lat,lon,alt,kmh FROM pts WHERE ride=? ORDER BY t", arrayOf(id.toString())).use { c ->
            while (c.moveToNext()) out.add(Pt(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getDouble(3), c.getDouble(4)))
        }
        return out
    }

    fun delete(id: Long) {
        writableDatabase.delete("pts", "ride=?", arrayOf(id.toString()))
        writableDatabase.delete("rides", "id=?", arrayOf(id.toString()))
    }

    /** Rides left unfinished (app killed mid-ride): keep what was recorded, drop tiny ones. */
    fun finishOrphans() {
        for (r in readRides("end_t=0", null)) {
            if (r.distM < 30) delete(r.id)
            else updateRide(r.id, r.distM, r.movingMs, r.elapsedMs, r.maxKmh, r.gainM, r.start + r.elapsedMs)
        }
    }

    companion object {
        @Volatile private var inst: Db? = null
        fun get(ctx: Context): Db = inst ?: synchronized(this) {
            inst ?: Db(ctx.applicationContext).also { inst = it }
        }
    }
}
