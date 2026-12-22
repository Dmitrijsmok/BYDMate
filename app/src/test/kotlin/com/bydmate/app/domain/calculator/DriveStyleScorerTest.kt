package com.bydmate.app.domain.calculator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The expected lines were printed by OverDrive's own TripScoreEngine for the same synthetic drives. */
class DriveStyleScorerTest {

    private var seed = 0L
    private fun random(): Int {
        seed = (seed * 1_103_515_245L + 12_345L) and 0x7fffffffL
        return (seed shr 8).toInt()
    }

    /** Drive [k]: 1 Hz readings repeated in 200 ms ticks. Top speed, pedal force, slope and length depend on [k]. */
    private fun score(k: Int): String {
        val seconds = 120 + (k * 37) % 900
        val top = listOf(35, 60, 120, 15)[k % 4]
        val force = listOf(20, 60, 90)[(k / 4) % 3]
        val slope = listOf(0.0, 1.0, 3.0, -3.0)[(k / 12) % 4]
        val stopEvery = if (top > 100) 900 else if (top < 20) 12 else 60
        seed = k + 1L
        var speed = 0.0
        var target = 0.0
        var altitude = 200.0
        var km = 0.0
        val scorer = DriveStyleScorer()
        repeat(seconds) { s ->
            val q = random()
            if (q % stopEvery == 0) target = 0.0 else if (q % 5 == 0) target = top * (50 + q % 51) / 100.0
            val p = random()
            var accel = 0
            var brake = 0
            when {
                target - speed > 2 -> { accel = minOf(100, force / 2 + p % force); speed += accel / 10.0 }
                target - speed < -2 && p % 3 == 0 -> speed -= 2
                target - speed < -2 -> { brake = minOf(100, force / 2 + p % force); speed -= brake / 8.0 }
                target > 0 -> accel = 10 + p % 5
            }
            speed = maxOf(speed, 0.0)
            altitude += slope * speed.toInt() / 360.0
            km += speed.toInt() / 3600.0
            val fix = Altitude(altitude + (random() % 7 - 3), if (k % 2 == 0) 4.0 else null)
            repeat(5) { t ->
                scorer.onTick(1000L + s * 1000L + t * 200L, speed.toInt(), accel, brake)
                scorer.onAltitude(1000L + s * 1000L + t * 200L, fix)
            }
        }
        val r = scorer.scores(km, seconds / 3600.0)!!
        val efficiency = r.efficiency((0.1 + (k % 10) * 0.03) * km, km)
        return "$k ${r.anticipation} ${r.smoothness} ${r.speedDiscipline} $efficiency ${r.consistency} ${r.traffic} ${r.terrain}"
    }

    @Test fun `scores equal those of OverDrive`() {
        // drive, anticipation, smoothness, speed discipline, efficiency, consistency, traffic, terrain
        val expected = listOf(
            "0 36 97 98 87 94 URBAN_FLOW FLAT",
            "1 38 96 98 80 92 URBAN_FLOW FLAT",
            "2 36 96 97 71 94 URBAN_FLOW FLAT",
            "3 97 97 98 50 95 HEAVY_GRIDLOCK FLAT",
            "9 38 83 95 7 61 URBAN_FLOW FLAT",
            "10 76 68 90 92 20 HIGHWAY_CRUISING FLAT",
            "15 100 97 99 55 97 HEAVY_GRIDLOCK HILLY",
            "16 100 95 97 47 84 HEAVY_GRIDLOCK HILLY",
            "23 100 95 98 69 76 HEAVY_GRIDLOCK HILLY",
            "26 93 96 95 64 92 HIGHWAY_CRUISING MOUNTAIN_CLIMB",
            "32 69 92 97 79 70 URBAN_FLOW MOUNTAIN_CLIMB",
            "38 100 96 97 17 93 HIGHWAY_CRUISING MOUNTAIN_DESCENT",
            "41 88 91 96 69 83 URBAN_FLOW MOUNTAIN_DESCENT",
            "47 100 96 98 22 82 HEAVY_GRIDLOCK MOUNTAIN_DESCENT",
        )
        assertEquals(expected, expected.map { score(it.substringBefore(' ').toInt()) })
    }

    @Test fun `too little data gives no score`() {
        val scorer = DriveStyleScorer()
        repeat(29) { scorer.onTick(it * 200L, 50, 10, 0) }
        assertNull(scorer.scores(1.0, 0.1))
    }
}
