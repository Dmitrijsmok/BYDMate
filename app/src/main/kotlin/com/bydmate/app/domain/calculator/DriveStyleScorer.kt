/*
 * Ported from OverDrive (TripScoreEngine), https://github.com/yash-srivastava/Overdrive-release
 * MIT License. Copyright (c) 2026 Yash Srivastava. Full licence text: ConsumptionBuckets.kt
 */
package com.bydmate.app.domain.calculator

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Traffic of a drive with the scoring limits OverDrive sets for it. */
@Suppress("LongParameterList") // one column per limit
enum class TrafficState(
    val targetCoastMs: Double,
    val maxJerk: Double,
    val maxSpeedStdDev: Double,
    val bestKwhPerKm: Double,
    val worstKwhPerKm: Double,
    val goodCv: Double,
    val badCv: Double,
) {
    HEAVY_GRIDLOCK(800.0, 20.0, 20.0, 0.10, 0.35, 0.45, 1.10),
    URBAN_FLOW(2500.0, 12.0, 16.0, 0.11, 0.32, 0.35, 0.95),
    HIGHWAY_CRUISING(1500.0, 8.0, 12.0, 0.14, 0.35, 0.25, 0.70);

    companion object {
        fun of(avgKmh: Double, stopsPerKm: Double): TrafficState = when {
            avgKmh < 22 && stopsPerKm >= 1.5 -> HEAVY_GRIDLOCK
            avgKmh > 75 && stopsPerKm <= 0.2 -> HIGHWAY_CRUISING
            else -> URBAN_FLOW
        }

        fun named(name: String): TrafficState = entries.find { it.name == name } ?: URBAN_FLOW
    }
}

/** Terrain of a drive with its corrections to the limits of [TrafficState]. */
@Suppress("LongParameterList") // one column per correction
enum class Terrain(
    val bestKwhShift: Double,
    val worstKwhFactor: Double,
    val jerkFactor: Double,
    val coastFactor: Double,
    val cvFactor: Double,
) {
    FLAT(0.0, 1.0, 1.0, 1.0, 1.0),
    HILLY(0.0, 1.25, 1.15, 0.85, 1.15),
    MOUNTAIN_CLIMB(0.0, 1.6, 1.4, 0.6, 1.3),
    MOUNTAIN_DESCENT(-0.05, 1.0, 1.35, 0.5, 1.4);

    companion object {
        fun of(gainPerKm: Double, lossPerKm: Double): Terrain = when {
            gainPerKm > 15 -> MOUNTAIN_CLIMB
            lossPerKm > 15 -> MOUNTAIN_DESCENT
            gainPerKm > 5 || lossPerKm > 5 -> HILLY
            else -> FLAT
        }

        fun named(name: String): Terrain = entries.find { it.name == name } ?: FLAT
    }
}

/**
 * Pedal and speed scores of one drive, each 0..100, 100 is best. The fifth OverDrive score,
 * efficiency, needs the energy of the finished trip, so it is worked out when a trip is matched.
 */
data class DriveScores(
    val anticipation: Int,
    val smoothness: Int,
    val speedDiscipline: Int,
    val consistency: Int,
    val traffic: TrafficState,
    val terrain: Terrain,
) {
    fun efficiency(kwh: Double?, km: Double): Int {
        if (kwh == null || kwh == 0.0 || km < MIN_EFFICIENCY_KM) return NEUTRAL.toInt()
        val best = traffic.bestKwhPerKm + terrain.bestKwhShift
        val worst = traffic.worstKwhPerKm * terrain.worstKwhFactor
        return shrink(curve(kwh / km, best, worst), 1.0)
    }

    companion object {
        const val NEUTRAL = 50.0
        private const val MIN_EFFICIENCY_KM = 0.5
        private const val STEEPNESS = 1.7346

        /** Logistic score: about 85 at [good], 50 halfway, about 15 at [bad]. */
        fun curve(value: Double, good: Double, bad: Double): Double =
            100.0 / (1.0 + exp(STEEPNESS * (value - (good + bad) / 2.0) / ((bad - good) / 2.0)))

        /** Pulls [raw] towards neutral when only a [coverage] share of the drive could be measured. */
        fun shrink(raw: Double, coverage: Double): Int =
            (NEUTRAL + coverage.coerceIn(0.0, 1.0) * (raw - NEUTRAL)).roundToInt().coerceIn(0, 100)
    }
}

