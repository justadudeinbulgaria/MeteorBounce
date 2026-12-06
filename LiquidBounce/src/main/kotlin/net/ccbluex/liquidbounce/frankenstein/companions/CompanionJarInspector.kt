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

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

data class InspectedJarMods(
    val rootModId: String?,
    val nestedModIds: Set<String>,
)

internal object CompanionJarInspector {

    const val MAX_JAR_BYTES = 134_217_728L
    const val MAX_FABRIC_MOD_JSON_BYTES = 262_144
    const val MAX_NESTED_JAR_BYTES = 33_554_432
    const val MAX_TOTAL_NESTED_BYTES = 67_108_864L
    const val MAX_ZIP_ENTRIES = 16_384
    const val MAX_NESTED_JARS = 64
    const val MAX_NESTED_DEPTH = 3

    private const val FABRIC_MOD_JSON = "fabric.mod.json"
    private const val NESTED_JARS_PREFIX = "META-INF/jars/"

    fun inspectJar(jarPath: Path): InspectedJarMods {
        validateOuterPath(jarPath)
        val budget = InspectionBudget()
        val nestedIds = LinkedHashSet<String>()

        ZipFile(jarPath.toFile(), StandardCharsets.UTF_8).use { zipFile ->
            if (zipFile.size() > MAX_ZIP_ENTRIES) {
                throw IOException("JAR contains too many ZIP entries (${zipFile.size()} > $MAX_ZIP_ENTRIES)")
            }
            val collected = collectOuterEntries(zipFile)
            val rootMeta = collected.rootModJsonEntry?.let { entry ->
                val jsonBytes = zipFile.getInputStream(entry).use {
                    JarZipSupport.readBounded(it, MAX_FABRIC_MOD_JSON_BYTES, "fabric.mod.json")
                }
                JarZipSupport.parseFabricModJson(jsonBytes)
            }

            val nestedEntries = resolveNestedJarEntries(collected, rootMeta, zipFile)
            for (entry in nestedEntries) {
                budget.consumeNestedJarSlot()
                val remainingTotal = (MAX_TOTAL_NESTED_BYTES - budget.totalNestedBytes).coerceAtLeast(0L)
                val maxEntryBytes = minOf(MAX_NESTED_JAR_BYTES.toLong(), remainingTotal).toInt()
                val nestedBytes = zipFile.getInputStream(entry).use {
                    JarZipSupport.readBounded(it, maxEntryBytes, entry.name)
                }
                budget.addNestedBytes(nestedBytes.size)
                inspectNestedJarBytes(nestedBytes, depth = 1, budget = budget, outNestedIds = nestedIds)
            }

            return InspectedJarMods(
                rootModId = rootMeta?.modId,
                nestedModIds = nestedIds,
            )
        }
    }

    private fun resolveNestedJarEntries(
        collected: OuterJarEntries,
        rootMeta: ParsedFabricModJson?,
        zipFile: ZipFile,
    ): Set<ZipEntry> {
        val nestedNames = LinkedHashSet<String>(collected.nestedJarNames)
        rootMeta?.declaredJars?.forEach { declared ->
            val clean = JarZipSupport.normalizeEntryName(declared)
            if (JarZipSupport.isSafeJarPath(clean)) {
                nestedNames.add(clean)
            }
        }

        val resolved = LinkedHashSet<ZipEntry>()
        for (entryName in nestedNames) {
            val mapped = collected.safeJarEntries[entryName]
            if (mapped != null) {
                resolved.addAll(mapped)
            } else {
                zipFile.getEntry(entryName)?.takeIf { !it.isDirectory }?.let(resolved::add)
            }
        }
        return resolved
    }

    private fun validateOuterPath(jarPath: Path) {
        val validRegular = !Files.isSymbolicLink(jarPath) &&
            Files.isRegularFile(jarPath, LinkOption.NOFOLLOW_LINKS)
        if (!validRegular) {
            throw IOException("Refused invalid or symlinked JAR path: $jarPath")
        }
        val size = Files.size(jarPath)
        if (size !in 1L..MAX_JAR_BYTES) {
            throw IOException("JAR size out of bounds ($size bytes)")
        }
    }

