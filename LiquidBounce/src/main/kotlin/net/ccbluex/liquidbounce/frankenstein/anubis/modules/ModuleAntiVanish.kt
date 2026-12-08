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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AntiVanishAnalyzer
import net.ccbluex.liquidbounce.frankenstein.anubis.AntiVanishAnalyzer.SignalKind
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.network.protocol.game.ClientboundExplodePacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.util.Locale
import java.util.UUID

private const val MAX_SENSOR_RANGE = 128.0
private const val TICKS_PER_SECOND = 20
private const val TAB_REMOVE_GRACE_TICKS = 20
private const val TAB_SCAN_INTERVAL_TICKS = 10
private const val INVIS_SCAN_INTERVAL_TICKS = 5
private const val MAX_BATCH_TAB_CHANGE = 4
private const val VISIBLE_CAUSE_RANGE_SQ = 16.0
private const val EXPLOSION_TTL_MS = 3_000L
private const val MAX_EXPLOSIONS = 8
private const val CONTAINER_SELF_GRACE_MS = 2_500L

/**
 * Port of Anubis `AntiVanishModule` — detects vanished or hidden staff/players using TAB
 * transitions, command-suggestion probes (strictly `30000..39999`), invisible entity
 * metadata, and orphan sound/particle/block signals via [AntiVanishAnalyzer].
 */
