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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseCounters
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import baritone.api.BaritoneAPI
import baritone.api.IBaritone
import baritone.api.event.events.PathEvent
import baritone.api.event.listener.AbstractGameEventListener
import baritone.api.pathing.goals.Goal
import baritone.api.pathing.goals.GoalBlock
import baritone.api.pathing.goals.GoalNear
import baritone.api.pathing.goals.GoalXZ
import baritone.api.pathing.goals.GoalYLevel
import baritone.api.utils.BlockOptionalMeta
import baritone.api.utils.SettingsUtil
import baritone.api.utils.interfaces.IGoalRenderPos
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.bridge.FailureLogThrottle
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Player
import java.nio.file.Path
import kotlin.math.sqrt

/**
 * Which Baritone is in use. The bundled fork is always present (nested in the jar) and steps aside
 * when the user installs standalone Baritone, so a standalone install wins.
 */
internal fun detectSource(isLoaded: (String) -> Boolean): BaritoneStatus.Source = when {
    isLoaded("baritone") -> BaritoneStatus.Source.STANDALONE
    isLoaded("baritone-meteor") -> BaritoneStatus.Source.BUNDLED
    else -> BaritoneStatus.Source.NONE
}

/** Null when every block id exists, else why the list is rejected. */
internal fun validateBlocks(blocks: List<String>, exists: (String) -> Boolean): String? {
    if (blocks.isEmpty()) return "no blocks given"
    return blocks.firstOrNull { !exists(it) }?.let { "unknown block '$it'" }
}

/**
 * The only way MeteorBounce talks to Baritone. Everything Baritone-typed lives in [Api], which is
 * loaded only when Baritone is installed, so a missing Baritone leaves every action returning
 * false and [status] reporting why.
 */
@Suppress("TooManyFunctions") // the single facade over Baritone's API
object BaritoneService : EventListener {

    const val OWNER_USER = "user"

    private const val OPSEC_LOCK_ERROR =
        "blocked by OpSec Hardened-AC lock (run .mb opsec override on to unlock)"
    private const val FAILURE_SHOWN_MS = 10_000L
    private const val MAX_NEAR_GOAL_RADIUS = 64

    /** displayName0() of Meteor's pause process in BaritonePathManager */
    private const val METEOR_PAUSE_PROCESS = "Meteor Client"

    /** Owners that act for the person at the keyboard: their tasks override modules driving Baritone */
    private val USER_OWNERS = setOf(OWNER_USER, "screen", "queue")

    /** Stops modules of other engines that would immediately restart their own task. */
    internal var takeOver: () -> Unit = {}

    val source: BaritoneStatus.Source = detectSource(FabricLoader.getInstance()::isModLoaded)

    /** Mod id of the Baritone in use: "baritone-meteor" (bundled) or "baritone" (the user's own). */
    val modId: String? = when (source) {
        BaritoneStatus.Source.BUNDLED -> "baritone-meteor"
        BaritoneStatus.Source.STANDALONE -> "baritone"
        BaritoneStatus.Source.NONE -> null
    }

    val version: String? = modId?.let { id ->
        FabricLoader.getInstance().getModContainer(id).map { it.metadata.version.friendlyString }.orElse(null)
    }

    /** Set when Baritone is installed but its API could not be used. */
    @Volatile
    private var loadFailure: String? = null

    val available: Boolean
        get() = source != BaritoneStatus.Source.NONE && loadFailure == null

    @Volatile
    var status: BaritoneStatus = initialStatus()
        private set

    /** Tasks run one after another by [BaritoneEvents] */
    val queue = BaritoneTaskQueue()

    /** The task we started most recently, used to describe and attribute it. */
    private data class StartedTask(
        val process: BaritoneProcess,
        val goalText: String,
        val owner: String,
        val mineBlocks: List<String> = emptyList(),
        val mineBaseline: Int = 0,
        val mineTarget: Int? = null
    )

    @Volatile
    private var started: StartedTask? = null

    /** The blocks the running mine task asked for (empty when not mining). */
    internal val miningBlocks: List<String>
        get() = started?.takeIf { it.process == BaritoneProcess.MINE }?.mineBlocks.orEmpty()

