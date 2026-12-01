package io.binnacle.obd.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.Channels
import io.binnacle.obd.core.Live
import io.binnacle.obd.core.Units
import io.binnacle.obd.obd.Pids

class GaugesPanel(act: MainActivity) : Panel(act) {
    private val root = act.vbox(12)
    override val view: View = act.scroll(root)
    private val gauges = mutableListOf<GaugeView>()
    private var allBox: LinearLayout? = null
    private val allRows = HashMap<String, TextView>()
    private var showAll = false

    override fun onShow() = build()

    private fun build() {
        val p = act.profile
        root.removeAllViews(); gauges.clear(); allRows.clear()
        val cells = mutableListOf<View>()
        p.gauges.forEachIndexed { idx, entry ->
            val (key, styleS) = entry.split('|').let { it[0] to it.getOrElse(1) { "" } }
            val g = GaugeView(act).apply {
                channel = Channels.get(key, p)
                style = if (styleS == "d") GaugeView.Style.DIGITAL else GaugeView.Style.DIAL
                imperial = p.imperial
                redFrom = when (key) {
                    "010C" -> p.shiftAlertRpm.toDouble()
                    "0105" -> if (p.imperial) 230.0 else 110.0
                    "X:SPEED" -> Units.convert("km/h", p.speedAlertKph, p.imperial).first
                    else -> null
                }
                tag = key
                setOnClickListener { toggleStyle(idx) }
                setOnLongClickListener { chooseChannel(idx); true }
            }
            gauges += g; cells += g
        }
        cells += GaugeView(act).apply { style = GaugeView.Style.DIGITAL; setOnClickListener { chooseChannel(-1) } }
        root.add(act.grid(cells, act.prefs.gaugeColumns.coerceIn(1, 4)))
        root.add(act.text("Tap a gauge to switch dial/digital · long-press to change or remove", 12f, C.DIM), top = 2)

        root.add(act.button(if (showAll) "Hide all live values" else "Show all live values") { showAll = !showAll; build() }, top = 14)
        if (showAll) {
            val box = act.card()
            allBox = box
            val chans = Channels.available(Live.info.value.supported, p)
            for (ch in chans) {
                val row = act.kv(ch.name, "–")
                allRows[ch.key] = row.getChildAt(1) as TextView
                box.add(row)
            }
            if (Live.rawPids.isNotEmpty()) {
                box.add(act.title("Raw / status PIDs"))
                for ((pid, hex) in Live.rawPids.toSortedMap()) box.add(act.kv("01%02X ${Pids.byPid[pid]?.name ?: ""}".format(pid), hex))
            }
            if (chans.size <= Channels.derived.size) box.add(act.text("Connect to list every PID your vehicle supports.", 13f, C.DIM), top = 6)
            root.add(box, top = 10)
        }
    }

    override fun onTick() {
        val p = act.profile
        for (g in gauges) g.value = Live.values[g.tag as String]
        if (showAll) for ((k, tv) in allRows) {
            val ch = Channels.get(k, p) ?: continue
            val v = Live.values[k]
            val unit = if (ch.fmt != null) "" else " " + Units.convert(ch.unit, 0.0, p.imperial).second
            tv.text = if (v == null) "–" else Units.format(ch, v, p.imperial) + unit
        }
    }

    private fun save(list: List<String>) { act.db.saveProfile(act.profile.copy(gauges = list)); build() }

    private fun toggleStyle(idx: Int) {
        val l = act.profile.gauges.toMutableList()
        val e = l[idx]
        l[idx] = if (e.endsWith("|d")) e.removeSuffix("|d") else "$e|d"
        save(l)
    }

    private fun chooseChannel(idx: Int) {
        val p = act.profile
        val chans = Channels.available(Live.info.value.supported.ifEmpty { Pids.all.map { it.pid }.toSet() }, p)
        val labels = chans.map { "${it.short}  —  ${it.name}" }.toMutableList()
        if (idx >= 0) labels.add(0, "✕ Remove this gauge")
        act.pick(if (idx >= 0) "Change gauge" else "Add gauge", labels) { i ->
            val l = p.gauges.toMutableList()
            if (idx >= 0 && i == 0) { l.removeAt(idx); save(l); return@pick }
            val ch = chans[if (idx >= 0) i - 1 else i]
            if (idx >= 0) l[idx] = ch.key + (if (l[idx].endsWith("|d")) "|d" else "") else l += ch.key
            save(l)
        }
    }
}
