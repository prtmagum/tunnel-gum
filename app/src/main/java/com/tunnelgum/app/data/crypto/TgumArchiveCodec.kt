package com.tunnelgum.app.data.crypto

import com.tunnelgum.app.domain.model.AuthMethod
import com.tunnelgum.app.domain.model.Profile
import com.tunnelgum.app.domain.model.RoutingMode
import com.tunnelgum.app.domain.model.SstpCertMode
import com.tunnelgum.app.domain.model.VpnProtocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class ExportedProfileDto(
    val name: String,
    val protocol: VpnProtocol,
    val serverHost: String,
    val port: Int? = null,
    val username: String,
    val password: String = "",
    val ipsecPsk: String = "",
    val ipsecIdentifier: String = "",
    val ipsecProposal: String = Profile.DEFAULT_IPSEC_PROPOSAL,
    val authMethod: AuthMethod = AuthMethod.AUTO,
    val mtu: Int = Profile.DEFAULT_MTU,
    val mru: Int = Profile.DEFAULT_MRU,
    val lcpEchoIntervalSec: Int = Profile.DEFAULT_LCP_INTERVAL_SEC,
    val lcpEchoFailureCount: Int = Profile.DEFAULT_LCP_FAILURE_COUNT,
    val sstpCertMode: SstpCertMode = SstpCertMode.SYSTEM_CA,
    val sstpCustomCaPem: String = "",
    val pptpRequireMppe128: Boolean = true,
    val pptpMppeStateless: Boolean = false,
    val routingMode: RoutingMode = RoutingMode.FULL_TUNNEL,
    val bypassLocalLan: Boolean = true,
    val splitRoutes: List<String> = emptyList(),
    val useServerDns: Boolean = true,
    val customDnsServers: List<String> = emptyList(),
    val killSwitchEnabled: Boolean = false,
    val autoReconnect: Boolean = true,
    val tags: List<String> = emptyList(),
)

@Serializable
data class RedactedProfileBundle(
    val format: String = TgumArchiveCodec.FORMAT_REDACTED,
    val schemaVersion: Int = TgumArchiveCodec.SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val profiles: List<ExportedProfileDto>,
)

@Serializable
data class EncryptedTgumArchive(
    val format: String = TgumArchiveCodec.FORMAT_ENCRYPTED,
    val schemaVersion: Int = TgumArchiveCodec.SCHEMA_VERSION,
    val kdf: String = TgumArchiveCodec.KDF_ALGORITHM,
    val iterations: Int = TgumArchiveCodec.PBKDF2_ITERATIONS,
    val saltBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String,
)

sealed interface ImportResult {
    data class Success(
        val profiles: List<Profile>,
        val redacted: Boolean,
    ) : ImportResult

    data object PassphraseRequired : ImportResult

    data class Failure(val reason: String) : ImportResult
}

object TgumArchiveCodec {
    const val FORMAT_ENCRYPTED = "tgum-encrypted"
    const val FORMAT_REDACTED = "tgum-redacted"
    const val SCHEMA_VERSION = 1
    internal const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    internal const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val json =
        Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private val secureRandom = SecureRandom()

    fun exportRedactedJson(
        profiles: List<Profile>,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): String {
        val bundle =
            RedactedProfileBundle(
                exportedAtEpochMs = nowEpochMs,
                profiles = profiles.map { it.toDto(includeSecrets = false) },
            )
        return json.encodeToString(bundle)
    }

    fun exportEncryptedTgum(
        profiles: List<Profile>,
        passphrase: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): String {
        require(passphrase.length >= 6) { "Passphrase must be at least 6 characters." }
        val payload =
            RedactedProfileBundle(
                format = FORMAT_ENCRYPTED,
                exportedAtEpochMs = nowEpochMs,
                profiles = profiles.map { it.toDto(includeSecrets = true) },
            )
        val plaintextBytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = deriveKey(passphrase, salt, PBKDF2_ITERATIONS)

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintextBytes)

