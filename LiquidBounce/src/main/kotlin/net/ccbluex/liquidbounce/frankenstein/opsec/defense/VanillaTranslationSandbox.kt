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

package net.ccbluex.liquidbounce.frankenstein.opsec.defense

import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.minecraft.client.Minecraft
import net.minecraft.locale.Language
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.util.FormattedCharSequence
import net.minecraft.util.StringDecomposer
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.Optional
import java.util.jar.JarFile

/**
 * Isolated locale-aware vanilla translation & keybind sandbox defending against MC-265322
 * client-side mod-detection oracles without tripping vanilla anti-blocker traps.
 *
 * Resolves exclusively from Minecraft's [net.minecraft.server.packs.VanillaPackResources]
 * (matching the user's active vanilla language with `en_us` fallback), active server-pushed
 * resource packs (`PackSource.SERVER`), and stock vanilla `key.*` keybinds — never reading
 * mod JAR translation tables or mod keybind registrations.
 */
object VanillaTranslationSandbox {

    private val sandboxDepth = ThreadLocal.withInitial { 0 }
    private val cacheLock = Any()

    @Volatile
    private var cachedKey: LocaleCacheKey? = null

    @Volatile
    private var cachedMergedTranslations: Map<String, String> = emptyMap()

    private val vanillaJarEnUs: Map<String, String> by lazy { VanillaLocaleLoader.loadVanillaJarEnUs() }

    private val vanillaKeybindDefaults: Map<String, String> = mapOf(
        "key.forward" to "W",
        "key.left" to "A",
        "key.back" to "S",
        "key.right" to "D",
        "key.jump" to "Space",
        "key.sneak" to "Left Shift",
        "key.sprint" to "Left Control",
        "key.attack" to "Left Button",
        "key.use" to "Right Button",
        "key.pickItem" to "Middle Button",
        "key.inventory" to "E",
        "key.swapOffhand" to "F",
        "key.drop" to "Q",
        "key.hotbar.1" to "1",
        "key.hotbar.2" to "2",
        "key.hotbar.3" to "3",
        "key.hotbar.4" to "4",
        "key.hotbar.5" to "5",
        "key.hotbar.6" to "6",
        "key.hotbar.7" to "7",
        "key.hotbar.8" to "8",
        "key.hotbar.9" to "9",
        "key.saveToolbarActivator" to "C",
        "key.loadToolbarActivator" to "X",
        "key.chat" to "T",
        "key.command" to "/",
        "key.playerlist" to "Tab",
        "key.socialInteractions" to "P",
        "key.friends" to "Not Bound",
        "key.advancements" to "L",
        "key.quickActions" to "G",
        "key.screenshot" to "F2",
        "key.togglePerspective" to "F5",
        "key.smoothCamera" to "Not Bound",
        "key.fullscreen" to "F11",
        "key.toggleGui" to "F1",
        "key.spectatorOutlines" to "Not Bound",
        "key.spectatorHotbar" to "Middle Button",
        "key.toggleSpectatorShaderEffects" to "Not Bound",
        "key.debug.modifier" to "F3",
        "key.debug.overlay" to "F3",
        "key.debug.crash" to "C",
        "key.debug.reloadChunk" to "A",
        "key.debug.showHitboxes" to "B",
        "key.debug.clearChat" to "D",
        "key.debug.showChunkBorders" to "G",
        "key.debug.showAdvancedTooltips" to "H",
        "key.debug.copyRecreateCommand" to "I",
        "key.debug.spectate" to "N",
        "key.debug.switchGameMode" to "F4",
        "key.debug.debugOptions" to "F6",
        "key.debug.focusPause" to "P",
        "key.debug.dumpDynamicTextures" to "S",
        "key.debug.reloadResourcePacks" to "T",
        "key.debug.profiling" to "L",
        "key.debug.copyLocation" to "C",
        "key.debug.dumpVersion" to "V",
        "key.debug.profilingChart" to "1",
        "key.debug.fpsCharts" to "2",
        "key.debug.networkCharts" to "3",
        "key.debug.lightmapTexture" to "Not Bound"
    )

