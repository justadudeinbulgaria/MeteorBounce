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

package net.ccbluex.liquidbounce.frankenstein.smart

import net.ccbluex.liquidbounce.frankenstein.util.keyName
import com.mojang.blaze3d.platform.InputConstants
import meteordevelopment.meteorclient.systems.modules.Modules
import net.ccbluex.liquidbounce.event.events.ValueChangedEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.frankenstein.FrankensteinBridge
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.BaritoneTaskEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModIntegrations
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionOverlapHint
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartAutomation
import net.ccbluex.liquidbounce.integration.theme.component.components.minimap.MinimapHudComponent
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.notification
import net.minecraft.client.Minecraft
import java.util.Locale

/**
 * Detects enabled modules, possibly from different engines, that fight over the same game resource.
 *
 * Interconnect families cover duplicates of one feature (three KillAuras). This covers different
 * features that still collide: two aim-controlling modules set rotations against each other, two
 * hotbar users flick the selected slot every tick, stacked movement modifiers multiply velocity.
 * Modules deliberately deployed together (same family with multi-deploy on) are not reported.
 */
object ConflictMonitor : EventListener {

    enum class Resource(val displayName: String, val effect: String) {
        ROTATION("Rotation", "both try to aim, so rotations jitter"),
        HOTBAR("Hotbar", "both switch the held slot, so it flickers between items"),
        MOVEMENT("Movement", "both change velocity, so speeds stack unpredictably"),
        TIMER("Timer", "both change the game tick rate"),
        INTERACTION("Interaction", "both interact or use items at the same time")
    }

    data class Conflict(val resource: Resource, val modules: List<String>)

    /**
     * Several bindings on one key. [bindings] are module names, suffixed with "(Meteor bind)" for
     * Meteor's own keybind system, which still runs next to LiquidBounce's.
     */
    data class KeybindConflict(val key: String, val bindings: List<String>) {
        /** The same module bound in both systems: one press toggles it twice, i.e. does nothing. */
        val togglesTwice: Boolean
            get() = bindings.map { it.removeSuffix(METEOR_BIND_SUFFIX) }.let { it.size != it.toSet().size }
    }

    private const val METEOR_BIND_SUFFIX = " (Meteor bind)"

    /** Setting name of the Smart Automation pause key, which is scanned along with the module binds. */
    private const val PAUSE_BIND_NAME = "PauseAutomation"

    /** Short-lived priority leases preventing modules from fighting over shared resources. */
    val leases = ResourceLeaseArbiter()

    @Volatile
    var conflicts: List<Conflict> = emptyList()
        private set

    @Volatile
    var keybindConflicts: List<KeybindConflict> = emptyList()
        private set

    @Volatile
    var companionOverlapHints: List<CompanionOverlapHint> = emptyList()
        private set

    private val announcedKeybinds = HashSet<KeybindConflict>()
    private var keybindsDirty = true

    /** Conflicts already announced, so each one is only notified once per session. */
    private val announced = HashSet<Conflict>()

    @Volatile
    internal var dirty = true
        private set

    /** Enabled claimants per resource, refreshed on the tick after any module toggle. */
    @Volatile
    private var activeClaimants: Map<Resource, List<ClientModule>> = emptyMap()

    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { event ->
        dirty = true
        if (!event.enabled) {
            leases.releaseOwner(event.moduleName)
        }
    }

    /** Baritone starting or stopping changes whether movement modules conflict with it */
    @Suppress("unused")
    private val baritoneHandler = handler<BaritoneTaskEvent> { event ->
        if (event.transition != BaritoneTransition.PAUSED && event.transition != BaritoneTransition.RESUMED) dirty = true
    }

