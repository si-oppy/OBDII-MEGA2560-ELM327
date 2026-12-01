package io.binnacle.obd.ui

import android.app.AlertDialog
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.Channels
import io.binnacle.obd.core.Live
import io.binnacle.obd.core.Units
import io.binnacle.obd.data.Profile
import io.binnacle.obd.obd.Channel
import io.binnacle.obd.obd.Pids

class GaugesPanel(act: MainActivity) : Panel(act) {
    private val root = act.vbox(10)
    override val view: View = act.scroll(root)
    private val gauges = mutableListOf<GaugeView>()
    private val allRows = HashMap<String, TextView>()
    private var showAll = false
    private var editMode = false

    private enum class PickerFilter { ALL, ON, POPULAR }

    override fun onShow() = build()

    private fun entryKey(entry: String) = entry.substringBefore('|')
    private fun isDigital(entry: String) = entry.endsWith("|d")

    private fun build() {
        val p = act.profile
        root.removeAllViews(); gauges.clear(); allRows.clear()

        // Mobile-friendly top toolbar: choose gauges, edit/reorder, and column count
        val cols = act.prefs.gaugeColumns.coerceIn(1, 3)
        val toolbar = act.hbox().apply { setPadding(0, 0, 0, act.dp(8)) }
        toolbar.add(
            act.button("Gauges (${p.gauges.size})", primary = p.gauges.isEmpty()) { openGaugeSelector() },
            0, WRAP, 1f, end = 6
        )
        if (p.gauges.isNotEmpty()) {
            toolbar.add(
                act.button(if (editMode) "Done" else "Edit", primary = editMode) {
                    editMode = !editMode; build()
                },
                WRAP, WRAP, end = 6
            )
        } else {
            editMode = false
        }
        toolbar.add(
            act.chip("${cols}c", active = false) {
                act.prefs.gaugeColumns = if (cols >= 3) 1 else cols + 1
                build()
            },
            WRAP, WRAP
        )
        root.add(toolbar)

        if (p.gauges.isEmpty()) {
            val empty = act.card(20).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                add(act.text("No gauges enabled", 17f, C.TEXT, bold = true).apply { gravity = Gravity.CENTER })
                add(
                    act.text(
                        "Turn on only the gauges you want to see on your dashboard.",
                        13f, C.DIM
                    ).apply { gravity = Gravity.CENTER },
                    top = 6, bottom = 14
                )
                add(act.button("Choose Gauges", primary = true) { openGaugeSelector() }, MATCH, WRAP)
            }
            root.add(empty, top = 6)
        } else {
            val cells = mutableListOf<View>()
            p.gauges.forEachIndexed { idx, entry ->
                val key = entryKey(entry)
                val digital = isDigital(entry)
                val g = GaugeView(act).apply {
                    channel = Channels.get(key, p)
                    style = if (digital) GaugeView.Style.DIGITAL else GaugeView.Style.DIAL
                    imperial = p.imperial
                    redFrom = when (key) {
                        "010C" -> p.shiftAlertRpm.toDouble()
                        "0105" -> if (p.imperial) 230.0 else 110.0
                        "X:SPEED" -> Units.convert("km/h", p.speedAlertKph, p.imperial).first
                        else -> null
                    }
                    tag = key
                    value = Live.values[key]
                    setOnClickListener { toggleStyle(idx) }
                    setOnLongClickListener { openGaugeSelector(); true }
                }
                gauges += g

                if (editMode) {
                    val wrap = act.vbox()
                    wrap.add(g, MATCH, WRAP)
                    val ctrls = act.hbox().apply { setPadding(0, act.dp(4), 0, 0) }
                    ctrls.add(
                        miniBtn(if (digital) "Dial" else "Num", C.TEXT) { toggleStyle(idx) },
                        0, WRAP, 1f, end = 4
                    )
                    if (idx > 0) {
                        ctrls.add(miniBtn("‹", C.DIM) { moveGauge(idx, idx - 1) }, WRAP, WRAP, end = 4)
                    }
                    if (idx < p.gauges.lastIndex) {
                        ctrls.add(miniBtn("›", C.DIM) { moveGauge(idx, idx + 1) }, WRAP, WRAP, end = 4)
                    }
                    ctrls.add(miniBtn("✕", C.BAD) { removeGauge(idx) }, WRAP, WRAP)
                    wrap.add(ctrls, MATCH, WRAP)
                    cells += wrap
                } else {
                    cells += g
                }
            }
            root.add(act.grid(cells, cols, gapDp = 8))
            root.add(
                act.text(
                    if (editMode) "Use Dial/Num to switch style, ‹ › to reorder, or ✕ to turn off"
                    else "Tap a gauge to switch dial/digital · tap Gauges to turn gauges on or off",
                    12f, C.DIM
                ),
                top = 2
            )
        }

