/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.frankenstein.auth

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import net.ccbluex.liquidbounce.config.ConfigSystem
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import javax.crypto.AEADBadTagException

enum class VaultTier {
    USER,
    MCP,
}

data class VaultEntry(
    val serverKey: String,
    val username: String,
    val password: String,
    val previousPassword: String? = null,
    val previousPasswordRemainingLogins: Int = 0,
    val tier: VaultTier = VaultTier.USER,
    val preferredCommand: String? = null,
    val repeatOnRegister: Boolean? = null,
    val successfulLogins: Int = 0,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val lastUsedAtMs: Long = 0L,
    val lastResult: String? = null,
) {
    fun toSummary(): VaultEntrySummary = VaultEntrySummary(
        serverKey = serverKey,
        username = username,
        tier = tier,
        hasPreviousPasswordBackup = !previousPassword.isNullOrEmpty() && previousPasswordRemainingLogins > 0,
        previousPasswordRemainingLogins = previousPasswordRemainingLogins,
        successfulLogins = successfulLogins,
        preferredCommand = preferredCommand,
        repeatOnRegister = repeatOnRegister,
        lastUsedAtMs = lastUsedAtMs,
        lastResult = lastResult,
    )
}

/** Secret-free view safe for CLI display and MCP telemetry. */
data class VaultEntrySummary(
    val serverKey: String,
    val username: String,
    val tier: VaultTier,
    val hasPreviousPasswordBackup: Boolean,
    val previousPasswordRemainingLogins: Int,
    val successfulLogins: Int,
    val preferredCommand: String?,
    val repeatOnRegister: Boolean?,
    val lastUsedAtMs: Long,
    val lastResult: String?,
)

data class VaultLookupResult(
    val entry: VaultEntry,
    val source: VaultTier,
)

enum class VaultCommitStatus {
    SAVED_USER,
    SAVED_MCP,
    STAGED_PENDING_UNLOCK,
}

data class VaultCommitOutcome(
    val status: VaultCommitStatus,
    val passwordRotated: Boolean,
    val previousBackupRemaining: Int,
)

private data class PendingUserSave(
    val serverKey: String,
    val username: String,
    val password: String,
    val preferredCommand: String?,
    val repeatOnRegister: Boolean?,
    val capturedAtMs: Long,
)

/**
 * Two-tier, multi-account encrypted server authentication vault:
 * - **User Vault (`auth-user.enc`, `0600`)**: opaque AES-256-GCM payload encrypted via PBKDF2-HMAC-SHA256
 *   from the user's master password. Server names, usernames, and passwords are hidden while locked.
 * - **MCP Vault (`auth-mcp.enc` + `auth-mcp.key`, `0600`)**: AES-256-GCM encrypted with a local `0600`
 *   key so authenticated MCP sessions can register and re-login passwordlessly across restarts.
 *
 * Supports unlimited distinct `(serverKey, username)` accounts per server and retains `previousPassword`
 * for [PREVIOUS_PASSWORD_RETENTION_LOGINS] (10) subsequent successful logins whenever a password changes.
 */
