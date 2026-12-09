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

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolCompatSummary
import net.ccbluex.liquidbounce.frankenstein.protocol.ChatGuardDecision
import net.ccbluex.liquidbounce.frankenstein.protocol.ChatOverflowMode
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolCompatEvaluator
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolCompatFinding
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolCompatReport
import net.ccbluex.liquidbounce.utils.client.activeMaxChatLength
import net.ccbluex.liquidbounce.utils.client.activeProtocolSnapshot
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.client.usesViaFabricPlus
import net.ccbluex.liquidbounce.utils.client.vfp.VfpCompatibility
import net.ccbluex.liquidbounce.utils.client.warning
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import java.util.concurrent.atomic.AtomicLong

/**
 * Safe experimental cross-version compatibility utility using documented ViaFabricPlus APIs
 * (`itemExistsInConnection`, `enchantmentExists`, `effectExists`, `getStackCount`,
 * `getMaxChatLength`) to inspect downgraded items/enchants/effects and guard outgoing chat
 * and `/` commands pre-signing against older server length limits.
 */
object ModuleProtocolCompatGuard : ClientModule("ProtocolCompatGuard", ModuleCategories.MISC, state = false) {

    private const val SCAN_INTERVAL_TICKS = 10
    private const val HOTBAR_SLOTS = 9

    private val armorSlots = arrayOf(
        EquipmentSlot.HEAD,
        EquipmentSlot.CHEST,
        EquipmentSlot.LEGS,
        EquipmentSlot.FEET,
    )

    val chatLengthGuard by boolean("ChatLengthGuard", true)
    val chatOverflowMode by enumChoice("ChatOverflowMode", ChatOverflowMode.CLAMP)
    val guardServerCommands by boolean("GuardServerCommands", true)
    val inspectHotbarItems by boolean("InspectHotbarItems", true)
    val inspectEnchantments by boolean("InspectEnchantments", true)
    val inspectStatusEffects by boolean("InspectStatusEffects", true)
    val joinSummaryNotification by boolean("JoinSummaryNotification", true)

    @Volatile
    private var lastReport: ProtocolCompatReport = ProtocolCompatReport()

    private val clampedChatCounter = AtomicLong(0L)
    private val blockedCommandCounter = AtomicLong(0L)
    private var scanTickCounter = 0
    private var joinSummaryNotified = false

    override val tag: String?
        get() = lastReport.totalWarnings.takeIf { it > 0 }?.let { "$it warn" }

    fun currentReport(): ProtocolCompatReport = lastReport

    fun currentSummary(): ProtocolCompatSummary =
        if (enabled) lastReport.toSummary() else ProtocolCompatSummary()

    /**
     * Pre-signing outgoing chat hook invoked from `MixinClientPacketListener.sendChat`.
     * Returns the (possibly clamped) string to send, or `null` if blocked.
     */
    fun guardOutgoingChat(content: String): String? {
        if (!enabled || !chatLengthGuard) return content

        val snapshot = activeProtocolSnapshot()
        val prefix = runCatching { CommandManager.GlobalSettings.prefix }.getOrDefault(".")
        val decision = ProtocolCompatEvaluator.evaluateOutgoingChat(
            message = content,
            maxChatLength = snapshot.maxChatLength,
            guardEnabled = chatLengthGuard,
            overflowMode = chatOverflowMode,
            clientCommandPrefix = prefix,
        )

        return when (decision) {
            is ChatGuardDecision.Allow -> decision.message
            is ChatGuardDecision.Clamped -> {
                val count = clampedChatCounter.incrementAndGet()
                lastReport = lastReport.copy(
                    protocolName = snapshot.activeVersionName,
                    isTranslated = snapshot.isTranslated,
                    maxChatLength = snapshot.maxChatLength,
                    lastClampedChatCount = count,
                    capturedAtMs = System.currentTimeMillis(),
                )
                runCatching {
                    chat(
                        warning(
                            "ProtocolCompatGuard trimmed ${decision.trimmedChars} chars to fit " +
                                "${decision.maxLength}-char limit (${snapshot.activeVersionName})."
                        ),
                        this,
                    )
                }
                decision.clampedMessage
            }
            is ChatGuardDecision.WarnOnly -> {
                runCatching {
                    chat(
                        warning(
                            "ProtocolCompatGuard: chat message (${decision.originalLength} chars) exceeds " +
                                "${decision.maxLength}-char limit (${snapshot.activeVersionName})."
                        ),
                        this,
                    )
                }
                decision.message
            }
            is ChatGuardDecision.Blocked -> {
                runCatching { chat(markAsError(decision.reason), this) }
                null
            }
        }
    }

    /**
     * Pre-signing outgoing `/` server command hook invoked from `MixinClientPacketListener.sendCommand`.
     * Returns `true` to allow sending, or `false` to block oversized server commands cleanly.
     */
    fun guardOutgoingCommand(command: String): Boolean {
        if (!enabled || !chatLengthGuard || !guardServerCommands) return true

        val maxLen = activeMaxChatLength
        val prefix = runCatching { CommandManager.GlobalSettings.prefix }.getOrDefault(".")
        val decision = ProtocolCompatEvaluator.evaluateOutgoingCommand(
            rawCommand = command,
            maxChatLength = maxLen,
            guardEnabled = chatLengthGuard,
            guardServerCommands = guardServerCommands,
            clientCommandPrefix = prefix,
        )

        return when (decision) {
            is ChatGuardDecision.Blocked -> {
                val count = blockedCommandCounter.incrementAndGet()
                val snapshot = activeProtocolSnapshot()
                lastReport = lastReport.copy(
                    protocolName = snapshot.activeVersionName,
                    isTranslated = snapshot.isTranslated,
                    maxChatLength = maxLen,
                    lastBlockedCommandCount = count,
                    capturedAtMs = System.currentTimeMillis(),
                )
                runCatching { chat(markAsError(decision.reason), this) }
                false
            }
            else -> true
        }
    }