    private fun collectOuterEntries(zipFile: ZipFile): OuterJarEntries {
        var rootModJson: ZipEntry? = null
        val nestedNames = LinkedHashSet<String>()
        val safeJarEntries = LinkedHashMap<String, MutableList<ZipEntry>>()
        val entries = zipFile.entries()
        var count = 0

        while (entries.hasMoreElements()) {
            count++
            if (count > MAX_ZIP_ENTRIES) {
                throw IOException("JAR exceeded maximum entry limit ($MAX_ZIP_ENTRIES)")
            }
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val normalized = JarZipSupport.normalizeEntryName(entry.name)
            if (normalized == FABRIC_MOD_JSON) {
                if (rootModJson != null) {
                    throw IOException("Duplicate fabric.mod.json entries in JAR")
                }
                rootModJson = entry
            } else if (JarZipSupport.isSafeJarPath(normalized)) {
                safeJarEntries.getOrPut(normalized) { ArrayList(1) }.add(entry)
                if (JarZipSupport.isNestedJarPath(normalized)) {
                    nestedNames.add(normalized)
                }
            }
        }
        return OuterJarEntries(rootModJson, nestedNames, safeJarEntries)
    }

    private fun inspectNestedJarBytes(
        bytes: ByteArray,
        depth: Int,
        budget: InspectionBudget,
        outNestedIds: MutableSet<String>,
    ) {
        if (!JarZipSupport.hasZipMagic(bytes)) {
            throw IOException("Nested JAR is not a valid ZIP archive")
        }
        val childNestedJars = ArrayList<ByteArray>()
        var modJsonMeta: ParsedFabricModJson? = null
        val entryCount = readNestedZipEntries(bytes, depth, budget, childNestedJars) { meta ->
            modJsonMeta = meta
        }
        if (entryCount == 0) {
            throw IOException("Nested JAR archive contained zero ZIP entries")
        }
        modJsonMeta?.modId?.let(outNestedIds::add)
        for (childBytes in childNestedJars) {
            inspectNestedJarBytes(childBytes, depth + 1, budget, outNestedIds)
        }
    }

