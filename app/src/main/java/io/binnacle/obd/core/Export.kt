package io.binnacle.obd.core

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.binnacle.obd.data.Db
import io.binnacle.obd.data.Profile
import io.binnacle.obd.data.Trip
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

object Export {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "exports").apply { mkdirs() }
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)
    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun n(v: Double) = if (v.isNaN()) "" else "%.6f".format(Locale.US, v).trimEnd('0').trimEnd('.')

    fun tripCsv(ctx: Context, trip: Trip): File {
        val f = File(dir(ctx), "trip-${trip.id}-${stamp.format(Date(trip.start))}.csv")
        f.bufferedWriter().use { w ->
            w.write("timestamp,iso_time," + Db.SAMPLE_COLS.drop(1).joinToString(",") + "\n")
            for (s in Db.get(ctx).samples(trip.id)) {
                val vals = listOf(s.lat, s.lon, s.alt, s.gpsSpeed, s.bearing, s.accuracy, s.speedKph, s.rpm, s.load, s.throttle, s.coolant,
                    s.iat, s.map, s.maf, s.fuelRate, s.fuelLevel, s.voltage, s.gear, s.accel).joinToString(",") { n(it) }
                w.write("${s.ts},${iso.format(Date(s.ts))},$vals,\"${s.extra.replace("\"", "\"\"")}\"\n")
            }
        }
        return f
    }

    fun tripGpx(ctx: Context, trip: Trip): File {
        val f = File(dir(ctx), "trip-${trip.id}-${stamp.format(Date(trip.start))}.gpx")
        f.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"Omnifarious OBDII\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            w.write("<trk><name>Trip ${trip.id}</name><trkseg>\n")
            for (s in Db.get(ctx).samples(trip.id)) {
                if (s.lat.isNaN() || s.lon.isNaN()) continue
                w.write("<trkpt lat=\"${n(s.lat)}\" lon=\"${n(s.lon)}\">")
                if (!s.alt.isNaN()) w.write("<ele>${n(s.alt)}</ele>")
                w.write("<time>${iso.format(Date(s.ts))}</time></trkpt>\n")
            }
            w.write("</trkseg></trk>\n")
            for (e in Db.get(ctx).events(trip.id)) {
                if (e.lat.isNaN() || e.lat == 0.0) continue
                w.write("<wpt lat=\"${n(e.lat)}\" lon=\"${n(e.lon)}\"><time>${iso.format(Date(e.ts))}</time><name>${TripTracker.LABELS[e.type] ?: e.type}</name></wpt>\n")
            }
            w.write("</gpx>\n")
        }
        return f
    }

    fun allTripsCsv(ctx: Context, p: Profile): File {
        val f = File(dir(ctx), "trips-${p.id}-${stamp.format(Date())}.csv")
        f.bufferedWriter().use { w ->
            w.write("id,start,end,distance_km,gps_distance_km,duration_s,moving_s,idle_s,max_speed_kph,avg_speed_kph,max_rpm,fuel_l,mpg,max_coolant_c,hard_accel,hard_brake,hard_corner,speeding_s,over_rev,score\n")
            for (t in Db.get(ctx).trips(p.id)) {
                w.write(listOf(t.id, iso.format(Date(t.start)), iso.format(Date(t.end)), n(t.distanceM / 1000), n(t.gpsDistanceM / 1000), n(t.durationS),
                    n(t.movingS), n(t.idleS), n(t.maxSpeedKph), n(t.avgSpeedKph), n(t.maxRpm), n(t.fuelL), n(t.mpg), n(t.maxCoolantC),
                    t.hardAccel, t.hardBrake, t.hardCorner, n(t.speedingS), t.overRev, n(t.score)).joinToString(",") + "\n")
            }
        }
        return f
    }

    fun share(ctx: Context, f: File, mime: String) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mime; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Export ${f.name}"))
    }
}
