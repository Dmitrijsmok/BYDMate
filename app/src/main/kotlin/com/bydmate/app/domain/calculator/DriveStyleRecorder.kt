package com.bydmate.app.domain.calculator

import android.util.Log
import com.bydmate.app.data.local.dao.DriveStyleDao
import com.bydmate.app.data.local.entity.DriveStyleEntity
import com.bydmate.app.data.remote.DiParsData
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Scores the driving style of the current ignition session and stores it.
 *
 * The pedals are taken about once a second, like OverDrive's collector does, and repeated in 200 ms
 * ticks for [DriveStyleScorer]. Pushed values fill in where the poll is slow: at a standstill it
 * runs every 5 s and would miss the start of each launch. A car that does not report the pedals
 * gets no score.
 */
@Singleton
class DriveStyleRecorder @Inject constructor(private val dao: DriveStyleDao) {

    private class Reading(val atMs: Long, val speed: Int, val accel: Int, val brake: Int, val parked: Boolean)

    private class Drive(val sessionId: Long, val startMs: Long) {
        val scorer = DriveStyleScorer()
        var last: Reading? = null
        var km = 0.0
        var drivenMs = 0L
        var rowId = 0L
        var savedAtMs = startMs
        var savedDrivingTicks = 0
    }

    private val lock = Any()
    private var drive: Drive? = null

    /** A snapshot from the poll or from a push. [elapsedMs] is monotonic. */
    fun onSnapshot(data: DiParsData, sessionId: Long?, altitude: Altitude?, elapsedMs: Long) = synchronized(lock) {
        if (sessionId == null) return@synchronized
        // A new session is opened by the poll, which saves the previous one first.
        val current = drive ?: Drive(sessionId, elapsedMs).also { drive = it }
        if (current.sessionId == sessionId) current.accept(data, altitude, elapsedMs)
    }

    /** The poll tick: [onSnapshot] plus saving once a minute, in P and at the end of the session. */
    suspend fun onPoll(data: DiParsData, sessionId: Long?, altitude: Altitude?, elapsedMs: Long, wallMs: Long) {
        val finished = synchronized(lock) { drive?.takeIf { it.sessionId != sessionId }?.also { drive = null } }
        finished?.let { save(it, elapsedMs, wallMs) }
        onSnapshot(data, sessionId, altitude, elapsedMs)
        val current = synchronized(lock) { drive } ?: return
        if (data.gear == GEAR_PARK || elapsedMs - current.savedAtMs >= SAVE_EVERY_MS) save(current, elapsedMs, wallMs)
    }

    private fun Drive.accept(data: DiParsData, altitude: Altitude?, elapsedMs: Long) {
        val speed = data.speed ?: return
        val accel = data.pedalAccel ?: return
        val brake = data.pedalBrake ?: return
        last?.let { previous ->
            val gap = elapsedMs - previous.atMs
            if (gap < MIN_GAP_MS) return
            // A value older than 2 s is not repeated any further.
            val held = gap.coerceAtMost(MAX_HOLD_MS)
            repeat(((held + TICK_MS / 2) / TICK_MS).toInt()) { i ->
                scorer.onTick(previous.atMs + i * TICK_MS, previous.speed, previous.accel, previous.brake)
            }
            km += speed * held / MS_PER_HOUR
            if (!previous.parked) drivenMs += gap.coerceAtMost(MAX_DRIVEN_GAP_MS)
        }
        // In P, or standing with the gear unknown, altitude only drifts.
        val canClimb = data.gear?.let { it != GEAR_PARK } ?: (speed > 0)
        if (altitude != null && canClimb) scorer.onAltitude(elapsedMs, altitude)
        last = Reading(elapsedMs, speed, accel, brake, parked = data.gear == GEAR_PARK)
    }

    private suspend fun save(drive: Drive, elapsedMs: Long, wallMs: Long) {
        val row = synchronized(lock) { drive.toRow(elapsedMs, wallMs) } ?: return
        try {
            val id = dao.save(row)
            synchronized(lock) { drive.rowId = id }
            Log.i(TAG, "saved $row")
        } catch (e: android.database.SQLException) {
            Log.w(TAG, "save failed: ${e.message}")
        }
    }

    /** Null when nothing was driven since the last save or the drive is too short to score. */
    private fun Drive.toRow(elapsedMs: Long, wallMs: Long): DriveStyleEntity? {
        val end = last ?: return null
        if (scorer.drivingTicks == savedDrivingTicks || km < MIN_KM || drivenMs < MIN_DRIVEN_MS) return null
        val scores = scorer.scores(km, drivenMs / MS_PER_HOUR) ?: return null
        savedAtMs = elapsedMs
        savedDrivingTicks = scorer.drivingTicks
        // Both edges are counted back from now: the head unit's clock can jump when it syncs after boot.
        return DriveStyleEntity(
            id = rowId,
            startTs = wallMs - (elapsedMs - startMs),
            endTs = wallMs - (elapsedMs - end.atMs),
            anticipation = scores.anticipation,
            smoothness = scores.smoothness,
            speedDiscipline = scores.speedDiscipline,
            consistency = scores.consistency,
            traffic = scores.traffic.name,
            terrain = scores.terrain.name,
        )
    }

    companion object {
        /** The fields worth a push: the rest of a pushed snapshot does not touch the score. */
        val PUSH_FIELDS = setOf("speed", "pedalAccel", "pedalBrake")

        private const val TAG = "DriveStyle"
        private const val GEAR_PARK = 1
        private const val TICK_MS = 200L
        private const val MIN_GAP_MS = 950L
        private const val MAX_HOLD_MS = 2_000L
        private const val MAX_DRIVEN_GAP_MS = 10_000L
        private const val SAVE_EVERY_MS = 60_000L
        private const val MIN_KM = 0.2
        private const val MIN_DRIVEN_MS = 60_000L
        private const val MS_PER_HOUR = 3_600_000.0
    }
}
