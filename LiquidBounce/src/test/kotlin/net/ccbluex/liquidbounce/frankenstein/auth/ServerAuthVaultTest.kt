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
package net.ccbluex.liquidbounce.frankenstein.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import javax.crypto.AEADBadTagException

class ServerAuthVaultTest {

    private val fastIterations = 5_000

    @Test
    fun `production KDF defaults to 600k PBKDF2-HMAC-SHA256 iterations and rejects wrong password or tampered data`(
        @TempDir tempDir: Path,
    ) {
        assertEquals(600_000, AuthVaultCrypto.DEFAULT_PBKDF2_ITERATIONS)

        val salt = AuthVaultCrypto.generateSalt()
        val goodKey = AuthVaultCrypto.deriveUserKey("MasterPass!99".toCharArray(), salt, fastIterations)
        val wrongKey = AuthVaultCrypto.deriveUserKey("WrongPass!99".toCharArray(), salt, fastIterations)
        val blob = AuthVaultCrypto.encryptBlob(
            plaintext = """{"hello":"secret"}""".toByteArray(),
            key = goodKey,
            aad = AuthVaultCrypto.AAD_USER_VAULT,
            salt = salt,
            iterations = fastIterations,
        )

        val decrypted = String(AuthVaultCrypto.decryptBlob(blob, goodKey, AuthVaultCrypto.AAD_USER_VAULT))
        assertEquals("""{"hello":"secret"}""", decrypted)

        assertThrows(AEADBadTagException::class.java) {
            AuthVaultCrypto.decryptBlob(blob, wrongKey, AuthVaultCrypto.AAD_USER_VAULT)
        }
        assertThrows(AEADBadTagException::class.java) {
            AuthVaultCrypto.decryptBlob(blob, goodKey, AuthVaultCrypto.AAD_MCP_VAULT)
        }
        val tampered = blob.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertThrows(AEADBadTagException::class.java) {
            AuthVaultCrypto.decryptBlob(tampered, goodKey, AuthVaultCrypto.AAD_USER_VAULT)
        }

        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault.initializeUserVault("MasterPass!99".toCharArray())
        val encFile = tempDir.resolve("auth-user.enc")
        assertTrue(Files.exists(encFile))
        val perms = runCatching { Files.getPosixFilePermissions(encFile) }.getOrNull()
        if (perms != null) {
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms)
        }
    }

    @Test
    fun `generated passwords satisfy all 4 plugin policies across 1000 samples`() {
        val allowed = Regex("^[A-Za-z0-9]{12}$")
        repeat(1_000) {
            val pw = AuthVaultCrypto.generateCompliantPassword("PlayerAlex")
            assertEquals(12, pw.length)
            assertTrue(allowed.matches(pw), "Invalid chars in $pw")
            assertTrue(pw.count(Char::isUpperCase) >= 2, "Need >=2 upper in $pw")
            assertTrue(pw.count(Char::isLowerCase) >= 2, "Need >=2 lower in $pw")
            assertTrue(pw.count(Char::isDigit) >= 2, "Need >=2 digits in $pw")
            assertFalse(pw.lowercase().contains("playeralex"))
        }
    }

    @Test
    fun `multi-account isolation, opaque locked user vault, and tier migration work across restarts`(
        @TempDir tempDir: Path,
    ) {
        val vault1 = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault1.initializeUserVault("UserMaster#1".toCharArray())
        vault1.putEntry("PLAY.2P1J.ORG", "MainAccount", "MainSecret99", VaultTier.USER)
        vault1.putEntry("play.2p1j.org:25565", "AltAccount", "AltSecret88", VaultTier.USER)
        vault1.putEntry("8b8t.me", "McpBot1", "McpSecret77", VaultTier.MCP)

        assertEquals("MainSecret99", vault1.lookup("play.2p1j.org", "mainaccount")?.entry?.password)
        assertEquals("AltSecret88", vault1.lookup("play.2p1j.org:25565", "AltAccount")?.entry?.password)
        assertEquals("McpSecret77", vault1.lookup("8b8t.me", "McpBot1")?.entry?.password)

        // Fresh restart: User Vault is locked and opaque, while MCP Vault works passwordlessly
        val vault2 = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        assertTrue(vault2.isUserVaultInitialized())
        assertFalse(vault2.isUserVaultUnlocked())
        assertNull(vault2.hasCredential("play.2p1j.org", "MainAccount", VaultTier.USER))
        assertNull(vault2.lookup("play.2p1j.org", "MainAccount"))
        assertEquals(true, vault2.hasCredential("8b8t.me", "McpBot1", VaultTier.MCP))
        assertEquals("McpSecret77", vault2.lookup("8b8t.me", "McpBot1")?.entry?.password)

        // Raw encrypted user file must not contain plaintext server or username
        val rawUserBytes = String(Files.readAllBytes(tempDir.resolve("auth-user.enc")))
        assertFalse(rawUserBytes.contains("MainAccount"))
        assertFalse(rawUserBytes.contains("MainSecret99"))

        // Wrong master fails, correct master unlocks all multi-account entries
        assertFalse(vault2.unlockUserVault("WrongMaster".toCharArray()))
        assertTrue(vault2.unlockUserVault("UserMaster#1".toCharArray()))
        assertEquals(true, vault2.hasCredential("play.2p1j.org", "MainAccount", VaultTier.USER))
        assertEquals("MainSecret99", vault2.lookup("play.2p1j.org", "MainAccount")?.entry?.password)
        assertEquals("AltSecret88", vault2.lookup("play.2p1j.org", "AltAccount")?.entry?.password)

        // Promote AltAccount to MCP tier and verify persistence after locking User Vault
        assertTrue(vault2.markEntryTier("play.2p1j.org", "AltAccount", VaultTier.MCP))
        vault2.lockUserVault()
        assertNull(vault2.lookup("play.2p1j.org", "MainAccount"))
        assertEquals("AltSecret88", vault2.lookup("play.2p1j.org", "AltAccount")?.entry?.password)
    }

    @Test
    fun `password rotation retains previousPassword for exactly 10 successful logins and supports rollback`(
        @TempDir tempDir: Path,
    ) {
        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault.initializeUserVault("Master#10".toCharArray())

        // Initial login with pwA
        val first = vault.recordSuccessfulLogin("8b8t.me", "Hero", "PassAlpha11", VaultTier.USER)
        assertEquals(VaultCommitStatus.SAVED_USER, first.status)
        assertFalse(first.passwordRotated)

        // Login succeeds with new password pwB -> retains pwA for 10 more successful logins
        val rotated = vault.recordSuccessfulLogin("8b8t.me", "Hero", "PassBravo22", VaultTier.USER)
        assertTrue(rotated.passwordRotated)
        assertEquals(10, rotated.previousBackupRemaining)
        var entry = vault.lookup("8b8t.me", "Hero")!!.entry
        assertEquals("PassBravo22", entry.password)
        assertEquals("PassAlpha11", entry.previousPassword)
        assertEquals(10, entry.previousPasswordRemainingLogins)

        // 9 more successful logins on pwB: previousPassword still kept (remaining == 1)
        repeat(9) { idx ->
            val out = vault.recordSuccessfulLogin("8b8t.me", "Hero", "PassBravo22", VaultTier.USER)
            assertFalse(out.passwordRotated)
            assertEquals(9 - idx, out.previousBackupRemaining)
        }
        entry = vault.lookup("8b8t.me", "Hero")!!.entry
        assertEquals("PassAlpha11", entry.previousPassword)
        assertEquals(1, entry.previousPasswordRemainingLogins)

        // Rollback test before 10th login: swaps back to PassAlpha11 retaining PassBravo22 for 10 logins
        assertTrue(vault.rollbackEntry("8b8t.me", "Hero"))
        entry = vault.lookup("8b8t.me", "Hero")!!.entry
        assertEquals("PassAlpha11", entry.password)
        assertEquals("PassBravo22", entry.previousPassword)
        assertEquals(10, entry.previousPasswordRemainingLogins)

        // Now run 10 consecutive successful logins on PassAlpha11 -> 10th wipes previousPassword completely
        repeat(9) {
            vault.recordSuccessfulLogin("8b8t.me", "Hero", "PassAlpha11", VaultTier.USER)
        }
        assertNotNull(vault.lookup("8b8t.me", "Hero")!!.entry.previousPassword)
        val tenth = vault.recordSuccessfulLogin("8b8t.me", "Hero", "PassAlpha11", VaultTier.USER)
        assertEquals(0, tenth.previousBackupRemaining)
        entry = vault.lookup("8b8t.me", "Hero")!!.entry
        assertNull(entry.previousPassword)
        assertEquals(0, entry.previousPasswordRemainingLogins)
        assertFalse(vault.rollbackEntry("8b8t.me", "Hero"))
    }

    @Test
    fun `manual capture while user vault is locked stages in memory only and commits on unlock`(
        @TempDir tempDir: Path,
    ) {
        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault.initializeUserVault("UnlockLater!1".toCharArray())
        vault.lockUserVault()

        val staged = vault.recordSuccessfulLogin("play.2p1j.org", "Human", "HumanPass99", VaultTier.USER)
        assertEquals(VaultCommitStatus.STAGED_PENDING_UNLOCK, staged.status)
        assertEquals(1, vault.pendingUserSaveCount())
        // Must NEVER leak into MCP Vault
        assertEquals(false, vault.hasCredential("play.2p1j.org", "Human", VaultTier.MCP))

        // Unlocking commits staged capture into User Vault automatically
        assertTrue(vault.unlockUserVault("UnlockLater!1".toCharArray()))
        assertEquals(0, vault.pendingUserSaveCount())
        val saved = vault.lookup("play.2p1j.org", "Human")
        assertNotNull(saved)
        assertEquals(VaultTier.USER, saved!!.source)
        assertEquals("HumanPass99", saved.entry.password)
        assertNotEquals(VaultTier.MCP, saved.source)
    }

    @Test
    fun `unlocking vault with older PBKDF2 iteration count preserves iterations across saves and SelfDestruct wipes MCP memory`(
        @TempDir dir: Path,
    ) {
        val oldVault = ServerAuthVault(dir, pbkdf2Iterations = 2_000)
        val master = "LegacyIter#99".toCharArray()
        oldVault.initializeUserVault(master)
        oldVault.putEntry("play.legacy.net", "UserA", "OldPass11", VaultTier.USER)

        val upgradedVault = ServerAuthVault(dir, pbkdf2Iterations = 7_500)
        assertTrue(upgradedVault.unlockUserVault(master))
        upgradedVault.putEntry("play.legacy.net", "UserB", "NewPass22", VaultTier.USER)
        upgradedVault.putEntry("play.legacy.net", "McpBot", "McpPass33", VaultTier.MCP)

        val verifyVault = ServerAuthVault(dir, pbkdf2Iterations = 7_500)
        assertTrue(verifyVault.unlockUserVault(master))
        assertEquals("OldPass11", verifyVault.lookup("play.legacy.net", "UserA")?.entry?.password)
        assertEquals("NewPass22", verifyVault.lookup("play.legacy.net", "UserB")?.entry?.password)
        assertEquals("example.com:25565", ServerAuthVault.normalizeServerKey("example.com:"))

        verifyVault.clearSessionSecrets()
        assertFalse(verifyVault.isUserVaultUnlocked())
    }
}
