package io.binnacle.obd.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "binnacle.db", null, 1) {

    companion object {
        @Volatile private var inst: Db? = null
        fun get(ctx: Context): Db = inst ?: synchronized(this) { inst ?: Db(ctx.applicationContext).also { inst = it } }
        val SAMPLE_COLS = listOf("ts", "lat", "lon", "alt", "gps_speed", "bearing", "accuracy", "speed", "rpm", "load", "throttle",
            "coolant", "iat", "map", "maf", "fuel_rate", "fuel_level", "voltage", "gear", "accel", "extra")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE profiles(id INTEGER PRIMARY KEY AUTOINCREMENT, json TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE trips(id INTEGER PRIMARY KEY AUTOINCREMENT, profile_id INTEGER, start_ts INTEGER, end_ts INTEGER,
            distance_m REAL DEFAULT 0, gps_distance_m REAL DEFAULT 0, duration_s REAL DEFAULT 0, moving_s REAL DEFAULT 0, idle_s REAL DEFAULT 0,
            max_speed REAL DEFAULT 0, max_rpm REAL DEFAULT 0, fuel_l REAL DEFAULT 0, max_coolant REAL DEFAULT 0, hard_accel INTEGER DEFAULT 0,
            hard_brake INTEGER DEFAULT 0, hard_corner INTEGER DEFAULT 0, speeding_s REAL DEFAULT 0, over_rev INTEGER DEFAULT 0,
            score REAL DEFAULT 100, start_lat REAL, start_lon REAL, end_lat REAL, end_lon REAL)""")
        db.execSQL("""CREATE TABLE samples(trip_id INTEGER, ts INTEGER, lat REAL, lon REAL, alt REAL, gps_speed REAL, bearing REAL,
            accuracy REAL, speed REAL, rpm REAL, load REAL, throttle REAL, coolant REAL, iat REAL, map REAL, maf REAL, fuel_rate REAL,
            fuel_level REAL, voltage REAL, gear REAL, accel REAL, extra TEXT)""")
        db.execSQL("CREATE INDEX samples_trip ON samples(trip_id, ts)")
        db.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY AUTOINCREMENT, trip_id INTEGER, ts INTEGER, type TEXT, value REAL, lat REAL, lon REAL)")
        db.execSQL("CREATE INDEX events_trip ON events(trip_id)")
        db.execSQL("CREATE TABLE dtcs(id INTEGER PRIMARY KEY AUTOINCREMENT, profile_id INTEGER, ts INTEGER, code TEXT, kind TEXT, description TEXT, ecu TEXT)")
        db.insert("profiles", null, ContentValues().apply { put("json", Profile.wranglerJk2015Sahara().toJson().toString()) })
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ---------- profiles ----------
    fun profiles(): List<Profile> = readableDatabase.rawQuery("SELECT id, json FROM profiles ORDER BY id", null).use { c ->
        buildList { while (c.moveToNext()) add(Profile.fromJson(c.getLong(0), JSONObject(c.getString(1)))) }
    }

    fun profile(id: Long): Profile? = profiles().firstOrNull { it.id == id }

    fun saveProfile(p: Profile): Long {
        val cv = ContentValues().apply { put("json", p.toJson().toString()) }
        return if (p.id == 0L) writableDatabase.insert("profiles", null, cv)
        else { writableDatabase.update("profiles", cv, "id=?", arrayOf(p.id.toString())); p.id }
    }

    fun deleteProfile(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val trips = tripIds("profile_id=?", arrayOf(id.toString()))
            trips.forEach { deleteTripInner(db, it) }
            db.delete("dtcs", "profile_id=?", arrayOf(id.toString()))
            db.delete("profiles", "id=?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // ---------- trips ----------
    fun startTrip(profileId: Long, ts: Long): Long = writableDatabase.insert("trips", null, ContentValues().apply {
        put("profile_id", profileId); put("start_ts", ts); put("end_ts", ts)
    })

    fun updateTrip(t: Trip) {
        writableDatabase.update("trips", ContentValues().apply {
            put("end_ts", t.end); put("distance_m", t.distanceM); put("gps_distance_m", t.gpsDistanceM); put("duration_s", t.durationS)
            put("moving_s", t.movingS); put("idle_s", t.idleS); put("max_speed", t.maxSpeedKph); put("max_rpm", t.maxRpm)
            put("fuel_l", t.fuelL); put("max_coolant", t.maxCoolantC); put("hard_accel", t.hardAccel); put("hard_brake", t.hardBrake)
            put("hard_corner", t.hardCorner); put("speeding_s", t.speedingS); put("over_rev", t.overRev); put("score", t.score)
            put("start_lat", t.startLat); put("start_lon", t.startLon); put("end_lat", t.endLat); put("end_lon", t.endLon)
        }, "id=?", arrayOf(t.id.toString()))
    }

    private fun tripFrom(c: Cursor) = Trip(
        c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getDouble(4), c.getDouble(5), c.getDouble(6), c.getDouble(7),
        c.getDouble(8), c.getDouble(9), c.getDouble(10), c.getDouble(11), c.getDouble(12), c.getInt(13), c.getInt(14), c.getInt(15),
        c.getDouble(16), c.getInt(17), c.getDouble(18), c.getDouble(19), c.getDouble(20), c.getDouble(21), c.getDouble(22),
    )

    private val tripCols = "id, profile_id, start_ts, end_ts, distance_m, gps_distance_m, duration_s, moving_s, idle_s, max_speed, max_rpm, " +
        "fuel_l, max_coolant, hard_accel, hard_brake, hard_corner, speeding_s, over_rev, score, " +
        "IFNULL(start_lat,0), IFNULL(start_lon,0), IFNULL(end_lat,0), IFNULL(end_lon,0)"

    fun trips(profileId: Long, sinceTs: Long = 0): List<Trip> =
        readableDatabase.rawQuery("SELECT $tripCols FROM trips WHERE profile_id=? AND start_ts>=? ORDER BY start_ts DESC",
            arrayOf(profileId.toString(), sinceTs.toString())).use { c -> buildList { while (c.moveToNext()) add(tripFrom(c)) } }

    fun trip(id: Long): Trip? = readableDatabase.rawQuery("SELECT $tripCols FROM trips WHERE id=?", arrayOf(id.toString()))
        .use { c -> if (c.moveToFirst()) tripFrom(c) else null }

    private fun tripIds(where: String, args: Array<String>) = readableDatabase.rawQuery("SELECT id FROM trips WHERE $where", args)
        .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    private fun deleteTripInner(db: SQLiteDatabase, id: Long) {
        val a = arrayOf(id.toString())
        db.delete("samples", "trip_id=?", a); db.delete("events", "trip_id=?", a); db.delete("trips", "id=?", a)
    }

    fun deleteTrip(id: Long) = deleteTripInner(writableDatabase, id)

    /** Drop trips that never really happened (engine on for a few seconds, no movement). */
    fun pruneTinyTrip(id: Long) {
        val t = trip(id) ?: return
        if (t.durationS < 30 && t.distanceM < 50) deleteTrip(id)
    }

    // ---------- samples / events ----------
    fun insertSamples(tripId: Long, rows: List<SampleRow>) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT INTO samples(trip_id, ${SAMPLE_COLS.joinToString()}) VALUES(${List(SAMPLE_COLS.size + 1) { "?" }.joinToString()})")
            for (r in rows) {
                st.clearBindings()
                st.bindLong(1, tripId); st.bindLong(2, r.ts)
                val d = doubleArrayOf(r.lat, r.lon, r.alt, r.gpsSpeed, r.bearing, r.accuracy, r.speedKph, r.rpm, r.load, r.throttle,
                    r.coolant, r.iat, r.map, r.maf, r.fuelRate, r.fuelLevel, r.voltage, r.gear, r.accel)
                d.forEachIndexed { i, v -> if (v.isNaN()) st.bindNull(i + 3) else st.bindDouble(i + 3, v) }
                st.bindString(SAMPLE_COLS.size + 1, r.extra)
                st.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun samples(tripId: Long): List<SampleRow> = readableDatabase.rawQuery(
        "SELECT ${SAMPLE_COLS.joinToString()} FROM samples WHERE trip_id=? ORDER BY ts", arrayOf(tripId.toString())).use { c ->
        fun d(i: Int) = if (c.isNull(i)) Double.NaN else c.getDouble(i)
        buildList {
            while (c.moveToNext()) add(SampleRow(c.getLong(0), d(1), d(2), d(3), d(4), d(5), d(6), d(7), d(8), d(9), d(10), d(11), d(12),
                d(13), d(14), d(15), d(16), d(17), d(18), d(19), c.getString(20) ?: ""))
        }
    }

    fun insertEvent(e: TripEvent) {
        writableDatabase.insert("events", null, ContentValues().apply {
            put("trip_id", e.tripId); put("ts", e.ts); put("type", e.type); put("value", e.value); put("lat", e.lat); put("lon", e.lon)
        })
    }

    fun events(tripId: Long): List<TripEvent> = readableDatabase.rawQuery(
        "SELECT trip_id, ts, type, value, IFNULL(lat,0), IFNULL(lon,0) FROM events WHERE trip_id=? ORDER BY ts", arrayOf(tripId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(TripEvent(c.getLong(0), c.getLong(1), c.getString(2), c.getDouble(3), c.getDouble(4), c.getDouble(5))) }
    }

    /** Histogram of a sample column across a profile's trips. */
    fun histogram(profileId: Long, column: String, bucket: Double, sinceTs: Long, where: String = "1"): Map<Int, Int> {
        require(column in SAMPLE_COLS)
        return readableDatabase.rawQuery(
            "SELECT CAST(s.$column / $bucket AS INTEGER) b, COUNT(*) FROM samples s JOIN trips t ON s.trip_id=t.id " +
                "WHERE t.profile_id=? AND t.start_ts>=? AND s.$column IS NOT NULL AND $where GROUP BY b ORDER BY b",
            arrayOf(profileId.toString(), sinceTs.toString())).use { c ->
            buildMap { while (c.moveToNext()) put(c.getInt(0), c.getInt(1)) }
        }
    }

    fun eventCounts(profileId: Long, sinceTs: Long): Map<String, Int> = readableDatabase.rawQuery(
        "SELECT e.type, COUNT(*) FROM events e JOIN trips t ON e.trip_id=t.id WHERE t.profile_id=? AND t.start_ts>=? GROUP BY e.type",
        arrayOf(profileId.toString(), sinceTs.toString())).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) } }

    /** Seconds driven per hour-of-day (0-23) – when do you drive? */
    fun hourOfDay(profileId: Long, sinceTs: Long): IntArray {
        val out = IntArray(24)
        readableDatabase.rawQuery(
            "SELECT CAST(strftime('%H', s.ts/1000, 'unixepoch', 'localtime') AS INTEGER) h, COUNT(*) FROM samples s JOIN trips t ON s.trip_id=t.id " +
                "WHERE t.profile_id=? AND t.start_ts>=? AND s.speed > 2 GROUP BY h", arrayOf(profileId.toString(), sinceTs.toString())).use { c ->
            while (c.moveToNext()) out[c.getInt(0).coerceIn(0, 23)] = c.getInt(1)
        }
        return out
    }

    // ---------- DTC history ----------
    fun insertDtc(profileId: Long, r: DtcRecord) {
        writableDatabase.insert("dtcs", null, ContentValues().apply {
            put("profile_id", profileId); put("ts", r.ts); put("code", r.code); put("kind", r.kind); put("description", r.description); put("ecu", r.ecu)
        })
    }

    fun dtcHistory(profileId: Long): List<DtcRecord> = readableDatabase.rawQuery(
        "SELECT ts, code, kind, description, IFNULL(ecu,'') FROM dtcs WHERE profile_id=? ORDER BY ts DESC LIMIT 200", arrayOf(profileId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(DtcRecord(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))) }
    }
}
