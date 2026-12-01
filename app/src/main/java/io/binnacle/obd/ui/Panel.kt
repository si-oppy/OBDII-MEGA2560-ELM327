package io.binnacle.obd.ui

import android.view.View
import io.binnacle.obd.MainActivity

abstract class Panel(val act: MainActivity) {
    abstract val view: View
    open fun onShow() {}
    open fun onTick() {}
}
