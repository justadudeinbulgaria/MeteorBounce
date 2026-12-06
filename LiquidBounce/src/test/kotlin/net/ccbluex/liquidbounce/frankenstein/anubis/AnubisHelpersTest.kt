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

import io.netty.buffer.Unpooled
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.IdMapper
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.Weapon
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.PalettedContainer
import net.minecraft.world.level.chunk.Strategy
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnubisHelpersTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }

        private val registryAccess by lazy { VanillaRegistries.createLookup() }
    }

    @BeforeTest
    fun setUp() {
        AnubisMeleeHelpers.clearShieldCooldowns()
    }

    private fun createSection(): LevelChunkSection {
        val biomeRegistry = registryAccess.lookupOrThrow(Registries.BIOME)
        val biomeMapper = IdMapper<Holder<Biome>>()
        val plains = biomeRegistry.getOrThrow(Biomes.PLAINS)
        val netherWastes = biomeRegistry.getOrThrow(Biomes.NETHER_WASTES)
        biomeMapper.add(plains)
        biomeMapper.add(netherWastes)

        val states = PalettedContainer(
            Blocks.AIR.defaultBlockState(),
            Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
        )
        val biomes = PalettedContainer<Holder<Biome>>(
            netherWastes,
            Strategy.createForBiomes(biomeMapper),
        )
        return LevelChunkSection(states, biomes)
    }

    private fun fillNetherrack(section: LevelChunkSection) {
        val netherrack = Blocks.NETHERRACK.defaultBlockState()
        for (y in 0 until 16) {
            for (z in 0 until 16) {
                for (x in 0 until 16) {
                    section.setBlockState(x, y, z, netherrack)
                }
            }
        }
    }

    private fun buildChunkPacketData(sectionPayload: ByteArray): ClientboundLevelChunkPacketData {
        val raw = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
        return try {
            raw.writeVarInt(0)
            raw.writeVarInt(sectionPayload.size)
            raw.writeBytes(sectionPayload)
            raw.writeVarInt(0)
            ClientboundLevelChunkPacketData(raw, 0, 0)
        } finally {
            raw.release()
        }
    }

    @Test
    fun `hidden debris scanner round-trips real MC 26_2 LevelChunkSection wire format`() {
        val debris = Blocks.ANCIENT_DEBRIS.defaultBlockState()
        val netherrack = Blocks.NETHERRACK.defaultBlockState()
        val debrisId = Block.getId(debris)

        val pureSection = createSection().apply { fillNetherrack(this) }
        val hiddenSection = createSection().apply {
            fillNetherrack(this)
            setBlockState(3, 4, 5, debris)
            setBlockState(3, 4, 5, netherrack)
            setBlockState(0, 0, 0, Blocks.LAVA.defaultBlockState())
        }
        val visibleSection = createSection().apply {
            fillNetherrack(this)
            setBlockState(8, 2, 11, debris)
        }

        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            pureSection.write(buf)
            hiddenSection.write(buf)
            visibleSection.write(buf)

            val sliceAll = FriendlyByteBuf(buf.retainedSlice())
            try {
                assertEquals(
                    listOf(
                        HiddenDebrisScanner.SectionHit(1, HiddenDebrisScanner.MatchKind.HIDDEN),
                        HiddenDebrisScanner.SectionHit(2, HiddenDebrisScanner.MatchKind.VISIBLE),
                    ),
                    HiddenDebrisScanner.scanSections(sliceAll, sectionCount = 3, minSectionY = 0, targetStateId = debrisId, includeVisible = true),
                )
            } finally {
                sliceAll.release()
            }

            val sliceHidden = FriendlyByteBuf(buf.retainedSlice())
            try {
                assertEquals(
                    listOf(HiddenDebrisScanner.SectionHit(1, HiddenDebrisScanner.MatchKind.HIDDEN)),
                    HiddenDebrisScanner.scanSections(sliceHidden, sectionCount = 3, minSectionY = 0, targetStateId = debrisId, includeVisible = false),
                )
            } finally {
                sliceHidden.release()
            }
        } finally {
            buf.release()
        }
    }

    @Test
    fun `hidden debris scanner findSections parses ClientboundLevelChunkPacketData and handles corrupt bytes safely`() {
        val debris = Blocks.ANCIENT_DEBRIS.defaultBlockState()
        val netherrack = Blocks.NETHERRACK.defaultBlockState()
        val debrisId = Block.getId(debris)
        val hiddenSection = createSection().apply {
            fillNetherrack(this)
            setBlockState(1, 1, 1, debris)
            setBlockState(1, 1, 1, netherrack)
        }

        val sectionBuf = FriendlyByteBuf(Unpooled.buffer())
        val payload = try {
            hiddenSection.write(sectionBuf)
            ByteArray(sectionBuf.readableBytes()).also { sectionBuf.readBytes(it) }
        } finally {
            sectionBuf.release()
        }

        assertEquals(
            listOf(HiddenDebrisScanner.SectionHit(0, HiddenDebrisScanner.MatchKind.HIDDEN)),
            HiddenDebrisScanner.findSections(buildChunkPacketData(payload), sectionCount = 1, minSectionY = 0, targetStateId = debrisId),
        )
        assertEquals(
            emptyList(),
            HiddenDebrisScanner.findSections(buildChunkPacketData(payload.copyOf(payload.size / 2)), sectionCount = 1, minSectionY = 0, targetStateId = debrisId),
        )

        val corruptBuf = FriendlyByteBuf(Unpooled.wrappedBuffer(byteArrayOf(0, 1, 0, 0, 4, 99, 1, 2, 3)))
        try {
            assertEquals(emptyList(), HiddenDebrisScanner.scanSections(corruptBuf, sectionCount = 1, minSectionY = 0, targetStateId = debrisId))
            assertEquals(1, corruptBuf.refCnt())
        } finally {
            corruptBuf.release()
        }
        assertEquals(0, corruptBuf.refCnt())
    }

    @Test
    fun `slot return swaps back after holdTicks and aborts on manual third slot`() {
        val sr = AnubisSlotReturn(holdTicks = 2)
        assertTrue(sr.take(currentSlot = 0, targetSlot = 4))
        assertTrue(sr.isHolding)
        assertNull(sr.tick(currentSlot = 4, swapBack = true))
        assertEquals(0, sr.tick(currentSlot = 4, swapBack = true))
        assertFalse(sr.isHolding)

        assertTrue(sr.take(currentSlot = 1, targetSlot = 5))
        assertNull(sr.tick(currentSlot = 7, swapBack = true))
        assertFalse(sr.isHolding)
        assertNull(sr.tick(currentSlot = 5, swapBack = true))

        assertTrue(sr.take(currentSlot = 2, targetSlot = 6))
        assertEquals(2, sr.drop(currentSlot = 6, swapBack = true))
        assertFalse(sr.isHolding)
    }

    @Test
    fun `melee scoreMace matches Damage, WindBurst, and BreachSwap picks`() {
        val densityDmg = AnubisMeleeHelpers.scoreMace(
            densityLevel = 5, windBurstLevel = 0, breachLevel = 0, sharpnessLevel = 0, smiteLevel = 0, pickWindBurst = false, smash = true,
        )
        val windDmg = AnubisMeleeHelpers.scoreMace(
            densityLevel = 0, windBurstLevel = 3, breachLevel = 0, sharpnessLevel = 0, smiteLevel = 0, pickWindBurst = false, smash = true,
        )
        assertTrue(densityDmg > windDmg)

        val densityForWind = AnubisMeleeHelpers.scoreMace(
            densityLevel = 5, windBurstLevel = 0, breachLevel = 0, sharpnessLevel = 0, smiteLevel = 0, pickWindBurst = true, smash = true,
        )
        val windForWind = AnubisMeleeHelpers.scoreMace(
            densityLevel = 0, windBurstLevel = 1, breachLevel = 0, sharpnessLevel = 0, smiteLevel = 0, pickWindBurst = true, smash = true,
        )
        assertTrue(windForWind > densityForWind)

        val breachNonSmash = AnubisMeleeHelpers.scoreMace(
            densityLevel = 0, windBurstLevel = 0, breachLevel = 4, sharpnessLevel = 5, smiteLevel = 0, pickWindBurst = false, smash = false,
        )
        val densityNonSmash = AnubisMeleeHelpers.scoreMace(
            densityLevel = 5, windBurstLevel = 3, breachLevel = 0, sharpnessLevel = 5, smiteLevel = 0, pickWindBurst = false, smash = false,
        )
        assertTrue(breachNonSmash > densityNonSmash)
    }

    @Test
    fun `melee shield helpers detect axes and track shield cooldown`() {
        val axeStack = ItemStack(Holder.direct(Items.NETHERITE_AXE))
        val weaponDisableStack = ItemStack(
            Holder.direct(
                Items.STICK,
                DataComponentMap.builder().set(DataComponents.WEAPON, Weapon(1, 5.0f)).build(),
            ),
        )
        val swordStack = ItemStack(Holder.direct(Items.NETHERITE_SWORD))

        assertTrue(AnubisMeleeHelpers.disablesShield(axeStack))
        assertTrue(AnubisMeleeHelpers.disablesShield(weaponDisableStack))
        assertFalse(AnubisMeleeHelpers.disablesShield(swordStack))
        assertFalse(AnubisMeleeHelpers.disablesShield(ItemStack.EMPTY))

        assertFalse(AnubisMeleeHelpers.isShieldBroken(entityId = 42, nowMs = 1_000L))
        AnubisMeleeHelpers.noteShieldBroken(entityId = 42, nowMs = 1_000L)
        assertTrue(AnubisMeleeHelpers.isShieldBroken(entityId = 42, nowMs = 4_000L))
        assertFalse(AnubisMeleeHelpers.isShieldBroken(entityId = 42, nowMs = 6_500L))
    }

    @Test
    fun `glyph shapes are all non-empty, quad-aligned, and finite`() {
        val allShapes = listOf(
            "ANKH" to AnubisGlyphShapes.ANKH,
            "SCARAB" to AnubisGlyphShapes.SCARAB,
            "SPARK" to AnubisGlyphShapes.SPARK,
            "GRAIN" to AnubisGlyphShapes.GRAIN,
            "DIAMOND" to AnubisGlyphShapes.DIAMOND,
            "DISK" to AnubisGlyphShapes.DISK,
            "OCTAGON" to AnubisGlyphShapes.OCTAGON,
            "HALO" to AnubisGlyphShapes.HALO,
            "EYE" to AnubisGlyphShapes.EYE,
            "EYE_PUPIL" to AnubisGlyphShapes.EYE_PUPIL,
            "EYE_COMPLETE" to AnubisGlyphShapes.EYE_COMPLETE,
            "DJED" to AnubisGlyphShapes.DJED,
            "FEATHER" to AnubisGlyphShapes.FEATHER,
            "WAS" to AnubisGlyphShapes.WAS,
            "DOLLAR" to AnubisGlyphShapes.DOLLAR,
            "EURO" to AnubisGlyphShapes.EURO,
            "BITCOIN" to AnubisGlyphShapes.BITCOIN,
        )
        for ((name, coords) in allShapes) {
            assertTrue(coords.isNotEmpty(), "$name must not be empty")
            assertEquals(0, coords.size % 8, "$name length must be divisible by 8")
            assertTrue(coords.all { it.isFinite() }, "$name must contain only finite floats")
        }
    }

    @Test
    fun `anti vanish probe ids stay strictly within 30000 to 39999 across 15000 allocations`() {
        val analyzer = AntiVanishAnalyzer()
        val seen = HashSet<Int>()
        repeat(15_000) {
            val id = analyzer.allocateProbeId()
            assertTrue(id in 30_000..39_999, "Probe ID $id escaped 30000..39999")
            seen.add(id)
        }
        assertEquals(10_000, seen.size)
        assertFalse(analyzer.isOwnProbeId(13_370))
    }

    @Test
    fun `anti vanish leave chat suppresses tab remove and self action suppresses orphan alerts`() {
        val analyzer = AntiVanishAnalyzer(sensorRange = 64.0)
        val leavingId = UUID.randomUUID()
        val vanishedId = UUID.randomUUID()

        analyzer.onTabPlayerSeen(leavingId, "NormalUser", 1_000L)
        analyzer.onLeaveChat("NormalUser", 1_050L)
        analyzer.onTabRemove(leavingId, 1_100L)
        assertEquals(emptyList(), analyzer.pollAlerts(1_150L))

        analyzer.onTabPlayerSeen(vanishedId, "SneakyMod", 1_000L)
        analyzer.onTabRemove(vanishedId, 2_000L)
        val vanishAlerts = analyzer.pollAlerts(2_050L)
        assertEquals(1, vanishAlerts.size)
        assertEquals("SneakyMod", vanishAlerts.first().name)
        assertNotNull(analyzer.activeSummary(2_050L))

        val pos = BlockPos(10, 64, 10)
        analyzer.recordSelfAction(nowMs = 5_000L, blockPos = pos)
        analyzer.onOrphanSignal(AntiVanishAnalyzer.SignalKind.SOUND, "block.chest.open", dist = 4.0, nowMs = 5_400L, blockPos = pos)
        assertEquals(emptyList(), analyzer.pollAlerts(5_450L))

        analyzer.onOrphanSignal(AntiVanishAnalyzer.SignalKind.SOUND, "block.chest.open", dist = 12.0, nowMs = 12_000L, blockPos = pos)
        assertEquals(1, analyzer.pollAlerts(12_050L).size)
    }

    @Test
    fun `anti vanish command suggestions flag hidden players and enforce 6 per 4s rate cap`() {
        val analyzer = AntiVanishAnalyzer()
        analyzer.onCommandSuggestions(names = listOf("VisibleOne", "HiddenStaff"), visibleTabNames = setOf("VisibleOne"), nowMs = 1_000L)
        val first = analyzer.pollAlerts(1_010L)
        assertEquals(1, first.size)
        assertEquals("HiddenStaff", first.first().name)

        analyzer.reset()
        for (i in 1..10) {
            analyzer.onTabUnlisted(UUID.randomUUID(), "Watcher$i", 10_000L + i)
        }
        assertEquals(6, analyzer.pollAlerts(10_050L).size)

        analyzer.onTabUnlisted(UUID.randomUUID(), "WatcherLater", 15_000L)
        assertEquals(1, analyzer.pollAlerts(15_010L).size)
    }

    @Test
    fun `anti vanish leave chat clears queued vanish alerts and critical watcher before pollAlerts`() {
        val analyzer = AntiVanishAnalyzer()
        val unlistedId = UUID.randomUUID()

        analyzer.onTabUnlisted(unlistedId, "LeavingStaff", 1_000L)
        analyzer.onLeaveChat("LeavingStaff", 1_010L)
        assertEquals(emptyList(), analyzer.pollAlerts(1_020L))
        assertNull(analyzer.activeSummary(1_020L))

        analyzer.onCommandSuggestions(names = listOf("ProbeLeaving"), visibleTabNames = emptySet(), nowMs = 2_000L)
        analyzer.onLeaveChat("ProbeLeaving", 2_010L)
        assertEquals(emptyList(), analyzer.pollAlerts(2_020L))
        assertNull(analyzer.activeSummary(2_020L))
    }

    @Test
    fun `prime chunk light analyzer detects below Y0 deltas, flags redstone with cooldown, and evicts LRU`() {
        val analyzer = PrimeChunkLightAnalyzer(maxTrackedChunks = 2)
        val c1 = ChunkPos.pack(4, -3)
        val c2 = ChunkPos.pack(1, 0)
        val c3 = ChunkPos.pack(2, 0)
        val base = ByteArray(2048)
        val lit = ByteArray(2048).apply { this[17] = (14 shl 4).toByte() }

        analyzer.baselineSection(c1, sectionY = -2, nibbles = base)
        val anomaly = analyzer.onLightUpdate(c1, sectionY = -2, nibbles = lit, nowMs = 1_000L)
        assertNotNull(anomaly)
        assertEquals(14, anomaly.newLight)
        assertTrue(c1 in analyzer.flaggedChunks())

        analyzer.baselineSection(c1, sectionY = 0, nibbles = base)
        assertNull(analyzer.onLightUpdate(c1, sectionY = 0, nibbles = lit, nowMs = 1_100L))

        assertFalse(analyzer.onRedstoneUpdate(c2, posY = 0, isRedstoneBlock = true, nowMs = 1_000L))
        assertTrue(analyzer.onRedstoneUpdate(c2, posY = -10, isRedstoneBlock = true, nowMs = 1_000L))
        assertFalse(analyzer.onRedstoneUpdate(c2, posY = -10, isRedstoneBlock = true, nowMs = 5_000L))
        assertTrue(analyzer.onRedstoneUpdate(c2, posY = -10, isRedstoneBlock = true, nowMs = 20_000L))

        analyzer.reset()
        analyzer.baselineSection(c1, sectionY = -1, nibbles = base)
        analyzer.baselineSection(c2, sectionY = -1, nibbles = base)
        analyzer.onLightUpdate(c1, sectionY = -1, nibbles = base, nowMs = 21_000L)
        analyzer.baselineSection(c3, sectionY = -1, nibbles = base)
        assertTrue(analyzer.hasTrackedChunk(c1))
        assertFalse(analyzer.hasTrackedChunk(c2))
        assertTrue(analyzer.hasTrackedChunk(c3))
    }

    @Test
    fun `auto inv totem closes self-opened inventory after CloseDelay`() {
        val machine = AutoInvTotemMachine()
        val config = AutoInvTotemMachine.Config(
            mode = AutoInvTotemMachine.Mode.INVENTORY,
            reactionDelay = 0,
            swapDelay = 1,
            closeDelay = 2,
        )

        val step1 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = false, storedTotemSlot = 15, screenOpen = false),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.OpenInventory, step1)
        assertTrue(machine.isBusy)
        assertTrue(machine.openedByUs)

        val step2 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = false, storedTotemSlot = 15, screenOpen = true, isPlayerInventoryScreen = true),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.SwapSlotTo(slot = 15, targetButton = 40), step2)

        val step3 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = true, storedTotemSlot = -1, screenOpen = true, isPlayerInventoryScreen = true),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.None, step3)

        val step4 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = true, storedTotemSlot = -1, screenOpen = true, isPlayerInventoryScreen = true),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.CloseInventory, step4)
        assertFalse(machine.isBusy)
    }

    @Test
    fun `auto inv totem never closes manually opened inventory`() {
        val machine = AutoInvTotemMachine()
        val config = AutoInvTotemMachine.Config(
            mode = AutoInvTotemMachine.Mode.INVENTORY,
            reactionDelay = 0,
            swapDelay = 0,
            closeDelay = 0,
        )

        val m1 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = false, storedTotemSlot = 18, screenOpen = true, isPlayerInventoryScreen = true),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.SwapSlotTo(slot = 18, targetButton = 40), m1)
        assertFalse(machine.openedByUs)

        val m2 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = true, storedTotemSlot = -1, screenOpen = true, isPlayerInventoryScreen = true),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.None, m2)
        assertFalse(machine.isBusy)
    }

    @Test
    fun `auto inv totem hotbar swap selects slot swaps offhand and returns after SwitchBackDelay`() {
        val machine = AutoInvTotemMachine()
        val config = AutoInvTotemMachine.Config(
            mode = AutoInvTotemMachine.Mode.HOTBAR_SWAP,
            reactionDelay = 0,
            swapDelay = 1,
            switchBackDelay = 2,
        )

        val a1 = machine.tick(AutoInvTotemMachine.TickContext(offhandHasTotem = false, selectedHotbarSlot = 0, hotbarTotemSlot = 7), config)
        assertEquals(AutoInvTotemMachine.Action.SelectHotbar(7), a1)
        assertTrue(machine.isBusy)
        assertTrue(machine.wantsHotbar)

        val a2 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = false, mainHandHasTotem = true, selectedHotbarSlot = 7, hotbarTotemSlot = 7),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.SwapMainWithOffhand, a2)

        val a3 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = true, mainHandHasTotem = false, selectedHotbarSlot = 7, hotbarTotemSlot = -1),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.None, a3)
        assertTrue(machine.wantsHotbar)

        val a4 = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = true, mainHandHasTotem = false, selectedHotbarSlot = 7, hotbarTotemSlot = -1),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.SelectHotbar(0), a4)
        assertFalse(machine.wantsHotbar)
    }

    @Test
    fun `double hand tracker activates on low HP or lethal crystal damage and returns after 10 safe ticks`() {
        val tracker = DoubleHandTracker()
        val swapToTotem = tracker.tick(
            enabled = true, effectiveHealth = 6.0f, maxCrystalDamage = 0.0f, selectedSlot = 0,
            mainHandHasTotem = false, offhandHasTotem = true, hotbarTotemSlot = 4,
        )
        assertEquals(4, swapToTotem)
        assertTrue(tracker.isHolding)

        repeat(9) {
            assertNull(
                tracker.tick(
                    enabled = true, effectiveHealth = 20.0f, maxCrystalDamage = 0.0f, selectedSlot = 4,
                    mainHandHasTotem = true, offhandHasTotem = true, hotbarTotemSlot = 4,
                ),
            )
            assertTrue(tracker.isHolding)
        }

        val restore = tracker.tick(
            enabled = true, effectiveHealth = 20.0f, maxCrystalDamage = 0.0f, selectedSlot = 4,
            mainHandHasTotem = true, offhandHasTotem = true, hotbarTotemSlot = 4,
        )
        assertEquals(0, restore)
        assertFalse(tracker.isHolding)

        val crystalSwap = tracker.tick(
            enabled = true, effectiveHealth = 20.0f, maxCrystalDamage = 20.0f, selectedSlot = 1,
            mainHandHasTotem = false, offhandHasTotem = true, hotbarTotemSlot = 8,
        )
        assertEquals(8, crystalSwap)
        assertTrue(tracker.isHolding)
    }

    @Test
    fun `crystal optimizer tracker confirms removals and marks timed out or alive crystals stubborn`() {
        val tracker = CrystalOptimizerTracker(restoreGhostTicks = 8)
        assertTrue(tracker.canOptimize(101))
        tracker.recordOptimisticRemove(entityId = 101, currentTick = 10)
        assertFalse(tracker.canOptimize(101))
        tracker.onServerConfirmRemove(101)
        assertTrue(tracker.canOptimize(101))
        assertFalse(tracker.isStubborn(101))

        tracker.recordOptimisticRemove(entityId = 202, currentTick = 20)
        assertEquals(emptyList(), tracker.tick(currentTick = 27))
        assertEquals(listOf(202), tracker.tick(currentTick = 28))
        assertTrue(tracker.isStubborn(202))
        assertFalse(tracker.canOptimize(202))

        tracker.recordOptimisticRemove(entityId = 303, currentTick = 30)
        tracker.onServerEntityStillAlive(303)
        assertTrue(tracker.isStubborn(303))
        assertFalse(tracker.canOptimize(303))
    }

    @Test
    fun `coord formatter formats all 3 formats with and without dimension label`() {
        assertEquals("120 64 -45", CoordFormatter.format(120, 64, -45, CoordFormatter.Format.XYZ, dimensionLabel = null))
        assertEquals("120, 64, -45", CoordFormatter.format(120, 64, -45, CoordFormatter.Format.COMMA_XYZ, dimensionLabel = null))
        assertEquals("/tp 120 64 -45", CoordFormatter.format(120, 64, -45, CoordFormatter.Format.TP_COMMAND, dimensionLabel = null))

        assertEquals("120 64 -45 [Nether]", CoordFormatter.format(120, 64, -45, CoordFormatter.Format.XYZ, dimensionLabel = "Nether"))
        assertEquals("120, 64, -45 [Nether]", CoordFormatter.format(120, 64, -45, CoordFormatter.Format.COMMA_XYZ, dimensionLabel = "Nether"))
        assertEquals("/tp 120 64 -45 [Nether]", CoordFormatter.format(120, 64, -45, CoordFormatter.Format.TP_COMMAND, dimensionLabel = "Nether"))

        AnubisCombatTarget.clear()
        assertNull(AnubisCombatTarget.resolveTarget(memoryMs = 4_000L, crosshairPick = true, playersOnly = false))
    }
}
