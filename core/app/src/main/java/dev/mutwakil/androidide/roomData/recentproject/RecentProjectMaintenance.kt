package dev.mutwakil.androidide.roomData.recentproject

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** No longer used. The table is part of version 5 of the database, so removing it needs a migration. */
@Entity(tableName = "recent_project_maintenance")
data class RecentProjectMaintenance(
    @PrimaryKey
    @ColumnInfo(name = "key") val key: String,
    @ColumnInfo(name = "completed") val completed: Boolean,
)