    /** Monotonically incremented each time a new task starts (used by Cruise to detect new tasks after disengage). */
    @Volatile
    internal var taskEpoch: Long = 0L
        private set

    /** Why the current task failed (path calculation); shown in the status and drives FAILED transitions */
    @Volatile
    private var lastFailure: String? = null

    /** Why the most recent action was refused (bad input, no Baritone); never affects the running task */
    @Volatile
    var lastActionError: String? = null
        private set

    internal fun clearLastActionError() {
        lastActionError = null
    }

    @Volatile
    private var lastFailureAt = 0L

    /** Baritone sent AT_GOAL since the current task started */
    @Volatile
    private var reachedGoal = false

    /** Explicitly stopped via [stop]; cleared when a new task starts or once observed on an IDLE snapshot */
    @Volatile
    private var explicitlyStopped = false

    /** Who holds a pause; filled in by [BaritonePauseArbiter]. */
    internal var pausedBy: () -> List<String> = { emptyList() }

    /** Owner of a task we did not start; filled in by [BaritoneEngineLinks]. */
    internal var externalOwner: () -> String? = { null }

    private fun initialStatus() = when (source) {
        BaritoneStatus.Source.NONE -> BaritoneStatus.unavailable("not installed")
        else -> BaritoneStatus.IDLE.copy(available = true, source = source)
    }

    /** Temporarily forces allowBreak=false and allowPlace=false via the highest-priority RuleOverrides walkOnly layer. */
    internal class WalkOnlyGuard(
        private val applyLayer: (Map<String, (String) -> String>) -> Unit,
    ) {
        @Volatile
        private var active = false

        val isActive: Boolean
            @Synchronized get() = active

        @Synchronized
        fun engage() {
            active = true
            applyLayer(WALK_ONLY_OVERRIDES)
        }

        @Synchronized
        fun clear() {
            if (!active) return
            active = false
            applyLayer(emptyMap())
        }

        internal companion object {
            val WALK_ONLY_OVERRIDES: Map<String, (String) -> String> = mapOf(
                "allowBreak" to { "false" },
                "allowPlace" to { "false" },
            )
        }
    }

    private val walkOnlyGuard = WalkOnlyGuard { overrides ->
        RuleOverrides.setLayer(RuleOverrides.WALK_ONLY_LAYER, overrides)
        RuleOverrides.reconcile()
    }

    internal val isWalkOnlyActive: Boolean
        get() = walkOnlyGuard.isActive

    // Actions ------------------------------------------------------------------------------------

    fun goto(
        goal: BaritoneGoal,
        owner: String = OWNER_USER,
        allowSmartUpgrade: Boolean = true,
        walkOnly: Boolean = false,
    ): Boolean {
        if (OpSecHardenedLock.isLocked) return fail("goto", OPSEC_LOCK_ERROR)
        if (!walkOnly && allowSmartUpgrade && ModuleBaritone.SmartSettings.autoUpgradeGoto &&
            owner in USER_OWNERS && SmartAutomation.allows(SmartFeature.SMART_TRAVEL)
        ) {
            val started = SmartTravelCoordinator.travel(goal, owner, report = true)
            // travel() also returns true for its ground fallback: only a flight it launched is marked
            if (started && SmartTravelCoordinator.flightLaunched && SmartAutomation.masterOn) {
                SmartTravelCoordinator.automationFlight = true
            }
            return started
        }
        return act("goto", BaritoneProcess.GOTO, goal.describe(), owner, walkOnly = walkOnly) {
            if (!walkOnly) {
                when (goal) {
                    is BaritoneGoal.Block -> BoatPilot.prepareSearch(goal.x, goal.z)
                    is BaritoneGoal.XZ -> BoatPilot.prepareSearch(goal.x, goal.z)
                    is BaritoneGoal.Y -> Unit
                }
            }
            Api.goto(goal)
        }
    }

    internal fun normalizeNearRadius(radius: Int): Int = radius.coerceIn(1, MAX_NEAR_GOAL_RADIUS)

