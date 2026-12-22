package com.bydmate.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.bydmate.app.data.local.entity.DriveStyleEntity

@Dao
interface DriveStyleDao {
    /** Returns the row id; saving again with that id replaces the row. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(style: DriveStyleEntity): Long

    @Query("SELECT * FROM drive_styles WHERE end_ts >= :from ORDER BY start_ts ASC")
    suspend fun getSince(from: Long): List<DriveStyleEntity>
}