class ServerAuthVault(
    private val vaultDir: Path,
    private val pbkdf2Iterations: Int = AuthVaultCrypto.DEFAULT_PBKDF2_ITERATIONS,
) {

    companion object {
        const val PREVIOUS_PASSWORD_RETENTION_LOGINS: Int = 10
        private const val MAX_PENDING_USER_SAVES: Int = 32
        private const val DEFAULT_MC_PORT: Int = 25565
        private const val USER_FILE_NAME = "auth-user.enc"
        private const val MCP_FILE_NAME = "auth-mcp.enc"
        private const val MCP_KEY_FILE_NAME = "auth-mcp.key"

        private val gson = Gson()
        private val entriesListType = object : TypeToken<List<VaultEntry>>() {}.type

        fun normalizeServerKey(raw: String): String {
            val cleaned = raw.trim().lowercase(Locale.ENGLISH).removeSuffix(".")
            require(cleaned.isNotEmpty()) { "Server address cannot be blank" }
            if (cleaned.startsWith("[")) {
                return if (cleaned.contains("]:")) cleaned else "$cleaned:$DEFAULT_MC_PORT"
            }
            val colonIdx = cleaned.lastIndexOf(':')
            val portPart = if (colonIdx > 0) cleaned.substring(colonIdx + 1) else ""
            return if (portPart.isNotEmpty() && portPart.all(Char::isDigit)) {
                cleaned
            } else {
                val hostOnly = if (colonIdx > 0 && portPart.isEmpty()) cleaned.substring(0, colonIdx) else cleaned
                "$hostOnly:$DEFAULT_MC_PORT"
            }
        }

        fun normalizeUsername(raw: String): String {
            val cleaned = raw.trim()
            require(cleaned.isNotEmpty()) { "Username cannot be blank" }
            return cleaned
        }

        internal fun entryKey(server: String, username: String): String =
            "${normalizeServerKey(server)}|${normalizeUsername(username).lowercase(Locale.ENGLISH)}"
    }

    private val lock = Any()
    private val userFile: Path = vaultDir.resolve(USER_FILE_NAME)
    private val mcpFile: Path = vaultDir.resolve(MCP_FILE_NAME)
    private val mcpKeyFile: Path = vaultDir.resolve(MCP_KEY_FILE_NAME)

    private var userKey: ByteArray? = null
    private var userSalt: ByteArray? = null
    private var userIterations: Int = pbkdf2Iterations
    private var userEntries: LinkedHashMap<String, VaultEntry>? = null

    private var mcpLoaded: Boolean = false
    private var mcpKey: ByteArray? = null
    private val mcpEntries = LinkedHashMap<String, VaultEntry>()

    private val pendingUserSaves = LinkedHashMap<String, PendingUserSave>()

    fun isUserVaultInitialized(): Boolean = synchronized(lock) { Files.exists(userFile) }

    fun isUserVaultUnlocked(): Boolean = synchronized(lock) { userEntries != null && userKey != null }

    fun initializeUserVault(masterPassword: CharArray) {
        synchronized(lock) {
            require(masterPassword.isNotEmpty()) { "Master password cannot be empty" }
            check(!Files.exists(userFile)) { "User vault is already initialized; unlock or change password instead" }
            val salt = AuthVaultCrypto.generateSalt()
            val derived = AuthVaultCrypto.deriveUserKey(masterPassword, salt, pbkdf2Iterations)
            clearUserMemoryLocked()
            userSalt = salt
            userKey = derived
            userIterations = pbkdf2Iterations
            userEntries = LinkedHashMap()
            saveUserVaultLocked()
            flushPendingUserSavesLocked()
        }
    }

    fun unlockUserVault(masterPassword: CharArray): Boolean = synchronized(lock) {
        if (!Files.exists(userFile) || masterPassword.isEmpty()) return@synchronized false
        val blob = Files.readAllBytes(userFile)
        val header = AuthVaultCrypto.parseBlob(blob)
        val iterations = if (header.iterations > 0) header.iterations else pbkdf2Iterations
        val derived = AuthVaultCrypto.deriveUserKey(masterPassword, header.salt, iterations)
        var committed = false
        var plain: ByteArray? = null
        return@synchronized try {
            plain = AuthVaultCrypto.decryptBlob(blob, derived, AuthVaultCrypto.AAD_USER_VAULT)
            val decoded = decodeEntries(plain)
            clearUserMemoryLocked()
            userSalt = header.salt.copyOf()
            userKey = derived
            userIterations = iterations
            userEntries = decoded
            committed = true
            flushPendingUserSavesLocked()
            true
        } catch (_: AEADBadTagException) {
            false
        } finally {
            AuthVaultCrypto.zeroize(plain)
            if (!committed) AuthVaultCrypto.zeroize(derived)
        }
    }

    fun lockUserVault() {
        synchronized(lock) {
            clearUserMemoryLocked()
        }
    }

    fun clearSessionSecrets() {
        synchronized(lock) {
            clearUserMemoryLocked()
            AuthVaultCrypto.zeroize(mcpKey)
            mcpKey = null
            mcpEntries.clear()
            mcpLoaded = false
            pendingUserSaves.clear()
        }
    }

    fun changeMasterPassword(oldPassword: CharArray, newPassword: CharArray): Boolean = synchronized(lock) {
        require(newPassword.isNotEmpty()) { "New master password cannot be empty" }
        if (!Files.exists(userFile)) return@synchronized false
        if (!unlockUserVault(oldPassword)) return@synchronized false
        val prevKey = userKey
        val prevSalt = userSalt
        val prevIterations = userIterations
        val newSalt = AuthVaultCrypto.generateSalt()
        val newKey = AuthVaultCrypto.deriveUserKey(newPassword, newSalt, pbkdf2Iterations)
        userKey = newKey
        userSalt = newSalt
        userIterations = pbkdf2Iterations
        try {
            saveUserVaultLocked()
            AuthVaultCrypto.zeroize(prevKey)
            AuthVaultCrypto.zeroize(prevSalt)
            true
        } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
            userKey = prevKey
            userSalt = prevSalt
            userIterations = prevIterations
            AuthVaultCrypto.zeroize(newKey)
            AuthVaultCrypto.zeroize(newSalt)
            throw err
        }
    }

    @Suppress("LongParameterList")
    fun putEntry(
        server: String,
        username: String,
        password: String,
        tier: VaultTier,
        preferredCommand: String? = null,
        repeatOnRegister: Boolean? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): VaultEntry = synchronized(lock) {
        require(password.isNotEmpty()) { "Credential password cannot be empty" }
        val normServer = normalizeServerKey(server)
        val normUser = normalizeUsername(username)
        val key = entryKey(normServer, normUser)
        val targetMap = when (tier) {
            VaultTier.USER -> requireUnlockedUserMapLocked()
            VaultTier.MCP -> {
                ensureMcpLoadedLocked()
                mcpEntries
            }
        }
        val existing = targetMap[key]
        val rotated = existing != null && existing.password != password
        val updated = if (existing == null) {
            VaultEntry(
                serverKey = normServer,
                username = normUser,
                password = password,
                tier = tier,
                preferredCommand = preferredCommand,
                repeatOnRegister = repeatOnRegister,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
                lastUsedAtMs = nowMs,
            )
        } else {
            existing.copy(
                username = normUser,
                password = password,
                previousPassword = if (rotated) existing.password else existing.previousPassword,
                previousPasswordRemainingLogins = if (rotated) {
                    PREVIOUS_PASSWORD_RETENTION_LOGINS
                } else {
                    existing.previousPasswordRemainingLogins
                },
                tier = tier,
                preferredCommand = preferredCommand ?: existing.preferredCommand,
                repeatOnRegister = repeatOnRegister ?: existing.repeatOnRegister,
                updatedAtMs = nowMs,
            )
        }
        targetMap[key] = updated
        persistTierLocked(tier)
        updated
    }

    /**
     * Records a confirmed successful login/registration/password-change.
     *
     * - Updates in place if an entry exists in the unlocked User Vault or MCP Vault.
     * - When the confirmed password differs from the stored one, retains the previous password for
     *   [PREVIOUS_PASSWORD_RETENTION_LOGINS] (10) additional successful logins.
     * - On each subsequent successful login with the current password, decrements the retention counter
     *   and wipes `previousPassword` once it reaches 0.
     * - If `preferredTier == USER` and User Vault is locked (with no existing MCP entry), stages in
     *   memory only (`pendingUserSaves`) so human credentials are never silently written to `MCP Vault`.
     */
    @Suppress("LongParameterList")
    fun recordSuccessfulLogin(
        server: String,
        username: String,
        usedPassword: String,
        preferredTier: VaultTier,
        preferredCommand: String? = null,
        repeatOnRegister: Boolean? = null,
        lastResult: String? = "AUTHENTICATED",
        nowMs: Long = System.currentTimeMillis(),
    ): VaultCommitOutcome = synchronized(lock) {
        require(usedPassword.isNotEmpty()) { "Password cannot be empty" }
        val normServer = normalizeServerKey(server)
        val normUser = normalizeUsername(username)
        val key = entryKey(normServer, normUser)
        ensureMcpLoadedLocked()

        val targetTier = resolveCommitTierLocked(key, preferredTier)
        if (targetTier == null) {
            stagePendingUserSaveLocked(
                key,
                PendingUserSave(normServer, normUser, usedPassword, preferredCommand, repeatOnRegister, nowMs),
            )
            return@synchronized VaultCommitOutcome(VaultCommitStatus.STAGED_PENDING_UNLOCK, false, 0)
        }

        val map = if (targetTier == VaultTier.USER) requireUnlockedUserMapLocked() else mcpEntries
        val existing = map[key]
        val (nextEntry, rotated) = applySuccessfulLoginTransition(
            existing = existing,
            serverKey = normServer,
            username = normUser,
            usedPassword = usedPassword,
            tier = targetTier,
            preferredCommand = preferredCommand,
            repeatOnRegister = repeatOnRegister,
            lastResult = lastResult,
            nowMs = nowMs,
        )
        map[key] = nextEntry
        persistTierLocked(targetTier)
        VaultCommitOutcome(
            status = if (targetTier == VaultTier.USER) VaultCommitStatus.SAVED_USER else VaultCommitStatus.SAVED_MCP,
            passwordRotated = rotated,
            previousBackupRemaining = nextEntry.previousPasswordRemainingLogins,
        )
    }

    /** Restores `previousPassword` as the active password (keeping the old current as backup for 10 logins). */
    fun rollbackEntry(
        server: String,
        username: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        val key = entryKey(server, username)
        ensureMcpLoadedLocked()
        val (tier, map) = findOwningMapLocked(key) ?: return@synchronized false
        val existing = map[key] ?: return@synchronized false
        val backup = existing.previousPassword?.takeIf { it.isNotEmpty() } ?: return@synchronized false
        map[key] = existing.copy(
            password = backup,
            previousPassword = existing.password,
            previousPasswordRemainingLogins = PREVIOUS_PASSWORD_RETENTION_LOGINS,
            updatedAtMs = nowMs,
            lastResult = "ROLLED_BACK",
        )
        persistTierLocked(tier)
        true
    }

    /** Moves an entry between `USER` and `MCP` vaults (requires unlocked User Vault). */
    fun markEntryTier(server: String, username: String, targetTier: VaultTier): Boolean = synchronized(lock) {
        val userMap = requireUnlockedUserMapLocked()
        ensureMcpLoadedLocked()
        val key = entryKey(server, username)
        return@synchronized when (targetTier) {
            VaultTier.MCP -> {
                val existing = userMap[key] ?: return@synchronized mcpEntries.containsKey(key)
                val moved = existing.copy(tier = VaultTier.MCP, updatedAtMs = System.currentTimeMillis())
                mcpEntries[key] = moved
                saveMcpVaultLocked()
                userMap.remove(key)
                saveUserVaultLocked()
                true
            }
            VaultTier.USER -> {
                val existing = mcpEntries[key] ?: return@synchronized userMap.containsKey(key)
                val moved = existing.copy(tier = VaultTier.USER, updatedAtMs = System.currentTimeMillis())
                userMap[key] = moved
                saveUserVaultLocked()
                mcpEntries.remove(key)
                saveMcpVaultLocked()
                true
            }
        }
    }

    fun removeEntry(server: String, username: String): Boolean = synchronized(lock) {
        val key = entryKey(server, username)
        ensureMcpLoadedLocked()
        var removed = false
        userEntries?.let { uMap ->
            if (uMap.remove(key) != null) {
                saveUserVaultLocked()
                removed = true
            }
        }
        if (mcpEntries.remove(key) != null) {
            saveMcpVaultLocked()
            removed = true
        }
        if (pendingUserSaves.remove(key) != null) {
            removed = true
        }
        removed
    }

    fun recordLastResult(server: String, username: String, result: String) {
        synchronized(lock) {
            val key = entryKey(server, username)
            ensureMcpLoadedLocked()
            val (tier, map) = findOwningMapLocked(key) ?: return
            val existing = map[key] ?: return
            map[key] = existing.copy(lastResult = result, lastUsedAtMs = System.currentTimeMillis())
            persistTierLocked(tier)
        }
    }

    /**
     * Looks up a credential for `(server, username)`.
     * Precedence: unlocked User Vault first (if [includeUserVault]), then MCP Vault (if [includeMcpVault]).
     */
    fun lookup(
        server: String,
        username: String,
        includeUserVault: Boolean = true,
        includeMcpVault: Boolean = true,
    ): VaultLookupResult? = synchronized(lock) {
        val key = entryKey(server, username)
        if (includeUserVault) {
            userEntries?.get(key)?.let { return@synchronized VaultLookupResult(it, VaultTier.USER) }
        }
        if (includeMcpVault) {
            ensureMcpLoadedLocked()
            mcpEntries[key]?.let { return@synchronized VaultLookupResult(it, VaultTier.MCP) }
        }
        null
    }

    /**
     * Returns whether a credential exists in [tier], or `null` if [tier] is [VaultTier.USER] and
     * the User Vault is currently locked (preserving at-rest opacity).
     */
    fun hasCredential(server: String, username: String, tier: VaultTier): Boolean? = synchronized(lock) {
        val key = entryKey(server, username)
        when (tier) {
            VaultTier.USER -> userEntries?.containsKey(key)
            VaultTier.MCP -> {
                ensureMcpLoadedLocked()
                mcpEntries.containsKey(key)
            }
        }
    }

    fun listSummaries(includeUserVault: Boolean): List<VaultEntrySummary> = synchronized(lock) {
        ensureMcpLoadedLocked()
        val out = ArrayList<VaultEntrySummary>()
        if (includeUserVault) {
            userEntries?.values?.forEach { out.add(it.toSummary()) }
        }
        mcpEntries.values.forEach { out.add(it.toSummary()) }
        out.sortWith(compareBy({ it.serverKey }, { it.username.lowercase(Locale.ENGLISH) }))
        out
    }

    fun mcpEntryCount(): Int = synchronized(lock) {
        ensureMcpLoadedLocked()
        mcpEntries.size
    }

    fun userEntryCount(): Int? = synchronized(lock) { userEntries?.size }

    fun pendingUserSaveCount(): Int = synchronized(lock) { pendingUserSaves.size }

    fun flushPendingUserSaves(): Int = synchronized(lock) { flushPendingUserSavesLocked() }

    private fun resolveCommitTierLocked(key: String, preferredTier: VaultTier): VaultTier? = when {
        userEntries?.containsKey(key) == true -> VaultTier.USER
        mcpEntries.containsKey(key) -> VaultTier.MCP
        preferredTier == VaultTier.MCP -> VaultTier.MCP
        userEntries != null -> VaultTier.USER
        else -> null
    }

    private fun findOwningMapLocked(key: String): Pair<VaultTier, LinkedHashMap<String, VaultEntry>>? {
        userEntries?.let { if (it.containsKey(key)) return VaultTier.USER to it }
        if (mcpEntries.containsKey(key)) return VaultTier.MCP to mcpEntries
        return null
    }

    private fun stagePendingUserSaveLocked(key: String, pending: PendingUserSave) {
        if (pendingUserSaves.size >= MAX_PENDING_USER_SAVES && !pendingUserSaves.containsKey(key)) {
            val oldestKey = pendingUserSaves.keys.firstOrNull()
            if (oldestKey != null) pendingUserSaves.remove(oldestKey)
        }
        pendingUserSaves[key] = pending
    }

    private fun flushPendingUserSavesLocked(): Int {
        val uMap = userEntries ?: return 0
        if (pendingUserSaves.isEmpty()) return 0
        var committed = 0
        for ((key, pending) in pendingUserSaves.entries.toList()) {
            val (nextEntry, _) = applySuccessfulLoginTransition(
                existing = uMap[key],
                serverKey = pending.serverKey,
                username = pending.username,
                usedPassword = pending.password,
                tier = VaultTier.USER,
                preferredCommand = pending.preferredCommand,
                repeatOnRegister = pending.repeatOnRegister,
                lastResult = "CAPTURED_LOGIN",
                nowMs = pending.capturedAtMs,
            )
            uMap[key] = nextEntry
            committed++
        }
        pendingUserSaves.clear()
        saveUserVaultLocked()
        return committed
    }

    @Suppress("LongParameterList")
    private fun applySuccessfulLoginTransition(
        existing: VaultEntry?,
        serverKey: String,
        username: String,
        usedPassword: String,
        tier: VaultTier,
        preferredCommand: String?,
        repeatOnRegister: Boolean?,
        lastResult: String?,
        nowMs: Long,
    ): Pair<VaultEntry, Boolean> {
        if (existing == null) {
            return VaultEntry(
                serverKey = serverKey,
                username = username,
                password = usedPassword,
                tier = tier,
                preferredCommand = preferredCommand,
                repeatOnRegister = repeatOnRegister,
                successfulLogins = 1,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
                lastUsedAtMs = nowMs,
                lastResult = lastResult,
            ) to false
        }
        val rotated = existing.password != usedPassword
        if (rotated) {
            return existing.copy(
                username = username,
                password = usedPassword,
                previousPassword = existing.password,
                previousPasswordRemainingLogins = PREVIOUS_PASSWORD_RETENTION_LOGINS,
                preferredCommand = preferredCommand ?: existing.preferredCommand,
                repeatOnRegister = repeatOnRegister ?: existing.repeatOnRegister,
                successfulLogins = existing.successfulLogins + 1,
                updatedAtMs = nowMs,
                lastUsedAtMs = nowMs,
                lastResult = lastResult ?: existing.lastResult,
            ) to true
        }
        val nextRemaining = if (existing.previousPassword != null) {
            (existing.previousPasswordRemainingLogins - 1).coerceAtLeast(0)
        } else {
            0
        }
        val keptPrevious = if (nextRemaining > 0) existing.previousPassword else null
        return existing.copy(
            username = username,
            previousPassword = keptPrevious,
            previousPasswordRemainingLogins = nextRemaining,
            preferredCommand = preferredCommand ?: existing.preferredCommand,
            repeatOnRegister = repeatOnRegister ?: existing.repeatOnRegister,
            successfulLogins = existing.successfulLogins + 1,
            lastUsedAtMs = nowMs,
            lastResult = lastResult ?: existing.lastResult,
        ) to false
    }

    private fun requireUnlockedUserMapLocked(): LinkedHashMap<String, VaultEntry> =
        userEntries ?: error("User vault is locked; unlock with your master password first")

    private fun persistTierLocked(tier: VaultTier) {
        when (tier) {
            VaultTier.USER -> saveUserVaultLocked()
            VaultTier.MCP -> saveMcpVaultLocked()
        }
    }

    private fun saveUserVaultLocked() {
        val key = userKey ?: error("User vault key unavailable")
        val salt = userSalt ?: error("User vault salt unavailable")
        val entries = userEntries ?: error("User vault is locked")
        val plain = encodeEntries(entries)
        try {
            val blob = AuthVaultCrypto.encryptBlob(
                plaintext = plain,
                key = key,
                aad = AuthVaultCrypto.AAD_USER_VAULT,
                salt = salt,
                iterations = userIterations,
            )
            AuthVaultCrypto.writeAtomic0600(userFile, blob)
        } finally {
            AuthVaultCrypto.zeroize(plain)
        }
    }

    private fun ensureMcpLoadedLocked() {
        if (mcpLoaded) return
        if (!Files.exists(mcpFile) || !Files.exists(mcpKeyFile)) {
            mcpLoaded = true
            return
        }
        val keyBytes = Files.readAllBytes(mcpKeyFile)
        var plain: ByteArray? = null
        var committed = false
        try {
            val blob = Files.readAllBytes(mcpFile)
            plain = AuthVaultCrypto.decryptBlob(blob, keyBytes, AuthVaultCrypto.AAD_MCP_VAULT)
            val decoded = decodeEntries(plain)
            mcpKey = keyBytes
            mcpEntries.clear()
            mcpEntries.putAll(decoded)
            mcpLoaded = true
            committed = true
        } finally {
            AuthVaultCrypto.zeroize(plain)
            if (!committed) AuthVaultCrypto.zeroize(keyBytes)
        }
    }

    private fun saveMcpVaultLocked() {
        val key = mcpKey ?: loadOrCreateMcpKeyLocked()
        val plain = encodeEntries(mcpEntries)
        try {
            val blob = AuthVaultCrypto.encryptBlob(
                plaintext = plain,
                key = key,
                aad = AuthVaultCrypto.AAD_MCP_VAULT,
            )
            AuthVaultCrypto.writeAtomic0600(mcpFile, blob)
        } finally {
            AuthVaultCrypto.zeroize(plain)
        }
    }

    private fun loadOrCreateMcpKeyLocked(): ByteArray {
        val existing = if (Files.exists(mcpKeyFile)) Files.readAllBytes(mcpKeyFile) else null
        val key = if (existing != null && existing.size == 32) existing else AuthVaultCrypto.generateLocalKey()
        if (existing == null || existing.size != 32) {
            AuthVaultCrypto.writeAtomic0600(mcpKeyFile, key)
        }
        mcpKey = key
        return key
    }

    private fun clearUserMemoryLocked() {
        AuthVaultCrypto.zeroize(userKey)
        AuthVaultCrypto.zeroize(userSalt)
        userKey = null
        userSalt = null
        userIterations = pbkdf2Iterations
        userEntries?.clear()
        userEntries = null
    }

    private fun encodeEntries(map: Map<String, VaultEntry>): ByteArray =
        gson.toJson(map.values.toList()).toByteArray(StandardCharsets.UTF_8)

    private fun decodeEntries(plain: ByteArray): LinkedHashMap<String, VaultEntry> {
        val json = String(plain, StandardCharsets.UTF_8)
        val list: List<VaultEntry> = gson.fromJson(json, entriesListType) ?: emptyList()
        val out = LinkedHashMap<String, VaultEntry>(list.size)
        for (entry in list) {
            out[entryKey(entry.serverKey, entry.username)] = entry
        }
        return out
    }
}

/** Lazily initialized default production vault singleton under `ConfigSystem.rootFolder/auth`. */
internal object ServerAuthVaults {
    @Volatile
    private var overrideForTest: ServerAuthVault? = null

    private val defaultInstance: ServerAuthVault by lazy {
        ServerAuthVault(ConfigSystem.rootFolder.toPath().resolve("auth"))
    }

    val active: ServerAuthVault
        get() = overrideForTest ?: defaultInstance

    internal fun setTestOverride(vault: ServerAuthVault?) {
        overrideForTest = vault
    }
}
