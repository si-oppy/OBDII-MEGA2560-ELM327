package io.binnacle.obd.data

import org.json.JSONArray
import org.json.JSONObject

/** User-defined / manufacturer enhanced PID (e.g. mode 22 on the TCM). */
data class CustomPid(
    val name: String,
    val short: String,
    val unit: String,
    val header: String,   // e.g. "7E1" (TCM) or "7E0" (ECM); blank = default broadcast
    val command: String,  // e.g. "2230"
    val formula: String,  // e.g. "A-40"
    val min: Double,
    val max: Double,
) {
    val key get() = "C:${header}:${command}"
    fun toJson() = JSONObject().put("name", name).put("short", short).put("unit", unit).put("header", header)
        .put("command", command).put("formula", formula).put("min", min).put("max", max)
    companion object {
        fun fromJson(o: JSONObject) = CustomPid(o.optString("name"), o.optString("short"), o.optString("unit"), o.optString("header"),
            o.optString("command"), o.optString("formula", "A"), o.optDouble("min", 0.0), o.optDouble("max", 255.0))
    }
}

data class Profile(
    val id: Long = 0,
    val name: String,
    val year: Int,
    val make: String,
    val model: String,
    val trim: String,
    val vin: String = "",
    val engineLiters: Double,
    val cylinders: Int,
    val fuelType: String = "Gasoline",
    val tankGallons: Double,
    /** Volumetric efficiency for MAP-based (speed-density) fuel estimates. */
    val volumetricEff: Double = 0.85,
    val transmission: String,
    val gearRatios: List<Double>,
    val finalDrive: Double,
    val transferLowRatio: Double = 0.0,
    val tireDiameterIn: Double,
    val stockTireDiameterIn: Double,
    val redlineRpm: Int = 6400,
    val shiftAlertRpm: Int = 4500,
    val speedAlertKph: Double = 120.0,
    val idleAlertMin: Double = 5.0,
    val protocol: String = "0",
    val imperial: Boolean = true,
    val gauges: List<String> = DEFAULT_GAUGES,
    val customPids: List<CustomPid> = emptyList(),
    val notes: String = "",
) {
    val title get() = name.ifBlank { "$year $make $model $trim".trim() }
    /** Multiply OBD-reported speed/distance by this to correct for non-stock tires. */
    val speedFactor get() = if (stockTireDiameterIn > 0 && tireDiameterIn > 0) tireDiameterIn / stockTireDiameterIn else 1.0

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name); put("year", year); put("make", make); put("model", model); put("trim", trim); put("vin", vin)
        put("engineLiters", engineLiters); put("cylinders", cylinders); put("fuelType", fuelType); put("tankGallons", tankGallons)
        put("ve", volumetricEff); put("transmission", transmission); put("gearRatios", JSONArray(gearRatios)); put("finalDrive", finalDrive)
        put("transferLow", transferLowRatio); put("tire", tireDiameterIn); put("stockTire", stockTireDiameterIn)
        put("redline", redlineRpm); put("shiftAlert", shiftAlertRpm); put("speedAlert", speedAlertKph); put("idleAlert", idleAlertMin)
        put("protocol", protocol); put("imperial", imperial); put("gauges", JSONArray(gauges))
        put("custom", JSONArray().apply { customPids.forEach { put(it.toJson()) } }); put("notes", notes)
    }

    companion object {
        val DEFAULT_GAUGES = listOf("X:SPEED", "010C", "0105", "ATRV", "X:MPG", "0104", "0111", "X:GEAR", "012F", "X:VAC", "010F", "010E")

        fun fromJson(id: Long, o: JSONObject): Profile {
            fun dl(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getDouble(it) } } ?: emptyList()
            fun sl(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } }
            return Profile(
                id, o.optString("name"), o.optInt("year"), o.optString("make"), o.optString("model"), o.optString("trim"), o.optString("vin"),
                o.optDouble("engineLiters", 2.0), o.optInt("cylinders", 4), o.optString("fuelType", "Gasoline"), o.optDouble("tankGallons", 15.0),
                o.optDouble("ve", 0.85), o.optString("transmission"), dl("gearRatios"), o.optDouble("finalDrive", 3.5),
                o.optDouble("transferLow", 0.0), o.optDouble("tire", 28.0), o.optDouble("stockTire", 28.0), o.optInt("redline", 6400),
                o.optInt("shiftAlert", 4500), o.optDouble("speedAlert", 120.0), o.optDouble("idleAlert", 5.0), o.optString("protocol", "0"),
                o.optBoolean("imperial", true), sl("gauges") ?: DEFAULT_GAUGES,
                o.optJSONArray("custom")?.let { a -> List(a.length()) { CustomPid.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
                o.optString("notes"),
            )
        }

        /** 2015 Jeep Wrangler JK Sahara – 3.6L Pentastar V6, W5A580 5-speed auto, 3.21 axles, 255/70R18. */
        fun wranglerJk2015Sahara() = Profile(
            name = "2015 Jeep Wrangler JK Sahara", year = 2015, make = "Jeep", model = "Wrangler JK", trim = "Sahara",
            engineLiters = 3.6, cylinders = 6, fuelType = "Gasoline",
            tankGallons = 18.6, // 2-door; set 22.5 for an Unlimited (4-door)
            volumetricEff = 0.85,
            transmission = "W5A580 5-speed automatic",
            gearRatios = listOf(3.59, 2.19, 1.41, 1.00, 0.83),
            finalDrive = 3.21, transferLowRatio = 2.72, // Command-Trac NV241 4-Lo
            tireDiameterIn = 32.1, stockTireDiameterIn = 32.1, // 255/70R18
            redlineRpm = 6400, shiftAlertRpm = 4500, speedAlertKph = 120.0, idleAlertMin = 5.0,
            protocol = "6", // ISO 15765-4 CAN 11-bit 500 kbps
            imperial = true,
            notes = "3.6L Pentastar is speed-density (no MAF): fuel use is estimated from MAP/IAT/RPM and fuel trims. " +
                "Tank: 18.6 gal (2-door) / 22.5 gal (Unlimited). Manual NSG370 ratios: 4.46, 2.61, 1.72, 1.25, 1.00, 0.84. " +
                "Update tire size after a lift/tire upgrade to correct speed, distance and MPG.",
        )
    }
}

