package com.tunnelgum.app.data.local

import com.tunnelgum.app.data.crypto.CryptoEngine
import com.tunnelgum.app.data.crypto.ImportResult
import com.tunnelgum.app.data.crypto.TgumArchiveCodec
import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.ConnectionRecord
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VpnProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class ProfileRepository(
    private val profileDao: ProfileDao,
    private val connectionRecordDao: ConnectionRecordDao,
    private val cryptoEngine: CryptoEngine,
) {
    private val listJson = Json { ignoreUnknownKeys = true }

    fun observeProfiles(): Flow<List<Profile>> =
        profileDao.observeAll().map { entities ->
            entities.map { it.toDomain() }
        }

    fun observeConnectionHistory(): Flow<List<ConnectionRecord>> =
        connectionRecordDao.observeRecent().map { entities ->
            entities.map { entity ->
                ConnectionRecord(
                    id = entity.id,
                    profileId = entity.profileId,
                    profileName = entity.profileName,
                    protocol = VpnProtocol.valueOf(entity.protocol),
                    startedAtEpochMs = entity.startedAtEpochMs,
                    endedAtEpochMs = entity.endedAtEpochMs,
                    rxBytes = entity.rxBytes,
                    txBytes = entity.txBytes,
                    exitReason = entity.exitReason,
                )
            }
        }

    suspend fun getProfile(id: String): Profile? = profileDao.getById(id)?.toDomain()

    suspend fun getPinnedProfile(): Profile? = profileDao.getPinned()?.toDomain()

    suspend fun getAllProfiles(): List<Profile> = profileDao.getAll().map { it.toDomain() }

    suspend fun saveProfile(profile: Profile) {
        val now = System.currentTimeMillis()
        val updated = profile.copy(updatedAtEpochMs = now)
        if (updated.isPinned) {
            profileDao.clearPinned()
        }
        profileDao.upsert(updated.toEntity())
    }

    suspend fun duplicateProfile(id: String): Profile? {
        val original = getProfile(id) ?: return null
        val now = System.currentTimeMillis()
        val copy =
            original.copy(
                id = UUID.randomUUID().toString(),
                name = "${original.name} (Copy)",
                isPinned = false,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
        profileDao.upsert(copy.toEntity())
        return copy
    }

    suspend fun deleteProfile(id: String) {
        profileDao.deleteById(id)
    }

    suspend fun togglePin(id: String) {
        val existing = profileDao.getById(id) ?: return
        if (existing.isPinned) {
            profileDao.clearPinned()
        } else {
            profileDao.pinExclusive(id)
        }
    }

    suspend fun exportEncrypted(passphrase: String): String =
        TgumArchiveCodec.exportEncryptedTgum(getAllProfiles(), passphrase)

    suspend fun exportRedacted(): String = TgumArchiveCodec.exportRedactedJson(getAllProfiles())

    suspend fun importFromText(
        rawText: String,
        passphrase: String? = null,
    ): ImportResult {
        val result = TgumArchiveCodec.importBundle(rawText, passphrase)
        if (result is ImportResult.Success) {
            profileDao.upsertAll(result.profiles.map { it.toEntity() })
        }
        return result
    }

    suspend fun startConnectionRecord(profile: Profile): Long =
        connectionRecordDao.insert(
            ConnectionRecordEntity(
                profileId = profile.id,
                profileName = profile.name,
                protocol = profile.protocol.name,
                startedAtEpochMs = System.currentTimeMillis(),
                endedAtEpochMs = null,
                rxBytes = 0L,
                txBytes = 0L,
                exitReason = "Active",
            ),
        )

    suspend fun finishConnectionRecord(
        recordId: Long,
        rxBytes: Long,
        txBytes: Long,
        exitReason: String,
    ) {
        connectionRecordDao.finishRecord(
            id = recordId,
            endedAtEpochMs = System.currentTimeMillis(),
            rxBytes = rxBytes,
            txBytes = txBytes,
            exitReason = exitReason,
        )
    }

    suspend fun clearConnectionHistory() {
        connectionRecordDao.clearAll()
    }

    private fun Profile.toEntity(): ProfileEntity =
        ProfileEntity(
            id = id,
            name = name.trim(),
            protocol = protocol.name,
            serverHost = serverHost.trim(),
            port = port ?: 0,
            username = username.trim(),
            encryptedPassword = cryptoEngine.encrypt(password),
            encryptedIpsecPsk = cryptoEngine.encrypt(ipsecPsk),
            ipsecIdentifier = ipsecIdentifier.trim(),
            ipsecProposal = ipsecProposal.trim().ifEmpty { Profile.DEFAULT_IPSEC_PROPOSAL },
            authMethod = authMethod.name,
            mtu = mtu,
            mru = mru,
            lcpEchoIntervalSec = lcpEchoIntervalSec,
            lcpEchoFailureCount = lcpEchoFailureCount,
            sstpCertMode = sstpCertMode.name,
            sstpCustomCaPem = sstpCustomCaPem.trim(),
            pptpRequireMppe128 = pptpRequireMppe128,
            pptpMppeStateless = pptpMppeStateless,
            routingMode = routingMode.name,
            bypassLocalLan = bypassLocalLan,
            splitRoutesJson = listJson.encodeToString(splitRoutes),
            useServerDns = useServerDns,
            customDnsJson = listJson.encodeToString(customDnsServers),
            killSwitchEnabled = killSwitchEnabled,
            autoReconnect = autoReconnect,
            tagsJson = listJson.encodeToString(tags),
            isPinned = isPinned,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
        )

    private fun ProfileEntity.toDomain(): Profile =
        Profile(
            id = id,
            name = name,
            protocol = runCatching { VpnProtocol.valueOf(protocol) }.getOrDefault(VpnProtocol.L2TP_IPSEC),
            serverHost = serverHost,
            port = port.takeIf { it > 0 },
            username = username,
            password = runCatching { cryptoEngine.decrypt(encryptedPassword) }.getOrDefault(""),
            ipsecPsk = runCatching { cryptoEngine.decrypt(encryptedIpsecPsk) }.getOrDefault(""),
            ipsecIdentifier = ipsecIdentifier,
            ipsecProposal = ipsecProposal,
            authMethod = runCatching { AuthMethod.valueOf(authMethod) }.getOrDefault(AuthMethod.AUTO),
            mtu = mtu,
            mru = mru,
            lcpEchoIntervalSec = lcpEchoIntervalSec,
            lcpEchoFailureCount = lcpEchoFailureCount,
            sstpCertMode = runCatching { SstpCertMode.valueOf(sstpCertMode) }.getOrDefault(SstpCertMode.SYSTEM_CA),
            sstpCustomCaPem = sstpCustomCaPem,
            pptpRequireMppe128 = pptpRequireMppe128,
            pptpMppeStateless = pptpMppeStateless,
            routingMode = runCatching { RoutingMode.valueOf(routingMode) }.getOrDefault(RoutingMode.FULL_TUNNEL),
            bypassLocalLan = bypassLocalLan,
            splitRoutes = decodeList(splitRoutesJson),
            useServerDns = useServerDns,
            customDnsServers = decodeList(customDnsJson),
            killSwitchEnabled = killSwitchEnabled,
            autoReconnect = autoReconnect,
            tags = decodeList(tagsJson),
            isPinned = isPinned,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
        )

    private fun decodeList(raw: String): List<String> =
        runCatching { listJson.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
}
