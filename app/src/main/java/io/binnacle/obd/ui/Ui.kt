package io.binnacle.obd.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

object C {
    const val BG = 0xFF0E1116.toInt()
    const val CARD = 0xFF171B22.toInt()
    const val CARD2 = 0xFF222935.toInt()
    const val LINE = 0xFF2C3440.toInt()
    const val TEXT = 0xFFE8EAED.toInt()
    const val DIM = 0xFF8B93A1.toInt()
    const val ACCENT = 0xFFFFB020.toInt()
    const val GOOD = 0xFF3DDC84.toInt()
    const val BAD = 0xFFFF5252.toInt()
    const val BLUE = 0xFF4FC3F7.toInt()
    const val PURPLE = 0xFFB388FF.toInt()
    val SERIES = intArrayOf(ACCENT, BLUE, GOOD, PURPLE, BAD)
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun Context.rounded(color: Int, radiusDp: Number = 12, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(radiusDp).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
}

fun Context.text(s: CharSequence, size: Float = 14f, color: Int = C.TEXT, bold: Boolean = false, mono: Boolean = false): TextView =
    TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        typeface = when { mono -> Typeface.MONOSPACE; bold -> Typeface.DEFAULT_BOLD; else -> Typeface.DEFAULT }
    }

fun Context.vbox(padDp: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; val p = dp(padDp); setPadding(p, p, p, p)
}

fun Context.hbox(padDp: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; val p = dp(padDp); setPadding(p, p, p, p)
}

fun Context.card(padDp: Int = 14): LinearLayout = vbox(padDp).apply { background = rounded(C.CARD, 14) }

fun Context.button(label: String, primary: Boolean = false, color: Int = C.ACCENT, onClick: (View) -> Unit): TextView =
    TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) C.BG else color)
        background = if (primary) rounded(color, 10) else rounded(C.CARD2, 10)
        minHeight = dp(44)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        isClickable = true; isFocusable = true
        setOnClickListener(onClick)
    }

fun Context.chip(label: String, active: Boolean = false, color: Int = C.ACCENT, onClick: (View) -> Unit): TextView =
    TextView(this).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (active) C.BG else C.TEXT)
        background = if (active) rounded(color, 18) else rounded(C.CARD2, 18, C.LINE)
        minHeight = dp(38)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        isClickable = true; isFocusable = true
        setOnClickListener(onClick)
    }

fun Context.divider(): View = View(this).apply { setBackgroundColor(C.LINE) }

fun Context.title(s: String): TextView = text(s, 13f, C.DIM, bold = true).apply {
    isAllCaps = true; letterSpacing = 0.08f; setPadding(dp(4), dp(18), 0, dp(8))
}

fun Context.input(hint: String, value: String, numeric: Boolean = false, decimal: Boolean = true): EditText = EditText(this).apply {
    this.hint = hint; setText(value); setTextColor(C.TEXT); setHintTextColor(C.DIM); textSize = 15f
    background = rounded(C.CARD2, 8); setPadding(dp(12), dp(10), dp(12), dp(10))
    if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
    else inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
}

fun <T : View> LinearLayout.add(v: T, w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
                                 weight: Float = 0f, top: Int = 0, end: Int = 0, bottom: Int = 0, start: Int = 0): T {
    val lp = LinearLayout.LayoutParams(w, h, weight)
    val c = context
    lp.setMargins(c.dp(start), c.dp(top), c.dp(end), c.dp(bottom))
    addView(v, lp)
    return v
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Label/value pair row. */
fun Context.kv(k: String, v: String, vColor: Int = C.TEXT): LinearLayout = hbox().apply {
    add(text(k, 14f, C.DIM), 0, WRAP, 1f)
    add(text(v, 14f, vColor, bold = true).apply { gravity = Gravity.END }, WRAP, WRAP)
    setPadding(0, dp(5), 0, dp(5))
}

/** Grid of equal-width cells built from rows of LinearLayouts. */
fun Context.grid(views: List<View>, cols: Int, gapDp: Int = 8): LinearLayout {
    val root = vbox()
    views.chunked(cols).forEach { row ->
        val h = hbox()
        row.forEachIndexed { i, v -> h.add(v, 0, WRAP, 1f, end = if (i < cols - 1) gapDp else 0) }
        repeat(cols - row.size) { h.add(View(this), 0, 1, 1f, start = gapDp) }
        root.add(h, bottom = gapDp)
    }
    return root
}

fun Context.statTile(label: String, value: String, sub: String = "", color: Int = C.TEXT): LinearLayout = card(12).apply {
    add(text(label, 12f, C.DIM))
    add(text(value, 20f, color, bold = true), top = 2)
    if (sub.isNotEmpty()) add(text(sub, 11f, C.DIM), top = 2)
}

fun Context.confirm(title: String, msg: String, ok: String = "OK", onOk: () -> Unit) {
    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title).setMessage(msg)
        .setPositiveButton(ok) { _, _ -> onOk() }.setNegativeButton("Cancel", null).show()
}

fun Context.pick(title: String, items: List<String>, onPick: (Int) -> Unit) {
    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title)
        .setItems(items.toTypedArray()) { _, i -> onPick(i) }.setNegativeButton("Cancel", null).show()
}

fun Context.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

fun Context.scroll(child: View): ScrollView = ScrollView(this).apply { isFillViewport = true; addView(child) }