    override fun onDisabled() {
        resetSessionState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetSessionState()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        resetSessionState()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        scanTickCounter++
        if (scanTickCounter < SCAN_INTERVAL_TICKS) return@handler
        scanTickCounter = 0
        runInspectionScan()
    }

    @Suppress("LongMethod")
    private fun runInspectionScan() {
        val currentPlayer = mc.player ?: return
        val snapshot = activeProtocolSnapshot()
        if (!usesViaFabricPlus || !snapshot.isTranslated) {
            lastReport = ProtocolCompatReport(
                protocolName = snapshot.activeVersionName,
                isTranslated = false,
                maxChatLength = snapshot.maxChatLength,
                lastClampedChatCount = clampedChatCounter.get(),
                lastBlockedCommandCount = blockedCommandCounter.get(),
                capturedAtMs = System.currentTimeMillis(),
            )
            return
        }

        val itemFindings = mutableListOf<ProtocolCompatFinding>()
        val enchantFindings = mutableListOf<ProtocolCompatFinding>()
        val effectFindings = mutableListOf<ProtocolCompatFinding>()

        if (inspectHotbarItems || inspectEnchantments) {
            for (slot in 0 until HOTBAR_SLOTS) {
                inspectStack(
                    stack = currentPlayer.inventory.getItem(slot),
                    slotLabel = "hotbar:${slot + 1}",
                    itemFindings = itemFindings,
                    enchantFindings = enchantFindings,
                )
            }
            inspectStack(
                stack = currentPlayer.offhandItem,
                slotLabel = "offhand",
                itemFindings = itemFindings,
                enchantFindings = enchantFindings,
            )
            for (armorSlot in armorSlots) {
                inspectStack(
                    stack = currentPlayer.getItemBySlot(armorSlot),
                    slotLabel = "armor:${armorSlot.name.lowercase()}",
                    itemFindings = itemFindings,
                    enchantFindings = enchantFindings,
                )
            }
        }

        if (inspectStatusEffects) {
            inspectActiveEffects(currentPlayer.activeEffects, snapshot.activeVersionName, effectFindings)
        }

        val report = ProtocolCompatReport(
            protocolName = snapshot.activeVersionName,
            isTranslated = true,
            maxChatLength = snapshot.maxChatLength,
            unsupportedItems = itemFindings,
            unsupportedEnchants = enchantFindings,
            unsupportedEffects = effectFindings,
            lastClampedChatCount = clampedChatCounter.get(),
            lastBlockedCommandCount = blockedCommandCounter.get(),
            capturedAtMs = System.currentTimeMillis(),
        )
        lastReport = report

        if (joinSummaryNotification && !joinSummaryNotified) {
            ProtocolCompatEvaluator.buildJoinSummaryMessage(report)?.let { summaryMsg ->
                joinSummaryNotified = true
                runCatching {
                    notification("Protocol Compat", summaryMsg, NotificationEvent.Severity.INFO)
                }
            }
        }
    }

    private fun inspectActiveEffects(
        activeEffects: Collection<net.minecraft.world.effect.MobEffectInstance>,
        activeVersionName: String,
        effectFindings: MutableList<ProtocolCompatFinding>,
    ) {
        for (effectInstance in activeEffects) {
            val holder = effectInstance.effect
            if (!VfpCompatibility.INSTANCE.unsafeEffectExists(holder)) {
                val label = holder.unwrapKey()
                    .map { it.identifier().toString() }
                    .orElse(holder.value().displayName.string)
                effectFindings += ProtocolCompatFinding(
                    kind = "EFFECT",
                    slot = "active",
                    label = label,
                    detail = "Effect unavailable on $activeVersionName",
                )
            }
        }
    }

    private fun inspectStack(
        stack: ItemStack,
        slotLabel: String,
        itemFindings: MutableList<ProtocolCompatFinding>,
        enchantFindings: MutableList<ProtocolCompatFinding>,
    ) {
        if (stack.isEmpty) return

        if (inspectHotbarItems) {
            if (!VfpCompatibility.INSTANCE.unsafeItemExistsInConnection(stack)) {
                itemFindings += ProtocolCompatFinding(
                    kind = "ITEM",
                    slot = slotLabel,
                    label = stack.hoverName.string,
                    detail = "Item downgraded or unsupported on target protocol",
                )
            }
            val translatedCount = VfpCompatibility.INSTANCE.unsafeGetStackCount(stack)
            if (translatedCount < 0) {
                itemFindings += ProtocolCompatFinding(
                    kind = "STACK_COUNT",
                    slot = slotLabel,
                    label = stack.hoverName.string,
                    detail = "Negative legacy stack count ($translatedCount)",
                )
            }
        }

        if (inspectEnchantments) {
            for (holder in stack.enchantments.keySet()) {
                val key = holder.unwrapKey().orElse(null) ?: continue
                if (!VfpCompatibility.INSTANCE.unsafeEnchantmentExists(key)) {
                    enchantFindings += ProtocolCompatFinding(
                        kind = "ENCHANT",
                        slot = slotLabel,
                        label = key.identifier().toString(),
                        detail = "Enchantment on ${stack.hoverName.string} unsupported on target protocol",
                    )
                }
            }
        }
    }

    private fun resetSessionState() {
        scanTickCounter = 0
        joinSummaryNotified = false
        clampedChatCounter.set(0L)
        blockedCommandCounter.set(0L)
        lastReport = ProtocolCompatReport()
    }
}
