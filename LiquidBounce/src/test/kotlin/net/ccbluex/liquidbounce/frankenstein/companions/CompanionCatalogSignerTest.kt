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
package net.ccbluex.liquidbounce.frankenstein.companions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

internal class CompanionCatalogSignerTest {

    private data class ProcessResult(
        val exitCode: Int,
        val output: String,
    )

    private fun runJava(vararg args: String): ProcessResult {
        val process = ProcessBuilder("java", *args)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.use { it.readAllBytes().toString(StandardCharsets.UTF_8) }
        val exitCode = process.waitFor()
        return ProcessResult(exitCode, output)
    }

    private fun generateEphemeralKey(tempDir: Path, signer: String): Pair<Path, String> {
        val keyPath = tempDir.resolve("ephemeral.key")
        assertEquals(0, runJava(signer, "keygen", keyPath.toString()).exitCode)
        val pubKey = Files.readString(Path.of("$keyPath.pub")).trim()
        return keyPath to pubKey
    }

    @Test
    fun `bundled and root companion catalogs match and pass ReleaseSigner sign-catalog and verify-catalog`(
        @TempDir tempDir: Path,
    ) {
        val repoRoot = Path.of("..").toAbsolutePath().normalize()
        val rootCatalog = repoRoot.resolve("docs/companion-catalog.json")
        val bundledCatalog = Path.of("src/main/resources/resources/liquidbounce/companion-catalog.json")
        assertTrue(Files.exists(rootCatalog), "docs/companion-catalog.json must exist")
        assertTrue(Files.exists(bundledCatalog), "bundled companion-catalog.json must exist")
        assertEquals(Files.readString(rootCatalog), Files.readString(bundledCatalog))

        val signer = repoRoot.resolve("tools/ReleaseSigner.java").toString()
        val (keyPath, pubKey) = generateEphemeralKey(tempDir, signer)

        val catalogCopy = tempDir.resolve("companion-catalog.json")
        Files.copy(rootCatalog, catalogCopy)
        val sigPath = tempDir.resolve("companion-catalog.json.sig")

        val signResult = runJava(
            signer, "sign-catalog", "--key", keyPath.toString(),
            "--catalog", catalogCopy.toString(), "--sig", sigPath.toString(),
        )
        assertEquals(0, signResult.exitCode, signResult.output)

        val verifyResult = runJava(
            signer, "verify-catalog", "--pubkey", pubKey,
            "--catalog", catalogCopy.toString(), "--sig", sigPath.toString(),
        )
        assertEquals(0, verifyResult.exitCode, verifyResult.output)

        // Tampering any byte must fail verification
        Files.writeString(
            catalogCopy,
            Files.readString(catalogCopy).replace("\"catalogVersion\": 1", "\"catalogVersion\": 2"),
        )
        assertNotEquals(
            0,
            runJava(
                signer, "verify-catalog", "--pubkey", pubKey,
                "--catalog", catalogCopy.toString(), "--sig", sigPath.toString(),
            ).exitCode,
        )
    }

    @Test
    fun `sign-catalog defaults sig path and verify-catalog enforces repo flag`(@TempDir tempDir: Path) {
        val repoRoot = Path.of("..").toAbsolutePath().normalize()
        val rootCatalog = repoRoot.resolve("docs/companion-catalog.json")
        val signer = repoRoot.resolve("tools/ReleaseSigner.java").toString()
        val (keyPath, pubKey) = generateEphemeralKey(tempDir, signer)

        val catalogCopy = tempDir.resolve("catalog.json")
        Files.copy(rootCatalog, catalogCopy)
        val defaultSigPath = Path.of("$catalogCopy.sig")

        val signResult = runJava(
            signer, "sign-catalog", "--key", keyPath.toString(), "--catalog", catalogCopy.toString(),
        )
        assertEquals(0, signResult.exitCode, signResult.output)
        assertTrue(Files.exists(defaultSigPath), "Default .sig file must be created at $defaultSigPath")

        assertEquals(
            0,
            runJava(
                signer, "verify-catalog", "--pubkey", pubKey, "--catalog", catalogCopy.toString(),
                "--sig", defaultSigPath.toString(), "--repo", "justadudeinbulgaria/MeteorBounce",
            ).exitCode,
        )

        assertNotEquals(
            0,
            runJava(
                signer, "verify-catalog", "--pubkey", pubKey, "--catalog", catalogCopy.toString(),
                "--sig", defaultSigPath.toString(), "--repo", "attacker/MeteorBounce",
            ).exitCode,
        )
    }

    @Test
    fun `sign-catalog and verify-catalog reject malformed or invalid catalog JSON`(@TempDir tempDir: Path) {
        val signer = Path.of("..").toAbsolutePath().normalize().resolve("tools/ReleaseSigner.java").toString()
        val (keyPath, _) = generateEphemeralKey(tempDir, signer)
        val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val localPub = Base64.getEncoder().encodeToString(kp.public.encoded)

        val invalidPayloads = listOf(
            """{"schema":"wrong.schema","repo":"justadudeinbulgaria/MeteorBounce","catalogVersion":1,"mods":[]}""",
            """{"schema":"meteorbounce.companion-catalog.v1","repo":"attacker/MeteorBounce","catalogVersion":1,"mods":[]}""",
            """{"schema":"meteorbounce.companion-catalog.v1","repo":"justadudeinbulgaria/MeteorBounce","catalogVersion":0,"mods":[]}""",
            """{"schema":"meteorbounce.companion-catalog.v1","repo":"justadudeinbulgaria/MeteorBounce","catalogVersion":1.5,"mods":[]}""",
            """{"schema":"meteorbounce.companion-catalog.v1","repo":"justadudeinbulgaria/MeteorBounce","catalogVersion":1,"mods":{}}""",
        )

        for ((idx, payload) in invalidPayloads.withIndex()) {
            val badCatalog = tempDir.resolve("bad-$idx.json").also { Files.writeString(it, payload) }
            assertNotEquals(
                0,
                runJava(signer, "sign-catalog", "--key", keyPath.toString(), "--catalog", badCatalog.toString()).exitCode,
                "sign-catalog must reject invalid payload $idx",
            )

            val sig = Signature.getInstance("Ed25519").apply {
                initSign(kp.private)
                update(payload.toByteArray(StandardCharsets.UTF_8))
            }.sign()
            val badSig = tempDir.resolve("bad-$idx.json.sig")
            Files.writeString(badSig, Base64.getEncoder().encodeToString(sig) + "\n")
            assertNotEquals(
                0,
                runJava(
                    signer, "verify-catalog", "--pubkey", localPub,
                    "--catalog", badCatalog.toString(), "--sig", badSig.toString(),
                ).exitCode,
                "verify-catalog must reject invalid payload $idx even if validly signed",
            )
        }
    }
}
