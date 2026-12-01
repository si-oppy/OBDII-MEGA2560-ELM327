package io.binnacle.obd.core

import io.binnacle.obd.data.Profile
import kotlin.math.PI
import kotlin.math.abs

object Derived {
    private const val GAS_DENSITY_G_PER_L = 745.0
    private const val STOICH = 14.7

    /** Air mass flow in g/s: MAF sensor if present, else speed-density from MAP/IAT/RPM. */
    fun airFlow(v: Map<String, Double>, p: Profile): Double? {
        v["0110"]?.let { return it }
        val rpm = v["010C"] ?: return null
        val map = v["010B"] ?: return null
        val iatK = (v["010F"] ?: 25.0) + 273.15
        val moles = map * 1000 * (p.engineLiters / 1000.0) / (8.314 * iatK)
        return moles * 28.97 * p.volumetricEff * rpm / 120.0
    }

    /** Fuel flow in L/h. */
    fun fuelRate(v: Map<String, Double>, p: Profile): Double? {
        v["015E"]?.let { return it }
        if (v["0103"] == 4.0 && (v["010C"] ?: 0.0) > 1000) return 0.0 // decel fuel cut-off
        val air = airFlow(v, p) ?: return null
        val lambda = v["0144"]?.takeIf { it in 0.5..1.5 } ?: 1.0
        val afr = if (p.fuelType.startsWith("Diesel")) 25.0 else STOICH * lambda
        return air / afr / GAS_DENSITY_G_PER_L * 3600.0
    }

    fun gear(speedKph: Double, rpm: Double, p: Profile): Double {
        if (speedKph < 4 || rpm < 500 || p.gearRatios.isEmpty() || p.finalDrive <= 0) return if (speedKph < 1) 0.0 else Double.NaN
        val wheelRpm = (speedKph * 1000 / 60) / (PI * p.tireDiameterIn * 0.0254)
        val overall = rpm / wheelRpm / p.finalDrive
        fun best(ratio: Double): Int? {
            val i = p.gearRatios.indices.minByOrNull { abs(p.gearRatios[it] - ratio) / p.gearRatios[it] } ?: return null
            return if (abs(p.gearRatios[i] - ratio) / p.gearRatios[i] < 0.10) i + 1 else null
        }
        best(overall)?.let { return it.toDouble() }
        if (p.transferLowRatio > 1) best(overall / p.transferLowRatio)?.let { return 10.0 + it }
        return Double.NaN
    }

    /** Compute all derived channels into [v] (in place). */
    fun compute(v: MutableMap<String, Double>, p: Profile, gpsSpeedKph: Double?, accelG: Double?, trip: io.binnacle.obd.data.Trip?) {
        val obdSpeed = v["010D"]
        val speed = obdSpeed?.times(p.speedFactor) ?: gpsSpeedKph
        speed?.let { v["X:SPEED"] = it }
        gpsSpeedKph?.let { v["X:GPSSPD"] = it }
        airFlow(v, p)?.let { v["X:MAF"] = it; v["X:HP"] = it * 1.3 }
        val fr = fuelRate(v, p)
        if (fr != null) {
            v["X:FUELRATE"] = fr
            val gph = fr * 0.264172
            val mph = (speed ?: 0.0) * 0.621371
            v["X:MPG"] = if (mph < 1) 0.0 else if (gph < 0.01) 99.0 else (mph / gph).coerceAtMost(99.0)
        }
        val baro = v["0133"] ?: 101.3
        v["010B"]?.let { v["X:VAC"] = (baro - it).coerceAtLeast(0.0) }
        val rpm = v["010C"]
        if (speed != null && rpm != null) v["X:GEAR"] = gear(speed, rpm, p)
        accelG?.let { v["X:ACCEL"] = it }
        trip?.let { t ->
            v["X:FUELUSED"] = t.fuelL
            v["X:SCORE"] = t.score
            if (!t.mpg.isNaN()) v["X:AVGMPG"] = t.mpg
            val level = v["012F"]
            val mpg = if (!t.mpg.isNaN() && t.distanceM > 3000) t.mpg else null
            if (level != null && mpg != null) v["X:RANGE"] = level / 100 * p.tankGallons * mpg * 1.609344
        }
    }
}
