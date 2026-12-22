package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.entity.TripEntity

/**
 * Feeds [ConsumptionBuckets] with the stored trips and the current conditions.
 *
 * The buckets are derived from the trips table instead of being kept in a table of their own:
 * imports, edits and deletions of trips are then always reflected. The derived set is reused for
 * [REFRESH_MS], since the estimate runs on every poll tick.
 */
class LearnedConsumptionSource(
    private val tripsProvider: suspend () -> List<TripEntity>,
    /** Average speed of the current drive, km/h; null while parked or in its first kilometre. */
    private val sessionSpeedProvider: suspend () -> Double?,
    private val exteriorTempProvider: () -> Int?,
    private val nowMs: () -> Long,
) {
    @Volatile private var cached: Pair<Long, ConsumptionBuckets>? = null
    @Volatile private var lastSpeed: SpeedProfile? = null
    @Volatile private var lastTemp: TempBand? = null

    /** Consumption for the current conditions, or null until there are enough trips. */
    suspend fun current(): BucketConsumption? {
        val speed = sticky(lastSpeed, sessionSpeedProvider() ?: 0.0, SPEED_MARGIN_KMH, SpeedProfile::of)
        val temp = sticky(lastTemp, exteriorTempProvider()?.toDouble() ?: DEFAULT_TEMP_C, TEMP_MARGIN_C, TempBand::of)
        lastSpeed = speed
        lastTemp = temp
        return buckets().resolve(speed, temp)
    }

    private suspend fun buckets(): ConsumptionBuckets {
        val now = nowMs()
        cached?.let { (at, buckets) -> if (now - at < REFRESH_MS) return buckets }
        return ConsumptionBuckets(tripsProvider().mapNotNull(TripConsumption::from)).also { cached = now to it }
    }

    /**
     * Keeps the previous class until the value is [margin] past the boundary: a value hovering at
     * a boundary would otherwise make the range on the widget jump back and forth.
     */
    private fun <T : Comparable<T>> sticky(previous: T?, value: Double, margin: Double, classify: (Double) -> T): T {
        val next = classify(value)
        if (previous == null || next == previous) return next
        val pulledBack = classify(if (next > previous) value - margin else value + margin)
        return if (pulledBack == previous) previous else next
    }

    companion object {
        const val REFRESH_MS = 60_000L
        const val HISTORY_DAYS = 365L
        private const val DEFAULT_TEMP_C = 20.0
        private const val SPEED_MARGIN_KMH = 3.0
        private const val TEMP_MARGIN_C = 1.0
    }
}
