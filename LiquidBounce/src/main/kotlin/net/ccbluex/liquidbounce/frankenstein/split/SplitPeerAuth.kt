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
package net.ccbluex.liquidbounce.frankenstein.split

import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

private const val SECRET_BYTE_LENGTH = 32
private const val PAIRING_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

/**
 * Cryptographic token generation, constant-time verification, loopback validation, and
 * single-use 5-minute pairing code management for Split Client loopback peer authentication.
 */
object SplitPeerAuth {

    const val HEADER_SPLIT_SECRET = "X-MB-Split-Secret"
    const val PAIRING_CODE_LENGTH = 8
    const val PAIRING_CODE_TTL_MS = 5 * 60 * 1000L

    private val random = SecureRandom()

    /**
     * Generates a cryptographically random 256-bit (32-byte) secret encoded as Base64URL without padding.
     */
    @JvmStatic
    fun generateSecret(): String {
        val bytes = ByteArray(SECRET_BYTE_LENGTH)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * Generates an 8-character uppercase alphanumeric single-use pairing code.
     */
    @JvmStatic
    fun generatePairingCode(): String {
        val chars = CharArray(PAIRING_CODE_LENGTH)
        for (i in chars.indices) {
            chars[i] = PAIRING_ALPHABET[random.nextInt(PAIRING_ALPHABET.length)]
        }
        return String(chars)
    }

    /**
     * Performs constant-time equality verification for peer secrets/codes, rejecting null or empty inputs.
     */
    @JvmStatic
    fun constantTimeEquals(expected: String?, actual: String?): Boolean {
        if (expected.isNullOrEmpty() || actual.isNullOrEmpty()) {
            return false
        }
        val expectedBytes = expected.toByteArray(StandardCharsets.UTF_8)
        val actualBytes = actual.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedBytes, actualBytes)
    }

    /**
     * Returns `true` only when [host] parses without DNS resolution as a loopback IP literal
     * (`127.0.0.1`, `::1`, `0:0:0:0:0:0:0:1`, etc.). Rejects hostnames, wildcards (`0.0.0.0`),
     * LAN addresses, and blank/null strings.
     */
    @JvmStatic
    fun isLoopbackHost(host: String?): Boolean {
        if (host.isNullOrBlank()) {
            return false
        }
        var cleaned = host.trim()
        if (cleaned.startsWith('[') && cleaned.endsWith(']') && cleaned.length >= 3) {
            cleaned = cleaned.substring(1, cleaned.length - 1)
        }
        if (':' in cleaned) {
            val zoneIndex = cleaned.indexOf('%')
            if (zoneIndex == cleaned.length - 1) {
                return false
            }
            if (zoneIndex > 0) {
                cleaned = cleaned.substring(0, zoneIndex)
            }
        }
        val parsed = runCatching { InetAddress.ofLiteral(cleaned) }.getOrNull() ?: return false
        return parsed.isLoopbackAddress
    }

    /**
     * Active single-use pairing code entry with creation and expiration epoch timestamps.
     */
    data class ActivePairingCode(
        val code: String,
        val createdAtMs: Long,
        val expiresAtMs: Long,
    )

    /**
     * Thread-safe, single-use, 5-minute-TTL pairing code store for the manual peer-pairing fallback.
     */
    class PairingCodeStore(
        private val clockMs: () -> Long = System::currentTimeMillis,
        private val ttlMs: Long = PAIRING_CODE_TTL_MS,
    ) {
        private val lock = Any()
        private var active: ActivePairingCode? = null

        fun create(): ActivePairingCode = synchronized(lock) {
            val now = clockMs()
            val entry = ActivePairingCode(
                code = generatePairingCode(),
                createdAtMs = now,
                expiresAtMs = now + ttlMs,
            )
            active = entry
            entry
        }

        fun currentValid(): ActivePairingCode? = synchronized(lock) {
            val entry = active ?: return@synchronized null
            if (clockMs() >= entry.expiresAtMs) {
                active = null
                return@synchronized null
            }
            entry
        }

        /**
         * Validates [candidateCode] in constant time and atomically consumes it on success,
         * returning a fresh 256-bit link secret, or `null` when missing, expired, or invalid.
         */
        fun redeem(candidateCode: String?): String? = synchronized(lock) {
            val entry = active ?: return@synchronized null
            if (clockMs() >= entry.expiresAtMs) {
                active = null
                return@synchronized null
            }
            val normalized = candidateCode?.trim()?.uppercase(Locale.ROOT)
            if (!constantTimeEquals(entry.code, normalized)) {
                return@synchronized null
            }
            active = null
            generateSecret()
        }

        fun clear() = synchronized(lock) {
            active = null
        }
    }
}
