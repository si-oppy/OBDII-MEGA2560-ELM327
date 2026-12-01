package io.binnacle.obd.ui

import android.app.Dialog
import android.view.Gravity
import android.view.View
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.Export
import io.binnacle.obd.core.TripTracker
import io.binnacle.obd.core.Units
import io.binnacle.obd.data.Trip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

class StatsPanel(act: MainActivity) : Panel(act) {
    private val root = act.vbox(12)
    override val view: View = act.scroll(root)
    private var rangeDays = 30
    private val dayFmt = SimpleDateFormat("M/d", Locale.getDefault())
    private val tripFmt = SimpleDateFormat("EEE MMM d · h:mm a", Locale.getDefault())

    override fun onShow() = build()

    private fun scoreColor(s: Double) = when { s >= 85 -> C.GOOD; s >= 65 -> C.ACCENT; else -> C.BAD }

    private fun build() {
        root.removeAllViews()
        val p = act.profile
        val imp = p.imperial
        val since = if (rangeDays <= 0) 0L else System.currentTimeMillis() - rangeDays * 86_400_000L

        val chips = act.hbox()
        listOf(7 to "7 days", 30 to "30 days", 90 to "90 days", 0 to "All time").forEach { (d, l) ->
            chips.add(act.button(l, primary = d == rangeDays) { rangeDays = d; build() }, 0, WRAP, 1f, end = 6)
        }
        root.add(chips)
        val loading = root.add(act.text("Loading…", 14f, C.DIM), top = 12)

        act.scope.launch {
            val data = withContext(Dispatchers.IO) {
                val trips = act.db.trips(p.id, since)
                object {
                    val trips = trips
                    val events = act.db.eventCounts(p.id, since)
                    val speedHist = act.db.histogram(p.id, "speed", if (imp) 16.09344 else 10.0, since)
                    val rpmHist = act.db.histogram(p.id, "rpm", 500.0, since)
                    val hours = act.db.hourOfDay(p.id, since)
                }
            }
            root.removeView(loading)
            val trips = data.trips
            val dist = trips.sumOf { it.distanceM }
            val fuel = trips.sumOf { it.fuelL }
            val dur = trips.sumOf { it.durationS }
            val idle = trips.sumOf { it.idleS }
            val mpg = if (fuel > 0.05) (dist / 1609.344) / (fuel / 3.78541) else Double.NaN
            val avgScore = if (dist > 0) trips.sumOf { it.score * it.distanceM } / dist else trips.map { it.score }.average()

            root.add(act.title("Summary · ${trips.size} trips"))
            root.add(act.grid(listOf(
                act.statTile("Distance", Units.dist(dist, imp)),
                act.statTile("Drive time", Units.duration(dur)),
                act.statTile("Fuel used", Units.fuel(fuel, imp)),
                act.statTile("Avg economy", Units.economy(mpg, imp)),
                act.statTile("Driving score", if (avgScore.isNaN()) "–" else "%.0f / 100".format(avgScore), color = if (avgScore.isNaN()) C.TEXT else scoreColor(avgScore)),
                act.statTile("Idle time", Units.duration(idle), if (dur > 0) "%.0f%% of drive time".format(idle / dur * 100) else ""),
                act.statTile("Top speed", Units.speed(trips.maxOfOrNull { it.maxSpeedKph } ?: 0.0, imp)),
                act.statTile("Avg trip", Units.dist(if (trips.isEmpty()) 0.0 else dist / trips.size, imp)),
            ), 2))

            root.add(act.title("Driving behavior"))
            val ev = act.card()
            val per100 = { n: Int -> if (dist > 1000) " · %.1f per 100 %s".format(n / (dist / (if (imp) 160934.4 else 100000.0)), if (imp) "mi" else "km") else "" }
            for (type in listOf(TripTracker.HARD_BRAKE, TripTracker.HARD_ACCEL, TripTracker.HARD_CORNER, TripTracker.SPEEDING, TripTracker.OVER_REV, TripTracker.LONG_IDLE, TripTracker.HIGH_COOLANT)) {
                val n = data.events[type] ?: 0
                ev.add(act.kv(TripTracker.LABELS[type]!!, "$n${per100(n)}", if (n == 0) C.GOOD else C.TEXT))
            }
            val speeding = trips.sumOf { it.speedingS }
            ev.add(act.kv("Time above speed alert", Units.duration(speeding)))
            root.add(ev)

            val chrono = trips.reversed()
            root.add(act.title("Fuel economy per trip (${if (imp) "mpg" else "L/100km"})"))
            root.add(act.card(10).apply {
                add(LineChart(act).apply {
                    points = chrono.filter { !it.mpg.isNaN() && it.distanceM > 1500 }.map { it.start.toDouble() to if (imp) it.mpg else it.lPer100 }
                    xFmt = { dayFmt.format(Date(it.toLong())) }
                })
            })
            root.add(act.title("Driving score per trip"))
            root.add(act.card(10).apply {
                add(LineChart(act).apply {
                    color = C.GOOD; fixedMin = 0.0; fixedMax = 100.0
                    points = chrono.map { it.start.toDouble() to it.score }
                    xFmt = { dayFmt.format(Date(it.toLong())) }; valueFmt = { "%.0f".format(it) }
                })
            })

            root.add(act.title("Distance per day (${if (imp) "mi" else "km"})"))
            val days = if (rangeDays in 1..31) rangeDays else 30
            val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            val dayStart = cal.timeInMillis - (days - 1) * 86_400_000L
            val perDay = DoubleArray(days)
            for (t in trips) { val i = ((t.start - dayStart) / 86_400_000L).toInt(); if (i in 0 until days) perDay[i] += t.distanceM }
            root.add(act.card(10).apply {
                add(BarChart(act).apply {
                    bars = perDay.mapIndexed { i, m -> dayFmt.format(Date(dayStart + i * 86_400_000L)) to m / (if (imp) 1609.344 else 1000.0) }
                })
            })

            root.add(act.title("Time at speed (${if (imp) "mph" else "km/h"}, minutes)"))
            root.add(act.card(10).apply {
                add(BarChart(act).apply {
                    color = C.BLUE
                    val max = (data.speedHist.keys.maxOrNull() ?: 0).coerceAtMost(15)
                    bars = (0..max).map { b -> "${b * 10}" to (data.speedHist[b] ?: 0) / 60.0 }
                })
            })
            root.add(act.title("Time at RPM (minutes)"))
            root.add(act.card(10).apply {
                add(BarChart(act).apply {
                    color = C.PURPLE
                    val max = (data.rpmHist.keys.maxOrNull() ?: 0).coerceAtMost(14)
                    bars = (0..max).map { b -> "${b * 500}" to (data.rpmHist[b] ?: 0) / 60.0 }
                })
            })
            root.add(act.title("When you drive (minutes by hour)"))
            root.add(act.card(10).apply {
                add(BarChart(act).apply { bars = data.hours.mapIndexed { h, s -> "${h}h" to s / 60.0 } })
            })

            val head = act.hbox()
            head.add(act.title("Trips"), 0, WRAP, 1f)
            head.add(act.button("Export CSV") { Export.share(act, Export.allTripsCsv(act, p), "text/csv") }, WRAP, WRAP)
            root.add(head)
            if (trips.isEmpty()) root.add(act.text("No trips yet. Connect to your adapter and start the engine – trips record automatically.", 14f, C.DIM))
            for (t in trips) root.add(tripRow(t), bottom = 8)
        }
    }