    internal fun gotoNear(
        x: Int,
        y: Int,
        z: Int,
        radius: Int,
        owner: String = OWNER_USER,
        walkOnly: Boolean = false,
    ): Boolean {
        if (OpSecHardenedLock.isLocked) return fail("goto", OPSEC_LOCK_ERROR)
        val clampedRadius = normalizeNearRadius(radius)
        return act("goto", BaritoneProcess.GOTO, "$x $y $z (r=$clampedRadius)", owner, walkOnly = walkOnly) {
            if (!walkOnly) {
                BoatPilot.prepareSearch(x, z)
            }
            Api.gotoNear(x, y, z, clampedRadius)
        }
    }

    fun smartTravel(goal: BaritoneGoal, owner: String = OWNER_USER): Boolean {
        if (OpSecHardenedLock.isLocked) return fail("smartTravel", OPSEC_LOCK_ERROR)
        return SmartTravelCoordinator.travel(goal, owner)
    }

    /** [count] 0 mines until stopped. [blocks] are block ids such as "diamond_ore". */
    fun mine(blocks: List<String>, count: Int, owner: String = OWNER_USER): Boolean {
        return act("mine", BaritoneProcess.MINE, blocks.joinToString(), owner, validate = {
            validateBlocks(blocks, ::blockExists)
        }, task = {
            StartedTask(
                BaritoneProcess.MINE, blocks.joinToString(), owner,
                mineBlocks = blocks,
                mineBaseline = countDrops(blocks),
                mineTarget = count.takeIf { it > 0 }
            )
        }) { Api.mine(blocks, count) }
    }

    fun follow(playerName: String, owner: String = OWNER_USER): Boolean =
        act("follow", BaritoneProcess.FOLLOW, playerName, owner, validate = {
            val present = mc.level?.players()?.any { it.gameProfile.name.equals(playerName, ignoreCase = true) } == true
            if (present) null else "no player named $playerName nearby"
        }) { Api.follow(playerName) }

    fun explore(owner: String = OWNER_USER): Boolean =
        act("explore", BaritoneProcess.EXPLORE, "around you", owner) { Api.explore() }

    fun farm(range: Int, owner: String = OWNER_USER): Boolean =
        act("farm", BaritoneProcess.FARM, if (range > 0) "within $range" else "nearby", owner) {
            Api.farm(range)
        }

    /** Flies to (x, z) with an elytra (Baritone's elytra autopilot; needs an elytra and fireworks). */
    fun elytra(x: Int, z: Int, owner: String = OWNER_USER, targetY: Int? = null): Boolean {
        lastActionError = null
        if (OpSecHardenedLock.isLocked) return fail("elytra", OPSEC_LOCK_ERROR)
        if (owner in USER_OWNERS) takeOver()
        ElytraPilot.start(x, z, owner, targetY)?.let { return fail("elytra", it) }
        // Only once the flight has started: stop stale ground/boat/Tungsten/walkOnly state
        walkOnlyGuard.clear()
        started = null
        TungstenEngine.onNewBaritoneTask()
        BoatPilot.stop()
        if (available) guarded("stop") { Api.stop() }
        // Every flight starts here: a new one never inherits the mark of the one before it. Only once
        // it has started: a refused start leaves the flight in the air, and its mark, as they were
        SmartTravelCoordinator.automationFlight = false
        lastFailure = null
        reachedGoal = false
        explicitlyStopped = false
        taskEpoch++
        logger.info("[Baritone] {} {} {} (by {})", BaritoneProcess.ELYTRA.label, x, z, owner)
        return true
    }

    /** Baritone's own elytra process is flying (it should not be: MeteorBounce's pilot flies) */
    internal fun baritoneElytraActive(): Boolean = available && guarded("status") { Api.elytraActive() } == true

    /** Builds [schematic] at the player's feet. */
    fun build(schematic: Path, owner: String = OWNER_USER): Boolean =
        act("build", BaritoneProcess.BUILD, schematic.fileName.toString(), owner) { Api.build(schematic) }

