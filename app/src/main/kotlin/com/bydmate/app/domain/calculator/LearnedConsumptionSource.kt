package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.entity.DriveStyleEntity
import com.bydmate.app.data.local.entity.TripEntity

/**
 * Feeds [ConsumptionBuckets] with the stored trips and the current conditions.
 *
 * The buckets are derived from the trips table instead of being kept in a table of their own:
 * imports, edits and deletions of trips are then always reflected. The derived set is reused for
 * [REFRESH_MS], since the estimate runs on every poll tick.
 *
 * The current style is the average of the last 30 days, not of the current drive, as in OverDrive.
 */
class LearnedConsumptionSource(
    private val tripsProvider: suspend () -> List<TripEntity>,
    private val stylesProvider: suspend () -> List<DriveStyleEntity>,
    /** Average speed of the current drive, km/h; null while parked or in its first kilometre. */
    private val sessionSpeedProvider: suspend () -> Double?,
    private val exteriorTempProvider: () -> Int?,
    /** Monotonic, for the cache. */
    private val nowMs: () -> Long,
    /** Wall clock, for the age of a trip. */
    private val wallMs: () -> Long,
) {
    private class Model(val loadedAt: Long, val buckets: ConsumptionBuckets, val style: StyleBracket)

    @Volatile private var cached: Model? = null
    @Volatile private var lastSpeed: SpeedProfile? = null
    @Volatile private var lastTemp: TempBand? = null

    /** Consumption for the current conditions, or null until there are enough trips. */
    suspend fun current(): BucketConsumption? {
        val speed = sticky(lastSpeed, sessionSpeedProvider() ?: 0.0, SPEED_MARGIN_KMH, SpeedProfile::of)
        val temp = sticky(lastTemp, exteriorTempProvider()?.toDouble() ?: DEFAULT_TEMP_C, TEMP_MARGIN_C, TempBand::of)
        lastSpeed = speed
        lastTemp = temp
        val model = model()
        return model.buckets.resolve(speed, temp, model.style)
    }

    private suspend fun model(): Model {
        val now = nowMs()
        cached?.let { if (now - it.loadedAt < REFRESH_MS) return it }
        val trips = tripsProvider()
        val styles = StyleHistory(stylesProvider())
        val buckets = ConsumptionBuckets(trips.mapNotNull { TripConsumption.from(it, styles.of(it)?.overall) })
        val since = wallMs() - STYLE_DAYS * MS_PER_DAY
        val average = StyleScore.average(trips.filter { it.startTs >= since }.mapNotNull(styles::of))
        return Model(now, buckets, StyleBracket.of(average)).also { cached = it }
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
        private const val STYLE_DAYS = 30L
        private const val MS_PER_DAY = 86_400_000L
        private const val DEFAULT_TEMP_C = 20.0
        private const val SPEED_MARGIN_KMH = 3.0
        private const val TEMP_MARGIN_C = 1.0
    }
}