    /**
     * [Language] instance substituted by `MixinTranslatableContents` whenever [isSandboxActive] is `true`.
     */
    val sandboxLanguage: Language = SandboxLanguage

    /**
     * Enters a re-entrant vanilla translation sandbox scope on the current thread.
     */
    fun enterSandbox() {
        sandboxDepth.set(sandboxDepth.get() + 1)
    }

    /**
     * Exits one re-entrant vanilla translation sandbox scope on the current thread.
     */
    fun exitSandbox() {
        val next = sandboxDepth.get() - 1
        if (next <= 0) {
            sandboxDepth.remove()
        } else {
            sandboxDepth.set(next)
        }
    }

    /**
     * Returns `true` when the current thread is inside an active sandbox scope and the
     * OpSec vanilla translation sandbox setting is enabled.
     */
    fun isSandboxActive(): Boolean {
        if (sandboxDepth.get() <= 0) return false
        val settings = OpSecPolicy.current()
        return settings.enabled && settings.vanillaTranslationSandbox
    }

    /**
     * Resolves [key] strictly against the active vanilla locale (plus `en_us` fallback) and
     * active server resource packs (`PackSource.SERVER`). Unknown/mod keys increment
     * [OpSecCounterKind.SANDBOXED_TRANSLATIONS] and return [fallback].
     */
    fun resolveTranslationOrNull(key: String, fallback: String?): String? {
        activeTranslations()[key]?.let { return it }
        OpSecCounters.increment(OpSecCounterKind.SANDBOXED_TRANSLATIONS)
        return fallback
    }

    /**
     * Returns `true` if [key] is a stock vanilla Minecraft keybind identifier.
     */
    fun isVanillaKeybind(key: String): Boolean = key in vanillaKeybindDefaults

    /**
     * Resolves a stock vanilla keybind identifier to its default display label, or returns
     * the raw [key] string and increments [OpSecCounterKind.SANDBOXED_TRANSLATIONS] for any
     * non-vanilla/mod keybind.
     */
    fun resolveVanillaKeybind(key: String): String {
        vanillaKeybindDefaults[key]?.let { return it }
        OpSecCounters.increment(OpSecCounterKind.SANDBOXED_TRANSLATIONS)
        return key
    }

