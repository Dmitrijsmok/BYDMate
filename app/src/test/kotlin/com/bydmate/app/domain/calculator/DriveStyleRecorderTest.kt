package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.dao.DriveStyleDao
import com.bydmate.app.data.local.entity.DriveStyleEntity
import com.bydmate.app.data.remote.diParsData
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DriveStyleRecorderTest {

    private class FakeDao : DriveStyleDao {
        val rows = linkedMapOf<Long, DriveStyleEntity>()
        var saves = 0
        override suspend fun save(style: DriveStyleEntity): Long {
            saves++
            val id = if (style.id == 0L) rows.size + 1L else style.id
            rows[id] = style.copy(id = id)
            return id
        }
        override suspend fun getSince(from: Long) = rows.values.toList()
    }

    private val dao = FakeDao()
    private val recorder = DriveStyleRecorder(dao)
    private var elapsed = 5_000L
    private var wallOffset = 1_700_000_000_000L

    private suspend fun poll(
        seconds: Int, speed: Int, session: Long? = 1L, gear: Int = 4, accel: (Int) -> Int? = { 15 },
    ) = repeat(seconds) { i ->
        val data = diParsData(speed = speed, gear = gear).copy(pedalAccel = accel(i), pedalBrake = 0)
        recorder.onPoll(data, session, null, elapsed, wallOffset + elapsed)
        elapsed += 1_000
    }

    @Test fun `a drive is saved once a minute into one row and closed with the session`() = runTest {
        val start = wallOffset + elapsed
        poll(150, speed = 50)
        assertEquals(2, dao.saves)
        poll(1, speed = 0, session = null)
        assertEquals(3, dao.saves)
        val row = dao.rows.values.single()
        assertEquals(start, row.startTs)
        assertEquals(start + 149_000, row.endTs)
        assertEquals("URBAN_FLOW", row.traffic)
        assertTrue("$row", row.smoothness > 90)
    }

    @Test fun `parking saves at once and a long stand in P adds nothing`() = runTest {
        poll(90, speed = 50)
        val before = dao.saves
        poll(1, speed = 0, gear = 1)
        assertEquals(before + 1, dao.saves)
        poll(300, speed = 0, gear = 1)
        assertEquals(before + 1, dao.saves)
    }

    @Test fun `every session gets its own row`() = runTest {
        poll(90, speed = 50, session = 1L)
        poll(90, speed = 50, session = 2L)
        poll(1, speed = 0, session = null)
        assertEquals(2, dao.rows.size)
        val (first, second) = dao.rows.values.toList()
        assertTrue(first.endTs <= second.startTs)
    }

    @Test fun `short drives and cars without pedal data are not scored`() = runTest {
        poll(40, speed = 50)
        poll(1, speed = 0, session = null)
        poll(300, speed = 50, session = 2L, accel = { null })
        poll(1, speed = 0, session = null)
        assertEquals(0, dao.saves)
    }

    @Test fun `rough pedal work scores lower than calm`() = runTest {
        poll(120, speed = 50)
        poll(120, speed = 50, session = 2L, accel = { if (it % 2 == 0) 90 else 0 })
        poll(1, speed = 0, session = null)
        val (calm, rough) = dao.rows.values.toList()
        assertTrue("$calm / $rough", rough.smoothness < 40 && calm.smoothness > 90)
    }

    @Test fun `pushes between polls do not change the sampling rate`() = runTest {
        poll(90, speed = 50, accel = { if (it % 2 == 0) 30 else 0 })
        poll(1, speed = 0, session = null)
        repeat(90) { i ->
            val data = diParsData(speed = 50, gear = 4).copy(pedalAccel = if (i % 2 == 0) 30 else 0, pedalBrake = 0)
            recorder.onPoll(data, 2L, null, elapsed, wallOffset + elapsed)
            listOf(200, 400, 600).forEach { recorder.onSnapshot(data.copy(pedalAccel = 100), 2L, null, elapsed + it) }
            elapsed += 1_000
        }
        poll(1, speed = 0, session = null)
        val (polled, pushed) = dao.rows.values.toList()
        assertEquals(polled.smoothness, pushed.smoothness)
    }

    @Test fun `a clock set during the drive moves the whole row`() = runTest {
        wallOffset = 0L
        poll(70, speed = 50)
        wallOffset = 1_700_000_000_000L
        poll(70, speed = 50)
        poll(1, speed = 0, session = null)
        val row = dao.rows.values.single()
        assertEquals(1_700_000_005_000L, row.startTs)
        assertEquals(139_000L, row.endTs - row.startTs)
    }
}
