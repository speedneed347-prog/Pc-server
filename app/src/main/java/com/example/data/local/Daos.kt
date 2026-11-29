package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface StreamProfileDao {
    @Query("SELECT * FROM stream_profiles ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<StreamProfileEntity>>

    @Query("SELECT * FROM stream_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): StreamProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: StreamProfileEntity): Long

    @Query("DELETE FROM stream_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface MediaLibraryDao {
    @Query("SELECT * FROM media_items ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE mediaUuid = :uuid LIMIT 1")
    suspend fun getByUuid(uuid: String): MediaItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MediaItemEntity): Long

    @Query("UPDATE media_items SET pcRelativePath = :pcPath, isAvailableOnPc = :available, sha256Checksum = COALESCE(:sha256, sha256Checksum) WHERE mediaUuid = :uuid")
    suspend fun updatePcAvailability(uuid: String, pcPath: String?, available: Boolean, sha256: String?)

    @Query("UPDATE media_items SET isAvailableOnMobile = :available WHERE mediaUuid = :uuid")
    suspend fun updateMobileAvailability(uuid: String, available: Boolean)

    @Query("DELETE FROM media_items WHERE mediaUuid = :uuid")
    suspend fun deleteByUuid(uuid: String)
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist_entries ORDER BY playlistId ASC, orderIndex ASC")
    fun observeAllEntries(): Flow<List<PlaylistEntryEntity>>

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    suspend fun getEntriesForPlaylist(playlistId: Long): List<PlaylistEntryEntity>

    @Query("SELECT * FROM playlists WHERE id = :playlistId LIMIT 1")
    suspend fun getPlaylistById(playlistId: Long): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: PlaylistEntity): Long

    @Update
    suspend fun updatePlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: PlaylistEntryEntity): Long

    @Update
    suspend fun updateEntry(entry: PlaylistEntryEntity)

    @Query("DELETE FROM playlist_entries WHERE id = :entryId")
    suspend fun deleteEntry(entryId: Long)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId")
    suspend fun clearEntries(playlistId: Long)
}

@Dao
interface StudioTaskDao {
    @Query("SELECT * FROM studio_tasks ORDER BY lastUpdateMs DESC")
    fun observeAllTasks(): Flow<List<StudioTaskEntity>>

    @Query("SELECT * FROM studio_tasks WHERE status IN ('QUEUED', 'STARTING', 'RUNNING', 'PAUSED', 'RECOVERING') ORDER BY startTimeMs DESC")
    fun observeActiveTasks(): Flow<List<StudioTaskEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: StudioTaskEntity)

    @Query("UPDATE studio_tasks SET status = :status, progress = :progress, lastUpdateMs = :updatedAt, errorDetails = :error WHERE taskId = :taskId")
    suspend fun updateTaskState(taskId: String, status: String, progress: Float, updatedAt: Long, error: String?)

    @Query("DELETE FROM studio_tasks WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinishedTasks()
}

@Dao
interface PairedPcDao {
    @Query("SELECT * FROM paired_pcs ORDER BY lastConnectedAt DESC")
    fun observePairedPcs(): Flow<List<PairedPcEntity>>

    @Query("SELECT * FROM paired_pcs WHERE pcId = :pcId LIMIT 1")
    suspend fun getById(pcId: String): PairedPcEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pc: PairedPcEntity)

    @Query("DELETE FROM paired_pcs WHERE pcId = :pcId")
    suspend fun deleteById(pcId: String)
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM schedules ORDER BY startTimeEpochMs ASC")
    fun observeSchedules(): Flow<List<ScheduleEntity>>

    @Query("SELECT * FROM schedules WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ScheduleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(schedule: ScheduleEntity): Long

    @Query("UPDATE schedules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM schedules WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM download_history ORDER BY createdAt DESC")
    fun observeDownloads(): Flow<List<DownloadHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownload(entry: DownloadHistoryEntity)

    @Query("SELECT * FROM conversion_presets ORDER BY id ASC")
    fun observePresets(): Flow<List<ConversionPresetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPreset(preset: ConversionPresetEntity): Long

    @Query("DELETE FROM conversion_presets WHERE id = :id")
    suspend fun deletePreset(id: Long)

    @Query("SELECT * FROM recording_history ORDER BY createdAt DESC")
    fun observeRecordings(): Flow<List<RecordingHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecording(recording: RecordingHistoryEntity)

    @Query("SELECT * FROM studio_logs ORDER BY timestampMs DESC LIMIT 300")
    fun observeRecentLogs(): Flow<List<LogEntryEntity>>

    @Insert
    suspend fun insertLog(log: LogEntryEntity)

    @Query("DELETE FROM studio_logs")
    suspend fun clearLogs()
}
