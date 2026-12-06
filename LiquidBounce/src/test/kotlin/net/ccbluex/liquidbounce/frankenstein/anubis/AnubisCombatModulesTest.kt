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

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleAutoInvTotem
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleCrystalOptimizer
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleFriendGuard
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleHoverTotem
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleKeyThrow
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleMaceSwap
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleShieldBreaker
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleSpearSwap
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.enqueuePendingCrystalRemoval
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.data.registries.VanillaRegistries
import net.minecraft.world.entity.EquipmentSlotGroup
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemAttributeModifiers
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.item.enchantment.ItemEnchantments
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnubisCombatModulesTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }

        private val registryAccess by lazy { VanillaRegistries.createLookup() }
    }

    @Test
    fun `all four anubis combat and totem modules implement AnubisModule with expected metadata and settings`() {
        val modules: List<ClientModule> = listOf(
            ModuleShieldBreaker,
            ModuleCrystalOptimizer,
            ModuleHoverTotem,
            ModuleAutoInvTotem,
        )

        modules.forEach { module ->
            assertTrue(module is AnubisModule, "${module.name} must implement AnubisModule")
            assertTrue(module.isAnubis, "${module.name} must report isAnubis == true")
            assertEquals(ModuleCategories.COMBAT, module.category)
        }

        assertEquals("ShieldBreaker", ModuleShieldBreaker.name)
        assertEquals("CrystalOptimizer", ModuleCrystalOptimizer.name)
        assertEquals("HoverTotem", ModuleHoverTotem.name)
        assertEquals("AutoInvTotem", ModuleAutoInvTotem.name)

        // Initial runtime flags on AutoInvTotem
        assertFalse(ModuleAutoInvTotem.isBusy)
        assertFalse(ModuleAutoInvTotem.wantsHotbar)

        // ShieldBreaker settings
        assertEquals("Passive", (ModuleShieldBreaker.settings["Mode"]?.get() as? Tagged)?.tag)
        assertEquals(true, ModuleShieldBreaker.settings["SwitchBack"]?.get())
        assertEquals(3.2f, ModuleShieldBreaker.settings["AutoRange"]?.get())

        // CrystalOptimizer settings
        assertEquals(8, ModuleCrystalOptimizer.settings["RestoreGhostTicks"]?.get())

        // HoverTotem settings
        assertEquals(false, ModuleHoverTotem.settings["HotbarRefill"]?.get())
        assertEquals(1, ModuleHoverTotem.settings["HotbarSlot"]?.get())

        // AutoInvTotem settings
        assertEquals("Inventory", (ModuleAutoInvTotem.settings["Mode"]?.get() as? Tagged)?.tag)
        assertEquals(false, ModuleAutoInvTotem.settings["HotbarRefill"]?.get())
        assertEquals(1, ModuleAutoInvTotem.settings["HotbarSlot"]?.get())
        assertEquals(0, ModuleAutoInvTotem.settings["ReactionDelay"]?.get())
        assertEquals(1, ModuleAutoInvTotem.settings["SwapDelay"]?.get())
        assertEquals(0, ModuleAutoInvTotem.settings["CloseDelay"]?.get())
        assertEquals(2, ModuleAutoInvTotem.settings["SwitchBackDelay"]?.get())
        assertEquals(false, ModuleAutoInvTotem.settings["DoubleHand"]?.get())
    }

    @Test
    fun `hover totem chooseSwapButton selects offhand 40, hotbar slot, or -1`() {
        data class Case(
            val offhandHasTotem: Boolean,
            val hotbarRefill: Boolean,
            val hotbarSlotHasTotem: Boolean,
            val hotbarSlotIndex: Int,
            val want: Int,
        )

        val cases = listOf(
            Case(offhandHasTotem = false, hotbarRefill = false, hotbarSlotHasTotem = true, hotbarSlotIndex = 0, want = 40),
            Case(offhandHasTotem = false, hotbarRefill = true, hotbarSlotHasTotem = false, hotbarSlotIndex = 5, want = 40),
            Case(offhandHasTotem = true, hotbarRefill = true, hotbarSlotHasTotem = false, hotbarSlotIndex = 0, want = 0),
            Case(offhandHasTotem = true, hotbarRefill = true, hotbarSlotHasTotem = false, hotbarSlotIndex = 8, want = 8),
            Case(offhandHasTotem = true, hotbarRefill = false, hotbarSlotHasTotem = false, hotbarSlotIndex = 0, want = -1),
            Case(offhandHasTotem = true, hotbarRefill = true, hotbarSlotHasTotem = true, hotbarSlotIndex = 3, want = -1),
            Case(offhandHasTotem = true, hotbarRefill = true, hotbarSlotHasTotem = false, hotbarSlotIndex = -1, want = -1),
            Case(offhandHasTotem = true, hotbarRefill = true, hotbarSlotHasTotem = false, hotbarSlotIndex = 9, want = -1),
        )

        for (case in cases) {
            assertEquals(
                case.want,
                ModuleHoverTotem.chooseSwapButton(
                    offhandHasTotem = case.offhandHasTotem,
                    hotbarRefill = case.hotbarRefill,
                    hotbarSlotHasTotem = case.hotbarSlotHasTotem,
                    hotbarSlotIndex = case.hotbarSlotIndex,
                ),
            )
        }
    }

    @Test
    fun `hover totem self-swap guard blocks swapping offhand or target slot onto itself`() {
        assertTrue(ModuleHoverTotem.isSelfSwapSlot(isPlayerInventoryContainer = true, containerSlot = 40, swapButton = 40))
        assertTrue(ModuleHoverTotem.isSelfSwapSlot(isPlayerInventoryContainer = true, containerSlot = 40, swapButton = 2))
        assertTrue(ModuleHoverTotem.isSelfSwapSlot(isPlayerInventoryContainer = true, containerSlot = 2, swapButton = 2))
        assertFalse(ModuleHoverTotem.isSelfSwapSlot(isPlayerInventoryContainer = true, containerSlot = 15, swapButton = 40))
        assertFalse(ModuleHoverTotem.isSelfSwapSlot(isPlayerInventoryContainer = false, containerSlot = 40, swapButton = 40))
    }

    @Test
    fun `auto inv totem hotbar source prioritizes non-reserved non-selected slots`() {
        val slotsWithNonReserved = setOf(0, 2, 5)
        assertEquals(
            5,
            ModuleAutoInvTotem.selectHotbarTotemSlot(
                hasTotemAtSlot = { it in slotsWithNonReserved },
                selectedSlot = 0,
                reservedSlot = 2,
                doubleHandHolding = false,
            ),
        )

        val onlyReservedAndSelected = setOf(0, 2)
        assertEquals(
            2,
            ModuleAutoInvTotem.selectHotbarTotemSlot(
                hasTotemAtSlot = { it in onlyReservedAndSelected },
                selectedSlot = 0,
                reservedSlot = 2,
                doubleHandHolding = false,
            ),
        )

        val onlySelected = setOf(0)
        assertEquals(
            0,
            ModuleAutoInvTotem.selectHotbarTotemSlot(
                hasTotemAtSlot = { it in onlySelected },
                selectedSlot = 0,
                reservedSlot = -1,
                doubleHandHolding = false,
            ),
        )
        assertEquals(
            -1,
            ModuleAutoInvTotem.selectHotbarTotemSlot(
                hasTotemAtSlot = { it in onlySelected },
                selectedSlot = 0,
                reservedSlot = -1,
                doubleHandHolding = true,
            ),
        )
        assertEquals(
            -1,
            ModuleAutoInvTotem.selectHotbarTotemSlot(
                hasTotemAtSlot = { false },
                selectedSlot = 0,
                reservedSlot = -1,
                doubleHandHolding = false,
            ),
        )
    }

    @Test
    fun `auto inv totem click safety requires zero movement and zero sprint`() {
        assertTrue(
            ModuleAutoInvTotem.isClickSafeInput(
                wasSprinting = false,
                forward = false,
                backward = false,
                left = false,
                right = false,
                jump = false,
                shift = false,
            ),
        )

        val unsafeInputs = listOf(
            listOf(true, false, false, false, false, false, false),
            listOf(false, true, false, false, false, false, false),
            listOf(false, false, true, false, false, false, false),
            listOf(false, false, false, true, false, false, false),
            listOf(false, false, false, false, true, false, false),
            listOf(false, false, false, false, false, true, false),
            listOf(false, false, false, false, false, false, true),
        )
        for (flags in unsafeInputs) {
            assertFalse(
                ModuleAutoInvTotem.isClickSafeInput(
                    wasSprinting = flags[0],
                    forward = flags[1],
                    backward = flags[2],
                    left = flags[3],
                    right = flags[4],
                    jump = flags[5],
                    shift = flags[6],
                ),
            )
        }
    }

    @Test
    fun `shield breaker computeLeadTicks scales latency and clamps to 0 through 4`() {
        assertEquals(0, ModuleShieldBreaker.computeLeadTicks(-50))
        assertEquals(0, ModuleShieldBreaker.computeLeadTicks(0))
        assertEquals(1, ModuleShieldBreaker.computeLeadTicks(49))
        assertEquals(2, ModuleShieldBreaker.computeLeadTicks(100))
        assertEquals(4, ModuleShieldBreaker.computeLeadTicks(200))
        assertEquals(4, ModuleShieldBreaker.computeLeadTicks(650))
    }

    @Test
    fun `crystal optimizer detects unconditional damage enchantments`() {
        val enchantments = registryAccess.lookupOrThrow(Registries.ENCHANTMENT)
        val components = DataComponentMap.builder().set(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY).build()

        val plainSword = ItemStack(Holder.direct(Items.NETHERITE_SWORD))
        assertFalse(ModuleCrystalOptimizer.hasDamageEnchantment(plainSword))

        val sharpSword = ItemStack(Holder.direct(Items.NETHERITE_SWORD, components)).apply {
            enchant(enchantments.getOrThrow(Enchantments.SHARPNESS), 5)
            enchant(enchantments.getOrThrow(Enchantments.UNBREAKING), 3)
        }
        assertFalse(sharpSword.enchantments.isEmpty)
        assertTrue(ModuleCrystalOptimizer.hasDamageEnchantment(sharpSword))

        val smiteSword = ItemStack(Holder.direct(Items.NETHERITE_SWORD, components)).apply {
            enchant(enchantments.getOrThrow(Enchantments.SMITE), 5)
        }
        assertFalse(smiteSword.enchantments.isEmpty)
        assertFalse(ModuleCrystalOptimizer.hasDamageEnchantment(smiteSword))

        val smiteAndSharpSword = ItemStack(Holder.direct(Items.NETHERITE_SWORD, components)).apply {
            enchant(enchantments.getOrThrow(Enchantments.SMITE), 5)
            enchant(enchantments.getOrThrow(Enchantments.SHARPNESS), 5)
        }
        assertTrue(ModuleCrystalOptimizer.hasDamageEnchantment(smiteAndSharpSword))

        val baneAndSharpSword = ItemStack(Holder.direct(Items.NETHERITE_SWORD, components)).apply {
            enchant(enchantments.getOrThrow(Enchantments.BANE_OF_ARTHROPODS), 5)
            enchant(enchantments.getOrThrow(Enchantments.SHARPNESS), 1)
        }
        assertTrue(ModuleCrystalOptimizer.hasDamageEnchantment(baneAndSharpSword))

        val conditionalOnlySword = ItemStack(Holder.direct(Items.NETHERITE_SWORD, components)).apply {
            enchant(enchantments.getOrThrow(Enchantments.SMITE), 5)
            enchant(enchantments.getOrThrow(Enchantments.BANE_OF_ARTHROPODS), 5)
        }
        assertFalse(ModuleCrystalOptimizer.hasDamageEnchantment(conditionalOnlySword))
    }

    @Test
    fun `crystal optimizer queues same-tick multiple crystal removals and deduplicates identical ids`() {
        val queue = ArrayDeque<Int>()
        assertTrue(enqueuePendingCrystalRemoval(queue, 101) { it })
        assertTrue(enqueuePendingCrystalRemoval(queue, 102) { it })
        assertFalse(enqueuePendingCrystalRemoval(queue, 101) { it })
        assertEquals(listOf(101, 102), queue.toList())
    }

    @Test
    fun `auto inv totem closes self-opened inventory after machine tick clears openedByUs`() {
        val machine = AutoInvTotemMachine()
        val config = AutoInvTotemMachine.Config(
            mode = AutoInvTotemMachine.Mode.INVENTORY,
            reactionDelay = 0,
            swapDelay = 1,
            closeDelay = 0,
        )

        val openAction = machine.tick(
            AutoInvTotemMachine.TickContext(offhandHasTotem = false, storedTotemSlot = 15, screenOpen = false),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.OpenInventory, openAction)
        assertTrue(machine.openedByUs)

        val swapAction = machine.tick(
            AutoInvTotemMachine.TickContext(
                offhandHasTotem = false,
                storedTotemSlot = 15,
                screenOpen = true,
                isPlayerInventoryScreen = true,
            ),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.SwapSlotTo(slot = 15, targetButton = 40), swapAction)

        val openedByUsBeforeTick = machine.openedByUs
        assertTrue(openedByUsBeforeTick)
        val closeAction = machine.tick(
            AutoInvTotemMachine.TickContext(
                offhandHasTotem = true,
                storedTotemSlot = -1,
                screenOpen = true,
                isPlayerInventoryScreen = true,
            ),
            config,
        )
        assertEquals(AutoInvTotemMachine.Action.CloseInventory, closeAction)
        assertFalse(machine.openedByUs)

        assertTrue(ModuleAutoInvTotem.shouldCloseInventoryAfterAction(closeAction, openedByUsBeforeTick, true))
        assertFalse(ModuleAutoInvTotem.shouldCloseInventoryAfterAction(closeAction, false, true))
        assertFalse(ModuleAutoInvTotem.shouldCloseInventoryAfterAction(closeAction, true, false))
        assertFalse(
            ModuleAutoInvTotem.shouldCloseInventoryAfterAction(
                AutoInvTotemMachine.Action.None,
                openedByUsBeforeTick,
                isInventoryScreen = true,
            ),
        )
    }

    @Test
    fun `auto inv totem keeps isBusy false while double hand holds without active swap`() {
        val doubleHandHolding = true

        assertFalse(
            ModuleAutoInvTotem.computeBusyState(
                machineBusy = false,
                clickedThisTick = false,
                offhandNeedsTotem = false,
            ),
        )
        assertTrue(
            ModuleAutoInvTotem.computeWantsHotbarState(
                machineWantsHotbar = false,
                doubleHandHolding = doubleHandHolding,
            ),
        )
        assertTrue(
            ModuleAutoInvTotem.computeBusyState(
                machineBusy = true,
                clickedThisTick = false,
                offhandNeedsTotem = false,
            ),
        )
        assertTrue(
            ModuleAutoInvTotem.computeBusyState(
                machineBusy = false,
                clickedThisTick = true,
                offhandNeedsTotem = false,
            ),
        )
        assertTrue(
            ModuleAutoInvTotem.computeBusyState(
                machineBusy = false,
                clickedThisTick = false,
                offhandNeedsTotem = true,
            ),
        )
    }

    @Test
    fun `keyThrow friendGuard maceSwap and spearSwap implement AnubisModule with expected metadata and defaults`() {
        val modules: List<ClientModule> = listOf(
            ModuleKeyThrow,
            ModuleFriendGuard,
            ModuleMaceSwap,
            ModuleSpearSwap,
        )

        modules.forEach { module ->
            assertTrue(module is AnubisModule, "${module.name} must implement AnubisModule")
            assertTrue(module.isAnubis, "${module.name} must report isAnubis == true")
            assertEquals(ModuleCategories.COMBAT, module.category)
        }

        assertEquals("KeyThrow", ModuleKeyThrow.name)
        assertEquals("FriendGuard", ModuleFriendGuard.name)
        assertEquals("MaceSwap", ModuleMaceSwap.name)
        assertEquals(listOf("AnubisMace"), ModuleMaceSwap.aliases)
        assertEquals("SpearSwap", ModuleSpearSwap.name)
        assertEquals(listOf("SpearLunge"), ModuleSpearSwap.aliases)

        // KeyThrow defaults
        val pearlBind = ModuleKeyThrow.settings["PearlKey"]?.get() as? InputBind
        val windChargeBind = ModuleKeyThrow.settings["WindChargeKey"]?.get() as? InputBind
        assertTrue(pearlBind != null && pearlBind.isUnbound, "PearlKey must default to unbound")
        assertTrue(windChargeBind != null && windChargeBind.isUnbound, "WindChargeKey must default to unbound")
        assertEquals(true, ModuleKeyThrow.settings["WindChargeBoostJump"]?.get())
        assertEquals(true, ModuleKeyThrow.settings["SwapBack"]?.get())

        // FriendGuard defaults
        assertEquals(true, ModuleFriendGuard.settings["ChatHint"]?.get())

        // MaceSwap defaults
        assertEquals(true, ModuleMaceSwap.settings["AutoSwap"]?.get())
        assertEquals("Damage", (ModuleMaceSwap.settings["Pick"]?.get() as? Tagged)?.tag)
        assertEquals(false, ModuleMaceSwap.settings["BreachSwap"]?.get())
        assertEquals(true, ModuleMaceSwap.settings["SwapBack"]?.get())
        assertEquals(false, ModuleMaceSwap.settings["SmashAssist"]?.get())
        assertEquals("Delayed", (ModuleMaceSwap.settings["SmashTiming"]?.get() as? Tagged)?.tag)
        assertEquals(3.0f, ModuleMaceSwap.settings["MinFall"]?.get())
        assertEquals(false, ModuleMaceSwap.settings["Mobs"]?.get())

        // SpearSwap defaults
        val lungeBind = ModuleSpearSwap.settings["LungeKey"]?.get() as? InputBind
        assertTrue(lungeBind != null && lungeBind.isUnbound, "LungeKey must default to unbound")
        assertEquals(false, ModuleSpearSwap.settings["ReachPoke"]?.get())
        assertEquals(true, ModuleSpearSwap.settings["SwitchBack"]?.get())
    }

    @Test
    fun `friend guard blocks only other friend players and throttles hints by 1500ms`() {
        assertTrue(ModuleFriendGuard.shouldBlockAttack(isPlayer = true, isSelf = false, isFriend = true))
        assertFalse(ModuleFriendGuard.shouldBlockAttack(isPlayer = true, isSelf = true, isFriend = true))
        assertFalse(ModuleFriendGuard.shouldBlockAttack(isPlayer = true, isSelf = false, isFriend = false))
        assertFalse(ModuleFriendGuard.shouldBlockAttack(isPlayer = false, isSelf = false, isFriend = true))

        assertTrue(ModuleFriendGuard.isHintCooldownElapsed(lastHintAtMs = -1L, nowMs = 1_000L))
        assertFalse(ModuleFriendGuard.isHintCooldownElapsed(lastHintAtMs = 1_000L, nowMs = 2_499L))
        assertTrue(ModuleFriendGuard.isHintCooldownElapsed(lastHintAtMs = 1_000L, nowMs = 2_500L))

        ModuleFriendGuard.resetHintCooldown()
        assertTrue(ModuleFriendGuard.tryAcquireHintCooldown(nowMs = 1_000L, chatHintEnabled = true))
        assertFalse(ModuleFriendGuard.tryAcquireHintCooldown(nowMs = 2_499L, chatHintEnabled = true))
        assertTrue(ModuleFriendGuard.tryAcquireHintCooldown(nowMs = 2_500L, chatHintEnabled = true))
        assertFalse(ModuleFriendGuard.tryAcquireHintCooldown(nowMs = 5_000L, chatHintEnabled = false))
        assertTrue(ModuleFriendGuard.tryAcquireHintCooldown(nowMs = 5_001L, chatHintEnabled = true))
        ModuleFriendGuard.resetHintCooldown()
    }

    @Test
    fun `mace swap shouldTriggerSmash distinguishes Direct vs Delayed smash assist timing`() {
        data class Case(
            val fallDistance: Double,
            val minFall: Float,
            val inReach: Boolean,
            val timing: ModuleMaceSwap.SmashTiming,
            val verticalSpeed: Double,
            val canHoldNextTick: Boolean = false,
            val want: Boolean,
        )

        val cases = listOf(
            Case(4.0, 3.0f, inReach = false, ModuleMaceSwap.SmashTiming.DIRECT, verticalSpeed = -0.5, want = false),
            Case(4.0, 3.0f, inReach = true, ModuleMaceSwap.SmashTiming.DIRECT, verticalSpeed = 0.0, want = false),
            Case(2.9, 3.0f, inReach = true, ModuleMaceSwap.SmashTiming.DIRECT, verticalSpeed = -0.5, want = false),
            Case(1.5, 1.5f, inReach = true, ModuleMaceSwap.SmashTiming.DIRECT, verticalSpeed = -0.5, want = false),
            // Direct triggers immediately while falling in reach, even if a safe hold tick remains
            Case(
                fallDistance = 3.5,
                minFall = 3.0f,
                inReach = true,
                timing = ModuleMaceSwap.SmashTiming.DIRECT,
                verticalSpeed = -0.5,
                canHoldNextTick = true,
                want = true,
            ),
            // Delayed holds while a safe next tick remains, then triggers at closest point before landing
            Case(
                fallDistance = 3.5,
                minFall = 3.0f,
                inReach = true,
                timing = ModuleMaceSwap.SmashTiming.DELAYED,
                verticalSpeed = -0.5,
                canHoldNextTick = true,
                want = false,
            ),
            Case(
                fallDistance = 3.5,
                minFall = 3.0f,
                inReach = true,
                timing = ModuleMaceSwap.SmashTiming.DELAYED,
                verticalSpeed = -0.5,
                canHoldNextTick = false,
                want = true,
            ),
        )

        for (case in cases) {
            assertEquals(
                case.want,
                ModuleMaceSwap.shouldTriggerSmash(
                    fallDistance = case.fallDistance,
                    minFall = case.minFall,
                    inReach = case.inReach,
                    timing = case.timing,
                    verticalSpeed = case.verticalSpeed,
                    canHoldNextTick = case.canHoldNextTick,
                ),
            )
        }
    }

    @Test
    fun `keyThrow pitch and spearSwap reach-poke helpers enforce expected bounds`() {
        assertEquals(90.0f, ModuleKeyThrow.resolveThrowPitch(isWindCharge = true, windChargeBoostJump = true, currentPitch = 12.5f))
        assertEquals(12.5f, ModuleKeyThrow.resolveThrowPitch(isWindCharge = true, windChargeBoostJump = false, currentPitch = 12.5f))
        assertEquals(-20.0f, ModuleKeyThrow.resolveThrowPitch(isWindCharge = false, windChargeBoostJump = true, currentPitch = -20.0f))
        assertFalse(ModuleKeyThrow.canExecuteThrow(handsFree = true, totemWantsHotbar = true, canRotateForWindCharge = true))
        assertTrue(ModuleKeyThrow.canExecuteThrow(handsFree = true, totemWantsHotbar = false, canRotateForWindCharge = true))

        assertFalse(ModuleSpearSwap.isPastStandardReach(distance = 3.0, standardReach = 3.0))
        assertTrue(ModuleSpearSwap.isPastStandardReach(distance = 3.6, standardReach = 3.0))
        assertFalse(ModuleSpearSwap.isPastStandardReach(distance = 4.6, standardReach = 3.0))
    }

    @Test
    fun `spear swap evaluates attack charge against candidate spear speed not held weapon speed`() {
        // Tick 13 is ready for a sword (1.6 speed -> 12.5 ticks) but NOT for a 1.0-speed spear (20 ticks).
        assertFalse(
            ModuleSpearSwap.isSpearAttackReady(
                attackStrengthTicker = 13,
                spearAttackSpeed = 1.0,
                minAttackCharge = 1.0f,
            ),
        )
        assertTrue(
            ModuleSpearSwap.isSpearAttackReady(
                attackStrengthTicker = 20,
                spearAttackSpeed = 1.0,
                minAttackCharge = 1.0f,
            ),
        )
        // Tick 22 is NOT ready for a mace (0.6 speed -> 33.33 ticks) but IS ready for a 1.0-speed spear.
        assertTrue(
            ModuleSpearSwap.isSpearAttackReady(
                attackStrengthTicker = 22,
                spearAttackSpeed = 1.0,
                minAttackCharge = 1.0f,
            ),
        )
        assertFalse(
            ModuleSpearSwap.isSpearAttackReady(
                attackStrengthTicker = 25,
                spearAttackSpeed = 0.0,
                minAttackCharge = 1.0f,
            ),
        )
        assertTrue(
            ModuleSpearSwap.isSpearAttackReady(
                attackStrengthTicker = 0,
                spearAttackSpeed = 1.0,
                minAttackCharge = 0.0f,
            ),
        )

        // Verify against a spear ItemStack with Netherite Spear components (1/1.15 attack speed = 23t delay, min charge 1.0f).
        val spearComponents = DataComponentMap.builder()
            .set(DataComponents.MINIMUM_ATTACK_CHARGE, 1.0f)
            .set(
                DataComponents.ATTRIBUTE_MODIFIERS,
                ItemAttributeModifiers.builder()
                    .add(
                        Attributes.ATTACK_SPEED,
                        AttributeModifier(Item.BASE_ATTACK_SPEED_ID, 1.0 / 1.15 - 4.0, AttributeModifier.Operation.ADD_VALUE),
                        EquipmentSlotGroup.MAINHAND,
                    )
                    .build(),
            )
            .build()
        val netheriteSpear = ItemStack(Holder.direct(Items.NETHERITE_SPEAR, spearComponents))
        assertTrue(netheriteSpear.has(DataComponents.MINIMUM_ATTACK_CHARGE))
        assertFalse(ModuleSpearSwap.isSpearStackChargeReady(netheriteSpear, attackStrengthTicker = 22))
        assertTrue(ModuleSpearSwap.isSpearStackChargeReady(netheriteSpear, attackStrengthTicker = 23))
    }

    @Test
    fun `mace swap does not stall smash assist during server RTT after shield is broken`() {
        // Tick T: unbroken raised shield defers smash so axe break runs first
        assertTrue(ModuleMaceSwap.shouldDeferSmashForShield(isShieldBlocking = true, isShieldBroken = false))
        // Tick T+1 RTT: client still sees blocking=true while broken=true -> must NOT stall smash assist
        assertFalse(ModuleMaceSwap.shouldDeferSmashForShield(isShieldBlocking = true, isShieldBroken = true))
        assertFalse(ModuleMaceSwap.shouldDeferSmashForShield(isShieldBlocking = false, isShieldBroken = false))
        assertFalse(ModuleMaceSwap.shouldDeferSmashForShield(isShieldBlocking = false, isShieldBroken = true))

        // AutoSwap shield checks
        assertTrue(
            ModuleMaceSwap.shouldSkipAutoSwapForShield(
                isShieldBlocking = true,
                isShieldBroken = false,
                holdingShieldBreaker = false,
                fromSmashAssist = false,
            ),
        )
        // Same-tick manual ShieldBreaker axe swap must not be overwritten
        assertTrue(
            ModuleMaceSwap.shouldSkipAutoSwapForShield(
                isShieldBlocking = true,
                isShieldBroken = true,
                holdingShieldBreaker = true,
                fromSmashAssist = false,
            ),
        )
        // Tick T+1 SmashAssist smash when SwapBack=false left axe in hand MUST still swap to mace during RTT
        assertFalse(
            ModuleMaceSwap.shouldSkipAutoSwapForShield(
                isShieldBlocking = true,
                isShieldBroken = true,
                holdingShieldBreaker = true,
                fromSmashAssist = true,
            ),
        )
        // Tick T+1 manual hit after ShieldBreaker returned to sword during RTT allows mace swap
        assertFalse(
            ModuleMaceSwap.shouldSkipAutoSwapForShield(
                isShieldBlocking = true,
                isShieldBroken = true,
                holdingShieldBreaker = false,
                fromSmashAssist = false,
            ),
        )
        assertFalse(
            ModuleMaceSwap.shouldSkipAutoSwapForShield(
                isShieldBlocking = false,
                isShieldBroken = false,
                holdingShieldBreaker = false,
                fromSmashAssist = false,
            ),
        )
    }

    @Test
    fun `mace swap resets smash lock on ground or upward wind burst bounce`() {
        assertTrue(ModuleMaceSwap.shouldResetSmashLock(onGround = true, verticalVelocity = 0.0))
        assertTrue(ModuleMaceSwap.shouldResetSmashLock(onGround = true, verticalVelocity = -0.5))
        assertTrue(ModuleMaceSwap.shouldResetSmashLock(onGround = false, verticalVelocity = 0.65))
        assertFalse(ModuleMaceSwap.shouldResetSmashLock(onGround = false, verticalVelocity = 0.0))
        assertFalse(ModuleMaceSwap.shouldResetSmashLock(onGround = false, verticalVelocity = -0.5))
    }

    @Test
    fun `keyThrow blocks buffered throws whenever a GUI screen is open or player cannot act`() {
        assertTrue(
            ModuleKeyThrow.evaluateHandsFree(
                hasOpenScreen = false,
                freeCamRunning = false,
                isSpectator = false,
                isDeadOrDying = false,
                isUsingItem = false,
                isHandsBusy = false,
                isDestroying = false,
            ),
        )
        assertFalse(
            ModuleKeyThrow.evaluateHandsFree(
                hasOpenScreen = true,
                freeCamRunning = false,
                isSpectator = false,
                isDeadOrDying = false,
                isUsingItem = false,
                isHandsBusy = false,
                isDestroying = false,
            ),
        )
        assertFalse(
            ModuleKeyThrow.canExecuteThrow(
                handsFree = ModuleKeyThrow.evaluateHandsFree(
                    hasOpenScreen = true,
                    freeCamRunning = false,
                    isSpectator = false,
                    isDeadOrDying = false,
                    isUsingItem = false,
                    isHandsBusy = false,
                    isDestroying = false,
                ),
                totemWantsHotbar = false,
                canRotateForWindCharge = true,
            ),
        )
    }
}
