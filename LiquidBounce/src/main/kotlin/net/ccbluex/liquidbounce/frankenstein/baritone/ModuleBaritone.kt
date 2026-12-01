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

package net.ccbluex.liquidbounce.frankenstein.baritone

import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.frankenstein.boat.BoatConfig
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseController
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseHighlightRenderer
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseInput
import net.ccbluex.liquidbounce.frankenstein.cruise.MovementKeyDisengage
import net.ccbluex.liquidbounce.frankenstein.tungsten.AutomationRenderThrottle
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldRenderer
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.EvaluationService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Awareness
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.AwarenessService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleGroups
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Planning
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleEngine
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleCodec
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverridesCodec
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.SmartRecovery
import net.ccbluex.liquidbounce.config.ModulesConfigSaver
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.CruiseHudComponent
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.logger

/**
 * Baritone in the ClickGUI. Enabling the module only shows Baritone's HUD card and goal marker;
 * Baritone itself is driven with `.baritone`, the Baritone screen or other modules.
 *
 * The Baritone settings shown here are mirrors: Baritone's own settings (saved in
 * `baritone/settings.txt`) stay the only store, so these are never saved in the client config and
 * are re-read from Baritone every second.
 */
object ModuleBaritone : ClientModule("Baritone", ModuleCategories.WORLD, state = true) {

    private class Mirror<T : Any>(
        val value: Value<T>,
        val baritoneName: String,
        val parse: (String) -> T?
    )

    private val mirrors = ArrayList<Mirror<*>>()

    @Volatile
    private var pulling = false

    private fun mirrorBoolean(name: String, baritoneName: String, default: Boolean) =
        mirror(boolean(name, default), baritoneName, String::toBooleanStrictOrNull)

    private fun mirrorInt(name: String, baritoneName: String, default: Int, range: IntRange, suffix: String = "") =
        mirror(int(name, default, range, suffix), baritoneName) { it.toLongOrNull()?.toInt() }

    private fun <T : Any> mirror(value: Value<T>, baritoneName: String, parse: (String) -> T?): Value<T> {
        value.notPersistent()
        value.onChanged { new ->
            if (!pulling) {
                BaritoneService.setSetting(baritoneName, new.toString())
                    .onFailure { logger.warn("[Baritone] Could not set {}: {}", baritoneName, it.message) }
            }
        }
        mirrors += Mirror(value, baritoneName, parse)
        return value
    }

    // Mirrors of Baritone settings, defaults as Baritone ships them
    init {
        mirrorBoolean("AllowBreak", "allowBreak", true)
        mirrorBoolean("AllowPlace", "allowPlace", true)
        mirrorBoolean("AllowSprint", "allowSprint", true)
        mirrorBoolean("AllowParkour", "allowParkour", false)
        mirrorBoolean("AllowInventory", "allowInventory", false)
        mirrorBoolean("RenderPath", "renderPath", true)
        mirrorBoolean("RenderGoal", "renderGoal", true)
        mirrorBoolean("FreeLook", "freeLook", true)
        mirrorInt("FollowRadius", "followRadius", 3, 1..32, "blocks")
        mirrorInt("CachedScanCount", "maxCachedWorldScanCount", 10, 1..64)
        mirrorInt("PrimaryTimeout", "primaryTimeoutMS", 500, 50..5000, "ms")
        mirrorInt("FailureTimeout", "failureTimeoutMS", 2000, 100..10000, "ms")
        mirrorBoolean("PrefixCommands", "prefixControl", true)
        mirrorBoolean("ChatCommands", "chatControl", false)
    }

    // MeteorBounce's own settings, saved in the client config

    val notifications by boolean("Notifications", true).onChanged { BaritoneNotifier.enabled = it }

    val goalMarker by boolean("GoalMarker", true)

    enum class QueueFailure(override val tag: String, val policy: BaritoneTaskQueue.FailurePolicy) : Tagged {
        STOP("Stop", BaritoneTaskQueue.FailurePolicy.STOP),
        SKIP("Skip", BaritoneTaskQueue.FailurePolicy.SKIP)
    }

    @Suppress("unused")
    private val queueOnFailure by enumChoice("QueueOnFailure", QueueFailure.STOP).onChanged {
        BaritoneService.queue.failurePolicy = it.policy
    }

    /** The task queue, kept across restarts (never shown; the queue starts only when asked). */
    private val savedQueue = text("SavedQueue", "").notAnOption().doNotIncludeAlways().onChanged { saved ->
        if (BaritoneService.queue.tasks.isEmpty()) BaritoneService.queue.restore(BaritoneTaskQueue.decode(saved))
    }