    /**
     * Stops stale pilots and Tungsten's standalone target before replacing the active task.
     * Overridable in unit tests.
     */
    internal var prepareNewTask: (owner: String) -> Unit = { taskOwner ->
        TungstenEngine.onNewBaritoneTask()
        BoatPilot.stop()
        if (taskOwner != ElytraPilot.OWNER && taskOwner != SmartTravelCoordinator.OWNER) {
            SmartTravelCoordinator.cancel()
            ElytraPilot.requestLand("replaced")
        }
    }

    /**
     * Ends what drives beside Baritone's own pathing: the pending final walk, the elytra pilot (it lands; its
     * own stop is not turned back on it), the boat pilot and Tungsten. None of it needs Baritone. A property
     * so the unit tests, which have no client, can watch it.
     */
    internal var stopDrivers: (owner: String) -> Unit = { owner ->
        if (owner != ElytraPilot.OWNER) SmartTravelCoordinator.cancel()
        if (owner != ElytraPilot.OWNER) ElytraPilot.requestLand("stopped")
        BoatPilot.stop()
        TungstenEngine.onBaritoneStopped()
    }

    /**
     * Stops the task and everything that drives for it. The pilots and Tungsten also fly and walk without
     * Baritone, so they are stopped whether or not it is there; only Baritone's own part needs it.
     */
    fun stop(owner: String = OWNER_USER) {
        val baritone = available
        if (baritone && owner in USER_OWNERS) takeOver()
        reachedGoal = false
        lastFailure = null
        explicitlyStopped = true
        if (owner != ElytraPilot.OWNER) started = null
        stopDrivers(owner)
        walkOnlyGuard.clear()
        if (!baritone) return
        guarded("stop") { Api.stop() }
        logger.info("[Baritone] Stopped by {}", owner)
    }

    /** Baritone's waypoints in the current world: name to position. */
    fun waypoints(): List<Pair<String, BlockPos>> =
        if (available) guarded("waypoints") { Api.waypoints() } ?: emptyList() else emptyList()

    // Settings -----------------------------------------------------------------------------------

    fun settingNames(): List<String> =
        if (available) guarded("settings") { Api.settingNames() } ?: emptyList() else emptyList()

    fun getSetting(name: String): String? =
        if (available) guarded("getSetting") { Api.getSetting(name) } else null

    fun setSetting(name: String, value: String): Result<Unit> {
        if (!available) return Result.failure(IllegalStateException(status.headline()))
        return runCatching { Api.setSetting(name, value) }
    }

    /** The next [limit] positions of the path Baritone is walking (empty when idle) */
    fun upcomingPath(limit: Int): List<BlockPos> =
        if (!available) emptyList() else runCatching { Api.upcomingPath(limit) }.getOrDefault(emptyList())

    /** Plans the current segment again, when that is safe (not mid-jump) */
    fun replanIfSafe() {
        if (OpSecHardenedLock.isLocked) return
        if (available) runCatching { Api.replanIfSafe() }
    }

    // Internals ----------------------------------------------------------------------------------

    @Suppress("LongParameterList")
    /**
     * Runs on the game thread just before a task goes to Baritone, with the blocks a mine task asks
     * for (the rules rebuild the danger field and let those blocks be broken)
     */
    @Volatile
    internal var beforeTask: (mineBlocks: List<String>) -> Unit = {}

    private inline fun act(
        name: String,
        process: BaritoneProcess,
        goalText: String,
        owner: String,
        walkOnly: Boolean = false,
        validate: () -> String? = { null },
        task: () -> StartedTask = { StartedTask(process, goalText, owner) },
        crossinline action: () -> Boolean
    ): Boolean {
        lastActionError = null
        val refusal = when {
            OpSecHardenedLock.isLocked -> OPSEC_LOCK_ERROR
            !available -> status.unavailableReason ?: "unavailable"
            mc.player == null -> "not in a world"
            else -> validate()
        }
        if (refusal != null) return fail(name, refusal)
        // Only a task that is going to start may switch off the modules driving Baritone
        if (owner in USER_OWNERS) takeOver()

        val next = task()
        prepareNewTask(owner)
        val wasWalkOnly = walkOnlyGuard.isActive
        if (walkOnly) walkOnlyGuard.engage()
        // The first search of a task reads a danger field built for where the player stands now
        beforeTask(next.mineBlocks)
        val ok = guarded(name) { action() } ?: false
        if (ok) {
            if (!walkOnly) walkOnlyGuard.clear()
            started = next
            lastFailure = null
            reachedGoal = false
            explicitlyStopped = false
            taskEpoch++
            logger.info("[Baritone] {} {} (by {})", process.label, goalText, owner)
        } else {
            if (walkOnly && !wasWalkOnly) walkOnlyGuard.clear()
            if (lastActionError == null) {
                fail(name, "Baritone rejected the task")
            }
        }
        return ok
    }

