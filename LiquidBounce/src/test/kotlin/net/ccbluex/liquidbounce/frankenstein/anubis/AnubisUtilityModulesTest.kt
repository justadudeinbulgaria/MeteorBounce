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
package net.ccbluex.liquidbounce.frankenstein.anubis

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleAntiTrap
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleAntiVanish
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleCoordSnapper
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleNetheriteFinder
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModulePlayerDetection
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModulePrimeChunkFinder
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleSpawnerNametags
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.minecraft.core.Holder
import net.minecraft.core.IdMapper
import net.minecraft.core.registries.Registries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.world.level.Level
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainer
import net.minecraft.world.level.chunk.Strategy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnubisUtilityModulesTest {

    companion object {
        private const val FORBIDDEN_BLUE_RGB = 0x4677FF

        init {
            MinecraftBootstrap.ensureInitialized()
        }

        private val registryAccess by lazy { VanillaRegistries.createLookup() }
    }

    @Test
    fun `all seven anubis utility modules implement AnubisModule with expected categories and names`() {
        val miscModules: List<ClientModule> = listOf(
            ModuleAntiVanish,
            ModulePlayerDetection,
            ModuleCoordSnapper,
            ModuleAntiTrap,
        )
        val renderModules: List<ClientModule> = listOf(
            ModuleSpawnerNametags,
            ModuleNetheriteFinder,
            ModulePrimeChunkFinder,
        )

        miscModules.forEach { module ->
            assertTrue(module is AnubisModule, "${module.name} must implement AnubisModule")
            assertTrue(module.isAnubis, "${module.name} must report isAnubis == true")
            assertEquals(ModuleCategories.MISC, module.category)
        }
        renderModules.forEach { module ->
            assertTrue(module is AnubisModule, "${module.name} must implement AnubisModule")
            assertTrue(module.isAnubis, "${module.name} must report isAnubis == true")
            assertEquals(ModuleCategories.RENDER, module.category)
        }

        assertEquals("AntiVanish", ModuleAntiVanish.name)
        assertEquals("PlayerDetection", ModulePlayerDetection.name)
        assertEquals("SpawnerNametags", ModuleSpawnerNametags.name)
        assertEquals("NetheriteFinder", ModuleNetheriteFinder.name)
        assertEquals("PrimeChunkFinder", ModulePrimeChunkFinder.name)
        assertEquals("CoordSnapper", ModuleCoordSnapper.name)
        assertEquals("AntiTrap", ModuleAntiTrap.name)

        for (module in miscModules + renderModules) {
            for (value in module.settings.values) {
                val raw = value.get()
                if (raw is Color4b) {
                    assertNotEquals(
                        FORBIDDEN_BLUE_RGB,
                        raw.argb and 0xFFFFFF,
                        "${module.name}.${value.name} must never default to #4677ff",
                    )
                }
            }
        }
    }

    @Test
    fun `all seven anubis utility modules enforce privacy and safety defaults`() {
        // AntiVanish defaults
        assertEquals(true, ModuleAntiVanish.settings["CommandProbe"]?.get())
        assertEquals(15, ModuleAntiVanish.settings["ProbeIntervalSeconds"]?.get())
        assertEquals(true, ModuleAntiVanish.settings["ChatAlerts"]?.get())
        assertEquals(true, ModuleAntiVanish.settings["Notifications"]?.get())
        assertEquals(false, ModuleAntiVanish.settings["SoundAlert"]?.get())
        assertEquals(64, ModuleAntiVanish.settings["SensorRange"]?.get())

        // PlayerDetection privacy & safety defaults: NO webhook/panic-pay settings, Disconnect == false
        val playerDetectionKeys = ModulePlayerDetection.settings.keys.map { it.lowercase() }
        val forbiddenKeys = listOf(
            "webhook", "webhookurl", "selfping", "discordid",
            "panicpay", "enablepanicpay", "targetplayer", "amount",
        )
        for (forbidden in forbiddenKeys) {
            assertFalse(forbidden in playerDetectionKeys, "ModulePlayerDetection must not expose $forbidden")
        }
        assertEquals(128.0f, ModulePlayerDetection.settings["Range"]?.get())
        assertEquals("", ModulePlayerDetection.settings["Whitelist"]?.get())
        assertEquals(true, ModulePlayerDetection.settings["IgnoreFriends"]?.get())
        assertEquals("Both", (ModulePlayerDetection.settings["NotificationMode"]?.get() as? Tagged)?.tag)
        assertEquals(false, ModulePlayerDetection.settings["Disconnect"]?.get())
        assertEquals(false, ModulePlayerDetection.settings["ToggleOnDetect"]?.get())
        assertEquals("", ModulePlayerDetection.settings["ModulesToToggle"]?.get())
    }

    @Test
    fun `render and utility modules expose expected default settings`() {
        // SpawnerNametags defaults
        assertEquals(64.0f, ModuleSpawnerNametags.settings["Range"]?.get())
        assertEquals(true, ModuleSpawnerNametags.settings["ActivationRadius"]?.get())
        assertEquals(Color4b(0x10, 0xB9, 0x81, 0xFF), ModuleSpawnerNametags.settings["RingColor"]?.get())
        assertEquals(Color4b(0xF5, 0x9E, 0x0B, 0xFF), ModuleSpawnerNametags.settings["ActiveColor"]?.get())

        // NetheriteFinder defaults (#ff7a00 -> #a855f7, DetectVisible == true)
        assertEquals(Color4b(0xFF, 0x7A, 0x00, 0xFF), ModuleNetheriteFinder.settings["NearColor"]?.get())
        assertEquals(Color4b(0xA8, 0x55, 0xF7, 0xFF), ModuleNetheriteFinder.settings["FarColor"]?.get())
        assertEquals(192.0f, ModuleNetheriteFinder.settings["FadeDistance"]?.get())
        assertEquals(512.0f, ModuleNetheriteFinder.settings["Range"]?.get())
        assertEquals(true, ModuleNetheriteFinder.settings["Tracers"]?.get())
        assertEquals(3, ModuleNetheriteFinder.settings["TracerCount"]?.get())
        assertEquals(true, ModuleNetheriteFinder.settings["DetectVisible"]?.get())
        assertEquals(true, ModuleNetheriteFinder.settings["Notifications"]?.get())

        // PrimeChunkFinder defaults (DeepslateOnly == true)
        assertEquals(true, ModulePrimeChunkFinder.settings["DeepslateOnly"]?.get())
        assertEquals(Color4b(0x10, 0xB9, 0x81, 90), ModulePrimeChunkFinder.settings["ChunkColor"]?.get())
        assertEquals(true, ModulePrimeChunkFinder.settings["Tracers"]?.get())
        assertEquals(true, ModulePrimeChunkFinder.settings["Sound"]?.get())
        assertEquals(true, ModulePrimeChunkFinder.settings["Notifications"]?.get())

        // CoordSnapper defaults
        val snapBind = ModuleCoordSnapper.settings["SnapKey"]?.get() as? InputBind
        assertEquals(InputConstants.UNKNOWN, snapBind?.boundKey)
        assertEquals("LookedAt", (ModuleCoordSnapper.settings["Target"]?.get() as? Tagged)?.tag)
        assertEquals(256.0f, ModuleCoordSnapper.settings["Range"]?.get())
        assertEquals(false, ModuleCoordSnapper.settings["StopAtFluids"]?.get())
        assertEquals("XYZ", (ModuleCoordSnapper.settings["Format"]?.get() as? Tagged)?.tag)
        assertEquals(true, ModuleCoordSnapper.settings["IncludeDimension"]?.get())
        assertEquals(true, ModuleCoordSnapper.settings["ChatConfirmation"]?.get())

        // AntiTrap defaults
        assertEquals(true, ModuleAntiTrap.settings["RemoveExisting"]?.get())
        assertEquals(true, ModuleAntiTrap.settings["PreventSpawn"]?.get())
        assertEquals(true, ModuleAntiTrap.settings["ArmorStands"]?.get())
        assertEquals(true, ModuleAntiTrap.settings["ChestMinecarts"]?.get())
    }

    @Test
    fun `player detection parses csv lists and excludes self freecam whitelist and friends`() {
        assertEquals(listOf("Alice", "bob", "Charlie"), ModulePlayerDetection.parseCsvList("Alice, bob , ,Charlie"))
        assertEquals(emptyList(), ModulePlayerDetection.parseCsvList("  ,  , "))

        val whitelist = setOf("trustedone", "ally_two")
        assertFalse(
            ModulePlayerDetection.shouldDetectPlayer(
                candidateName = "SelfPlayer",
                isSelf = true,
                whitelist = whitelist,
                ignoreFriends = true,
                isFriend = false,
            ),
        )
        assertFalse(
            ModulePlayerDetection.shouldDetectPlayer(
                candidateName = "FreeCamera",
                isSelf = false,
                whitelist = emptySet(),
                ignoreFriends = false,
                isFriend = false,
            ),
        )
        assertFalse(
            ModulePlayerDetection.shouldDetectPlayer(
                candidateName = "TrustedOne",
                isSelf = false,
                whitelist = whitelist,
                ignoreFriends = false,
                isFriend = false,
            ),
        )
        assertFalse(
            ModulePlayerDetection.shouldDetectPlayer(
                candidateName = "BestMate",
                isSelf = false,
                whitelist = emptySet(),
                ignoreFriends = true,
                isFriend = true,
            ),
        )
        assertTrue(
            ModulePlayerDetection.shouldDetectPlayer(
                candidateName = "BestMate",
                isSelf = false,
                whitelist = emptySet(),
                ignoreFriends = false,
                isFriend = true,
            ),
        )
        assertTrue(
            ModulePlayerDetection.shouldDetectPlayer(
                candidateName = "Intruder99",
                isSelf = false,
                whitelist = whitelist,
                ignoreFriends = true,
                isFriend = false,
            ),
        )
    }

    @Test
    fun `player detection only reports newly entered players across enter partial leave and re-enter`() {
        val tracked = LinkedHashSet<String>()

        // Enter: {Alice, Bob} -> ["Alice", "Bob"]
        val onEnter = linkedSetOf("Alice", "Bob")
        assertEquals(listOf("Alice", "Bob"), ModulePlayerDetection.findNewlyDetectedPlayers(tracked, onEnter))
        tracked.clear()
        tracked.addAll(onEnter)

        // Stay in range: {Alice, Bob} -> empty
        assertEquals(emptyList(), ModulePlayerDetection.findNewlyDetectedPlayers(tracked, onEnter))

        // Partial leave: Alice leaves while Bob stays -> empty (must not re-trigger for Bob)
        val afterPartialLeave = linkedSetOf("Bob")
        assertEquals(emptyList(), ModulePlayerDetection.findNewlyDetectedPlayers(tracked, afterPartialLeave))
        tracked.clear()
        tracked.addAll(afterPartialLeave)

        // Re-enter: Alice returns while Bob is still present -> ["Alice"] only
        val onReenter = linkedSetOf("Bob", "Alice")
        assertEquals(listOf("Alice"), ModulePlayerDetection.findNewlyDetectedPlayers(tracked, onReenter))
        tracked.clear()
        tracked.addAll(onReenter)

        // All leave -> empty, then Bob enters -> ["Bob"]
        assertEquals(emptyList(), ModulePlayerDetection.findNewlyDetectedPlayers(tracked, emptySet()))
        tracked.clear()
        assertEquals(listOf("Bob"), ModulePlayerDetection.findNewlyDetectedPlayers(tracked, linkedSetOf("Bob")))
    }

    @Test
    fun `anti trap never removes player vehicle and honors entity type toggles`() {
        assertTrue(ModuleAntiTrap.isRemovableTrap(true, false, true, true, isPlayerVehicle = false))
        assertTrue(ModuleAntiTrap.isRemovableTrap(false, true, true, true, isPlayerVehicle = false))

        // Must NEVER remove the player's own vehicle
        assertFalse(ModuleAntiTrap.isRemovableTrap(false, true, true, true, isPlayerVehicle = true))
        assertFalse(ModuleAntiTrap.isRemovableTrap(true, false, true, true, isPlayerVehicle = true))

        // Disabled type toggles or non-trap entities
        assertFalse(ModuleAntiTrap.isRemovableTrap(true, false, false, true, isPlayerVehicle = false))
        assertFalse(ModuleAntiTrap.isRemovableTrap(false, true, true, false, isPlayerVehicle = false))
        assertFalse(ModuleAntiTrap.isRemovableTrap(false, false, true, true, isPlayerVehicle = false))
    }

    @Test
    fun `anti vanish probe ids and sound particle leave heuristics stay valid`() {
        val id = ModuleAntiVanish.allocateProbeTransactionId()
        assertTrue(id in 30_000..39_999)
        assertTrue(ModuleAntiVanish.isOwnProbeTransactionId(id))
        assertFalse(ModuleAntiVanish.isOwnProbeTransactionId(13_370))

        assertTrue(ModuleAntiVanish.isSuspiciousSoundPath("minecraft:block.chest.open"))
        assertTrue(ModuleAntiVanish.isSuspiciousSoundPath("minecraft:block.lever.click"))
        assertFalse(ModuleAntiVanish.isSuspiciousSoundPath("minecraft:entity.cow.ambient"))

        assertTrue(ModuleAntiVanish.isSuspiciousParticlePath("minecraft:crit"))
        assertTrue(ModuleAntiVanish.isSuspiciousParticlePath("minecraft:smoke"))
        assertFalse(ModuleAntiVanish.isSuspiciousParticlePath("minecraft:bubble"))

        assertEquals("Steve", ModuleAntiVanish.extractDepartedPlayerName("§eSteve left the game"))
        assertEquals("Alex", ModuleAntiVanish.extractDepartedPlayerName("Alex has quit"))
        assertNull(ModuleAntiVanish.extractDepartedPlayerName("<Steve> hello left the game"))
    }

    @Test
    fun `spawner nametags, netherite finder, prime chunk finder, and coord snapper helpers behave cleanly`() {
        assertEquals(
            "Skeleton · 12m (16m)",
            ModuleSpawnerNametags.formatLabel(
                mobName = "Skeleton",
                distanceMeters = 12,
                activationRange = 16,
                inside = true,
                showActivation = true,
            ),
        )
        assertEquals(
            "Spawner · 40m",
            ModuleSpawnerNametags.formatLabel(
                mobName = null,
                distanceMeters = 40,
                activationRange = 16,
                inside = false,
                showActivation = false,
            ),
        )
        assertTrue(ModuleSpawnerNametags.isInsideActivationRadius(distanceSq = 100.0, requiredPlayerRange = 16))
        assertTrue(ModuleSpawnerNametags.isInsideActivationRadius(distanceSq = 10_000.0, requiredPlayerRange = -1))
        assertFalse(ModuleSpawnerNametags.isInsideActivationRadius(distanceSq = 300.0, requiredPlayerRange = 16))
        assertEquals(48, ModuleSpawnerNametags.MAX_LABELS)
        assertEquals(64, ModuleSpawnerNametags.RING_SEGMENTS)

        assertEquals(512, ModuleNetheriteFinder.MAX_CANDIDATE_SECTIONS)
        assertTrue(ModuleNetheriteFinder.isNetherDimension(Level.NETHER))
        assertFalse(ModuleNetheriteFinder.isNetherDimension(Level.OVERWORLD))
        assertEquals(
            0.0,
            ModuleNetheriteFinder.distanceSqToBox(0.0, 0.0, 0.0, 16.0, 16.0, 16.0, 8.0, 8.0, 8.0),
        )
        assertEquals(
            25.0,
            ModuleNetheriteFinder.distanceSqToBox(0.0, 0.0, 0.0, 16.0, 16.0, 16.0, 21.0, 8.0, 8.0),
        )

        assertFalse(ModulePrimeChunkFinder.isAllowedStartY(deepslateOnly = true, playerY = 0.0))
        assertFalse(ModulePrimeChunkFinder.isAllowedStartY(deepslateOnly = true, playerY = 64.0))
        assertTrue(ModulePrimeChunkFinder.isAllowedStartY(deepslateOnly = true, playerY = -0.1))
        assertTrue(ModulePrimeChunkFinder.isAllowedStartY(deepslateOnly = false, playerY = 64.0))
        assertTrue(ModulePrimeChunkFinder.isRedstoneComponent(Blocks.REPEATER))
        assertTrue(ModulePrimeChunkFinder.isRedstoneComponent(Blocks.OBSERVER))
        assertTrue(ModulePrimeChunkFinder.isRedstoneComponent(Blocks.REDSTONE_LAMP))
        assertTrue(ModulePrimeChunkFinder.isRedstoneComponent(Blocks.SCULK_SENSOR))
        assertFalse(ModulePrimeChunkFinder.isRedstoneComponent(Blocks.DEEPSLATE))
        assertNull(ModuleAntiVanish.tag)

        assertEquals(CoordFormatter.Format.XYZ, ModuleCoordSnapper.toCoordFormat(ModuleCoordSnapper.FormatOption.XYZ))
        assertEquals(
            CoordFormatter.Format.COMMA_XYZ,
            ModuleCoordSnapper.toCoordFormat(ModuleCoordSnapper.FormatOption.COMMA_XYZ),
        )
        assertEquals(
            CoordFormatter.Format.TP_COMMAND,
            ModuleCoordSnapper.toCoordFormat(ModuleCoordSnapper.FormatOption.TP_COMMAND),
        )
    }

    @Test
    fun `anti vanish preserves chat alert history with non-removing metadata`() {
        assertEquals("MAntiVanish", ModuleAntiVanish.alertMessageMetadata.id)
        assertFalse(ModuleAntiVanish.alertMessageMetadata.remove)
    }

    @Test
    fun `netherite finder rejects anti-xray palette-leak sections lacking debris in storage`() {
        val biomeRegistry = registryAccess.lookupOrThrow(Registries.BIOME)
        val biomeMapper = IdMapper<Holder<Biome>>()
        val netherWastes = biomeRegistry.getOrThrow(Biomes.NETHER_WASTES)
        biomeMapper.add(netherWastes)

        fun newNetherSection(): LevelChunkSection {
            val states = PalettedContainer(
                Blocks.NETHERRACK.defaultBlockState(),
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
            )
            val biomes = PalettedContainer<Holder<Biome>>(
                netherWastes,
                Strategy.createForBiomes(biomeMapper),
            )
            return LevelChunkSection(states, biomes)
        }

        val pureSection = newNetherSection()
        assertFalse(ModuleNetheriteFinder.sectionHasAncientDebris(pureSection))

        val paletteLeakSection = newNetherSection().apply {
            setBlockState(2, 3, 4, Blocks.ANCIENT_DEBRIS.defaultBlockState())
            setBlockState(2, 3, 4, Blocks.NETHERRACK.defaultBlockState())
        }
        assertTrue(paletteLeakSection.maybeHas { it.block === Blocks.ANCIENT_DEBRIS })
        assertFalse(ModuleNetheriteFinder.sectionHasAncientDebris(paletteLeakSection))

        val visibleSection = newNetherSection().apply {
            setBlockState(7, 8, 9, Blocks.ANCIENT_DEBRIS.defaultBlockState())
        }
        assertTrue(ModuleNetheriteFinder.sectionHasAncientDebris(visibleSection))
    }

    @Test
    fun `prime chunk finder evaluates notifications and sound channels independently`() {
        data class Case(val notifications: Boolean, val sound: Boolean, val wantText: Int, val wantSound: Int)

        val cases = listOf(
            Case(notifications = false, sound = true, wantText = 0, wantSound = 1),
            Case(notifications = true, sound = false, wantText = 1, wantSound = 0),
            Case(notifications = true, sound = true, wantText = 1, wantSound = 1),
            Case(notifications = false, sound = false, wantText = 0, wantSound = 0),
        )

        for (case in cases) {
            var textCount = 0
            var soundCount = 0
            ModulePrimeChunkFinder.emitAlertWith(
                message = "Light anomaly at 0, -32, 0 (0->12)",
                notificationsEnabled = case.notifications,
                soundEnabled = case.sound,
                sendText = { textCount++ },
                playSound = { soundCount++ },
            )
            assertEquals(case.wantText, textCount, "Unexpected text count for $case")
            assertEquals(case.wantSound, soundCount, "Unexpected sound count for $case")
        }
    }
}