    init {
        BaritoneService.queue.onChange = { savedQueue.set(BaritoneTaskQueue.encode(BaritoneService.queue.tasks)) }
    }

    /** Rule profiles, zones, triggers and the leave log as JSON (edited in the Baritone screen, never shown here) */
    private val savedRules = text("SavedRules", "").notAnOption().doNotIncludeAlways().onChanged { saved ->
        RulesService.restore(saved)
    }

    init {
        RulesService.onChange = {
            val text = RuleCodec.encode(it)
            RulesService.lastSaved = text
            savedRules.set(text)
            // Written now, not at the next world change: rules and overrides must survive a crash
            ModulesConfigSaver.requestSave()
        }
        // Evaluation and the rule engine register their handlers when first touched
        EvaluationService.auto = true
        RuleEngine.enabled = true
        SmartRecovery.enabled = true
        AwarenessService.links = Awareness.LINKS
    }

    /** How hard rules work: 1 fast … 5 thorough (danger detail, evaluation radius, search time) */
    val planning by int("Planning", Planning.DEFAULT, 1..5).onChanged { RulesService.planningLevel = it }

    /** Danger makes the client leave the server (and say why) instead of only warning */
    var safeMode by boolean("SafeMode", true).onChanged { RuleEngine.safeMode = it }

    /** Outlines of zones in the world, coloured by severity */
    val showZones by boolean("ShowZones", true)

    // Whole parts of the rules, on or off
    private val zonesOn by boolean("Zones", true).onChanged { updateGroups() }
    private val blockRulesOn by boolean("BlockRules", true).onChanged { updateGroups() }
    private val avoidPlayersOn by boolean("AvoidPlayers", true).onChanged { updateGroups() }
    private val avoidMobsOn by boolean("AvoidMobs", true).onChanged { updateGroups() }
    private val triggersOn by boolean("Triggers", true).onChanged { RuleEngine.enabled = it }
    private val autoEvaluate by boolean("AutoEvaluate", true).onChanged { EvaluationService.auto = it }

    private fun updateGroups() {
        RulesService.groups = RuleGroups(zonesOn, blockRulesOn, avoidPlayersOn, avoidMobsOn)
    }

    /** What client modules and situations may change in Baritone (spec: module links) */
    object ModuleLinks : ValueGroup("ModuleLinks") {
        private val switches = Awareness.LINKS.associateWith { link ->
            boolean(link.replaceFirstChar(Char::uppercaseChar), true).onChanged { update() }
        }

        /** Link names that are on */
        val on: Set<String> get() = switches.filterValues { it.get() }.keys

        /** Switches one link (the Baritone screen and commands); false when [link] is unknown */
        fun set(link: String, enabled: Boolean): Boolean {
            val value = switches[link] ?: return false
            value.set(enabled)
            return true
        }

        private fun update() {
            AwarenessService.links = on
        }
    }

    /** MeteorBounce's own elytra pilot: how its rotations apply (Silent movement correction = free look) */
    object ElytraPilotSettings : ValueGroup("ElytraPilot") {
        val rotations = tree(RotationsValueGroup(ModuleBaritone, MovementCorrection.CHANGE_LOOK))
    }

    /** Multi-modal travel intelligence & lagback self-healing settings */
    object SmartSettings : ValueGroup("SmartIntelligence") {
        var autoUpgradeGoto by boolean("AutoUpgradeGoto", false)
        var elytraMinDistance by int("ElytraMinDistance", 200, 75..2000, "blocks")
        var autoEquipElytra by boolean("AutoEquipElytra", true)
        var lagbackAdaptation by boolean("LagbackAdaptation", true).onChanged { SmartRecovery.enabled = it }
    }

    /** Hybrid Baritone boat pilot: water/ice thresholds, boat stealing, break & collect, Tokyo Drift, and Racecar mode */
    object BoatPilotSettings : ValueGroup("BoatPilot") {
        var enabled by boolean("Enabled", true)
        var racecarMode by boolean("RacecarMode", false)
        var waterTriggerBlocks by int("WaterTriggerBlocks", 150, 20..1000, "blocks")
        var iceTriggerBlocks by int("IceTriggerBlocks", 75, 10..1000, "blocks")
        var detourPercent by int("DetourPercent", 25, 0..200, "%")
        var lowerWaterSwitchBlocks by int("LowerWaterSwitchBlocks", 75, 10..500, "blocks")
        var stealRadius by int("StealRadius", 50, 0..128, "blocks")
        var autoBreakCollect by boolean("AutoBreakCollect", true)
        var driftAggression by int("DriftAggression", 100, 20..200, "%")