    /** What Baritone itself is doing, before the elytra pilot's flight is laid over the status */
    @Volatile
    internal var rawProcess: BaritoneProcess = BaritoneProcess.IDLE
        private set

    /** The pilot's flight ended: reached the goal, or short of it with [failure] (null and not reached = cancelled) */
    internal fun pilotFinished(reached: Boolean, failure: String?) {
        reachedGoal = reached
        lastFailure = failure
        if (failure != null) lastFailureAt = System.currentTimeMillis()
        SmartTravelCoordinator.onElytraEnded(reached, failure)
    }

    /** While the elytra pilot flies, the status shows its flight (even while Baritone walks to a take-off spot) */
    private fun withPilot(base: BaritoneStatus): BaritoneStatus {
        val pilot = ElytraPilot.status() ?: return base
        return base.copy(
            available = true, process = BaritoneProcess.ELYTRA, goalText = "${pilot.goal.x} ${pilot.goal.z}", goal = pilot.goal,
            distance = pilot.distance, etaTicks = null, progress = null, owner = pilot.owner, pathLength = null,
            phase = pilot.phase.label, explicitlyStopped = false,
        )
    }

    /** Refuses an action; the reason goes to [lastActionError], never to the running task's status. */
    private fun fail(action: String, reason: String): Boolean {
        lastActionError = reason
        logger.info("[Baritone] {} failed: {}", action, reason)
        return false
    }

    private fun blockExists(id: String): Boolean {
        val key = Identifier.tryParse(if (':' in id) id else "minecraft:$id") ?: return false
        return BuiltInRegistries.BLOCK.containsKey(key)
    }

    private inline fun <T> guarded(name: String, block: () -> T): T? = try {
        block()
    } catch (e: LinkageError) {
        loadFailure = "failed to load (${e.javaClass.simpleName})"
        status = BaritoneStatus.unavailable(loadFailure!!)
        logger.error("[Baritone] API unusable, disabling the integration", e)
        null
    } catch (e: Exception) {
        if (FailureLogThrottle.shouldLog("baritone:$name")) logger.warn("[Baritone] {} failed", name, e)
        lastActionError = e.message ?: e.javaClass.simpleName
        null
    }

    /** Items in the inventory that mining [blocks] drops, matched the way Baritone counts them. */
    private fun countDrops(blocks: List<String>): Int = guarded("countDrops") { Api.countDrops(blocks) } ?: 0

    internal fun onPathFailed() {
        lastFailure = "No path found"
        lastFailureAt = System.currentTimeMillis()
    }

    internal fun didCalcFailRecently(withinMs: Long = 1200L): Boolean =
        lastFailure == "No path found" && (System.currentTimeMillis() - lastFailureAt) in 0L..withinMs

    /** A new path calculation: earlier failures and sub-goal arrivals (each mined ore) no longer count */
    internal fun onPathStarted() {
        CruiseCounters.replans.incrementAndGet()
        lastFailure = null
        reachedGoal = false
    }

    internal fun onAtGoal() {
        lastFailure = null
        reachedGoal = true
    }

    internal fun overlayStandalone(
        base: BaritoneStatus,
        standaloneActive: Boolean,
        goalText: String?,
        goalPos: BlockPos?,
        distance: Double?,
        fallbackOwner: String?,
    ): BaritoneStatus {
        if (!standaloneActive || base.process != BaritoneProcess.IDLE) return base
        return base.copy(
            process = BaritoneProcess.GOTO,
            goalText = goalText ?: base.goalText,
            goal = goalPos,
            distance = distance,
            owner = fallbackOwner ?: OWNER_USER,
            reachedGoal = false,
            explicitlyStopped = false,
        )
    }

