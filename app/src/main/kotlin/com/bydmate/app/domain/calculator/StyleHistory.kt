package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.entity.DriveStyleEntity
import com.bydmate.app.data.local.entity.TripEntity
import kotlin.math.roundToInt

/** The five OverDrive scores of one trip. */
data class StyleScore(val axes: List<Int>) {
    val overall: Int get() = (axes.sum() / axes.size.toDouble()).roundToInt()

    companion object {
        /** Overall score of several trips, neutral without any. Rounded per axis, then cut, as in OverDrive. */
        fun average(scores: List<StyleScore>): Int {
            if (scores.isEmpty()) return DriveScores.NEUTRAL.toInt()
            val axes = scores.first().axes.indices.map { i -> scores.map { it.axes[i] }.average().roundToInt() }
            return axes.sum() / axes.size
        }
    }
}

/** Finds the recorded driving style of a trip by time. [styles] are sorted by start and do not overlap. */
class StyleHistory(private val styles: List<DriveStyleEntity>) {

    /** The drive that overlaps the trip most; null when they share less than half of the shorter one. */
    fun of(trip: TripEntity): StyleScore? {
        val end = trip.endTs ?: return null
        val km = trip.distanceKm ?: return null
        val found = styles.binarySearchBy(trip.startTs) { it.endTs }
        val style = generateSequence(if (found < 0) -found - 1 else found) { it + 1 }
            .map { styles.getOrNull(it) }
            .takeWhile { it != null && it.startTs < end }
            .filterNotNull()
            .maxByOrNull { overlap(it, trip.startTs, end) } ?: return null
        val shorter = minOf(end - trip.startTs, style.endTs - style.startTs)
        if (overlap(style, trip.startTs, end) * 2 < shorter) return null
        val scores = DriveScores(
            style.anticipation, style.smoothness, style.speedDiscipline, style.consistency,
            TrafficState.named(style.traffic), Terrain.named(style.terrain),
        )
        return StyleScore(
            listOf(
                scores.anticipation, scores.smoothness, scores.speedDiscipline,
                scores.efficiency(trip.kwhConsumed, km), scores.consistency,
            ),
        )
    }

    private fun overlap(style: DriveStyleEntity, start: Long, end: Long) =
        minOf(style.endTs, end) - maxOf(style.startTs, start)
}