        fun toConfig(): BoatConfig = BoatConfig(
            enabled = enabled,
            racecarMode = racecarMode,
            waterTriggerBlocks = waterTriggerBlocks,
            iceTriggerBlocks = iceTriggerBlocks,
            detourPercent = detourPercent,
            lowerWaterSwitchBlocks = lowerWaterSwitchBlocks,
            stealRadius = stealRadius,
            autoBreakCollect = autoBreakCollect,
            driftAggression = driftAggression
        )
    }

    /** Unified Tungsten 1.21.11 physics engine + 20 Hz Hybrid CPU-SIMD / Metal 4 MPPI settings */
    object TungstenSettings : ValueGroup("Tungsten") {
        var enabled by boolean("Enabled", true)
        var tungstenParkour by boolean("TungstenParkour", true)
        var idleProjectileDodge by boolean("IdleProjectileDodge", false)
        var exportRolloutFan by boolean("ExportRolloutFan", true)
    }

    /**
     * Cruise: ride along while an automation drives. The mouse moves only the view, and the trip is
     * ended with the disengage bind, the Disengage button or a movement key.
     */
    internal object CruiseSettings : ToggleableValueGroup(ModuleBaritone, "Cruise", enabled = false) {
        val disengage by bind("Disengage")
        val movementKeyDisengage by enumChoice("MovementKeyDisengage", MovementKeyDisengage.DOUBLE_TAP)
        val doubleTapWindowMs by int("DoubleTapWindowMs", 350, 100..1000, "ms")
        val highlights by boolean("Highlights", true)
        val highlightRange by int("HighlightRange", 48, 8..128, "blocks")
        val chaseCamera by boolean("ChaseCamera", true)
        val chaseCameraDelay by int("ChaseCameraDelay", 3, 0..30, "s")

        /**
         * Switching Cruise on switches its HUD card on, once. Only this overload runs for the group's own
         * switch alone; the others also run when the module is toggled or a world is joined, and would
         * bring back a card the user turned off.
         */
        override fun onToggled(state: Boolean): Boolean {
            if (state && inGame) {
                CruiseHudComponent.enabled = true
            }
            return super.onToggled(state)
        }
    }

    /** Dual-mode compute-priority render throttling & frame-time governor settings */
    object ComputeBoostSettings : ValueGroup("ComputeBoost") {
        @Volatile
        private var lastThrottle = true

        var throttleRenderForSpeed by boolean("ThrottleRenderForSpeed", true).onChanged { next ->
            val prev = lastThrottle
            lastThrottle = next
            ModulePerformance.syncThrottleMirror(next)
            AutomationRenderThrottle.notifyLiveToggleChanged(prev, next)
        }
        var boostFpsCap by int("BoostFpsCap", 30, 10..60, "fps").onChanged {
            AutomationRenderThrottle.syncLiveState()
        }
        var unthrottledMinFpsTarget by int("UnthrottledMinFpsTarget", 90, 45..240, "fps").onChanged {
            AutomationRenderThrottle.refreshBudget()
        }

        internal fun setThrottleFromMirror(next: Boolean) {
            if (throttleRenderForSpeed != next) {
                throttleRenderForSpeed = next
            }
        }
    }

    override fun onDisabled() {
        AutomationRenderThrottle.syncLiveState()
    }

    init {
        tree(ModuleLinks)
        tree(ElytraPilotSettings)
        tree(SmartSettings)
        tree(BoatPilotSettings)
        tree(TungstenSettings)
        tree(CruiseSettings)
        tree(ComputeBoostSettings)
        BoatPilot.register()
        SmartTravelCoordinator.register()
        TungstenExecutor.register()
        TungstenEngine.register()
        AutomationRenderThrottle.register()
        TungstenWorldRenderer.register()
        @Suppress("UNUSED_EXPRESSION")
        TungstenWorldSync
        // Cruise registers its handlers when first touched
        @Suppress("UNUSED_EXPRESSION")
        CruiseController
        @Suppress("UNUSED_EXPRESSION")
        CruiseInput
        @Suppress("UNUSED_EXPRESSION")
        CruiseHighlightRenderer
    }

    /** Overrides rules wrote into Baritone and the values they replaced (never shown) */
    private val savedRuleOverrides = text("SavedRuleOverrides", "").notAnOption().doNotIncludeAlways().onChanged { saved ->
        RuleOverridesCodec.decode(saved)?.let(RuleOverrides::restore)
    }

    init {
        RuleOverrides.onChange = {
            savedRuleOverrides.set(RuleOverridesCodec.encode(it))
            ModulesConfigSaver.requestSave()
        }
    }