/**
 * Streaming driving style score. Fed with [onTick] every 200 ms: OverDrive's limits are set for
 * that step, with the pedals refreshed about once a second and repeated in between.
 */
class DriveStyleScorer {
    private val elevation = ElevationEstimator()
    private val steadiness = SteadinessWindow()

    private var ticks = 0
    var drivingTicks = 0
        private set
    private var stops = 0
    private var wasMoving = false
    private var lastSpeed = 0
    private var lastAccel = 0
    private var lastBrake = 0
    private var jerkSum = 0.0
    private var jerkTicks = 0
    private var coastStartMs: Long? = null
    private var coastSumMs = 0L
    private var coasts = 0

    fun onAltitude(tMs: Long, altitude: Altitude) = elevation.add(tMs, altitude)

    fun onTick(tMs: Long, speedKmh: Int, accel: Int, brake: Int) {
        val driving = speedKmh > MIN_DRIVING_KMH
        ticks++
        if (driving) {
            drivingTicks++
            wasMoving = true
        } else if (speedKmh <= 1 && wasMoving) {
            stops++
            wasMoving = false
        }
        if (driving && lastSpeed > MIN_DRIVING_KMH) {
            jerkSum += (abs(accel - lastAccel) + abs(brake - lastBrake)).toDouble().coerceAtMost(JERK_CAP)
            jerkTicks++
        }
        trackCoast(tMs, coasting = driving && accel < COAST_ACCEL && brake == 0)
        steadiness.add(speedKmh, accel + brake, driving)
        lastSpeed = speedKmh
        lastAccel = accel
        lastBrake = brake
    }

    private fun trackCoast(tMs: Long, coasting: Boolean) {
        val start = coastStartMs
        if (coasting) {
            if (start == null) coastStartMs = tMs
        } else if (start != null) {
            val gap = tMs - start
            if (gap in 1 until MAX_COAST_MS) {
                coastSumMs += gap
                coasts++
            }
            coastStartMs = null
        }
    }

    /** Scores so far, or null while there is too little data. */
    fun scores(km: Double, hours: Double): DriveScores? {
        if (ticks < MIN_TICKS || km <= 0.0 || hours <= 0.0) return null
        val traffic = TrafficState.of(km / hours, stops / km)
        val terrain = Terrain.of(elevation.gainM / km, elevation.lossM / km)
        return DriveScores(
            anticipation(traffic, terrain, km), smoothness(traffic, terrain),
            speedDiscipline(traffic), consistency(traffic, terrain), traffic, terrain,
        )
    }

    /** How long the car rolls with both pedals released before braking or accelerating again. */
    private fun anticipation(traffic: TrafficState, terrain: Terrain, km: Double): Int {
        if (coasts == 0) return DriveScores.NEUTRAL.toInt()
        val target = traffic.targetCoastMs * terrain.coastFactor
        val raw = DriveScores.curve(coastSumMs.toDouble() / coasts, target, target * POOR_COAST_FRACTION)
        return DriveScores.shrink(raw, coasts / (km * COASTS_PER_KM).coerceAtLeast(1.0))
    }

    /** Mean pedal movement per tick while driving. */
    private fun smoothness(traffic: TrafficState, terrain: Terrain): Int {
        if (jerkTicks == 0) return DriveScores.NEUTRAL.toInt()
        val limit = traffic.maxJerk * terrain.jerkFactor
        val raw = DriveScores.curve(jerkSum / jerkTicks, limit * GOOD_JERK_FRACTION, limit)
        return DriveScores.shrink(raw, jerkTicks / (drivingTicks * MIN_JERK_FRACTION).coerceAtLeast(1.0))
    }