    /**
     * Pure JSON parser converting a Minecraft language JSON document into a `Map<String, String>`.
     */
    fun parseVanillaLangJson(jsonText: String): Map<String, String> {
        if (jsonText.isBlank()) return emptyMap()
        return runCatching {
            val root = JsonParser.parseString(jsonText)
            if (!root.isJsonObject) return emptyMap()
            val map = LinkedHashMap<String, String>()
            for ((key, element) in root.asJsonObject.entrySet()) {
                if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                    map[key] = element.asString
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun activeTranslations(): Map<String, String> {
        val client = NullableBypass.mc() ?: return vanillaJarEnUs
        val langCode = VanillaLocaleLoader.normalizeLangCode(
            runCatching { client.languageManager.selected }.getOrNull()
        )
        val serverPacks = runCatching {
            client.resourceManager.listPacks()
                .filter { it.location().source() == PackSource.SERVER }
                .toList()
        }.getOrDefault(emptyList())
        val key = LocaleCacheKey(langCode, serverPacks.map { it.packId() })
        if (key == cachedKey) return cachedMergedTranslations

        return synchronized(cacheLock) {
            if (key == cachedKey) return@synchronized cachedMergedTranslations
            val loaded = VanillaLocaleLoader.loadForClient(client, langCode, serverPacks, vanillaJarEnUs)
            cachedKey = key
            cachedMergedTranslations = loaded
            loaded
        }
    }

    private data class LocaleCacheKey(
        val langCode: String,
        val serverPackIds: List<String>
    )

    private object SandboxLanguage : Language() {

        override fun getOrDefault(key: String, fallback: String): String =
            resolveTranslationOrNull(key, fallback) ?: fallback

        override fun has(key: String): Boolean = key in activeTranslations()

        override fun isDefaultRightToLeft(): Boolean = false

        override fun getVisualOrder(text: FormattedText): FormattedCharSequence = FormattedCharSequence { visitor ->
            text.visit({ style, string ->
                if (StringDecomposer.iterateFormatted(string, style, visitor)) {
                    Optional.empty()
                } else {
                    FormattedText.STOP_ITERATION
                }
            }, Style.EMPTY).isPresent
        }

    }

}

private object VanillaLocaleLoader {

    private const val DEFAULT_LANG = "en_us"
    private const val VANILLA_NAMESPACE = "minecraft"
    private const val VANILLA_LANG_ENTRY = "assets/minecraft/lang/en_us.json"
    private val validLangCodePattern = Regex("^[a-z0-9_.-]+$")

    fun normalizeLangCode(raw: String?): String {
        val candidate = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (candidate.isNotEmpty() && validLangCodePattern.matches(candidate)) {
            candidate
        } else {
            DEFAULT_LANG
        }
    }

    /**
     * Reads `assets/minecraft/lang/en_us.json` strictly from the Minecraft client code source
     * (never via general classpath `getResourceAsStream`, which could resolve a mod JAR).
     */
    fun loadVanillaJarEnUs(): Map<String, String> = runCatching {
        val location = Minecraft::class.java.protectionDomain?.codeSource?.location ?: return@runCatching emptyMap()
        val file = File(location.toURI())
        when {
            file.isFile -> JarFile(file).use { jar ->
                val entry = jar.getJarEntry(VANILLA_LANG_ENTRY) ?: return@use emptyMap()
                jar.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).use {
                    VanillaTranslationSandbox.parseVanillaLangJson(it.readText())
                }
            }
            file.isDirectory -> {
                val langPath: Path = file.toPath().resolve(VANILLA_LANG_ENTRY)
                if (Files.isRegularFile(langPath)) {
                    VanillaTranslationSandbox.parseVanillaLangJson(Files.readString(langPath, StandardCharsets.UTF_8))
                } else {
                    emptyMap()
                }
            }
            else -> emptyMap()
        }
    }.getOrDefault(emptyMap())

    fun loadForClient(
        client: Minecraft,
        langCode: String,
        serverPacks: List<PackResources>,
        jarFallback: Map<String, String>
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        val vanillaPack = runCatching { client.vanillaPackResources }.getOrNull()
        if (vanillaPack != null) {
            readPackLocale(vanillaPack, VANILLA_NAMESPACE, DEFAULT_LANG, merged)
        }
        if (merged.isEmpty()) {
            merged.putAll(jarFallback)
        }
        if (vanillaPack != null && langCode != DEFAULT_LANG) {
            readPackLocale(vanillaPack, VANILLA_NAMESPACE, langCode, merged)
        }
        for (pack in serverPacks) {
            readServerPack(pack, langCode, merged)
        }
        return merged
    }

    private fun readServerPack(pack: PackResources, langCode: String, target: MutableMap<String, String>) {
        runCatching {
            val namespaces = pack.getNamespaces(PackType.CLIENT_RESOURCES)
            for (namespace in namespaces) {
                readPackLocale(pack, namespace, DEFAULT_LANG, target)
            }
            if (langCode != DEFAULT_LANG) {
                for (namespace in namespaces) {
                    readPackLocale(pack, namespace, langCode, target)
                }
            }
        }
    }

    private fun readPackLocale(
        pack: PackResources,
        namespace: String,
        langCode: String,
        target: MutableMap<String, String>
    ) {
        runCatching {
            val id = Identifier.fromNamespaceAndPath(namespace, "lang/$langCode.json")
            val supplier = pack.getResource(PackType.CLIENT_RESOURCES, id) ?: return
            supplier.get().bufferedReader(StandardCharsets.UTF_8).use { reader ->
                target.putAll(VanillaTranslationSandbox.parseVanillaLangJson(reader.readText()))
            }
        }
    }

}