        root.add(
            act.button(if (showAll) "Hide all live values" else "Show all live values") {
                showAll = !showAll; build()
            },
            top = 14
        )
        if (showAll) {
            val box = act.card(12)
            val chans = Channels.available(Live.info.value.supported, p)
            val enabledKeys = p.gauges.map { entryKey(it) }.toSet()
            for (ch in chans) {
                val on = ch.key in enabledKeys
                val row = act.hbox().apply { setPadding(0, act.dp(6), 0, act.dp(6)) }
                row.add(
                    act.text(ch.name, 13f, C.DIM).apply {
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    },
                    0, WRAP, 1f, end = 8
                )
                val valTv = act.text("–", 13f, C.TEXT, bold = true).apply { gravity = Gravity.END }
                allRows[ch.key] = valTv
                row.add(valTv, WRAP, WRAP, end = 8)
                row.add(
                    miniBtn(if (on) "✓" else "+", if (on) C.GOOD else C.ACCENT) {
                        setGaugeEnabled(ch.key, !on)
                    },
                    WRAP, WRAP
                )
                box.add(row)
            }
            if (Live.rawPids.isNotEmpty()) {
                box.add(act.title("Raw / status PIDs"))
                for ((pid, hex) in Live.rawPids.toSortedMap()) {
                    box.add(act.kv("01%02X ${Pids.byPid[pid]?.name ?: ""}".format(pid), hex))
                }
            }
            if (chans.size <= Channels.derived.size) {
                box.add(act.text("Connect to list every PID your vehicle supports.", 13f, C.DIM), top = 6)
            }
            root.add(box, top = 10)
        }
    }

    private fun miniBtn(label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(act).apply {
            text = label; textSize = 12f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(color)
            background = act.rounded(C.CARD2, 8, C.LINE)
            minWidth = act.dp(34); minHeight = act.dp(34)
            setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(6))
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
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

    private fun save(list: List<String>) {
        act.db.saveProfile(act.profile.copy(gauges = list))
        build()
    }

    private fun toggleStyle(idx: Int) {
        val l = act.profile.gauges.toMutableList()
        if (idx !in l.indices) return
        val e = l[idx]
        l[idx] = if (e.endsWith("|d")) e.removeSuffix("|d") else "$e|d"
        save(l)
    }

    private fun moveGauge(from: Int, to: Int) {
        val l = act.profile.gauges.toMutableList()
        if (from !in l.indices || to !in l.indices) return
        val item = l.removeAt(from)
        l.add(to, item)
        save(l)
    }

    private fun removeGauge(idx: Int) {
        val l = act.profile.gauges.toMutableList()
        if (idx !in l.indices) return
        l.removeAt(idx)
        save(l)
    }

    private fun setGaugeEnabled(key: String, enabled: Boolean) {
        val l = act.profile.gauges.toMutableList()
        if (enabled) {
            if (l.none { entryKey(it) == key }) l += key
        } else {
            l.removeAll { entryKey(it) == key }
        }
        save(l)
    }

    private fun openGaugeSelector() {
        val p = act.profile
        val allChannels = Channels.available(
            Live.info.value.supported.ifEmpty { Pids.all.map { it.pid }.toSet() },
            p
        )
        val popularKeys = Profile.DEFAULT_GAUGES.toSet()

        var filter = PickerFilter.ALL
        var query = ""

        val container = act.vbox(14).apply { setBackgroundColor(C.BG) }
        val search = act.input("Search gauges (e.g. RPM, coolant, MPG)…", "")
        container.add(search, bottom = 10)

        val chipsRow = act.hbox()
        container.add(chipsRow, bottom = 8)

        val quickRow = act.hbox()
        container.add(quickRow, bottom = 8)

        val listBox = act.vbox()
        val scroller = ScrollView(act).apply { addView(listBox) }
        val maxListH = (act.resources.displayMetrics.heightPixels * 0.52f).toInt()
        container.add(scroller, MATCH, maxListH)

        var onChip: TextView? = null
        fun updateOnChip() {
            onChip?.text = "On (${act.profile.gauges.size})"
        }

        fun renderList() {
            val current = act.profile.gauges
            val enabledKeys = current.map { entryKey(it) }.toSet()

            chipsRow.removeAllViews()
            chipsRow.add(act.chip("All", filter == PickerFilter.ALL) { filter = PickerFilter.ALL; renderList() }, 0, WRAP, 1f, end = 6)
            onChip = chipsRow.add(act.chip("On (${enabledKeys.size})", filter == PickerFilter.ON) { filter = PickerFilter.ON; renderList() }, 0, WRAP, 1f, end = 6)
            chipsRow.add(act.chip("Popular", filter == PickerFilter.POPULAR) { filter = PickerFilter.POPULAR; renderList() }, 0, WRAP, 1f)

            quickRow.removeAllViews()
            quickRow.add(miniBtn("Defaults", C.ACCENT) {
                save(Profile.DEFAULT_GAUGES)
                renderList()
            }, 0, WRAP, 1f, end = 6)
            quickRow.add(miniBtn("All Off", C.BAD) {
                save(emptyList())
                renderList()
            }, 0, WRAP, 1f)

            listBox.removeAllViews()
            val q = query.trim().lowercase()
            val filtered = allChannels.filter { ch ->
                val matchesFilter = when (filter) {
                    PickerFilter.ALL -> true
                    PickerFilter.ON -> ch.key in enabledKeys
                    PickerFilter.POPULAR -> ch.key in popularKeys
                }
                val matchesQuery = q.isEmpty() ||
                    ch.name.lowercase().contains(q) ||
                    ch.short.lowercase().contains(q) ||
                    ch.key.lowercase().contains(q) ||
                    ch.unit.lowercase().contains(q)
                matchesFilter && matchesQuery
            }

            if (filtered.isEmpty()) {
                listBox.add(
                    act.text(
                        if (filter == PickerFilter.ON) "No gauges turned on yet." else "No matching gauges.",
                        14f, C.DIM
                    ).apply { gravity = Gravity.CENTER; setPadding(0, act.dp(24), 0, act.dp(24)) }
                )
                return
            }

            filtered.forEachIndexed { idx, ch ->
                val isOn = ch.key in enabledKeys
                val row = act.hbox().apply {
                    setPadding(act.dp(4), act.dp(10), act.dp(4), act.dp(10))
                    isClickable = true; isFocusable = true
                }
                val info = act.vbox()
                val titleTv = info.add(act.text(ch.short, 15f, if (isOn) C.ACCENT else C.TEXT, bold = true))
                val unit = if (ch.fmt != null) "" else Units.convert(ch.unit, 0.0, p.imperial).second
                val sub = if (unit.isNotBlank()) "${ch.name} ($unit)" else ch.name
                info.add(
                    act.text(sub, 12f, C.DIM).apply {
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    },
                    top = 2
                )
                row.add(info, 0, WRAP, 1f, end = 8)

                val sw = Switch(act).apply {
                    isChecked = isOn
                    setOnCheckedChangeListener { _, checked ->
                        setGaugeEnabled(ch.key, checked)
                        titleTv.setTextColor(if (checked) C.ACCENT else C.TEXT)
                        updateOnChip()
                        if (filter == PickerFilter.ON && !checked) renderList()
                    }
                }
                row.add(sw, WRAP, WRAP)
                row.setOnClickListener { sw.toggle() }

                listBox.add(row)
                if (idx < filtered.lastIndex) listBox.add(act.divider(), MATCH, act.dp(1))
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                renderList()
            }
        })

        renderList()

        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select Gauges")
            .setView(container)
            .setPositiveButton("Done", null)
            .show()
    }
}
