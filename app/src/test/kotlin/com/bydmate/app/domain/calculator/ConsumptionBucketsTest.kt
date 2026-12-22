package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.entity.DriveStyleEntity
import com.bydmate.app.data.local.entity.TripEntity
import com.bydmate.app.domain.calculator.SpeedProfile.CITY
import com.bydmate.app.domain.calculator.SpeedProfile.HIGHWAY
import com.bydmate.app.domain.calculator.SpeedProfile.SUBURBAN
import com.bydmate.app.domain.calculator.StyleBracket.HIGH
import com.bydmate.app.domain.calculator.StyleBracket.LOW
import com.bydmate.app.domain.calculator.StyleBracket.MID
import com.bydmate.app.domain.calculator.TempBand.COLD
import com.bydmate.app.domain.calculator.TempBand.HOT
import com.bydmate.app.domain.calculator.TempBand.MILD
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConsumptionBucketsTest {

    private fun trips(n: Int, speed: SpeedProfile, temp: TempBand?, rate: Double, style: StyleBracket = MID) =
        List(n) { TripConsumption(speed, temp, rate, style) }

    @Suppress("LongParameterList") // test factory: one optional field per rule
    private fun trip(
        km: Double? = 10.0,
        kwh: Double? = 1.8,
        speed: Double? = 50.0,
        temp: Int? = 15,
        endTs: Long? = 1_200_000L,
        hevKm: Double? = null,
    ) = TripEntity(
        startTs = 0L, endTs = endTs, distanceKm = km, kwhConsumed = kwh,
        avgSpeedKmh = speed, exteriorTemp = temp, hevKm = hevKm,
    )

    @Test fun `class boundaries match OverDrive`() {
        assertEquals(listOf(CITY, SUBURBAN, SUBURBAN, HIGHWAY), listOf(39.9, 40.0, 80.0, 80.1).map(SpeedProfile::of))
        assertEquals(listOf(COLD, MILD, MILD, HOT), listOf(9.0, 10.0, 25.0, 26.0).map(TempBand::of))
        assertEquals(listOf(LOW, MID, MID, HIGH), listOf(39, 40, 70, 71).map(StyleBracket::of))
    }

    @Test fun `exact bucket wins with three trips`() {
        val b = ConsumptionBuckets(
            listOf(0.14, 0.16, 0.18).map { TripConsumption(CITY, MILD, it) } + trips(20, CITY, COLD, 0.30),
        ).resolve(CITY, MILD, MID)!!
        assertEquals("city_mild_mid", b.bucket)
        assertEquals(0.16, b.kwhPerKm, 1e-9)
        assertEquals(0.016330, b.stdDev, 1e-6)
        assertEquals(3.0, b.samples, 1e-9)
    }

    @Test fun `thin bucket is blended with other temperatures at weight 0_3`() {
        val b = ConsumptionBuckets(trips(2, CITY, COLD, 0.24) + trips(10, CITY, MILD, 0.16)).resolve(CITY, COLD, MID)!!
        assertEquals("city_cold_mid(blend)", b.bucket)
        // (2 × 0.24 + 3 × 0.16) / 5
        assertEquals(0.192, b.kwhPerKm, 1e-9)
    }

    @Test fun `blend of equal rates keeps the rate`() {
        // OverDrive's integer truncation gave 0.63 / 3 = 0.21 here
        val b = ConsumptionBuckets(trips(2, CITY, COLD, 0.18) + trips(5, CITY, MILD, 0.18)).resolve(CITY, COLD, MID)!!
        assertEquals(0.18, b.kwhPerKm, 1e-9)
    }

    @Test fun `thin bucket is blended with other styles at 0_5 and other temperatures of the same style at 0_3`() {
        val b = ConsumptionBuckets(
            trips(2, CITY, MILD, 0.15, HIGH) + trips(4, CITY, MILD, 0.20, LOW) + trips(10, CITY, COLD, 0.25, HIGH) +
                trips(10, CITY, COLD, 0.70, LOW),
        ).resolve(CITY, MILD, HIGH)!!
        assertEquals("city_mild_high(blend)", b.bucket)
        // (2 × 0.15 + 2 × 0.20 + 3 × 0.25) / 7; cold trips in another style differ in both and stay out
        assertEquals(1.45 / 7, b.kwhPerKm, 1e-9)
    }

    @Test fun `falls back to the speed profile, then to all trips, then to null`() {
        val few = trips(1, CITY, COLD, 0.20) + trips(2, CITY, null, 0.17)
        val profile = ConsumptionBuckets(few + trips(9, HIGHWAY, COLD, 0.25)).resolve(CITY, COLD, MID)!!
        assertEquals("city(profile)", profile.bucket)
        assertEquals(0.18, profile.kwhPerKm, 1e-9)

        assertEquals("overall", ConsumptionBuckets(few).resolve(HIGHWAY, HOT, MID)!!.bucket)
        assertNull(ConsumptionBuckets(few.take(2)).resolve(CITY, COLD, MID))
        assertNull(ConsumptionBuckets(emptyList()).resolve(CITY, COLD, MID))
    }

    @Test fun `trips that cannot teach the model are skipped`() {
        assertEquals(TripConsumption(SUBURBAN, MILD, 0.18), TripConsumption.from(trip()))
        val skipped = mapOf(
            "too short" to trip(km = 0.5, kwh = 0.1),
            "no distance" to trip(km = null),
            "no energy" to trip(kwh = null),
            "rate too low" to trip(kwh = 0.2),
            "rate too high" to trip(kwh = 9.0),
            "driven on the engine" to trip(hevKm = 1.0),
            "no speed and no end" to trip(speed = null, endTs = null),
        )
        for ((label, t) in skipped) assertNull(label, TripConsumption.from(t))
    }

    @Test fun `speed comes from the trip edges when it was not stored`() {
        // 10 km in 20 minutes = 30 km/h
        assertEquals(CITY, TripConsumption.from(trip(speed = null))!!.speed)
        assertNull(TripConsumption.from(trip(temp = null))!!.temp)
    }

    @Test fun `source picks the bucket for the current conditions and does not flap at a boundary`() = runTest {
        var speed: Double? = 50.0
        var temp: Int? = 15
        val stored = List(3) { trip(kwh = 1.8) } + List(3) { trip(kwh = 1.5, speed = 20.0) } +
            List(3) { trip(kwh = 2.4, temp = 0) }
        val s = LearnedConsumptionSource({ stored }, { emptyList() }, { speed }, { temp }, { 0L }, { 0L })
        assertEquals("suburban_mild_mid", s.current()!!.bucket)
        speed = 38.0
        assertEquals("suburban_mild_mid", s.current()!!.bucket)
        speed = 36.0
        assertEquals("city_mild_mid", s.current()!!.bucket)
        speed = 42.0
        assertEquals("city_mild_mid", s.current()!!.bucket)
        speed = 50.0
        temp = 9
        assertEquals("suburban_mild_mid", s.current()!!.bucket)
        temp = 8
        assertEquals("suburban_cold_mid", s.current()!!.bucket)
        // parked, no temperature: city at OverDrive's default 20 °C
        speed = null
        temp = null
        assertEquals("city_mild_mid", s.current()!!.bucket)
    }

    @Test fun `source reloads trips once a minute`() = runTest {
        var now = 0L
        var loads = 0
        var stored = emptyList<TripEntity>()
        val s = LearnedConsumptionSource({ loads++; stored }, { emptyList() }, { 50.0 }, { 15 }, { now }, { now })
        assertNull(s.current())
        stored = List(3) { trip() }
        now = 59_999L
        assertNull(s.current())
        now = 60_000L
        assertNotNull(s.current())
        assertEquals(2, loads)
    }

    private fun style(start: Long, end: Long, score: Int) =
        DriveStyleEntity(0, start, end, score, score, score, score, "URBAN_FLOW", "FLAT")

    @Test fun `source groups trips by their recorded style and uses the 30-day average as the current one`() = runTest {
        val day = 86_400_000L
        val calm = List(3) { trip(kwh = 1.4).copy(startTs = it * day, endTs = it * day + 1_200_000) }
        val hard = List(3) { trip(kwh = 2.2).copy(startTs = (40 + it) * day, endTs = (40 + it) * day + 1_200_000) }
        val styles = calm.map { style(it.startTs, it.endTs!!, 95) } + hard.map { style(it.startTs, it.endTs!!, 20) }
        suspend fun at(now: Long) =
            LearnedConsumptionSource({ calm + hard }, { styles }, { 50.0 }, { 15 }, { 0L }, { now }).current()!!
        assertEquals("suburban_mild_low", at(43 * day).bucket)
        assertEquals(0.22, at(43 * day).kwhPerKm, 1e-9)
        // nothing scored in the last 30 days: neutral
        assertEquals("suburban_mild_mid(blend)", at(100 * day).bucket)
    }

    @Test fun `style is matched to the drive that overlaps the trip most`() {
        val history = StyleHistory(listOf(style(0, 90, 10), style(100, 1_000, 90), style(1_100, 5_000, 30)))
        fun anticipation(start: Long, end: Long?) =
            history.of(trip().copy(startTs = start, endTs = end))?.axes?.first()
        assertEquals(90, anticipation(80, 1_050))
        assertEquals(30, anticipation(2_000, 2_100)) // inside a longer recorded drive
        assertNull(anticipation(900, 1_150)) // only the edges touch
        assertNull(anticipation(6_000, 7_000))
        assertNull(anticipation(100, null))
    }

    @Test fun `average score rounds each axis and cuts the total like OverDrive`() {
        assertEquals(50, StyleScore.average(emptyList()))
        assertEquals(41, StyleScore.average(listOf(StyleScore(listOf(40, 41, 42, 43, 43)))))
        assertEquals(42, StyleScore(listOf(40, 41, 42, 43, 43)).overall)
    }
}