@Suppress("detekt:TooManyFunctions")
object ModuleAntiVanish : ClientModule(
    name = "AntiVanish",
    category = ModuleCategories.MISC,
), AnubisModule {

    private data class PendingTabRemoval(val uuid: UUID, val dueTick: Int)
    private data class RecentExplosion(val center: Vec3, val radius: Double, val timeMs: Long)

    private val commandProbe by boolean("CommandProbe", true)
    private val probeIntervalSeconds by int("ProbeIntervalSeconds", 15, 5..60, "s")
    private val chatAlerts by boolean("ChatAlerts", true)
    private val notifications by boolean("Notifications", true)
    private val soundAlert by boolean("SoundAlert", false)
    private val sensorRange by int("SensorRange", 64, 16..128, "blocks")

    internal val alertMessageMetadata = MessageMetadata(id = "MAntiVanish", remove = false)

    private val analyzerLock = Any()
    private val analyzer = AntiVanishAnalyzer(MAX_SENSOR_RANGE)

    private val knownTabNames = HashMap<UUID, String>()
    private val pendingTabRemovals = ArrayDeque<PendingTabRemoval>()
    private val recentExplosions = ArrayDeque<RecentExplosion>()

    private var tickCounter = 0
    private var lastProbeTick = 0
    private var lastContainerActivityMs = 0L

    override val tag: String?
        get() = if (!enabled) null else synchronized(analyzerLock) { analyzer.activeSummary(System.currentTimeMillis()) }

    override fun onEnabled() {
        resetState()
        if (mc.connection != null && mc.player != null) {
            trackListedPlayers(System.currentTimeMillis())
        }
    }

    override fun onDisabled() {
        resetState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) { event ->
        if (event.isCancelled) return@handler

        when (event.origin) {
            TransferOrigin.OUTGOING -> handleOutboundPacket(event.packet)
            TransferOrigin.INCOMING -> handleInboundPacket(event)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentPlayer = mc.player
        val currentWorld = mc.level
        val connection = mc.connection
        if (currentPlayer == null || currentWorld == null || connection == null) {
            resetState()
            return@handler
        }

        val nowMs = System.currentTimeMillis()
        tickCounter++
        if (currentPlayer.containerMenu !== currentPlayer.inventoryMenu) {
            lastContainerActivityMs = nowMs
        }

        drainPendingTabRemovals(nowMs)

        if (commandProbe && !OpSecHardenedLock.isLocked &&
            tickCounter - lastProbeTick >= probeIntervalSeconds * TICKS_PER_SECOND
        ) {
            lastProbeTick = tickCounter
            val txId = synchronized(analyzerLock) { analyzer.allocateProbeId() }
            connection.send(ServerboundCommandSuggestionPacket(txId, "msg "))
        }

        if (tickCounter % TAB_SCAN_INTERVAL_TICKS == 0) {
            trackListedPlayers(nowMs)
        }

        if (tickCounter % INVIS_SCAN_INTERVAL_TICKS == 0) {
            scanInvisiblePlayers(nowMs)
        }

        val alerts = synchronized(analyzerLock) { analyzer.pollAlerts(nowMs) }
        for (alert in alerts) {
            emitAlert(alert)
        }
    }

    private fun handleOutboundPacket(packet: Any) {
        val nowMs = System.currentTimeMillis()
        when (packet) {
            is ServerboundUseItemOnPacket -> {
                val hit = packet.hitResult.blockPos
                val adjacent = hit.relative(packet.hitResult.direction)
                synchronized(analyzerLock) {
                    analyzer.recordSelfAction(nowMs, hit)
                    analyzer.recordSelfAction(nowMs, adjacent)
                }
            }
            is ServerboundPlayerActionPacket -> {
                synchronized(analyzerLock) {
                    analyzer.recordSelfAction(nowMs, packet.pos)
                }
            }
            is ServerboundUseItemPacket, is ServerboundAttackPacket, is ServerboundSwingPacket -> {
                synchronized(analyzerLock) {
                    analyzer.recordSelfAction(nowMs)
                }
            }
        }
    }

    private fun handleInboundPacket(event: PacketEvent) {
        when (val packet = event.packet) {
            is ClientboundCommandSuggestionsPacket -> handleCommandSuggestionPacket(event, packet)
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> executeIfRunning(::resetState)
            is ClientboundPlayerInfoRemovePacket -> handleTabRemovePacket(packet)
            is ClientboundPlayerInfoUpdatePacket -> executeIfRunning { handlePlayerInfoUpdate(packet) }
            is ClientboundSystemChatPacket -> handleSystemChatPacket(packet)
            is ClientboundSetEntityDataPacket -> executeIfRunning { inspectInvisibleEntity(packet.id) }
            is ClientboundSoundPacket -> handleSoundPacket(packet)
            is ClientboundSoundEntityPacket -> handleEntitySoundPacket(packet)
            is ClientboundLevelParticlesPacket -> handleParticlesPacket(packet)
            is ClientboundExplodePacket -> handleExplodePacket(packet)
            is ClientboundBlockUpdatePacket -> handleSingleBlockPacket(packet)
            is ClientboundSectionBlocksUpdatePacket -> handleSectionBlocksPacket(packet)
        }
    }

    private inline fun executeIfRunning(crossinline action: () -> Unit) {
        mc.execute {
            if (running) action()
        }
    }

    private fun handleCommandSuggestionPacket(event: PacketEvent, packet: ClientboundCommandSuggestionsPacket) {
        val ownProbe = synchronized(analyzerLock) { analyzer.isOwnProbeId(packet.id(), consume = true) }
        if (!ownProbe) return
        event.cancelEvent()
        val names = packet.suggestions().mapNotNull { entry -> entry.text().trim().takeIf(String::isNotEmpty) }
        executeIfRunning { handleCommandSuggestions(names) }
    }

    private fun handleTabRemovePacket(packet: ClientboundPlayerInfoRemovePacket) {
        if (packet.profileIds.size >= MAX_BATCH_TAB_CHANGE) return
        val ids = packet.profileIds.toList()
        executeIfRunning { queueTabRemovals(ids) }
    }

    private fun handleSystemChatPacket(packet: ClientboundSystemChatPacket) {
        val departed = extractDepartedFromComponent(packet.content()) ?: return
        executeIfRunning { handleLeaveDetected(departed) }
    }

    private fun handleSoundPacket(packet: ClientboundSoundPacket) {
        val soundId = packet.sound.unwrapKey().map { it.identifier().toString() }.orElse("")
        val pos = Vec3(packet.x, packet.y, packet.z)
        executeIfRunning { inspectPositionalSound(soundId, pos) }
    }

    private fun handleEntitySoundPacket(packet: ClientboundSoundEntityPacket) {
        val soundId = packet.sound.unwrapKey().map { it.identifier().toString() }.orElse("")
        val entityId = packet.id
        executeIfRunning { inspectEntitySound(soundId, entityId) }
    }

    private fun handleParticlesPacket(packet: ClientboundLevelParticlesPacket) {
        val particleId = BuiltInRegistries.PARTICLE_TYPE.getKey(packet.particle.type)?.toString().orEmpty()
        val pos = Vec3(packet.x, packet.y, packet.z)
        executeIfRunning { inspectParticle(particleId, pos) }
    }

    private fun handleExplodePacket(packet: ClientboundExplodePacket) {
        val center = packet.center()
        val radius = packet.radius().toDouble()
        executeIfRunning { rememberExplosion(center, radius) }
    }

    private fun handleSingleBlockPacket(packet: ClientboundBlockUpdatePacket) {
        val pos = packet.pos.immutable()
        val state = packet.blockState
        executeIfRunning { inspectBlockUpdate(pos, state) }
    }

    private fun handleSectionBlocksPacket(packet: ClientboundSectionBlocksUpdatePacket) {
        val updates = ArrayList<Pair<BlockPos, BlockState>>()
        packet.runUpdates { pos, state -> updates.add(pos.immutable() to state) }
        executeIfRunning {
            for ((pos, state) in updates) {
                inspectBlockUpdate(pos, state)
            }
        }
    }

    private fun handleCommandSuggestions(names: List<String>) {
        val currentPlayer = mc.player ?: return
        val connection = mc.connection ?: return
        val selfName = currentPlayer.gameProfile.name
        val visibleTabNames = connection.listedOnlinePlayers
            .mapNotNull { info ->
                info.profile.name.takeIf { it.isNotBlank() && info.profile.id != currentPlayer.uuid }
            }
            .toSet()

        val filtered = names.filterNot { it.equals(selfName, ignoreCase = true) }
        synchronized(analyzerLock) {
            analyzer.onCommandSuggestions(filtered, visibleTabNames, System.currentTimeMillis())
        }
    }

    private fun queueTabRemovals(ids: List<UUID>) {
        val selfUuid = mc.player?.uuid
        for (uuid in ids) {
            if (uuid == selfUuid) continue
            pendingTabRemovals.removeAll { it.uuid == uuid }
            pendingTabRemovals.addLast(PendingTabRemoval(uuid, tickCounter + TAB_REMOVE_GRACE_TICKS))
        }
    }

    private fun drainPendingTabRemovals(nowMs: Long) {
        val connection = mc.connection ?: return
        while (pendingTabRemovals.isNotEmpty() && pendingTabRemovals.first().dueTick <= tickCounter) {
            val pending = pendingTabRemovals.removeFirst()
            if (connection.getPlayerInfo(pending.uuid) == null) {
                synchronized(analyzerLock) {
                    analyzer.onTabRemove(pending.uuid, nowMs)
                }
            }
        }
    }

    private fun handlePlayerInfoUpdate(packet: ClientboundPlayerInfoUpdatePacket) {
        val selfUuid = mc.player?.uuid
        val actions = packet.actions()
        val nowMs = System.currentTimeMillis()
        val entries = packet.entries()

        if (ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER in actions) {
            recordAddedTabPlayers(entries, selfUuid, nowMs)
        }
        if (ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED in actions) {
            recordListingTransitions(entries, selfUuid, nowMs)
        }
    }

    private fun recordAddedTabPlayers(
        entries: List<ClientboundPlayerInfoUpdatePacket.Entry>,
        selfUuid: UUID?,
        nowMs: Long,
    ) {
        for (entry in entries) {
            if (entry.profileId == selfUuid) continue
            val name = entry.profile?.name.orEmpty()
            if (name.isBlank()) continue
            knownTabNames[entry.profileId] = name
            if (entry.listed) {
                synchronized(analyzerLock) { analyzer.onTabPlayerSeen(entry.profileId, name, nowMs) }
            }
        }
    }

    private fun recordListingTransitions(
        entries: List<ClientboundPlayerInfoUpdatePacket.Entry>,
        selfUuid: UUID?,
        nowMs: Long,
    ) {
        val unlistedEntries = entries.filter { !it.listed && it.profileId != selfUuid }
        if (unlistedEntries.size in 1 until MAX_BATCH_TAB_CHANGE) {
            for (entry in unlistedEntries) {
                val name = resolveEntryName(entry)
                synchronized(analyzerLock) { analyzer.onTabUnlisted(entry.profileId, name, nowMs) }
            }
        }
        for (entry in entries) {
            if (!entry.listed || entry.profileId == selfUuid) continue
            val name = resolveEntryName(entry)
            if (name.isBlank()) continue
            knownTabNames[entry.profileId] = name
            synchronized(analyzerLock) { analyzer.onTabPlayerSeen(entry.profileId, name, nowMs) }
        }
    }

    private fun resolveEntryName(entry: ClientboundPlayerInfoUpdatePacket.Entry): String =
        entry.profile?.name?.takeIf { it.isNotBlank() } ?: knownTabNames[entry.profileId].orEmpty()

    private fun handleLeaveDetected(name: String) {
        val nowMs = System.currentTimeMillis()
        pendingTabRemovals.removeAll { pending ->
            knownTabNames[pending.uuid]?.equals(name, ignoreCase = true) == true
        }
        synchronized(analyzerLock) {
            analyzer.onLeaveChat(name, nowMs)
        }
    }

    private fun trackListedPlayers(nowMs: Long) {
        val currentPlayer = mc.player ?: return
        val connection = mc.connection ?: return
        for (info in connection.listedOnlinePlayers) {
            val profile = info.profile
            val uuid = profile.id
            val name = profile.name
            if (uuid != currentPlayer.uuid && name.isNotBlank()) {
                knownTabNames[uuid] = name
                synchronized(analyzerLock) {
                    analyzer.onTabPlayerSeen(uuid, name, nowMs)
                }
            }
        }
    }

    private fun scanInvisiblePlayers(nowMs: Long) {
        val currentWorld = mc.level ?: return
        val currentPlayer = mc.player ?: return
        val maxRange = sensorRange.toDouble()
        for (other in currentWorld.players()) {
            if (other === currentPlayer || other.uuid == currentPlayer.uuid || !other.isInvisible) continue
            val dist = other.distanceTo(currentPlayer).toDouble()
            if (dist <= maxRange) {
                val label = other.gameProfile.name.ifBlank { other.name.string }
                synchronized(analyzerLock) {
                    analyzer.onOrphanSignal(SignalKind.INVISIBLE, label, dist, nowMs)
                }
            }
        }
    }

    private fun inspectInvisibleEntity(entityId: Int) {
        val currentWorld = mc.level ?: return
        val currentPlayer = mc.player ?: return
        val target = currentWorld.getEntity(entityId) as? Player ?: return
        if (target === currentPlayer || target.uuid == currentPlayer.uuid || !target.isInvisible) return

        val dist = target.distanceTo(currentPlayer).toDouble()
        if (dist <= sensorRange.toDouble()) {
            val label = target.gameProfile.name.ifBlank { target.name.string }
            synchronized(analyzerLock) {
                analyzer.onOrphanSignal(SignalKind.INVISIBLE, label, dist, System.currentTimeMillis())
            }
        }
    }

    private fun inspectPositionalSound(soundId: String, pos: Vec3) {
        if (!isSuspiciousSoundPath(soundId)) return
        val currentPlayer = mc.player ?: return
        val dist = currentPlayer.position().distanceTo(pos)
        if (dist > sensorRange.toDouble()) return

        val nowMs = System.currentTimeMillis()
        if (isContainerSignalPath(soundId) && nowMs - lastContainerActivityMs < CONTAINER_SELF_GRACE_MS) {
            return
        }
        if (hasVisibleCause(pos) || isNearExplosion(pos, nowMs)) return

        val label = shortRegistryPath(soundId)
        synchronized(analyzerLock) {
            analyzer.onOrphanSignal(SignalKind.SOUND, label, dist, nowMs, BlockPos.containing(pos))
        }
    }

    private fun inspectEntitySound(soundId: String, entityId: Int) {
        if (!isSuspiciousSoundPath(soundId)) return
        val currentWorld = mc.level ?: return
        val currentPlayer = mc.player ?: return
        val target = currentWorld.getEntity(entityId) as? Player ?: return
        if (target === currentPlayer || target.uuid == currentPlayer.uuid || !target.isInvisible) return

        val dist = target.distanceTo(currentPlayer).toDouble()
        if (dist <= sensorRange.toDouble()) {
            val label = "${shortRegistryPath(soundId)} (${target.gameProfile.name})"
            synchronized(analyzerLock) {
                analyzer.onOrphanSignal(SignalKind.SOUND, label, dist, System.currentTimeMillis())
            }
        }
    }

    private fun inspectParticle(particleId: String, pos: Vec3) {
        if (!isSuspiciousParticlePath(particleId)) return
        val currentPlayer = mc.player ?: return
        val dist = currentPlayer.position().distanceTo(pos)
        if (dist > sensorRange.toDouble()) return

        val nowMs = System.currentTimeMillis()
        if (hasVisibleCause(pos) || isNearExplosion(pos, nowMs)) return

        val label = shortRegistryPath(particleId)
        synchronized(analyzerLock) {
            analyzer.onOrphanSignal(SignalKind.PARTICLE, label, dist, nowMs, BlockPos.containing(pos))
        }
    }

    private fun inspectBlockUpdate(pos: BlockPos, state: BlockState) {
        if (!isSuspiciousBlockUpdate(state.block)) return
        val currentWorld = mc.level ?: return
        val currentPlayer = mc.player ?: return
        if (currentWorld.hasNeighborSignal(pos)) return

        val center = Vec3.atCenterOf(pos)
        val dist = currentPlayer.position().distanceTo(center)
        if (dist > sensorRange.toDouble()) return

        val nowMs = System.currentTimeMillis()
        if (hasVisibleCause(center) || isNearExplosion(center, nowMs)) return

        val label = BuiltInRegistries.BLOCK.getKey(state.block).path
        synchronized(analyzerLock) {
            analyzer.onOrphanSignal(SignalKind.BLOCK, label, dist, nowMs, pos)
        }
    }

    private fun hasVisibleCause(pos: Vec3): Boolean {
        val currentWorld = mc.level ?: return true
        val currentPlayer = mc.player ?: return true
        for (entity in currentWorld.entitiesForRendering()) {
            if (entity === currentPlayer) continue
            val isVisiblePlayer = entity is Player && !entity.isInvisible
            if ((isVisiblePlayer || entity is Projectile) && entity.position().distanceToSqr(pos) <= VISIBLE_CAUSE_RANGE_SQ) {
                return true
            }
        }
        return false
    }

    private fun rememberExplosion(center: Vec3, radius: Double) {
        val nowMs = System.currentTimeMillis()
        recentExplosions.addLast(RecentExplosion(center, maxOf(2.0, radius + 4.0), nowMs))
        while (recentExplosions.size > MAX_EXPLOSIONS) {
            recentExplosions.removeFirst()
        }
    }

    private fun isNearExplosion(pos: Vec3, nowMs: Long): Boolean {
        while (recentExplosions.isNotEmpty() && nowMs - recentExplosions.first().timeMs > EXPLOSION_TTL_MS) {
            recentExplosions.removeFirst()
        }
        return recentExplosions.any { it.center.distanceToSqr(pos) <= it.radius * it.radius }
    }

    private fun emitAlert(alert: AntiVanishAnalyzer.WatcherAlert) {
        if (chatAlerts) {
            chat("${alert.reason} (${alert.name})".asPlainText(), metadata = alertMessageMetadata)
        }
        if (notifications) {
            val severity = if (alert.critical) NotificationEvent.Severity.ERROR else NotificationEvent.Severity.INFO
            notification("AntiVanish", "${alert.name}: ${alert.reason}", severity)
        }
        if (soundAlert) {
            val pitch = if (alert.critical) 1.2f else 1.0f
            mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING.value(), pitch))
        }
    }

    private fun resetState() {
        synchronized(analyzerLock) {
            analyzer.reset()
        }
        knownTabNames.clear()
        pendingTabRemovals.clear()
        recentExplosions.clear()
        tickCounter = 0
        lastProbeTick = 0
        lastContainerActivityMs = 0L
    }

    fun allocateProbeTransactionId(): Int = synchronized(analyzerLock) {
        analyzer.allocateProbeId()
    }

    fun isOwnProbeTransactionId(id: Int): Boolean = synchronized(analyzerLock) {
        analyzer.isOwnProbeId(id)
    }

    fun isSuspiciousSoundPath(id: String): Boolean {
        val path = shortRegistryPath(id)
        return SUSPICIOUS_SOUND_SUBSTRINGS.any { it in path }
    }

    fun isSuspiciousParticlePath(id: String): Boolean {
        val path = shortRegistryPath(id)
        return path == "block" || SUSPICIOUS_PARTICLE_SUBSTRINGS.any { it in path }
    }

    fun extractDepartedPlayerName(rawText: String): String? {
        val cleaned = stripFormattingCodes(rawText).trim()
        if (cleaned.isEmpty()) return null

        val lower = cleaned.lowercase(Locale.ROOT)
        for (suffix in LEAVE_SUFFIXES) {
            if (lower.endsWith(suffix)) {
                val candidate = cleaned.substring(0, cleaned.length - suffix.length).trim()
                if (USERNAME_REGEX.matches(candidate)) {
                    return candidate
                }
            }
        }
        return null
    }

    private fun extractDepartedFromComponent(component: Component): String? {
        val contents = component.contents
        if (contents is TranslatableContents && contents.key == "multiplayer.player.left") {
            val firstArg = contents.args.firstOrNull()
            val argText = when (firstArg) {
                is Component -> firstArg.string
                null -> ""
                else -> firstArg.toString()
            }.trim()
            if (argText.isNotEmpty()) {
                return argText
            }
        }
        return extractDepartedPlayerName(component.string)
    }

    private fun isContainerSignalPath(id: String): Boolean {
        val path = shortRegistryPath(id)
        return "chest" in path || "barrel" in path || "shulker" in path
    }

    private fun isSuspiciousBlockUpdate(block: Block): Boolean =
        block is ChestBlock ||
            block is ShulkerBoxBlock ||
            block is DoorBlock ||
            block is TrapDoorBlock ||
            block is FenceGateBlock ||
            block is LeverBlock ||
            block is ButtonBlock

    private fun shortRegistryPath(id: String): String {
        val split = id.indexOf(':')
        val raw = if (split >= 0 && split + 1 < id.length) id.substring(split + 1) else id
        return raw.lowercase(Locale.ROOT)
    }

    private fun stripFormattingCodes(text: String): String =
        FORMATTING_CODE_REGEX.replace(text, "")

    private val FORMATTING_CODE_REGEX = Regex("§[0-9a-fk-orx]", RegexOption.IGNORE_CASE)
    private val USERNAME_REGEX = Regex("^[A-Za-z0-9_]{3,16}$")

    private val LEAVE_SUFFIXES = listOf(
        " left the game",
        " has left",
        " left",
        " has quit",
        " quit",
        " disconnected",
        " logged out",
    )

    private val SUSPICIOUS_SOUND_SUBSTRINGS = listOf(
        "chest.open",
        "chest.close",
        "chest.locked",
        "barrel.open",
        "barrel.close",
        "shulker_box.open",
        "shulker_box.close",
        "door.open",
        "door.close",
        "fence_gate.open",
        "fence_gate.close",
        "button.click",
        "lever.click",
    )

    private val SUSPICIOUS_PARTICLE_SUBSTRINGS = listOf(
        "crit",
        "enchanted_hit",
        "damage_indicator",
        "smoke",
    )
}