    @Suppress("unused")
    private val bindChangeHandler = handler<ValueChangedEvent> { event ->
        val value = event.value
        val name = value.name
        if (name.equals("Bind", ignoreCase = true) || name.equals(PAUSE_BIND_NAME, ignoreCase = true)) {
            keybindsDirty = true
        }
        if (isHudBlurEnabledValue(value) || isMinimapEnabledValue(value)) {
            dirty = true
            refreshCompanionOverlapHints()
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        // Meteor binds can change through its own .bind command, which fires no event
        keybindsDirty = true
        leases.clearAll()
    }

    /**
     * Advances the lease tick and prunes expired leases BEFORE pilots, Tungsten, SmartContext,
     * and SurvivalSupervisor run on this tick so `ttlTicks = 1` leases survive through input events.
     */
    @Suppress("unused")
    private val leaseTickHandler = handler<GameTickEvent>(priority = 1100) {
        leases.advanceTick()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        // Re-evaluate on the next tick after toggles, so a family's exclusive mode has settled first
        if (dirty) {
            evaluate()
        }
        if (keybindsDirty && FrankensteinBridge.isReady) {
            keybindsDirty = false
            evaluateKeybinds()
        }
    }

    private fun evaluateKeybinds() {
        val byKey = HashMap<String, MutableList<String>>()
        collectLiquidBounceBinds(byKey)
        collectMeteorBinds(byKey)

        val found = byKey.filter { (_, bindings) -> bindings.size > 1 && !deployedTogetherByName(bindings) }
            .map { (key, bindings) -> KeybindConflict(key, bindings.sorted()) }
            .sortedBy { it.key }
        keybindConflicts = found
        found.filter { announcedKeybinds.add(it) }.forEach(::announce)
    }

    private fun collectLiquidBounceBinds(byKey: MutableMap<String, MutableList<String>>) {
        // The Smart Automation pause key is not a module bind, but one press on a shared key fires both
        val binds = ModuleManager.map { it.name to it.bind } +
            ("${ModuleSmartAutomation.name}: $PAUSE_BIND_NAME" to ModuleSmartAutomation.pauseBind)
        for ((name, bind) in binds) {
            if (bind.isUnbound) continue
            val modifiers = bind.modifiers.map { it.name }.sorted().joinToString("+")
            val key = if (modifiers.isEmpty()) bind.keyName else "$modifiers+${bind.keyName}"
            byKey.getOrPut(key) { ArrayList() } += name
        }
    }

    /** Meteor's own keybinds still toggle its modules, independently of the adapters' binds. */
    private fun collectMeteorBinds(byKey: MutableMap<String, MutableList<String>>) = runCatching {
        for (module in Modules.get().getAll()) {
            val keybind = module.keybind
            if (!keybind.isSet) continue
            val type = if (keybind.isKey) InputConstants.Type.KEYSYM else InputConstants.Type.MOUSE
            val name = InputBind(type, keybind.value, InputBind.BindAction.TOGGLE).keyName
            val key = if (keybind.hasMods()) "MODS+$name" else name
            byKey.getOrPut(key) { ArrayList() } += "${module.title} - Meteor$METEOR_BIND_SUFFIX"
        }
    }

    private fun announce(conflict: KeybindConflict) {
        logger.info("[Frankenstein] Keybind conflict on {}: {}", conflict.key, conflict.bindings)
        val effect = if (conflict.togglesTwice) {
            "bound in both LiquidBounce and Meteor, so one press toggles it twice"
        } else {
            "one press toggles all of them"
        }
        notification(
            "Keybind conflict: ${conflict.key}",
            "${conflict.bindings.joinToString(" + ")}: $effect",
            NotificationEvent.Severity.INFO
        )
    }

    /** Bindings that all belong to one multi-deploy family are an intentional combo key. */
    private fun deployedTogetherByName(bindings: List<String>): Boolean {
        val names = bindings.map { it.removeSuffix(METEOR_BIND_SUFFIX) }
        if (names.toSet().size < 2) return false
        val families = names.map { InterconnectManager.getFamilyByModule(it) }
        val family = families.firstOrNull() ?: return false
        return families.all { it === family } && family.multiDeploy
    }

    fun baseName(moduleName: String) = moduleBaseName(moduleName)

    /** Enabled modules, other than [self], that claim [resource]. Cheap: served from a cache. */
    fun otherClaimants(resource: Resource, self: String? = null): List<ClientModule> =
        activeClaimants[resource].orEmpty().filter { it.name != self && it.enabled }

    internal fun evaluate() {
        dirty = false
        val enabledModules = if (runCatching { Minecraft.getInstance() }.getOrNull() != null) {
            runCatching { ModuleManager.filter { it.enabled } }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val enabledByBase = enabledModules.groupBy { baseName(it.name) }
        activeClaimants = RESOURCE_CLAIMS.mapValues { (_, names) -> names.flatMap { enabledByBase[it].orEmpty() } }

        val found = ArrayList<Conflict>()

        for (resource in Resource.entries) {
            val claimants = activeClaimants[resource].orEmpty()
            if (claimants.size < 2 || deployedTogether(claimants)) continue
            found += Conflict(resource, claimants.map { it.name }.sorted())
        }

        found += baritoneConflicts(BaritoneService.status.isActive, baritoneRivals(enabledByBase))
        conflicts = found

        val enabledModuleNames = enabledByBase.values.flatten().mapTo(HashSet()) { it.name }
        CompanionModIntegrations.appendNativeOverlayModuleNames(enabledModuleNames)
        refreshCompanionOverlapHints(enabledModuleNames = enabledModuleNames)

        for (conflict in found) {
            if (!announced.add(conflict)) continue
            logger.info("[Frankenstein] {} conflict: {}", conflict.resource.displayName, conflict.modules)
            val effect = if (conflict.modules.first() == BARITONE) BARITONE_EFFECT else conflict.resource.effect
            notification(
                "${conflict.resource.displayName} conflict",
                "${conflict.modules.joinToString(" + ")}: $effect",
                NotificationEvent.Severity.INFO
            )
        }
    }

    /** Enabled modules that steer the player and so fight a running Baritone. */
    private fun baritoneRivals(enabledByBase: Map<String, List<ClientModule>>): List<String> =
        (RESOURCE_CLAIMS.getValue(Resource.MOVEMENT) + BARITONE_EXTRA_RIVALS).flatMap { base ->
            enabledByBase[base].orEmpty().map { it.name }
        }

    /** All claimants belong to one interconnect family whose multi-deploy is on. */
    private fun deployedTogether(claimants: List<ClientModule>): Boolean {
        val families = claimants.map { InterconnectManager.getFamilyByModule(it.name) }
        val family = families.firstOrNull() ?: return false
        return families.all { it === family } && family.multiDeploy
    }

    internal fun refreshCompanionOverlapHints(
        loadedModIds: Set<String> = CompanionModIntegrations.currentLoadedMods().keys,
        enabledModuleNames: Set<String> = CompanionModIntegrations.currentEnabledModuleNames(),
    ): List<CompanionOverlapHint> = runCatching {
        CompanionModIntegrations.computeOverlapHints(
            loadedModIds = loadedModIds,
            enabledModuleNames = enabledModuleNames,
        )
    }.getOrDefault(emptyList()).also { companionOverlapHints = it }
}

private val NON_ALPHANUMERIC = Regex("[^A-Za-z0-9]")

/**
 * Normalized base names (engine suffix and punctuation removed) claiming each resource. File-level so
 * that readers outside the monitor (the Smart Automation flaggable set) do not initialise the object.
 */
internal val RESOURCE_CLAIMS: Map<ConflictMonitor.Resource, Set<String>> = mapOf(
    ConflictMonitor.Resource.ROTATION to setOf(
        "killaura", "multiaura", "tpaura", "clickaura", "crystalaura", "thundercrystal", "autoanchor",
        "anchoraura", "bedaura", "scaffold", "nuker", "nukerlegit", "speednuker", "aimbot", "aimassist",
        "bowaimbot", "autoarmorstand", "tillaura", "pistonaura"
    ),
    ConflictMonitor.Resource.HOTBAR to setOf(
        "autotool", "veinminer", "autoweapon", "autosword", "autogap", "autopot", "autosoup",
        "scaffold", "crystalaura", "thundercrystal", "autoanchor", "pistonaura", "blocker", "surround"
    ),
    ConflictMonitor.Resource.MOVEMENT to setOf(
        "speed", "fly", "flight", "longjump", "elytrafly", "strafe", "bhop", "bunnyhop", "boatfly",
        "jetpack", "glide", "holesnap"
    ),
    ConflictMonitor.Resource.TIMER to setOf("timer", "tickbase", "tickshift"),
    ConflictMonitor.Resource.INTERACTION to emptySet()
)

private const val BARITONE = "Baritone"
private const val BARITONE_EFFECT = "both steer the player. Turn the module off, or pause Baritone with .b pause"

/** Besides the movement claimants: modules that move the camera or the player while placing */
private val BARITONE_EXTRA_RIVALS = listOf("freecam", "scaffold")

/** A running Baritone conflicts with every enabled module in [rivals] (names of movement modules). */
internal fun baritoneConflicts(baritoneActive: Boolean, rivals: List<String>): List<ConflictMonitor.Conflict> {
    if (!baritoneActive || rivals.isEmpty()) return emptyList()
    return listOf(ConflictMonitor.Conflict(ConflictMonitor.Resource.MOVEMENT, listOf(BARITONE) + rivals.sorted()))
}

/**
 * Engine-independent module identity: "Auto Tool - Meteor", "AutoTool - Wurst" and "AutoTool" all
 * become "autotool".
 */
internal fun moduleBaseName(moduleName: String) = moduleName
    .removeSuffix(" - Meteor")
    .removeSuffix(" - Wurst")
    .replace(NON_ALPHANUMERIC, "")
    .lowercase(Locale.ENGLISH)

private const val HUD_BLUR_ENABLED_KEY = "liquidbounce.module.hud.blur.enabled"
private const val MINIMAP_ENABLED_KEY = "liquidbounce.module.hud.additionalComponents.minimap.enabled"

private inline fun matchesNativeHudEnabledValue(
    value: Value<*>,
    expectedKey: String,
    crossinline liveValue: () -> Value<*>,
): Boolean =
    runCatching { Minecraft.getInstance() != null && value === liveValue() }.getOrDefault(false) ||
        value.key.equals(expectedKey, ignoreCase = true)

internal fun isHudBlurEnabledValue(value: Value<*>): Boolean =
    matchesNativeHudEnabledValue(value, HUD_BLUR_ENABLED_KEY) { ModuleHud.Blur.enabledValue }

internal fun isMinimapEnabledValue(value: Value<*>): Boolean =
    matchesNativeHudEnabledValue(value, MINIMAP_ENABLED_KEY) { MinimapHudComponent.enabledValue }
