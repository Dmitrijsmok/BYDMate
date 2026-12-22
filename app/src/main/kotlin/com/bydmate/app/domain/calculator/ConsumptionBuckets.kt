/*
 * Range model ported from OverDrive (RangeEstimator / ConsumptionBucket),
 * https://github.com/yash-srivastava/Overdrive-release
 *
 * MIT License. Copyright (c) 2026 Yash Srivastava
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.entity.TripEntity
import kotlin.math.sqrt

/** Speed dimension of a bucket: below 40, 40..80, above 80 km/h (trip average). */
enum class SpeedProfile {
    CITY, SUBURBAN, HIGHWAY;

    companion object {
        fun of(kmh: Double): SpeedProfile = when {
            kmh < 40.0 -> CITY
            kmh <= 80.0 -> SUBURBAN
            else -> HIGHWAY
        }
    }
}

/** Outside temperature dimension of a bucket: below 10, 10..25, above 25 °C. */
enum class TempBand {
    COLD, MILD, HOT;

    companion object {
        fun of(celsius: Double): TempBand = when {
            celsius < 10.0 -> COLD
            celsius <= 25.0 -> MILD
            else -> HOT
        }
    }
}

/** Driving style dimension of a bucket: overall score below 40, 40..70, above 70. */
enum class StyleBracket {
    LOW, MID, HIGH;

    companion object {
        fun of(score: Int): StyleBracket = when {
            score < 40 -> LOW
            score <= 70 -> MID
            else -> HIGH
        }
    }
}

/**
 * One completed trip as the model sees it. [temp] is null when the trip has no outside temperature.
 * A trip without a style score counts as [StyleBracket.MID], as in OverDrive.
 */
data class TripConsumption(
    val speed: SpeedProfile,
    val temp: TempBand?,
    val kwhPerKm: Double,
    val style: StyleBracket = StyleBracket.MID,
) {
    companion object {
        private const val MIN_TRIP_KM = 0.5
        private const val MAX_ENGINE_SHARE = 0.05
        private const val MS_PER_HOUR = 3_600_000.0
        private val SANE_KWH_PER_KM = 0.03..0.8

        /** Null when the trip cannot teach the model: too short, no energy, an outlier, driven on the engine. */
        fun from(trip: TripEntity, styleScore: Int? = null): TripConsumption? {
            val km = trip.distanceKm?.takeIf { it > MIN_TRIP_KM } ?: return null
            val rate = (trip.kwhConsumed ?: return null) / km
            if (rate !in SANE_KWH_PER_KM) return null
            if ((trip.hevKm ?: 0.0) / km > MAX_ENGINE_SHARE) return null
            // Trips recorded by TripRecorder carry no average speed, only the two edges.
            val kmh = trip.avgSpeedKmh
                ?: trip.endTs?.let { end -> (end - trip.startTs).takeIf { it > 0 }?.let { km / (it / MS_PER_HOUR) } }
                ?: return null
            val temp = trip.exteriorTemp?.toDouble() ?: trip.tempAvgC ?: trip.exteriorTempEnd?.toDouble()
            val style = styleScore?.let(StyleBracket::of) ?: StyleBracket.MID
            return TripConsumption(SpeedProfile.of(kmh), temp?.let(TempBand::of), rate, style)
        }
    }
}

/** Consumption picked for the current conditions. [bucket] names the level it came from, for the log. */
data class BucketConsumption(
    val bucket: String,
    val kwhPerKm: Double,
    val stdDev: Double,
    val samples: Double,
) {
    /** Few trips widen the interval: 2.5 sigma at 3 trips, 1.0 from 50 on. */
    val ciMultiplier: Double
        get() = 2.5 - 1.5 * ((samples - 3.0) / 47.0).coerceIn(0.0, 1.0)
}

/** Mean consumption of past trips grouped by speed, outside temperature and driving style. */
class ConsumptionBuckets(private val trips: List<TripConsumption>) {

    /**
     * Fallback chain, each level needs [MIN_SAMPLES] trips: the exact bucket; the exact bucket
     * blended with its neighbours, which differ in the style or in the temperature only; the speed
     * profile; all trips.
     */
    fun resolve(speed: SpeedProfile, temp: TempBand, style: StyleBracket): BucketConsumption? {
        val sameSpeed = trips.filter { it.speed == speed }
        val key = "${speed}_${temp}_$style".lowercase()
        return stats(key, sameSpeed.filter { it.temp == temp && it.style == style }) { 1.0 }
            ?: stats("$key(blend)", sameSpeed.filter { it.temp == temp || (it.temp != null && it.style == style) }) {
                when {
                    it.temp != temp -> OTHER_TEMP_WEIGHT
                    it.style != style -> OTHER_STYLE_WEIGHT
                    else -> 1.0
                }
            }
            ?: stats("$speed(profile)".lowercase(), sameSpeed) { 1.0 }
            ?: stats("overall", trips) { 1.0 }
    }

    // OverDrive truncates the neighbours' weighted count to an integer but not their weighted sum,
    // which inflates the blended mean. Here both use the same weight.
    private fun stats(bucket: String, group: List<TripConsumption>, weight: (TripConsumption) -> Double): BucketConsumption? {
        val total = group.sumOf(weight)
        if (total < MIN_SAMPLES) return null
        val mean = group.sumOf { weight(it) * it.kwhPerKm } / total
        val variance = group.sumOf { weight(it) * (it.kwhPerKm - mean) * (it.kwhPerKm - mean) } / total
        return BucketConsumption(bucket, mean, sqrt(variance), total)
    }

    companion object {
        const val MIN_SAMPLES = 3
        private const val OTHER_STYLE_WEIGHT = 0.5
        private const val OTHER_TEMP_WEIGHT = 0.3
    }
}
