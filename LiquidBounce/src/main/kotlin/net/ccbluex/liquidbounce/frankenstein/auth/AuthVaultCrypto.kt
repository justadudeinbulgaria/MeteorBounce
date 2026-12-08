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

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic primitives and atomic `0600` file I/O for the two-tier server auth vault.
 *
 * Uses standard JDK JCE (`PBKDF2WithHmacSHA256` + `AES/GCM/NoPadding`, 256-bit keys, 128-bit tags,
 * random salt and IV per write, AAD binding format version and vault tier). Zero external crypto deps.
 */
internal object AuthVaultCrypto {

    const val FORMAT_VERSION: Byte = 1
    const val DEFAULT_PBKDF2_ITERATIONS: Int = 600_000
    const val AAD_USER_VAULT: String = "meteorbounce-auth-v1:user"
    const val AAD_MCP_VAULT: String = "meteorbounce-auth-v1:mcp"
    const val GENERATED_PASSWORD_LENGTH: Int = 12

    private const val MAGIC: Int = 0x4D424156 // "MBAV"
    private const val SALT_BYTES: Int = 16
    private const val IV_BYTES: Int = 12
    private const val KEY_BYTES: Int = 32
    private const val GCM_TAG_BITS: Int = 128
    private const val HEADER_BYTES: Int = 4 + 1 + 4 + SALT_BYTES + IV_BYTES

    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val DIGITS = "23456789"
    private const val ALL_ALNUM = UPPER + LOWER + DIGITS
    private const val MAX_GENERATION_ATTEMPTS = 64

    private val random = SecureRandom()

    private val OWNER_ONLY_PERMS: Set<PosixFilePermission> = setOf(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
    )
    private val OWNER_DIR_PERMS: Set<PosixFilePermission> = setOf(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE,
    )

