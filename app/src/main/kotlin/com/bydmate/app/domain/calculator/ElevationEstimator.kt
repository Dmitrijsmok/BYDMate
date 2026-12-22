/*
 * Ported from OverDrive (ElevationEstimator), https://github.com/yash-srivastava/Overdrive-release
 * MIT License. Copyright (c) 2026 Yash Srivastava. Full licence text: ConsumptionBuckets.kt
 */
package com.bydmate.app.domain.calculator

/** Altitude of a GPS fix. [accuracyM] is null when the receiver does not report a vertical accuracy. */
data class Altitude(val meters: Double, val accuracyM: Double?)

/**
 * Metres climbed and descended from noisy GPS altitude: a 10 s moving median, then only movement
 * past a noise band counts. The band is 5 m or the reported vertical accuracy if that is larger.
 *
 * OverDrive also resets on a switch between sea-level and ellipsoidal altitude; Android's Location
 * always gives the ellipsoidal one, so there is nothing to switch here.
 */
class ElevationEstimator {
    private data class Fix(val tMs: Long, val altitude: Altitude)

    private val window = ArrayDeque<Fix>()
    private var extremum: Double? = null
    private var direction = 0

    var gainM = 0.0
        private set
    var lossM = 0.0
        private set

    fun add(tMs: Long, altitude: Altitude) {
        if (altitude.meters.isNaN() || altitude.meters == 0.0) return
        if ((altitude.accuracyM ?: 0.0) > MAX_ACCURACY_M) return
        if (window.isNotEmpty() && tMs - window.last().tMs > MAX_GAP_MS) reset()

        window.addLast(Fix(tMs, altitude))
        while (tMs - window.first().tMs > WINDOW_MS) window.removeFirst()

        val smoothed = median(window.map { it.altitude.meters })
        val accuracies = window.mapNotNull { fix -> fix.altitude.accuracyM?.takeIf { it > 0 } }
        val band = maxOf(NOISE_M, if (accuracies.isEmpty()) 0.0 else median(accuracies))
        follow(smoothed, band)
    }

    private fun follow(altitude: Double, band: Double) {
        val delta = altitude - (extremum ?: altitude.also { extremum = it })
        when {
            // Still going the same way: count it.
            direction > 0 && delta > 0 -> gainM += delta
            direction < 0 && delta < 0 -> lossM -= delta
            // A turn, or the first direction: the band itself is not counted.
            direction <= 0 && delta >= band -> direction = 1
            direction >= 0 && delta <= -band -> direction = -1
            else -> return
        }
        extremum = altitude
    }

    private fun reset() {
        window.clear()
        extremum = null
        direction = 0
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private companion object {
        const val NOISE_M = 5.0
        const val MAX_ACCURACY_M = 10.0
        const val WINDOW_MS = 10_000L
        const val MAX_GAP_MS = 30_000L
    }
}