    private fun snapshot(): BaritoneStatus {
        if (!available) return status
        val raw = guarded("status") { Api.read() } ?: return status
        val standaloneActive = raw.process == BaritoneProcess.IDLE && !ElytraPilot.active && TungstenEngine.isStandaloneActive
        val isIdle = raw.process == BaritoneProcess.IDLE && !standaloneActive
        val task = started?.takeIf { it.process == raw.process || standaloneActive }
        var stopped = false
        var arrived = false
        if (isIdle) {
            started = null
            if (walkOnlyGuard.isActive) walkOnlyGuard.clear()
            stopped = explicitlyStopped
            explicitlyStopped = false
            arrived = reachedGoal
            reachedGoal = false
        }

        val failure = lastFailure?.takeIf {
            !isIdle || System.currentTimeMillis() - lastFailureAt < FAILURE_SHOWN_MS
        }
        val progress = task?.takeIf { it.process == BaritoneProcess.MINE }?.let {
            BaritoneProgress((countDrops(it.mineBlocks) - it.mineBaseline).coerceAtLeast(0), it.mineTarget)
        }
        val owner = when {
            raw.process == BaritoneProcess.IDLE -> null
            task != null -> task.owner
            else -> externalOwner() ?: "Baritone"
        }

        val base = BaritoneStatus(
            available = true,
            unavailableReason = null,
            source = source,
            process = raw.process,
            goalText = task?.goalText ?: raw.goalText,
            goal = raw.goal,
            distance = raw.goal?.let { distanceTo(it, raw.horizontalOnly) },
            etaTicks = raw.etaTicks,
            progress = progress,
            pausedBy = pausedBy() + listOfNotNull(raw.pausedByOther),
            lastFailure = failure,
            owner = owner,
            pathLength = raw.pathLength,
            reachedGoal = arrived,
            explicitlyStopped = stopped,
        )
        if (!standaloneActive) return base
        val standalonePos = TungstenEngine.standaloneGoalPos
        return overlayStandalone(
            base = base,
            standaloneActive = true,
            goalText = TungstenEngine.standaloneGoalText ?: task?.goalText,
            goalPos = standalonePos,
            distance = standalonePos?.let { distanceTo(it, false) },
            fallbackOwner = task?.owner,
        )
    }