    fun deriveUserKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    ): ByteArray {
        require(password.isNotEmpty()) { "Master password cannot be empty" }
        require(salt.size == SALT_BYTES) { "Expected $SALT_BYTES-byte salt" }
        require(iterations > 0) { "PBKDF2 iterations must be positive" }
        val spec = PBEKeySpec(password, salt, iterations, KEY_BYTES * 8)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun generateSalt(): ByteArray = ByteArray(SALT_BYTES).also(random::nextBytes)

    fun generateLocalKey(): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

    /**
     * Encrypts [plaintext] with [key] (`AES/GCM/NoPadding`) and returns a self-describing binary blob:
     * `MAGIC(4) || VERSION(1) || ITERATIONS(4) || SALT(16) || IV(12) || CIPHERTEXT_WITH_TAG`.
     */
    fun encryptBlob(
        plaintext: ByteArray,
        key: ByteArray,
        aad: String,
        salt: ByteArray = ByteArray(SALT_BYTES),
        iterations: Int = 0,
    ): ByteArray {
        require(key.size == KEY_BYTES) { "Expected $KEY_BYTES-byte AES-256 key" }
        require(salt.size == SALT_BYTES) { "Expected $SALT_BYTES-byte salt" }
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val headerBytes = ByteBuffer.allocate(HEADER_BYTES).apply {
            putInt(MAGIC)
            put(FORMAT_VERSION)
            putInt(iterations)
            put(salt)
            put(iv)
        }.array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(key, "AES")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(headerBytes)
        cipher.updateAAD(aad.toByteArray(StandardCharsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)

        val buf = ByteBuffer.allocate(HEADER_BYTES + ciphertext.size)
        buf.put(headerBytes)
        buf.put(ciphertext)
        return buf.array()
    }

    data class BlobHeader(
        val version: Byte,
        val iterations: Int,
        val salt: ByteArray,
        val iv: ByteArray,
        val ciphertext: ByteArray,
    )

    fun parseBlob(blob: ByteArray): BlobHeader {
        require(blob.size > HEADER_BYTES) { "Encrypted vault file is truncated or corrupt" }
        val buf = ByteBuffer.wrap(blob)
        val magic = buf.int
        require(magic == MAGIC) { "Invalid vault file header" }
        val version = buf.get()
        require(version == FORMAT_VERSION) { "Unsupported vault version: $version" }
        val iterations = buf.int
        val salt = ByteArray(SALT_BYTES)
        buf.get(salt)
        val iv = ByteArray(IV_BYTES)
        buf.get(iv)
        val ciphertext = ByteArray(buf.remaining())
        buf.get(ciphertext)
        return BlobHeader(version, iterations, salt, iv, ciphertext)
    }

    fun decryptBlob(blob: ByteArray, key: ByteArray, aad: String): ByteArray {
        require(key.size == KEY_BYTES) { "Expected $KEY_BYTES-byte AES-256 key" }
        val parsed = parseBlob(blob)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(key, "AES")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, parsed.iv))
        cipher.updateAAD(blob, 0, HEADER_BYTES)
        cipher.updateAAD(aad.toByteArray(StandardCharsets.UTF_8))
        return cipher.doFinal(parsed.ciphertext)
    }

    /**
     * Generates a 12-char `[A-Za-z0-9]` password accepted across AuthMeReloaded (5-30),
     * LimboAuth (4-71 + strength), OpeNLogin/nLogin (5-15), and LoginSecurity (6-32),
     * guaranteeing >=2 uppercase, >=2 lowercase, >=2 digits, and never containing [username].
     */
    fun generateCompliantPassword(username: String = ""): String {
        val cleanUser = username.trim().lowercase().takeIf { it.length >= 3 }
        repeat(MAX_GENERATION_ATTEMPTS) {
            val chars = CharArray(GENERATED_PASSWORD_LENGTH)
            chars[0] = UPPER[random.nextInt(UPPER.length)]
            chars[1] = UPPER[random.nextInt(UPPER.length)]
            chars[2] = LOWER[random.nextInt(LOWER.length)]
            chars[3] = LOWER[random.nextInt(LOWER.length)]
            chars[4] = DIGITS[random.nextInt(DIGITS.length)]
            chars[5] = DIGITS[random.nextInt(DIGITS.length)]
            for (i in 6 until GENERATED_PASSWORD_LENGTH) {
                chars[i] = ALL_ALNUM[random.nextInt(ALL_ALNUM.length)]
            }
            for (i in chars.lastIndex downTo 1) {
                val j = random.nextInt(i + 1)
                val tmp = chars[i]
                chars[i] = chars[j]
                chars[j] = tmp
            }
            val candidate = String(chars)
            Arrays.fill(chars, '\u0000')
            if (cleanUser == null || !candidate.lowercase().contains(cleanUser)) {
                return candidate
            }
        }
        error("Failed to generate compliant password")
    }

    fun writeAtomic0600(target: Path, bytes: ByteArray) {
        val parent = target.parent
        if (parent != null && !Files.exists(parent)) {
            runCatching {
                Files.createDirectories(parent, PosixFilePermissions.asFileAttribute(OWNER_DIR_PERMS))
            }.getOrElse {
                Files.createDirectories(parent)
            }
            runCatching { Files.setPosixFilePermissions(parent, OWNER_DIR_PERMS) }
        }
        val suffix = java.lang.Long.toUnsignedString(random.nextLong(), 16)
        val tmp = target.resolveSibling("${target.fileName}.tmp.$suffix")
        try {
            writeNewFileOwnerOnly(tmp, bytes, OWNER_ONLY_PERMS)
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            applyOwnerOnlyPermissions(target, OWNER_ONLY_PERMS)
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    fun zeroize(bytes: ByteArray?) {
        if (bytes != null) Arrays.fill(bytes, 0)
    }

    fun zeroize(chars: CharArray?) {
        if (chars != null) Arrays.fill(chars, '\u0000')
    }
}

private fun writeNewFileOwnerOnly(path: Path, bytes: ByteArray, perms: Set<PosixFilePermission>) {
    val opts = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    val created = runCatching {
        Files.newByteChannel(path, opts, PosixFilePermissions.asFileAttribute(perms)).use { ch ->
            val buf = ByteBuffer.wrap(bytes)
            while (buf.hasRemaining()) ch.write(buf)
        }
    }
    if (created.isFailure) {
        Files.write(path, bytes)
        applyOwnerOnlyPermissions(path, perms)
    }
}

private fun applyOwnerOnlyPermissions(path: Path, perms: Set<PosixFilePermission>) {
    runCatching { Files.setPosixFilePermissions(path, perms) }
}
