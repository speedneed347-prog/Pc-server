package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        StreamProfileEntity::class,
        MediaItemEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class,
        StudioTaskEntity::class,
        PairedPcEntity::class,
        ScheduleEntity::class,
        DownloadHistoryEntity::class,
        ConversionPresetEntity::class,
        RecordingHistoryEntity::class,
        LogEntryEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class LoopCastDatabase : RoomDatabase() {
    abstract fun streamProfileDao(): StreamProfileDao
    abstract fun mediaLibraryDao(): MediaLibraryDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun studioTaskDao(): StudioTaskDao
    abstract fun pairedPcDao(): PairedPcDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun historyDao(): HistoryDao

    companion object {
        @Volatile
        private var INSTANCE: LoopCastDatabase? = null

        fun getInstance(context: Context): LoopCastDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LoopCastDatabase::class.java,
                    "loopcast_studio.db"
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also {
                    INSTANCE = it
                }
            }
        }
    }
}
