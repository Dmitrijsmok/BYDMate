package com.bydmate.app.domain.calculator

import android.util.Log
import com.bydmate.app.data.charging.AutoserviceChargingDetector
import com.bydmate.app.data.repository.SettingsRepository
import javax.inject.Singleton

/** Test-friendly seam: production binding is OdometerConsumptionBuffer. */
interface ConsumptionAvgSource {
    suspend fun recentAvgConsumption(): Double
}

/**
 * Intermediate values produced by the range estimation.
 *
 *   rangeKm              = energy down to the BMS cutoff / avgKwhPer100 * 100
 *   remainingKwh         = SOC * effectiveCapacityKwh / 100 - carryOver, down to 0% SOC
 *   effectiveCapacityKwh = capacityKwh (the user's setting) * SoH
 *
 * [lowKm]..[highKm] is the confidence interval and [bucket] the source of the consumption; both
 * are null when the figure does not come from the learned buckets.
 */
data class RangeEstimate(
    val rangeKm: Double,
    val avgKwhPer100: Double,
    val capacityKwh: Double,
    val remainingKwh: Double,
    val effectiveCapacityKwh: Double = capacityKwh,
    val lowKm: Double? = null,
    val highKm: Double? = null,
    val bucket: String? = null,
)

@Singleton
@Suppress("LongParameterList") // one provider per input of the estimate
class RangeCalculator(
    private val buffer: ConsumptionAvgSource,
    private val capacityProvider: suspend () -> Double,
    private val socInterpolator: SocInterpolator,
    private val manualCalculator: ManualRangeCalculator = ManualRangeCalculator(),
    private val methodProvider: suspend () -> String = { SettingsRepository.RANGE_CALC_AUTO },
    private val manualTableProvider: suspend () -> List<SettingsRepository.ManualRangePoint> = { emptyList() },
    private val learnedProvider: suspend () -> BucketConsumption? = { null },
    private val sohProvider: suspend () -> Double? = { null },
) {
    /**
     * Returns full estimation breakdown, or null when inputs are insufficient.
     *
     * When SettingsRepository.KEY_RANGE_CALC_METHOD is "manual", delegates to
     * [ManualRangeCalculator] (a user-edited temperature table) instead of the
     * automatic estimate below. [batteryTempC] is only consulted
     * in that mode, and the table can only be applied when it is known: without a
     * battery temperature (or with a table the manual calculator rejects) we fall
     * back to the automatic estimate silently rather than guessing a temperature.
     *
     * Automatic estimate, OverDrive's model:
     *   remaining_kwh = SOC * cap * SoH / 100 - socInterpolator.carryOver(totalElec, soc)
     *   usable_kwh    = remaining_kwh without the last [BMS_CUTOFF_SOC] %, tapered below [TAPER_SOC] %
     *   range_km      = usable_kwh / consumption of similar past trips ([ConsumptionBuckets])
     *
     * Until there are enough trips for the buckets the consumption comes from [buffer].
     */
    suspend fun estimateDetailed(soc: Int?, totalElecKwh: Double?, batteryTempC: Int? = null): RangeEstimate? {
        if (methodProvider() == SettingsRepository.RANGE_CALC_MANUAL && batteryTempC != null) {
            manualCalculator.estimateDetailed(
                soc = soc,
                temperatureC = batteryTempC,
                table = manualTableProvider(),
                fallbackCapacityKwh = capacityProvider(),
            )?.let { return it }
        }

        if (soc == null || soc <= 0 || soc > 100) return null
        val cap = capacityProvider()
        // Capacity is a free-form user setting: outside the sane EV range it is a
        // typo, not a battery (also rejects NaN/Infinity via the range check).
        if (cap !in CAPACITY_SANE_KWH) return null
        val learned = learnedProvider()
        val avg = learned?.let { it.kwhPerKm * 100.0 } ?: buffer.recentAvgConsumption()
        if (!avg.isFinite() || avg <= 0.0) return null
        var carry = socInterpolator.carryOver(totalElecKwh, soc)
        if (!carry.isFinite()) return null
        // carry is the energy spent since the last 1% SOC step, so it cannot sanely exceed a
        // few percent of capacity. A single odometer/counter glitch can otherwise hand back
        // carry close to the full capacity, zeroing remainingKwh on an otherwise normal drive.
        if (carry > cap * CARRY_SANE_FRACTION) {
            Log.w(TAG, "carryOver=$carry exceeds sane bound (cap=$cap); treating as 0")
            carry = 0.0
        }
        val soh = sohProvider()?.takeIf { it in AutoserviceChargingDetector.SOH_SANITY_MIN..100.0 } ?: 100.0
        val effectiveCap = cap * soh / 100.0
        val remainingKwh = (soc / 100.0) * effectiveCap - carry
        if (!remainingKwh.isFinite() || remainingKwh <= 0.0) return null
        val usableKwh = usableKwh(remainingKwh, effectiveCap)
        val rangeKm = usableKwh / avg * 100.0
        if (!rangeKm.isFinite()) return null
        return RangeEstimate(
            rangeKm = rangeKm,
            avgKwhPer100 = avg,
            capacityKwh = cap,
            remainingKwh = remainingKwh,
            effectiveCapacityKwh = effectiveCap,
            lowKm = learned?.let { usableKwh / (it.kwhPerKm + it.stdDev * it.ciMultiplier) },
            highKm = learned?.let {
                val optimistic = maxOf(it.kwhPerKm * MIN_OPTIMISTIC_SHARE, it.kwhPerKm - it.stdDev * it.ciMultiplier)
                minOf(rangeKm * MAX_HIGH_FACTOR, usableKwh / optimistic)
            },
            bucket = learned?.bucket,
        )
    }

    /**
     * Energy the BMS lets the car spend: nothing below [BMS_CUTOFF_SOC], and a linear taper from
     * [TAPER_SOC] down to it. 0 at the cutoff is a real answer (0 km), not missing data: callers
     * keep the previous figure on null.
     */
    private fun usableKwh(remainingKwh: Double, effectiveCap: Double): Double {
        val soc = remainingKwh / effectiveCap * 100.0
        val aboveCutoff = (soc - BMS_CUTOFF_SOC).coerceAtLeast(0.0)
        val taper = (aboveCutoff / (TAPER_SOC - BMS_CUTOFF_SOC)).coerceAtMost(1.0)
        return effectiveCap * aboveCutoff / 100.0 * taper
    }

    /** Returns estimated range in km, or null when inputs are insufficient. */
    suspend fun estimate(soc: Int?, totalElecKwh: Double?, batteryTempC: Int? = null): Double? =
        estimateDetailed(soc, totalElecKwh, batteryTempC)?.rangeKm

    companion object {
        private const val TAG = "RangeCalculator"

        /** Plausible EV battery capacity bounds for the user-entered setting, kWh. */
        val CAPACITY_SANE_KWH = 1.0..1000.0

        /** carryOver above this fraction of capacity is a counter glitch, not real energy spent
         *  since the last SOC step (~1% of capacity, plus headroom). */
        const val CARRY_SANE_FRACTION = 0.03

        const val BMS_CUTOFF_SOC = 2.0
        const val TAPER_SOC = 5.0
        private const val MIN_OPTIMISTIC_SHARE = 0.3
        private const val MAX_HIGH_FACTOR = 1.8
    }
}