        val archive =
            EncryptedTgumArchive(
                saltBase64 = Base64.getEncoder().encodeToString(salt),
                ivBase64 = Base64.getEncoder().encodeToString(iv),
                ciphertextBase64 = Base64.getEncoder().encodeToString(ciphertext),
            )
        return json.encodeToString(archive)
    }

    fun importBundle(
        rawContent: String,
        passphrase: String? = null,
    ): ImportResult {
        val root =
            runCatching { json.decodeFromString<JsonObject>(rawContent) }.getOrElse {
                return ImportResult.Failure("File is not valid Tunnel Gum JSON.")
            }
        val format = root["format"]?.jsonPrimitive?.content
        return when (format) {
            FORMAT_REDACTED -> decodeRedacted(rawContent)
            FORMAT_ENCRYPTED -> decodeEncrypted(rawContent, passphrase)
            else -> ImportResult.Failure("Unsupported archive format: ${format ?: "unknown"}")
        }
    }

    private fun decodeRedacted(rawContent: String): ImportResult {
        val bundle =
            runCatching { json.decodeFromString<RedactedProfileBundle>(rawContent) }.getOrElse {
                return ImportResult.Failure("Could not parse redacted profile bundle: ${it.message}")
            }
        if (bundle.schemaVersion > SCHEMA_VERSION) {
            return ImportResult.Failure("Archive schema v${bundle.schemaVersion} is newer than supported.")
        }
        return ImportResult.Success(
            profiles = bundle.profiles.map { it.toDomain() },
            redacted = true,
        )
    }

    private fun decodeEncrypted(
        rawContent: String,
        passphrase: String?,
    ): ImportResult {
        if (passphrase.isNullOrEmpty()) return ImportResult.PassphraseRequired
        val archive = runCatching { json.decodeFromString<EncryptedTgumArchive>(rawContent) }.getOrNull()
        return when {
            archive == null -> ImportResult.Failure("Could not parse .tgum header.")
            archive.schemaVersion > SCHEMA_VERSION ->
                ImportResult.Failure("Archive schema v${archive.schemaVersion} is newer than supported.")
            else -> decryptArchivePayload(archive, passphrase)
        }
    }

    private fun decryptArchivePayload(
        archive: EncryptedTgumArchive,
        passphrase: String,
    ): ImportResult {
        val decryptedJson =
            runCatching {
                val salt = Base64.getDecoder().decode(archive.saltBase64)
                val iv = Base64.getDecoder().decode(archive.ivBase64)
                val ciphertext = Base64.getDecoder().decode(archive.ciphertextBase64)
                val key = deriveKey(passphrase, salt, archive.iterations)
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            }.getOrNull() ?: return ImportResult.Failure("Incorrect passphrase or corrupted .tgum archive.")

        val bundle =
            runCatching { json.decodeFromString<RedactedProfileBundle>(decryptedJson) }.getOrNull()
                ?: return ImportResult.Failure("Decrypted payload is malformed.")

        return ImportResult.Success(
            profiles = bundle.profiles.map { it.toDomain() },
            redacted = false,
        )
    }

    private fun deriveKey(
        passphrase: String,
        salt: ByteArray,
        iterations: Int,
    ): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        val encoded = factory.generateSecret(spec).encoded
        return SecretKeySpec(encoded, "AES")
    }

    private fun Profile.toDto(includeSecrets: Boolean): ExportedProfileDto =
        ExportedProfileDto(
            name = name,
            protocol = protocol,
            serverHost = serverHost,
            port = port,
            username = username,
            password = if (includeSecrets) password else "",
            ipsecPsk = if (includeSecrets) ipsecPsk else "",
            ipsecIdentifier = ipsecIdentifier,
            ipsecProposal = ipsecProposal,
            authMethod = authMethod,
            mtu = mtu,
            mru = mru,
            lcpEchoIntervalSec = lcpEchoIntervalSec,
            lcpEchoFailureCount = lcpEchoFailureCount,
            sstpCertMode = sstpCertMode,
            sstpCustomCaPem = sstpCustomCaPem,
            pptpRequireMppe128 = pptpRequireMppe128,
            pptpMppeStateless = pptpMppeStateless,
            routingMode = routingMode,
            bypassLocalLan = bypassLocalLan,
            splitRoutes = splitRoutes,
            useServerDns = useServerDns,
            customDnsServers = customDnsServers,
            killSwitchEnabled = killSwitchEnabled,
            autoReconnect = autoReconnect,
            tags = tags,
        )

    private fun ExportedProfileDto.toDomain(): Profile =
        Profile(
            id = UUID.randomUUID().toString(),
            name = name,
            protocol = protocol,
            serverHost = serverHost,
            port = port,
            username = username,
            password = password,
            ipsecPsk = ipsecPsk,
            ipsecIdentifier = ipsecIdentifier,
            ipsecProposal = ipsecProposal,
            authMethod = authMethod,
            mtu = mtu,
            mru = mru,
            lcpEchoIntervalSec = lcpEchoIntervalSec,
            lcpEchoFailureCount = lcpEchoFailureCount,
            sstpCertMode = sstpCertMode,
            sstpCustomCaPem = sstpCustomCaPem,
            pptpRequireMppe128 = pptpRequireMppe128,
            pptpMppeStateless = pptpMppeStateless,
            routingMode = routingMode,
            bypassLocalLan = bypassLocalLan,
            splitRoutes = splitRoutes,
            useServerDns = useServerDns,
            customDnsServers = customDnsServers,
            killSwitchEnabled = killSwitchEnabled,
            autoReconnect = autoReconnect,
            tags = tags,
        )
}
