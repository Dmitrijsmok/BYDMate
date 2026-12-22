package com.bydmate.app.domain.calculator

import com.bydmate.app.data.repository.SettingsRepository

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeCalculatorTest {

    private fun newCalc(
        capacity: Double = 72.9,
        recentAvg: Double = 18.0,
        carry: Double = 0.0,
    ) = RangeCalculator(
        buffer = StubBuffer(recentAvg),
        capacityProvider = { capacity },
        socInterpolator = StubInterpolator(carry),
    )

    @Test fun `null SOC returns null`() = runBlocking {
        val c = newCalc()
        assertNull(c.estimate(soc = null, totalElecKwh = 1500.0))
    }

    @Test fun `normal case 50 percent at 18 avg`() = runBlocking {
        val c = newCalc(capacity = 72.9, recentAvg = 18.0)
        // (50% - 2% cutoff) × 72.9 = 34.99 kWh; 34.99 / 18 × 100 = 194.4 km
        assertEquals(194.4, c.estimate(soc = 50, totalElecKwh = 1500.0)!!, 0.5)
    }

    @Test fun `carry reduces remaining kwh`() = runBlocking {
        val c = newCalc(capacity = 72.9, recentAvg = 18.0, carry = 0.5)
        // (48% × 72.9 - 0.5) / 18 × 100 ≈ 191.6 km
        assertEquals(191.6, c.estimate(soc = 50, totalElecKwh = 1500.0)!!, 0.5)
    }

    @Test fun `carry glitch near full capacity is discarded, not treated as real`() = runBlocking {
        // A counter glitch handing back carry close to the full pack must not zero the range —
        // carry above CARRY_SANE_FRACTION of capacity is discarded and treated as 0.
        val c = newCalc(capacity = 72.0, recentAvg = 18.0, carry = 35.99)
        // 48% × 72 = 34.56 kWh (carry ignored); 34.56 / 18 × 100 = 192 km
        assertEquals(192.0, c.estimate(soc = 50, totalElecKwh = 1500.0)!!, 0.5)
    }

    @Test fun `zero avg returns null`() = runBlocking {
        val c = newCalc(recentAvg = 0.0)
        assertNull(c.estimate(soc = 50, totalElecKwh = 1500.0))
    }

    @Test fun `detailed exposes avg capacity and remaining kwh`() = runTest {
        val c = newCalc()
        val est = c.estimateDetailed(50, null)!!
        assertEquals(18.0, est.avgKwhPer100, 1e-9)
        assertEquals(72.9, est.capacityKwh, 1e-9)
        assertEquals(36.45, est.remainingKwh, 1e-9)
        assertEquals(72.9, est.effectiveCapacityKwh, 1e-9)
        assertEquals(0.48 * 72.9 / 18.0 * 100.0, est.rangeKm, 1e-9)
        assertNull(est.bucket)
    }

    @Test fun `detailed null on null soc`() = runTest {
        val c = newCalc()
        assertNull(c.estimateDetailed(null, null))
    }

    @Test fun `estimate delegates to detailed`() = runTest {
        val c = newCalc()
        assertEquals(c.estimateDetailed(50, null)!!.rangeKm, c.estimate(50, null)!!, 1e-9)
    }

    // Sentinel / non-finite guard (MAJOR 1): every bad input gives null
    @Test fun `insane soc, capacity or carry returns null`() = runBlocking {
        data class Case(val label: String, val soc: Int, val capacity: Double, val carry: Double)
        val cases = listOf(
            Case("soc above 100", 101, 72.9, 0.0),
            Case("NaN capacity", 50, Double.NaN, 0.0),
            Case("Infinity capacity", 50, Double.POSITIVE_INFINITY, 0.0),
            Case("NaN carry", 50, 72.9, Double.NaN),
            Case("finite but absurd capacity", 100, Double.MAX_VALUE, 0.0),
            Case("capacity above sane bound", 50, 1001.0, 0.0),
            Case("capacity below sane bound", 50, 0.5, 0.0),
        )
        for (c in cases) {
            val calc = newCalc(capacity = c.capacity, carry = c.carry)
            assertNull("case: ${c.label}", calc.estimate(soc = c.soc, totalElecKwh = 1500.0))
        }
    }

    @Test fun `capacity change applies immediately`() = runBlocking {
        var cap = 50.0
        val c = RangeCalculator(
            buffer = StubBuffer(18.0),
            capacityProvider = { cap },
            socInterpolator = StubInterpolator(0.0),
        )
        val before = c.estimate(soc = 50, totalElecKwh = 1500.0)!!
        cap = 72.9
        val after = c.estimate(soc = 50, totalElecKwh = 1500.0)!!
        assertTrue("range increased after capacity bump", after > before * 1.4)
    }

    private fun learnedCalc(learned: BucketConsumption?, soh: Double? = null) = RangeCalculator(
        buffer = StubBuffer(18.0),
        capacityProvider = { 60.0 },
        socInterpolator = StubInterpolator(0.0),
        learnedProvider = { learned },
        sohProvider = { soh },
    )

    @Test fun `learned bucket replaces the recent average`() = runTest {
        val est = learnedCalc(BucketConsumption("city_mild", 0.15, 0.03, 3.0)).estimateDetailed(52, null)!!
        // 50% × 60 = 30 kWh usable
        assertEquals(200.0, est.rangeKm, 1e-9)
        assertEquals(15.0, est.avgKwhPer100, 1e-9)
        assertEquals("city_mild", est.bucket)
        // 3 samples: ±2.5 sigma → 0.225 and 0.075 kWh/km; the high side is capped at 1.8 × range
        assertEquals(30.0 / 0.225, est.lowKm!!, 1e-9)
        assertEquals(360.0, est.highKm!!, 1e-9)
    }

    @Test fun `many samples narrow the interval to one sigma`() = runTest {
        val est = learnedCalc(BucketConsumption("city_mild", 0.15, 0.03, 50.0)).estimateDetailed(52, null)!!
        assertEquals(30.0 / 0.18, est.lowKm!!, 1e-9)
        assertEquals(30.0 / 0.12, est.highKm!!, 1e-9)
    }

    @Test fun `soh scales the energy and an implausible soh is ignored`() = runTest {
        val bucket = BucketConsumption("city_mild", 0.15, 0.0, 10.0)
        val worn = learnedCalc(bucket, soh = 90.0).estimateDetailed(52, null)!!
        assertEquals(180.0, worn.rangeKm, 1e-9)
        assertEquals(60.0, worn.capacityKwh, 1e-9)
        assertEquals(54.0, worn.effectiveCapacityKwh, 1e-9)
        for (soh in listOf(0.0, 49.0, 101.0, 255.0, Double.NaN)) {
            assertEquals("soh=$soh", 200.0, learnedCalc(bucket, soh).estimate(52, null)!!, 1e-9)
        }
    }

    @Test fun `range tapers below 5 percent and is zero, not null, at the cutoff`() = runTest {
        val c = learnedCalc(BucketConsumption("city_mild", 0.15, 0.0, 10.0))
        // 5%: 3% × 60 / 0.15 = 12 km; 4%: 2% × 60 / 0.15 × 2/3 ≈ 5.3 km
        assertEquals(12.0, c.estimate(5, null)!!, 1e-9)
        assertEquals(16.0 / 3.0, c.estimate(4, null)!!, 1e-9)
        assertEquals(0.0, c.estimate(2, null)!!, 1e-9)
        assertEquals(0.0, c.estimate(1, null)!!, 1e-9)
    }

    @Test fun `manual mode uses supplied battery temperature`() = runTest {
        val table = listOf(
            SettingsRepository.ManualRangePoint(temperatureC = -20, consumptionKwhPer100Km = 30.0),
            SettingsRepository.ManualRangePoint(temperatureC = 20, consumptionKwhPer100Km = 10.0),
        )
        val c = RangeCalculator(
            buffer = StubBuffer(18.0),
            capacityProvider = { 60.0 },
            socInterpolator = StubInterpolator(0.0),
            methodProvider = { SettingsRepository.RANGE_CALC_MANUAL },
            manualTableProvider = { table },
        )

        val cold = c.estimate(soc = 50, totalElecKwh = null, batteryTempC = -20)!!
        val warm = c.estimate(soc = 50, totalElecKwh = null, batteryTempC = 20)!!

        assertEquals(100.0, cold, 1e-9)
        assertEquals(300.0, warm, 1e-9)
    }

    @Test fun `manual mode without battery temperature falls back to auto`() = runTest {
        val table = listOf(
            SettingsRepository.ManualRangePoint(temperatureC = -20, consumptionKwhPer100Km = 30.0),
            SettingsRepository.ManualRangePoint(temperatureC = 20, consumptionKwhPer100Km = 10.0),
        )
        val c = RangeCalculator(
            buffer = StubBuffer(18.0),
            capacityProvider = { 60.0 },
            socInterpolator = StubInterpolator(0.0),
            methodProvider = { SettingsRepository.RANGE_CALC_MANUAL },
            manualTableProvider = { table },
        )

        // 48% × 60 = 28.8 kWh; 28.8 / 18 × 100 = 160 km — the automatic estimate, not the table
        val est = c.estimateDetailed(soc = 50, totalElecKwh = null, batteryTempC = null)!!
        assertEquals(18.0, est.avgKwhPer100, 1e-9)
        assertEquals(28.8 / 18.0 * 100.0, est.rangeKm, 1e-9)
    }

    @Test fun `manual mode with unusable table falls back to auto`() = runTest {
        // zero consumption makes the manual calculator return null
        val table = listOf(SettingsRepository.ManualRangePoint(temperatureC = 20, consumptionKwhPer100Km = 0.0))
        val c = RangeCalculator(
            buffer = StubBuffer(18.0),
            capacityProvider = { 60.0 },
            socInterpolator = StubInterpolator(0.0),
            methodProvider = { SettingsRepository.RANGE_CALC_MANUAL },
            manualTableProvider = { table },
        )

        val est = c.estimateDetailed(soc = 50, totalElecKwh = null, batteryTempC = 20)!!
        assertEquals(18.0, est.avgKwhPer100, 1e-9)
        assertEquals(28.8 / 18.0 * 100.0, est.rangeKm, 1e-9)
    }
}

private class StubBuffer(private val avg: Double) : ConsumptionAvgSource {
    override suspend fun recentAvgConsumption(): Double = avg
}

private class StubInterpolator(private val carry: Double) : SocInterpolator(
    persistence = NoOpPrefs(),
) {
    override fun carryOver(totalElecKwh: Double?, soc: Int?): Double = carry
}

private class NoOpPrefs : SocInterpolatorPrefs {
    override fun load(): SocInterpolatorState? = null
    override fun save(state: SocInterpolatorState) {}
    override fun clear() {}
}