    private fun readNestedZipEntries(
        bytes: ByteArray,
        depth: Int,
        budget: InspectionBudget,
        childNestedJars: MutableList<ByteArray>,
        onModJson: (ParsedFabricModJson) -> Unit,
    ): Int {
        var entryCount = 0
        var seenModJson = false
        ZipInputStream(ByteArrayInputStream(bytes), StandardCharsets.UTF_8).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw IOException("Nested JAR exceeded maximum entry limit ($MAX_ZIP_ENTRIES)")
                }
                if (!entry.isDirectory) {
                    val foundModJson = processNestedZipEntry(
                        zis = zis,
                        entry = entry,
                        depth = depth,
                        budget = budget,
                        childNestedJars = childNestedJars,
                        seenModJson = seenModJson,
                        onModJson = onModJson,
                    )
                    if (foundModJson) {
                        seenModJson = true
                    }
                }
                zis.closeEntry()
            }
        }
        return entryCount
    }

    @Suppress("LongParameterList")
    private fun processNestedZipEntry(
        zis: ZipInputStream,
        entry: ZipEntry,
        depth: Int,
        budget: InspectionBudget,
        childNestedJars: MutableList<ByteArray>,
        seenModJson: Boolean,
        onModJson: (ParsedFabricModJson) -> Unit,
    ): Boolean {
        val normalized = JarZipSupport.normalizeEntryName(entry.name)
        if (normalized == FABRIC_MOD_JSON) {
            if (seenModJson) {
                throw IOException("Duplicate fabric.mod.json entries in JAR")
            }
            val jsonBytes = JarZipSupport.readBounded(zis, MAX_FABRIC_MOD_JSON_BYTES, normalized)
            onModJson(JarZipSupport.parseFabricModJson(jsonBytes))
            return true
        }
        if (depth < MAX_NESTED_DEPTH && JarZipSupport.isNestedJarPath(normalized)) {
            budget.consumeNestedJarSlot()
            val remaining = (MAX_TOTAL_NESTED_BYTES - budget.totalNestedBytes).coerceAtLeast(0L)
            val maxBytes = minOf(MAX_NESTED_JAR_BYTES.toLong(), remaining).toInt()
            val nestedBytes = JarZipSupport.readBounded(zis, maxBytes, normalized)
            budget.addNestedBytes(nestedBytes.size)
            childNestedJars.add(nestedBytes)
        }
        return false
    }

    private class OuterJarEntries(
        val rootModJsonEntry: ZipEntry?,
        val nestedJarNames: Set<String>,
        val safeJarEntries: Map<String, List<ZipEntry>>,
    )

    private class InspectionBudget {
        var nestedJarCount: Int = 0
            private set
        var totalNestedBytes: Long = 0L
            private set

        fun consumeNestedJarSlot() {
            nestedJarCount++
            if (nestedJarCount > MAX_NESTED_JARS) {
                throw IOException("JAR exceeded maximum nested JAR count ($MAX_NESTED_JARS)")
            }
        }

        fun addNestedBytes(count: Int) {
            totalNestedBytes += count.toLong()
            if (totalNestedBytes > MAX_TOTAL_NESTED_BYTES) {
                throw IOException("Nested JAR inspection exceeded $MAX_TOTAL_NESTED_BYTES bytes")
            }
        }
    }

    private class ParsedFabricModJson(
        val modId: String?,
        val declaredJars: List<String>,
    )

    private object JarZipSupport {

        private const val STREAM_BUFFER_SIZE = 16_384
        private const val ZIP_MAGIC_0: Byte = 0x50
        private const val ZIP_MAGIC_1: Byte = 0x4B

        fun hasZipMagic(bytes: ByteArray): Boolean =
            bytes.size >= 4 && bytes[0] == ZIP_MAGIC_0 && bytes[1] == ZIP_MAGIC_1

        fun normalizeEntryName(rawName: String): String {
            var current = rawName.replace('\\', '/')
            while (current.startsWith('/') || current.startsWith("./")) {
                current = if (current.startsWith('/')) current.removePrefix("/") else current.removePrefix("./")
            }
            return current
        }

        fun isSafeArchiveEntryName(normalized: String): Boolean =
            normalized.isNotEmpty() && !normalized.split('/').any { it == ".." || it == "." }

        fun isSafeJarPath(normalized: String): Boolean =
            isSafeArchiveEntryName(normalized) && normalized.lowercase(Locale.ROOT).endsWith(".jar")

        fun isNestedJarPath(normalized: String): Boolean =
            isSafeJarPath(normalized) && normalized.startsWith(NESTED_JARS_PREFIX)

        fun readBounded(stream: InputStream, maxBytes: Int, label: String): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IOException("ZIP entry '$label' exceeded maximum inspection size ($maxBytes bytes)")
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        fun parseFabricModJson(bytes: ByteArray): ParsedFabricModJson {
            val jsonText = decodeUtf8Strict(bytes)
                ?: throw IOException("fabric.mod.json is not valid UTF-8")
            val obj = runCatching { JsonParser.parseString(jsonText) }
                .getOrNull()
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?: throw IOException("fabric.mod.json is not a valid JSON object")

            val modId = (obj.get("id") as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.asString
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            val declaredJars = ArrayList<String>()
            val jarsArray = obj.get("jars")?.takeIf { it.isJsonArray }?.asJsonArray
            if (jarsArray != null) {
                for (elem in jarsArray) {
                    val fileStr = (elem.takeIf { it.isJsonObject }?.asJsonObject?.get("file") as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.asString
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    if (fileStr != null) {
                        declaredJars.add(fileStr)
                    }
                }
            }
            return ParsedFabricModJson(modId = modId, declaredJars = declaredJars)
        }

        private fun decodeUtf8Strict(bytes: ByteArray): String? = runCatching {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()
    }
}