    private fun tripRow(t: Trip): View {
        val imp = act.profile.imperial
        return act.card(12).apply {
            val top = act.hbox()
            top.add(act.text(tripFmt.format(Date(t.start)), 14f, C.TEXT, bold = true), 0, WRAP, 1f)
            top.add(act.text("%.0f".format(t.score), 16f, scoreColor(t.score), bold = true))
            add(top)
            add(act.text("${Units.dist(t.distanceM, imp)} · ${Units.duration(t.durationS)} · ${Units.economy(t.mpg, imp)} · " +
                "${t.hardBrake + t.hardAccel + t.hardCorner} harsh events", 13f, C.DIM), top = 3)
            setOnClickListener { TripDetail(act, t.id) { build() }.show() }
        }
    }
}

class TripDetail(private val act: MainActivity, private val tripId: Long, private val onChange: () -> Unit) {
    fun show() {
        val trip = act.db.trip(tripId) ?: return
        val p = act.profile; val imp = p.imperial
        val dlg = Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = act.vbox(14).apply { setBackgroundColor(C.BG) }
        val top = act.hbox()
        top.add(act.text("Trip #${trip.id}", 20f, C.TEXT, bold = true), 0, WRAP, 1f)
        top.add(act.button("Close") { dlg.dismiss() }, WRAP, WRAP)
        root.add(top)
        root.add(act.text(SimpleDateFormat("EEEE, MMM d yyyy · h:mm a", Locale.getDefault()).format(Date(trip.start)), 13f, C.DIM), top = 2)
        val loading = root.add(act.text("Loading samples…", 14f, C.DIM), top = 10)
        dlg.setContentView(act.scroll(root))
        dlg.show()

        act.scope.launch {
            val (samples, events) = withContext(Dispatchers.IO) { act.db.samples(trip.id) to act.db.events(trip.id) }
            root.removeView(loading)
            val evColor = mapOf(TripTracker.HARD_BRAKE to C.BAD, TripTracker.HARD_ACCEL to C.ACCENT, TripTracker.HARD_CORNER to C.PURPLE,
                TripTracker.SPEEDING to C.BLUE, TripTracker.OVER_REV to C.ACCENT, TripTracker.LONG_IDLE to C.DIM, TripTracker.HIGH_COOLANT to C.BAD)
            root.add(TrackView(act).apply {
                points = samples.map { Triple(it.lat, it.lon, it.speedKph) }
                this.events = events.map { Triple(it.lat, it.lon, evColor[it.type] ?: C.TEXT) }
            }, top = 10)
            root.add(act.grid(listOf(
                act.statTile("Distance", Units.dist(trip.distanceM, imp), "GPS: " + Units.dist(trip.gpsDistanceM, imp)),
                act.statTile("Duration", Units.duration(trip.durationS), "Moving " + Units.duration(trip.movingS)),
                act.statTile("Economy", Units.economy(trip.mpg, imp), Units.fuel(trip.fuelL, imp) + " used"),
                act.statTile("Score", "%.0f / 100".format(trip.score)),
                act.statTile("Avg / max speed", Units.speed(trip.avgSpeedKph, imp), "max " + Units.speed(trip.maxSpeedKph, imp)),
                act.statTile("Max RPM", "%.0f".format(trip.maxRpm), "Max coolant " + Units.temp(trip.maxCoolantC, imp)),
                act.statTile("Idle", Units.duration(trip.idleS)),
                act.statTile("Harsh events", "${trip.hardBrake + trip.hardAccel + trip.hardCorner}", "${trip.hardBrake} brake · ${trip.hardAccel} accel · ${trip.hardCorner} corner"),
            ), 2), top = 10)

            val t0 = samples.firstOrNull()?.ts ?: trip.start
            fun series(title: String, color: Int, f: (io.binnacle.obd.data.SampleRow) -> Double) {
                val pts = samples.map { (it.ts - t0) / 60000.0 to f(it) }.filter { !it.second.isNaN() }
                if (pts.size < 2) return
                root.add(act.title(title))
                root.add(act.card(10).apply { add(LineChart(act).apply { this.color = color; points = pts; xFmt = { "%.0f min".format(it) } }) })
            }
            series("Speed (${if (imp) "mph" else "km/h"})", C.ACCENT) { Units.convert("km/h", it.speedKph, imp).first }
            series("RPM", C.PURPLE) { it.rpm }
            series("Coolant (${if (imp) "°F" else "°C"})", C.BAD) { Units.convert("°C", it.coolant, imp).first }
            series("Fuel flow (${if (imp) "gal/h" else "L/h"})", C.BLUE) { Units.convert("L/h", it.fuelRate, imp).first }
            series("Altitude (${if (imp) "ft" else "m"})", C.GOOD) { Units.convert("m", it.alt, imp).first }

            root.add(act.title("Events (${events.size})"))
            val evBox = act.card()
            if (events.isEmpty()) evBox.add(act.text("No events – smooth drive.", 14f, C.GOOD))
            val tf = SimpleDateFormat("h:mm:ss a", Locale.getDefault())
            for (e in events) {
                val v = when (e.type) {
                    TripTracker.SPEEDING -> Units.speed(e.value, imp)
                    TripTracker.OVER_REV -> "%.0f rpm".format(e.value)
                    TripTracker.LONG_IDLE -> "%.0f min".format(e.value)
                    TripTracker.HIGH_COOLANT -> Units.temp(e.value, imp)
                    else -> "%.2f g".format(e.value)
                }
                evBox.add(act.hbox().apply {
                    add(View(act).apply { background = act.rounded(evColor[e.type] ?: C.TEXT, 5) }, act.dp(10), act.dp(10), end = 8)
                    add(act.text("${tf.format(Date(e.ts))}  ${TripTracker.LABELS[e.type] ?: e.type}", 14f), 0, WRAP, 1f)
                    add(act.text(v, 14f, C.TEXT, bold = true).apply { gravity = Gravity.END })
                    setPadding(0, act.dp(4), 0, act.dp(4))
                })
            }
            root.add(evBox)

            val btns = act.hbox()
            btns.add(act.button("CSV") { Export.share(act, Export.tripCsv(act, trip), "text/csv") }, 0, WRAP, 1f, end = 6)
            btns.add(act.button("GPX") { Export.share(act, Export.tripGpx(act, trip), "application/gpx+xml") }, 0, WRAP, 1f, end = 6)
            btns.add(act.button("Delete", color = C.BAD) {
                act.confirm("Delete trip?", "This removes the trip and all of its samples.", "Delete") {
                    act.db.deleteTrip(trip.id); dlg.dismiss(); onChange()
                }
            }, 0, WRAP, 1f)
            root.add(btns, top = 16, bottom = 24)
        }
    }
}
