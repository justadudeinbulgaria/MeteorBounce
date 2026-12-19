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
package net.ccbluex.liquidbounce.frankenstein.autoconfig

import meteordevelopment.meteorclient.systems.modules.Modules
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.hotpoint.UniversalRotationBridge
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecPolicy
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.minecraft.network.chat.Component
import java.util.Locale

internal enum class AutoConfigProfileId(
    val slug: String,
    val title: String,
    val badge: String,
    val summary: String,
    val bestFor: String,
    val honestyNote: String,
    val modulesToEnable: List<String>,
    val modulesToDisable: List<String>,
    val multiDeployFamilies: Set<String>,
    val humanRotations: Boolean,
    val rotationJitter: Float,
) {
    VANILLA_PLUS(
        slug = "vanilla_plus",
        title = "Everyday Vanilla+",
        badge = "Safest",
        summary = "Clean HUD, FullBright, and EnchantPredictor only. Turns off combat and movement mods.",
        bestFor = "Official accounts, strict servers, and everyday play",
        honestyNote = "Keeps your client passive and vanilla-blended; never guarantees undetectability.",
        modulesToEnable = listOf("HUD", "FullBright", "EnchantPredictor"),
        modulesToDisable = listOf(
            "KillAura", "KillAura - Meteor", "Killaura - Wurst", "GhostKillAura",
            "Fly", "Flight - Meteor", "Flight - Wurst", "GhostFlight",
            "Speed", "Speed - Meteor", "Speed - Wurst",
            "Scaffold", "CrystalAura", "ThunderCrystal", "Blocker", "Velocity",
        ),
        multiDeployFamilies = emptySet(),
        humanRotations = true,
        rotationJitter = 0.05f,
    ),
    SURVIVAL_HELPER(
        slug = "survival_helper",
        title = "Smart Survival & Utility",
        badge = "Survival",
        summary = "Quality-of-life survival tools: FullBright, AutoTool, SmartUtility, SmartVisuals, and EnchantPredictor.",
        bestFor = "Singleplayer worlds, LAN co-op, and friendly SMP",
        honestyNote = "Focuses on building, mining, and awareness without combat or speed hacks.",
        modulesToEnable = listOf(
            "HUD", "FullBright", "SmartUtility", "SmartVisuals",
            "EnchantPredictor", "AutoTool", "NoFall",
        ),
        modulesToDisable = listOf(
            "KillAura", "KillAura - Meteor", "Killaura - Wurst", "GhostKillAura",
            "Fly", "Flight - Meteor", "Flight - Wurst", "Speed", "ThunderCrystal", "CrystalAura",
        ),
        multiDeployFamilies = emptySet(),
        humanRotations = true,
        rotationJitter = 0.04f,
    ),
    STRICT_PVP(
        slug = "strict_pvp",
        title = "Strict Anti-Cheat PvP",
        badge = "Conservative",
        summary = "Single-engine KillAura, Velocity, and AutoArmor with smoothed rotations. Disables Fly, Speed, and Multi-Deploy.",
        bestFor = "Servers running GrimAC, Polar, Intave, Matrix, Vulcan, or NCP",
        honestyNote = "Reduces avoidable flags with single-engine modules; no config can guarantee an anti-cheat bypass.",
        modulesToEnable = listOf("KillAura", "Velocity", "AutoArmor"),
        modulesToDisable = listOf(
            "KillAura - Meteor", "Killaura - Wurst", "GhostKillAura",
            "Fly", "Flight - Meteor", "Flight - Wurst", "GhostFlight",
            "Speed", "Speed - Meteor", "Speed - Wurst",
            "Blocker", "ThunderCrystal", "CrystalAura", "Timer",
        ),
        multiDeployFamilies = emptySet(),
        humanRotations = true,
        rotationJitter = 0.03f,
    ),
    LIGHT_PVP(
        slug = "light_pvp",
        title = "Balanced PvP",
        badge = "Balanced",
        summary = "Conflict-free single-engine KillAura, AutoTotem, AutoArmor, Velocity, Criticals, and NoFall.",
        bestFor = "Casual PvP arenas, practice servers, and SMP duels",
        honestyNote = "Uses humanized rotations and disables duplicate combat engines to avoid jitter.",
        modulesToEnable = listOf("KillAura", "AutoTotem", "AutoArmor", "Velocity", "Criticals", "NoFall"),
        modulesToDisable = listOf(
            "KillAura - Meteor", "Killaura - Wurst", "GhostKillAura",
            "Fly", "Flight - Meteor", "Flight - Wurst", "Speed",
        ),
        multiDeployFamilies = emptySet(),
        humanRotations = true,
        rotationJitter = 0.06f,
    ),
    ANARCHY_FULL(
        slug = "anarchy_full",
        title = "Anarchy / Full Power",
        badge = "Anarchy",
        summary = "Full anarchy combat & mobility kit: KillAura, AutoTotem, ThunderCrystal, Blocker, FastLatency, and Scaffold.",
        bestFor = "Anarchy servers (2b2t, 9b9t, 6b6t, Constantiam)",
        honestyNote = "Enables high-impact anarchy modules; avoid on standard minigame or official SMP servers.",
        modulesToEnable = listOf(
            "KillAura", "AutoTotem", "FastLatency", "Blocker",
            "ThunderCrystal", "Scaffold", "AutoArmor", "NoFall",
        ),
        modulesToDisable = listOf("AimAssist", "GhostKillAura", "Speed"),
        multiDeployFamilies = setOf("autototem"),
        humanRotations = false,
        rotationJitter = 0.0f,
    );

    companion object {
        fun bySlug(raw: String): AutoConfigProfileId? =
            entries.find { it.slug.equals(raw.trim(), ignoreCase = true) || it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

internal data class AutoConfigRecommendation(
    val profileId: AutoConfigProfileId,
    val reason: String,
    val honestyNote: String,
    val advisories: List<String>,
)

internal data class AutoConfigUndoSnapshot(
    val previouslyEnabledModules: Set<String>,
    val multiDeployStates: Map<String, Boolean>,
    val humanRotations: Boolean,
    val rotationJitter: Float,
    val previousActiveProfileId: AutoConfigProfileId?,
)

internal data class AutoConfigApplyResult(
    val applied: Boolean,
    val profileId: AutoConfigProfileId,
    val enabledCount: Int,
    val disabledCount: Int,
    val canUndo: Boolean,
    val message: String,
)

internal data class AutoConfigUndoResult(
    val restored: Boolean,
    val restoredModuleCount: Int,
    val message: String,
)

internal data class ConflictResolutionPlan(
    val resource: ConflictMonitor.Resource,
    val keptModule: String,
    val modulesToDisable: List<String>,
)

internal data class ConflictResolutionResult(
    val resolved: Boolean,
    val keptModules: List<String>,
    val disabledModules: List<String>,
    val clearedMeteorKeybinds: Int = 0,
    val message: String,
)

/**
 * Pure conflict-resolution planner shared by ClickGUI, REST, and CLI.
 */
internal object ConflictResolutionEngine {

    private const val BARITONE_NAME = "Baritone"

    private fun engineRank(moduleName: String): Int = when {
        moduleName == BARITONE_NAME -> 0
        moduleName.endsWith(" - Script") -> 6
        moduleName.endsWith(" - Wurst") -> 4
        moduleName.endsWith(" - Meteor") -> 3
        else -> 1
    }

    fun planResolution(
        conflict: ConflictMonitor.Conflict,
        keepModule: String?,
    ): ConflictResolutionPlan {
        val candidates = conflict.modules
        val kept = when {
            !keepModule.isNullOrBlank() && candidates.any { it.equals(keepModule, ignoreCase = true) } ->
                candidates.first { it.equals(keepModule, ignoreCase = true) }
            candidates.contains(BARITONE_NAME) -> BARITONE_NAME
            else -> candidates.minWith(compareBy<String>({ engineRank(it) }, { it }))
        }
        val toDisable = candidates.filter { it != kept && it != BARITONE_NAME }
        return ConflictResolutionPlan(
            resource = conflict.resource,
            keptModule = kept,
            modulesToDisable = toDisable,
        )
    }

    fun planAllResolutions(conflicts: List<ConflictMonitor.Conflict>): List<ConflictResolutionPlan> =
        conflicts.map { planResolution(it, keepModule = null) }

    fun applyResolution(resource: ConflictMonitor.Resource, keepModule: String?): ConflictResolutionResult {
        val conflict = ConflictMonitor.conflicts.firstOrNull { it.resource == resource }
            ?: return ConflictResolutionResult(
                resolved = false,
                keptModules = emptyList(),
                disabledModules = emptyList(),
                message = "No active ${resource.displayName} conflict found.",
            )
        val plan = planResolution(conflict, keepModule)
        val disabled = disableModules(plan.modulesToDisable)
        ConflictMonitor.evaluate()
        return ConflictResolutionResult(
            resolved = disabled.isNotEmpty(),
            keptModules = listOf(plan.keptModule),
            disabledModules = disabled,
            message = if (disabled.isNotEmpty()) {
                "Kept ${plan.keptModule} and turned off ${disabled.joinToString(", ")}."
            } else {
                "Nothing to disable for ${resource.displayName}."
            },
        )
    }

    fun applyAllResolutions(): ConflictResolutionResult {
        val plans = planAllResolutions(ConflictMonitor.conflicts)
        val allToDisable = plans.flatMapTo(LinkedHashSet()) { it.modulesToDisable }
        val kept = plans.mapTo(LinkedHashSet()) { it.keptModule }.toList()
        val disabled = disableModules(allToDisable.toList())
        val clearedBinds = clearDuplicateMeteorKeybinds()
        ConflictMonitor.evaluate()
        val resolved = disabled.isNotEmpty() || clearedBinds > 0
        val message = buildString {
            if (disabled.isNotEmpty()) {
                append("Resolved conflicts by turning off ${disabled.size} module(s): ${disabled.joinToString(", ")}.")
            }
            if (clearedBinds > 0) {
                if (isNotEmpty()) append(' ')
                append("Cleared $clearedBinds duplicate Meteor keybind(s).")
            }
            if (isEmpty()) {
                append("No active module or keybind conflicts to fix.")
            }
        }
        return ConflictResolutionResult(
            resolved = resolved,
            keptModules = kept,
            disabledModules = disabled,
            clearedMeteorKeybinds = clearedBinds,
            message = message,
        )
    }

    fun clearDuplicateMeteorKeybinds(): Int {
        val doubleToggles = ConflictMonitor.keybindConflicts.filter { it.togglesTwice }
        if (doubleToggles.isEmpty()) return 0

        var cleared = 0
        val targetTitles = doubleToggles
            .flatMap { it.bindings }
            .filter { it.endsWith(" - Meteor (Meteor bind)") }
            .map { it.removeSuffix(" - Meteor (Meteor bind)") }
            .toSet()

        runCatching {
            for (meteorMod in Modules.get().getAll()) {
                if (meteorMod.title in targetTitles && meteorMod.keybind.isSet) {
                    meteorMod.keybind.set(true, -1, 0)
                    cleared++
                }
            }
        }.onFailure {
            logger.warn("[AutoConfigurator] Failed to clear duplicate Meteor keybinds", it)
        }
        return cleared
    }

    private fun disableModules(names: List<String>): List<String> {
        val disabled = mutableListOf<String>()
        for (name in names) {
            val mod = ModuleManager[name] ?: continue
            if (mod.enabled) {
                mod.enabled = false
                disabled += mod.name
            }
        }
        return disabled
    }
}

/**
 * Pure, unit-testable state machine for applying and undoing Automatic Configurator setups.
 */
internal class AutoConfigStateHarness(
    private val allKnownModules: () -> Set<String>,
    private val isModuleEnabled: (String) -> Boolean,
    private val setModuleEnabled: (String, Boolean) -> Unit,
    private val listMultiDeployFamilies: () -> Map<String, Boolean>,
    private val setFamilyMultiDeploy: (String, Boolean) -> Unit,
    private val getRotationConfig: () -> Pair<Boolean, Float>,
    private val setRotationConfig: (Boolean, Float) -> Unit,
) {
    @Volatile
    var activeProfileId: AutoConfigProfileId? = null
        private set

    @Volatile
    private var undoSnapshot: AutoConfigUndoSnapshot? = null

    val canUndo: Boolean
        get() = undoSnapshot != null

    fun apply(profileId: AutoConfigProfileId): AutoConfigApplyResult {
        val known = allKnownModules()
        val previouslyEnabled = known.filterTo(LinkedHashSet()) { isModuleEnabled(it) }
        val (prevSmooth, prevJitter) = getRotationConfig()
        undoSnapshot = AutoConfigUndoSnapshot(
            previouslyEnabledModules = previouslyEnabled,
            multiDeployStates = listMultiDeployFamilies(),
            humanRotations = prevSmooth,
            rotationJitter = prevJitter,
            previousActiveProfileId = activeProfileId,
        )

        val currentFamilies = listMultiDeployFamilies()
        for (familyId in currentFamilies.keys) {
            setFamilyMultiDeploy(familyId, familyId in profileId.multiDeployFamilies)
        }

        var disabledCount = 0
        for (modName in profileId.modulesToDisable) {
            if (modName in known && isModuleEnabled(modName)) {
                setModuleEnabled(modName, false)
                disabledCount++
            }
        }

        var enabledCount = 0
        for (modName in profileId.modulesToEnable) {
            if (modName in known && !isModuleEnabled(modName)) {
                setModuleEnabled(modName, true)
                enabledCount++
            }
        }

        setRotationConfig(profileId.humanRotations, profileId.rotationJitter)
        activeProfileId = profileId

        return AutoConfigApplyResult(
            applied = true,
            profileId = profileId,
            enabledCount = enabledCount,
            disabledCount = disabledCount,
            canUndo = true,
            message = "Applied '${profileId.title}' (+$enabledCount enabled, -$disabledCount disabled). Click Undo anytime to revert.",
        )
    }

    fun undo(): AutoConfigUndoResult {
        val snap = undoSnapshot ?: return AutoConfigUndoResult(
            restored = false,
            restoredModuleCount = 0,
            message = "No previous setup snapshot available to undo.",
        )
        val known = allKnownModules()
        var changed = 0
        for (modName in known) {
            val shouldBeEnabled = modName in snap.previouslyEnabledModules
            if (isModuleEnabled(modName) != shouldBeEnabled) {
                setModuleEnabled(modName, shouldBeEnabled)
                changed++
            }
        }
        for ((familyId, multi) in snap.multiDeployStates) {
            setFamilyMultiDeploy(familyId, multi)
        }
        setRotationConfig(snap.humanRotations, snap.rotationJitter)
        activeProfileId = snap.previousActiveProfileId
        undoSnapshot = null

        return AutoConfigUndoResult(
            restored = true,
            restoredModuleCount = changed,
            message = "Restored your previous configuration ($changed module state(s) reverted).",
        )
    }
}

/**
 * Unified, plain-English Automatic Configurator bridging ServerContext, OpSec,
 * Protocol translation, Interconnect families, and ConflictMonitor.
 */
internal object AutoConfigurator {

    private val ANARCHY_HOST_HINTS = listOf("2b2t", "9b9t", "6b6t", "0b0t", "constantiam", "anarchy")

    private val liveHarness = AutoConfigStateHarness(
        allKnownModules = { ModuleManager.mapTo(LinkedHashSet()) { it.name } },
        isModuleEnabled = { name -> ModuleManager[name]?.enabled == true },
        setModuleEnabled = { name, on -> ModuleManager[name]?.let { it.enabled = on } },
        listMultiDeployFamilies = {
            InterconnectManager.getAllFamilies().associate { it.id to it.multiDeploy }
        },
        setFamilyMultiDeploy = { id, on -> InterconnectManager.setMultiDeploy(id, on) },
        getRotationConfig = { UniversalRotationBridge.humanSmoothingEnabled to UniversalRotationBridge.jitterAmount },
        setRotationConfig = { smooth, jitter ->
            UniversalRotationBridge.humanSmoothingEnabled = smooth
            UniversalRotationBridge.jitterAmount = jitter
        },
    )

    val activeProfileId: AutoConfigProfileId?
        get() = liveHarness.activeProfileId

    val canUndo: Boolean
        get() = liveHarness.canUndo

    fun recommend(
        context: ServerContextSnapshot = ServerObserver.serverContext,
        conflictCount: Int = ConflictMonitor.conflicts.size,
    ): AutoConfigRecommendation {
        val ac = context.detectedAntiCheat?.trim().orEmpty()
        val endpointLower = context.endpointKey.lowercase(Locale.ROOT)
        val isAnarchy = ac.equals("Anarchy", ignoreCase = true) ||
            ANARCHY_HOST_HINTS.any { endpointLower.contains(it) }
        val hasStrictAc = ac.isNotEmpty() &&
            !ac.equals("Vanilla", ignoreCase = true) &&
            !ac.equals("Anarchy", ignoreCase = true)

        val (profileId, reason) = when {
            context.isSingleplayer -> AutoConfigProfileId.SURVIVAL_HELPER to
                "You're in Singleplayer — enabling helpful survival & utility tools without PvP clutter."
            context.officialAccount && context.hardenedLockActive -> AutoConfigProfileId.VANILLA_PLUS to
                "Official account on a hardened anti-cheat server — keeping setup passive and vanilla-blended."
            isAnarchy -> AutoConfigProfileId.ANARCHY_FULL to
                "Anarchy environment detected (${context.endpointKey.ifBlank { "Anarchy" }}) — full anarchy combat & utility kit ready."
            hasStrictAc || context.posture == ServerPosture.HARDENED_ANTICHEAT -> AutoConfigProfileId.STRICT_PVP to
                "Detected anti-cheat (${ac.ifBlank { context.posture.displayName }}) — recommending conservative single-engine combat with smoothed rotations."
            else -> AutoConfigProfileId.VANILLA_PLUS to
                "No specialized server profile detected — recommending Everyday Vanilla+ as a clean, safe starting point."
        }

        val advisories = buildList {
            if (context.officialAccount) {
                add("Official Microsoft/Mojang account active — OpSec stays in Vanilla Blend mode.")
            }
            if (context.protocol.isTranslated) {
                add(
                    "Cross-version translation active (${context.protocol.activeVersionName}) — " +
                        "ProtocolCompatGuard & ProtocolAutoAdapter are recommended.",
                )
            }
            if (conflictCount > 0) {
                add("$conflictCount active module conflict(s) detected — use Fix All Conflicts below.")
            }
        }

        return AutoConfigRecommendation(
            profileId = profileId,
            reason = reason,
            honestyNote = profileId.honestyNote,
            advisories = advisories,
        )
    }

    fun applyProfile(profileId: AutoConfigProfileId): AutoConfigApplyResult {
        val result = liveHarness.apply(profileId)
        ConflictMonitor.evaluate()
        logger.info("[AutoConfigurator] {}", result.message)
        return result
    }

    fun applyRecommended(): AutoConfigApplyResult = applyProfile(recommend().profileId)

    fun undo(): AutoConfigUndoResult {
        val result = liveHarness.undo()
        ConflictMonitor.evaluate()
        logger.info("[AutoConfigurator] {}", result.message)
        return result
    }

    fun currentContextSummary(): String {
        val ctx = ServerObserver.serverContext
        val env = when {
            ctx.isSingleplayer -> "Singleplayer"
            ctx.endpointKey.isNotBlank() -> ctx.endpointKey.substringBefore(':')
            else -> "Menus / Not Connected"
        }
        val acct = if (ctx.officialAccount || OpSecPolicy.isOfficialAuthenticatedAccount()) {
            "Official Account"
        } else {
            "Offline / Alt"
        }
        val ac = ctx.detectedAntiCheat?.takeIf { it.isNotBlank() } ?: ctx.posture.displayName
        return "$env · $acct · $ac"
    }
}

internal object AutoConfigCommandRegistrar {

    fun registerOn(scope: CmdLiteralScope, say: (Component) -> Unit) = with(scope) {
        literal("autoconfig", aliases = listOf("setup", "wizard")) {
            exec {
                reportRecommendation(say)
                1
            }
            literal("recommend") {
                exec {
                    reportRecommendation(say)
                    1
                }
            }
            literal("apply") {
                exec {
                    val res = AutoConfigurator.applyRecommended()
                    say(regular("[AutoConfig] ${res.message}"))
                    1
                }
                argument("profile", ClientStringArgumentType.word()) { profileArg ->
                    exec { ctx ->
                        val raw = ctx.get(profileArg)
                        val profile = AutoConfigProfileId.bySlug(raw)
                        if (profile == null) {
                            val valid = AutoConfigProfileId.entries.joinToString(", ") { it.slug }
                            say(warning("[AutoConfig] Unknown setup '$raw'. Valid setups: $valid"))
                            return@exec 1
                        }
                        val res = AutoConfigurator.applyProfile(profile)
                        say(regular("[AutoConfig] ${res.message}"))
                        1
                    }
                }
            }
            literal("undo") {
                exec {
                    val res = AutoConfigurator.undo()
                    say(if (res.restored) regular("[AutoConfig] ${res.message}") else warning("[AutoConfig] ${res.message}"))
                    1
                }
            }
            literal("fix-conflicts", aliases = listOf("fixconflicts")) {
                exec {
                    val res = ConflictResolutionEngine.applyAllResolutions()
                    say(regular("[AutoConfig] ${res.message}"))
                    1
                }
            }
        }
    }

    private fun reportRecommendation(say: (Component) -> Unit) {
        val rec = AutoConfigurator.recommend()
        say(regular("=== MeteorBounce Quick Setup ==="))
        say(regular("Context: ").append(variable(AutoConfigurator.currentContextSummary())))
        say(regular("Recommended: ").append(variable("${rec.profileId.title} (${rec.profileId.slug})")))
        say(regular("Why: ${rec.reason}"))
        for (adv in rec.advisories) {
            say(warning("Note: $adv"))
        }
        say(regular("Run ").append(variable(".mb autoconfig apply")).append(regular(" or open Quick Setup in ClickGUI.")))
    }
}
