package com.bydmate.app.data.local.database

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.bydmate.app.di.AppModule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class Migration25to26Test {

    private val dbName = "migration-test-25-26.db"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @Test
    fun `25 to 26 keeps every trip and adds an empty table of style scores`() {
        helper.createDatabase(dbName, 25).use { old ->
            old.execSQL("INSERT INTO trips (start_ts, end_ts, distance_km, kwh_consumed) VALUES (1000, 2000, 50.5, 9.1)")
        }

        val migrated = helper.runMigrationsAndValidate(dbName, 26, true, AppModule.MIGRATION_25_26)

        migrated.query("SELECT count(*), sum(distance_km), sum(kwh_consumed) FROM trips").use { c ->
            c.moveToFirst()
            assertEquals(1, c.getInt(0))
            assertEquals(50.5, c.getDouble(1), 1e-9)
            assertEquals(9.1, c.getDouble(2), 1e-9)
        }
        migrated.query("SELECT count(*) FROM drive_styles").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
        }
        migrated.close()
    }
}