    private fun distanceTo(goal: BlockPos, horizontalOnly: Boolean): Double? {
        val player = mc.player ?: return null
        val dx = goal.x + 0.5 - player.x
        val dy = if (horizontalOnly) 0.0 else goal.y - player.y
        val dz = goal.z + 0.5 - player.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!available) return@handler
        if (mc.player != null) guarded("listen") { Api.listen() }
        val old = status
        val base = snapshot()
        rawProcess = base.process
        status = withPilot(base)
        if (OpSecHardenedLock.isLocked) {
            if (queue.isRunning) queue.stop()
            if (base.isActive || status.isActive || baritoneElytraActive()) {
                stop("opsec")
            }
        }
        BaritoneEvents.onSnapshot(old, status)
    }

    /**
     * Leaving a world or changing dimension ends the task: Baritone itself keeps a running process
     * across a dimension change, which would resurface in the new world as an unattributed task.
     */
    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        started = null
        lastFailure = null
        reachedGoal = false
        explicitlyStopped = false
        walkOnlyGuard.clear()
        if (available) {
            guarded("stop") { Api.stop() }
            status = BaritoneStatus.IDLE.copy(available = true, source = source)
        }
    }

    /** What [Api.read] gets from Baritone in one tick. */
    internal data class RawState(
        val process: BaritoneProcess,
        val goalText: String?,
        val goal: BlockPos?,
        val horizontalOnly: Boolean,
        val etaTicks: Int?,
        val pathLength: Int?,
        /** Another client's pause process (Meteor's) is in control */
        val pausedByOther: String? = null
    )

    /** Everything that touches Baritone classes. Loaded on first use only. */
    @Suppress("TooManyFunctions")
    private object Api {

        private var listening: IBaritone? = null

        fun primary(): IBaritone = BaritoneAPI.getProvider().primaryBaritone

        fun listen() {
            val baritone = primary()
            if (listening === baritone) return
            baritone.gameEventHandler.registerEventListener(object : AbstractGameEventListener {
                override fun onPathEvent(event: PathEvent) = when (event) {
                    PathEvent.CALC_FAILED, PathEvent.NEXT_CALC_FAILED -> BaritoneService.onPathFailed()
                    PathEvent.CALC_STARTED -> BaritoneService.onPathStarted()
                    PathEvent.AT_GOAL -> BaritoneService.onAtGoal()
                    else -> {}
                }
            })
            listening = baritone
        }

        fun goto(goal: BaritoneGoal): Boolean {
            val baritone = primary()
            val target: Goal = when (goal) {
                is BaritoneGoal.Block -> GoalBlock(goal.x, goal.y, goal.z)
                is BaritoneGoal.XZ -> GoalXZ(goal.x, goal.z)
                is BaritoneGoal.Y -> GoalYLevel(goal.y)
            }
            baritone.customGoalProcess.setGoalAndPath(target)
            return true
        }

        fun gotoNear(x: Int, y: Int, z: Int, radius: Int): Boolean {
            val baritone = primary()
            baritone.customGoalProcess.setGoalAndPath(GoalNear(BlockPos(x, y, z), radius))
            return true
        }

        fun mine(blocks: List<String>, count: Int): Boolean {
            val baritone = primary()
            baritone.mineProcess.mineByName(count, *blocks.toTypedArray())
            return baritone.mineProcess.isActive
        }

        fun follow(name: String): Boolean {
            val baritone = primary()
            val target = mc.level?.players()?.firstOrNull { it.gameProfile.name.equals(name, ignoreCase = true) }
                ?: return false
            val targetName = target.gameProfile.name
            baritone.followProcess.follow { it is Player && it.gameProfile.name == targetName }
            return true
        }

        fun explore(): Boolean {
            val baritone = primary()
            val player = mc.player ?: return false
            baritone.exploreProcess.explore(player.blockX, player.blockZ)
            return true
        }

        fun elytraSupported(): Boolean = primary().elytraProcess.isLoaded

        fun elytraActive(): Boolean = primary().elytraProcess.isActive

        /** Baritone refuses goals and starting points outside its elytra bounds with IllegalArgumentException */
        fun elytra(x: Int, z: Int): Boolean {
            primary().elytraProcess.pathTo(GoalXZ(x, z))
            return true
        }

        fun farm(range: Int): Boolean {
            val baritone = primary()
            baritone.farmProcess.farm(range)
            return true
        }

        fun build(schematic: Path): Boolean {
            val baritone = primary()
            val player = mc.player ?: return false
            return baritone.builderProcess.build(schematic.fileName.toString(), schematic.toFile(), player.blockPosition())
                .also { if (!it) lastActionError = "could not load ${schematic.fileName}" }
        }

        fun stop() {
            val behavior = primary().pathingBehavior
            if (behavior is baritone.behavior.PathingBehavior) {
                behavior.forceCancel()
            } else {
                behavior.cancelEverything()
            }
        }

        fun countDrops(blocks: List<String>): Int {
            val inventory = mc.player?.inventory ?: return 0
            val selectors = blocks.mapNotNull { runCatching { BlockOptionalMeta(it) }.getOrNull() }
            return (0 until inventory.containerSize).sumOf { slot ->
                val stack = inventory.getItem(slot)
                if (!stack.isEmpty && selectors.any { it.matches(stack) }) stack.count else 0
            }
        }

        fun waypoints(): List<Pair<String, BlockPos>> =
            primary().worldProvider.currentWorld?.waypoints?.allWaypoints.orEmpty()
                .map { it.name to BlockPos(it.location.x, it.location.y, it.location.z) }
                .sortedBy { it.first }

        fun settingNames(): List<String> = BaritoneAPI.getSettings().allSettings
            .filterNot(SettingsUtil::javaOnlySetting)
            .map { it.name }

        fun getSetting(name: String): String? {
            val setting = BaritoneAPI.getSettings().byLowerName[name.lowercase()] ?: return null
            if (SettingsUtil.javaOnlySetting(setting)) return null
            return SettingsUtil.settingValueToString(setting)
        }

        fun upcomingPath(limit: Int): List<BlockPos> {
            val executor = primary().pathingBehavior.current ?: return emptyList()
            return executor.path.positions().drop(executor.position).take(limit).map { BlockPos(it.x, it.y, it.z) }
        }

        fun replanIfSafe() {
            (primary().pathingBehavior as? baritone.behavior.PathingBehavior)?.cancelSegmentIfSafe()
        }

        fun setSetting(name: String, value: String, save: Boolean = true) {
            val settings = BaritoneAPI.getSettings()
            val setting = requireNotNull(settings.byLowerName[name.lowercase()]) { "unknown setting $name" }
            require(!SettingsUtil.javaOnlySetting(setting)) { "$name can only be changed from code" }
            if (value.isBlank() && setting.value is List<*>) {
                // An empty list (restoring a list that was empty): Baritone's parser wants at least one entry
                @Suppress("UNCHECKED_CAST")
                (setting as baritone.api.Settings.Setting<Any>).value = ArrayList<Any>()
            } else {
                // Baritone looks the name up in byLowerName
                SettingsUtil.parseAndApply(settings, setting.name.lowercase(), value)
            }
            if (save) SettingsUtil.save(settings)
        }

        fun read(): RawState {
            val baritone = primary()
            val process = when {
                baritone.mineProcess.isActive -> BaritoneProcess.MINE
                baritone.followProcess.isActive -> BaritoneProcess.FOLLOW
                baritone.exploreProcess.isActive -> BaritoneProcess.EXPLORE
                baritone.farmProcess.isActive -> BaritoneProcess.FARM
                baritone.builderProcess.isActive -> BaritoneProcess.BUILD
                baritone.elytraProcess.isActive -> BaritoneProcess.ELYTRA
                baritone.customGoalProcess.isActive -> BaritoneProcess.GOTO
                baritone.getToBlockProcess.isActive -> BaritoneProcess.GOTO
                baritone.pathingBehavior.isPathing -> BaritoneProcess.CUSTOM
                else -> BaritoneProcess.IDLE
            }
            if (process == BaritoneProcess.IDLE) {
                return RawState(process, null, null, false, null, null)
            }

            // Meteor pauses Baritone through its own process, named "Meteor Client"
            val inControl = baritone.pathingControlManager.mostRecentInControl().orElse(null)
            val pausedByOther = inControl?.displayName()?.takeIf { it == METEOR_PAUSE_PROCESS }?.let { "Meteor" }

            val behavior = baritone.pathingBehavior
            // While a pause process is in control Baritone has no current goal; the task still has one
            val goal = behavior.goal ?: when (process) {
                BaritoneProcess.GOTO -> baritone.customGoalProcess.goal
                else -> null
            }
            val (pos, horizontal) = when (goal) {
                is IGoalRenderPos -> goal.goalPos to false
                is GoalXZ -> BlockPos(goal.x, mc.player?.blockY ?: 64, goal.z) to true
                else -> null to false
            }
            val goalText = when (goal) {
                null -> null
                is GoalXZ -> "${goal.x} ${goal.z}"
                is GoalYLevel -> "y=${goal.level}"
                is IGoalRenderPos -> goal.goalPos.let { "${it.x} ${it.y} ${it.z}" }
                // Composite goals (mining several ores) have no single place to name
                else -> null
            }
            return RawState(
                process = process,
                goalText = goalText,
                goal = pos,
                horizontalOnly = horizontal,
                etaTicks = behavior.estimatedTicksToGoal().map { it.toInt() }.orElse(null),
                pathLength = behavior.path.map { it.length() }.orElse(null),
                pausedByOther = pausedByOther
            )
        }
    }
}