data class Trip(
    val id: Long,
    val profileId: Long,
    val start: Long,
    val end: Long,
    val distanceM: Double,
    val gpsDistanceM: Double,
    val durationS: Double,
    val movingS: Double,
    val idleS: Double,
    val maxSpeedKph: Double,
    val maxRpm: Double,
    val fuelL: Double,
    val maxCoolantC: Double,
    val hardAccel: Int,
    val hardBrake: Int,
    val hardCorner: Int,
    val speedingS: Double,
    val overRev: Int,
    val score: Double,
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
) {
    val avgSpeedKph get() = if (movingS > 0) distanceM / movingS * 3.6 else 0.0
    val mpg get() = if (fuelL > 0.05) (distanceM / 1609.344) / (fuelL / 3.78541) else Double.NaN
    val lPer100 get() = if (distanceM > 100) fuelL / (distanceM / 100000.0) else Double.NaN
}

data class TripEvent(val tripId: Long, val ts: Long, val type: String, val value: Double, val lat: Double, val lon: Double)

data class SampleRow(
    val ts: Long, val lat: Double, val lon: Double, val alt: Double, val gpsSpeed: Double, val bearing: Double, val accuracy: Double,
    val speedKph: Double, val rpm: Double, val load: Double, val throttle: Double, val coolant: Double, val iat: Double, val map: Double,
    val maf: Double, val fuelRate: Double, val fuelLevel: Double, val voltage: Double, val gear: Double, val accel: Double, val extra: String,
)

data class DtcRecord(val ts: Long, val code: String, val kind: String, val description: String, val ecu: String)