    /** Mean speed deviation inside 6 s windows. */
    private fun speedDiscipline(traffic: TrafficState): Int {
        if (steadiness.windows == 0) return DriveScores.NEUTRAL.toInt()
        val limit = traffic.maxSpeedStdDev
        val raw = DriveScores.curve(steadiness.meanSpeedStdDev, limit * GOOD_STDDEV_FRACTION, limit)
        val expected = (drivingTicks.toDouble() / SteadinessWindow.STEP).coerceAtLeast(1.0)
        return DriveScores.shrink(raw, steadiness.windows / expected)
    }

    /** How much the pedal effort differs from one 6 s window to another. */
    private fun consistency(traffic: TrafficState, terrain: Terrain): Int {
        val cv = steadiness.effortCv ?: return DriveScores.NEUTRAL.toInt()
        val raw = DriveScores.curve(cv, traffic.goodCv * terrain.cvFactor, traffic.badCv * terrain.cvFactor)
        return DriveScores.shrink(raw, steadiness.windows / FULL_CONSISTENCY_WINDOWS)
    }

    private companion object {
        const val MIN_TICKS = 30
        const val MIN_DRIVING_KMH = 3
        const val COAST_ACCEL = 5
        const val MAX_COAST_MS = 30_000L
        const val JERK_CAP = 60.0
        const val COASTS_PER_KM = 0.5
        const val POOR_COAST_FRACTION = 0.25
        const val GOOD_JERK_FRACTION = 0.40
        const val MIN_JERK_FRACTION = 0.30
        const val GOOD_STDDEV_FRACTION = 0.45
        const val FULL_CONSISTENCY_WINDOWS = 4.0
    }
}

/** Rolling 6 s window (30 ticks, moved by 15) over the driving ticks: speed deviation and pedal effort. */
private class SteadinessWindow {
    private data class Tick(val speed: Int, val effort: Int, val driving: Boolean)

    private val ticks = ArrayDeque<Tick>()
    private var sinceLast = 0
    private var stdDevSum = 0.0
    private var effortMean = 0.0
    private var effortM2 = 0.0

    var windows = 0
        private set

    val meanSpeedStdDev: Double get() = stdDevSum / windows

    /** Deviation of the windows' pedal effort relative to its mean; null with nothing to compare. */
    val effortCv: Double?
        get() = if (windows < 2 || effortMean <= MIN_EFFORT) null
        else sqrt(effortM2 / windows) / maxOf(effortMean, EFFORT_FLOOR)

    fun add(speed: Int, effort: Int, driving: Boolean) {
        ticks.addLast(Tick(speed.coerceAtMost(SPEED_CAP), effort, driving))
        if (ticks.size > SIZE) ticks.removeFirst()
        sinceLast++
        if (ticks.size < SIZE || sinceLast < STEP) return
        sinceLast = 0
        evaluate(ticks.filter { it.driving })
    }

    private fun evaluate(driving: List<Tick>) {
        if (driving.size < MIN_DRIVING) return
        val mean = driving.sumOf { it.speed } / driving.size.toDouble()
        stdDevSum += sqrt(driving.sumOf { (it.speed - mean) * (it.speed - mean) } / driving.size)
        windows++
        val effort = driving.sumOf { it.effort } / driving.size.toDouble()
        val delta = effort - effortMean
        effortMean += delta / windows
        effortM2 += delta * (effort - effortMean)
    }

    companion object {
        const val STEP = 15
        private const val SIZE = 30
        private const val MIN_DRIVING = 6
        private const val SPEED_CAP = 200
        private const val MIN_EFFORT = 1.0
        private const val EFFORT_FLOOR = 20.0
    }
}
