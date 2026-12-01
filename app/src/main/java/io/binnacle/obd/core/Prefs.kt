package io.binnacle.obd.core

import android.content.Context

enum class AdapterType(val label: String) { BT_CLASSIC("Bluetooth (classic SPP)"), BLE("Bluetooth LE"), WIFI("WiFi"), DEMO("Demo simulator") }

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("binnacle", Context.MODE_PRIVATE)
    var adapterType: AdapterType
        get() = runCatching { AdapterType.valueOf(sp.getString("adapterType", AdapterType.DEMO.name)!!) }.getOrDefault(AdapterType.DEMO)
        set(v) = sp.edit().putString("adapterType", v.name).apply()
    var btAddress: String get() = sp.getString("btAddress", "")!!; set(v) = sp.edit().putString("btAddress", v).apply()
    var btName: String get() = sp.getString("btName", "")!!; set(v) = sp.edit().putString("btName", v).apply()
    var wifiHost: String get() = sp.getString("wifiHost", "192.168.0.10")!!; set(v) = sp.edit().putString("wifiHost", v).apply()
    var wifiPort: Int get() = sp.getInt("wifiPort", 35000); set(v) = sp.edit().putInt("wifiPort", v).apply()
    var activeProfileId: Long get() = sp.getLong("activeProfile", 1L); set(v) = sp.edit().putLong("activeProfile", v).apply()
    var autoReconnect: Boolean get() = sp.getBoolean("autoReconnect", true); set(v) = sp.edit().putBoolean("autoReconnect", v).apply()
    var keepScreenOn: Boolean get() = sp.getBoolean("keepScreenOn", true); set(v) = sp.edit().putBoolean("keepScreenOn", v).apply()
    var gaugeColumns: Int get() = sp.getInt("gaugeColumns", 2); set(v) = sp.edit().putInt("gaugeColumns", v).apply()
    var vehicleColor: Int get() = sp.getInt("vehicleColor", 0xFFC8B589.toInt()); set(v) = sp.edit().putInt("vehicleColor", v).apply()
}
