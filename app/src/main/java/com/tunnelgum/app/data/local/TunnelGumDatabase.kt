package com.tunnelgum.app.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val protocol: String,
    val serverHost: String,
    val port: Int,
    val username: String,
    val encryptedPassword: String,
    val encryptedIpsecPsk: String,
    val ipsecIdentifier: String,
    val ipsecProposal: String,
    val authMethod: String,
    val mtu: Int,
    val mru: Int,
    val lcpEchoIntervalSec: Int,
    val lcpEchoFailureCount: Int,
    val sstpCertMode: String,
    val sstpCustomCaPem: String,
    val pptpRequireMppe128: Boolean,
    val pptpMppeStateless: Boolean,
    val routingMode: String,
    val bypassLocalLan: Boolean,
    val splitRoutesJson: String,
    val useServerDns: Boolean,
    val customDnsJson: String,
    val killSwitchEnabled: Boolean,
    val autoReconnect: Boolean,
    val tagsJson: String,
    val isPinned: Boolean,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(tableName = "connection_records")
data class ConnectionRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val profileId: String,
    val profileName: String,
    val protocol: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val rxBytes: Long,
    val txBytes: Long,
    val exitReason: String,
)

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY isPinned DESC, updatedAtEpochMs DESC")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProfileEntity?

    @Query("SELECT * FROM profiles WHERE isPinned = 1 LIMIT 1")
    suspend fun getPinned(): ProfileEntity?

    @Query("SELECT * FROM profiles ORDER BY isPinned DESC, updatedAtEpochMs DESC")
    suspend fun getAll(): List<ProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ProfileEntity>)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE profiles SET isPinned = 0")
    suspend fun clearPinned()

    @Query("UPDATE profiles SET isPinned = 1 WHERE id = :id")
    suspend fun markPinned(id: String)

    @Transaction
    suspend fun pinExclusive(id: String) {
        clearPinned()
        markPinned(id)
    }
}

@Dao
interface ConnectionRecordDao {
    @Query("SELECT * FROM connection_records ORDER BY startedAtEpochMs DESC LIMIT 50")
    fun observeRecent(): Flow<List<ConnectionRecordEntity>>

    @Insert
    suspend fun insert(entity: ConnectionRecordEntity): Long

    @Query(
        """
        UPDATE connection_records
        SET endedAtEpochMs = :endedAtEpochMs,
            rxBytes = :rxBytes,
            txBytes = :txBytes,
            exitReason = :exitReason
        WHERE id = :id
        """,
    )
    suspend fun finishRecord(
        id: Long,
        endedAtEpochMs: Long,
        rxBytes: Long,
        txBytes: Long,
        exitReason: String,
    )

    @Query("DELETE FROM connection_records")
    suspend fun clearAll()
}

@Database(
    entities = [ProfileEntity::class, ConnectionRecordEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class TunnelGumDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao

    abstract fun connectionRecordDao(): ConnectionRecordDao
}
