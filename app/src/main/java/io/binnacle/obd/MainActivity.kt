package io.binnacle.obd

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.binnacle.obd.core.*
import io.binnacle.obd.data.Db
import io.binnacle.obd.data.Profile
import io.binnacle.obd.ui.*
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

class MainActivity : Activity() {
    val scope = MainScope()
    lateinit var db: Db
    lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var content: FrameLayout
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var profileText: TextView
    private lateinit var connectBtn: TextView
    private val tabs = mutableListOf<TextView>()
    private lateinit var panels: List<Panel>
    private var current = 0

    val profile: Profile get() = db.profile(prefs.activeProfileId) ?: db.profiles().first().also { prefs.activeProfileId = it.id }

    private val tick = object : Runnable {
        override fun run() { updateHeader(); panels[current].onTick(); handler.postDelayed(this, 300) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db.get(this); prefs = Prefs(this)
        if (prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = vbox().apply { setBackgroundColor(C.BG); fitsSystemWindows = true }
        // Header
        val header = hbox(10).apply { setPadding(dp(12), dp(10), dp(12), dp(8)) }
        val titleBox = vbox()
        titleBox.add(text("OMNIFARIOUS OBDII", 11f, C.ACCENT, bold = true).apply { letterSpacing = 0.14f })
        profileText = titleBox.add(text("", 15f, C.TEXT, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        val st = hbox()
        statusDot = st.add(View(this).apply { background = rounded(C.DIM, 5) }, dp(8), dp(8), end = 6)
        statusText = st.add(text("", 12f, C.DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, 0, WRAP, 1f)
        titleBox.add(st, top = 2)
        header.add(titleBox, 0, WRAP, 1f, end = 8)
        connectBtn = header.add(button("Connect", primary = true) { toggleConnection() }, WRAP, WRAP)
        root.add(header)
        root.add(divider(), MATCH, dp(1))

        content = root.add(FrameLayout(this), MATCH, 0, 1f)

        root.add(divider(), MATCH, dp(1))
        val bar = hbox().apply { setBackgroundColor(C.CARD); setPadding(dp(6), dp(6), dp(6), dp(6)) }
        panels = listOf(GaugesPanel(this), Vehicle3DPanel(this), StatsPanel(this), DiagnosticsPanel(this), ProfilesPanel(this))
        listOf("Gauges", "3D", "Stats", "Diag", "Profiles").forEachIndexed { i, name ->
            val t = text(name, 12f, C.DIM, bold = true).apply {
                gravity = Gravity.CENTER; minHeight = dp(44); maxLines = 1
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener { show(i) }
            }
            tabs += bar.add(t, 0, WRAP, 1f, start = 2, end = 2)
        }
        root.add(bar)
        setContentView(root)
        show(0)
        requestPerms()
    }

    fun show(i: Int) {
        current = i
        content.removeAllViews()
        content.addView(panels[i].view, FrameLayout.LayoutParams(MATCH, MATCH))
        tabs.forEachIndexed { j, t ->
            t.setTextColor(if (j == i) C.ACCENT else C.DIM)
            t.background = if (j == i) rounded(C.CARD2, 10) else null
        }
        panels[i].onShow()
    }

    fun refreshAll() { panels[current].onShow(); updateHeader() }

    private fun updateHeader() {
        val p = profile
        profileText.text = p.title
        val s = Live.state.value
        val trip = Live.trip
        statusText.text = when {
            s == ConnState.CONNECTED && trip != null -> "● REC ${Units.duration(trip.durationS)} · ${Units.dist(trip.distanceM, p.imperial)} · %.1f Hz".format(Live.pollHz)
            s == ConnState.CONNECTED -> Live.message + " · %.1f Hz".format(Live.pollHz)
            else -> Live.message
        }
        statusDot.background = rounded(when (s) {
            ConnState.CONNECTED -> if (trip != null) C.BAD else C.GOOD
            ConnState.CONNECTING -> C.ACCENT
            ConnState.ERROR -> C.BAD
            else -> C.DIM
        }, 5)
        connectBtn.text = if (s == ConnState.DISCONNECTED) "Connect" else "Disconnect"
    }

    private fun toggleConnection() {
        if (Live.state.value == ConnState.DISCONNECTED) {
            if (!requestPerms()) { toast("Grant permissions, then tap Connect again"); return }
            LoggerService.start(this)
        } else LoggerService.stop(this)
    }

    /** Returns true when everything needed for the selected adapter is granted. */
    private fun requestPerms(): Boolean {
        val need = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { need += Manifest.permission.BLUETOOTH_CONNECT; need += Manifest.permission.BLUETOOTH_SCAN }
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        val bt = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        return prefs.adapterType == AdapterType.DEMO || prefs.adapterType == AdapterType.WIFI || bt
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
