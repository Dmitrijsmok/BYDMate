package com.bydmate.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Driving style scores of one drive, written by DriveStyleRecorder. Linked to a trip by time, not
 * by id: energydata trips are imported later and can be deleted and imported again.
 */
@Entity(tableName = "drive_styles", indices = [Index("start_ts")])
data class DriveStyleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "start_ts") val startTs: Long,
    @ColumnInfo(name = "end_ts") val endTs: Long,
    @ColumnInfo(name = "anticipation") val anticipation: Int,
    @ColumnInfo(name = "smoothness") val smoothness: Int,
    @ColumnInfo(name = "speed_discipline") val speedDiscipline: Int,
    @ColumnInfo(name = "consistency") val consistency: Int,
    /** Name of a TrafficState. */
    @ColumnInfo(name = "traffic") val traffic: String,
    /** Name of a Terrain. */
    @ColumnInfo(name = "terrain") val terrain: String,
)