    /** Values High load replaced in versions before the override layers; restored once (never shown). */
    private val savedLoadSettings = text("SavedLoadSettings", "").notAnOption().doNotIncludeAlways()

    enum class LoadProfile(override val tag: String) : Tagged {
        DEFAULT("Default"),
        HIGH_LOAD("HighLoad"),

        /** High load while the server is slow (TPS below 15 for 10 s, back at 18 for 10 s) */
        AUTO("Auto")
    }

    var loadProfile by enumChoice("LoadProfile", LoadProfile.DEFAULT).onChanged { applyLoadProfile(it) }

    /**
     * High load is the "load" override layer, so it and Planning (which scales the same timeouts)
     * never mistake each other's values for a change by hand.
     */
    private fun applyLoadProfile(profile: LoadProfile) {
        // Values the older mechanism replaced (saved by an earlier version) are put back once
        if (BaritoneService.available && savedLoadSettings.get().isNotBlank()) {
            applyOverrides(false, BaritoneLoadProfile.HIGH_LOAD, savedLoadSettings)
        }
        val high = profile == LoadProfile.HIGH_LOAD || profile == LoadProfile.AUTO && AwarenessService.autoHighLoad
        val layer = if (high) BaritoneLoadProfile.HIGH_LOAD.mapValues { (_, value) -> { _: String -> value } } else emptyMap()
        // The layer is kept even before Baritone loads; reconciling waits for it
        RuleOverrides.setLayer("load", layer)
        RuleOverrides.reconcile()
        pull()
    }

    init {
        AwarenessService.onAutoLoad = { if (loadProfile == LoadProfile.AUTO) applyLoadProfile(LoadProfile.AUTO) }
    }

    /** Baritone colours replaced by Theme colours, restored when it is turned off (never shown). */
    private val savedColourSettings = text("SavedColourSettings", "").notAnOption().doNotIncludeAlways()

    private val accentColour by color("AccentColour", Color4b(16, 185, 129)).onChanged {
        if (themeColours) applyThemeColours(true)
    }

    private val themeColours by boolean("ThemeColours", false).onChanged { applyThemeColours(it) }

    /** Goal marker colour: the accent colour with Theme colours on, Baritone's goal green otherwise */
    val markerColour: Color4b
        get() = if (themeColours) accentColour else BARITONE_GOAL_GREEN

    private val BARITONE_GOAL_GREEN = Color4b(0, 255, 0)

    private fun applyThemeColours(on: Boolean) {
        val accent = accentColour
        val faded = Color4b(accent.r, accent.g, accent.b, 255).darker()
        val colours = mapOf(
            "colorCurrentPath" to "${accent.r},${accent.g},${accent.b}",
            "colorNextPath" to "${faded.r},${faded.g},${faded.b}",
            "colorGoalBox" to "${accent.r},${accent.g},${accent.b}"
        )
        applyOverrides(on, colours, savedColourSettings)
    }

    /** Writes [overrides] into Baritone, remembering the replaced values in [store], or restores them. */
    private fun applyOverrides(on: Boolean, overrides: Map<String, String>, store: Value<String>) {
        if (!BaritoneService.available) return
        val saved = BaritoneLoadProfile.decode(store.get()).toMutableMap()
        BaritoneLoadProfile.apply(on, BaritoneService::getSetting, ::writeSetting, saved, overrides)
        store.set(BaritoneLoadProfile.encode(saved))
        pull()
    }

    private fun writeSetting(name: String, value: String) {
        BaritoneService.setSetting(name, value)
            .onFailure { logger.warn("[Baritone] Could not set {}: {}", name, it.message) }
    }

    /** Copies Baritone's current values into the mirrors. */
    fun pull() {
        if (!BaritoneService.available) return
        pulling = true
        try {
            for (mirror in mirrors) pullOne(mirror)
        } finally {
            pulling = false
        }
    }

    private fun <T : Any> pullOne(mirror: Mirror<T>) {
        val text = BaritoneService.getSetting(mirror.baritoneName) ?: return
        val parsed = mirror.parse(text) ?: return
        if (parsed != mirror.value.get()) mirror.value.set(parsed)
    }

    /** Keeps the mirrors in step with Baritone (changed through `.b set`, `#set` or Meteor) whether or not the module is enabled. */
    object Sync : EventListener {
        private const val INTERVAL_TICKS = 20
        private var ticks = 0

        @Suppress("unused")
        private val tickHandler = handler<GameTickEvent> {
            if (++ticks % INTERVAL_TICKS == 0) pull()
        }
    }
}
