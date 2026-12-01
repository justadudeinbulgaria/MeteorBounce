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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventState
import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.events.ChunkDeltaUpdateEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.PlayerNetworkMovementTickEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import java.nio.file.Files
import java.nio.file.Path

/** What `POST /tungsten/prediction/trace` reports. */
internal data class TraceStatus(
    val recording: Boolean,
    val name: String?,
    val ticks: Int,
    val truncated: Boolean,
    val scriptTicksLeft: Int,
    val path: String? = null,
    val error: String? = null,
)

/** A stopped recording, written off the game thread by [PredictionTraceRecorder.write]. */
internal class FinishedTrace(val name: String, val lines: List<String>, val ticks: Int, val truncated: Boolean)

/**
 * Spec §9.2 trace recorder: per tick the FINAL_INPUT control and movement yaw, the POST_MOVE state, and on start the
 * mirrored sections within 2 chunks plus the archetype table (sections re-sent on block changes) and the scene's
 * border and fluid currents (re-sent when they change). A scripted input
 * override drives exact per-tick keys from `MovementInputEvent` / `SprintEvent(INPUT)` at FIRST_PRIORITY. Output:
 * `run/prediction-traces/<name>.jsonl`. Game thread only, except [write].
 */
internal object PredictionTraceRecorder : EventListener {
    private val NAME = Regex("[A-Za-z0-9_.-]{1,64}")

    private var session: TraceSession? = null
    private val script = TraceScript()

    override val running: Boolean get() = session != null || script.current != null || script.remainingTicks > 0

    val directory: Path get() = mc.gameDirectory.toPath().resolve("prediction-traces")

    fun status(path: String? = null, error: String? = null) = TraceStatus(
        session != null, session?.name, session?.ticks ?: 0, session?.truncated ?: false, script.remainingTicks, path, error,
    )

    /** Starts a recording; [correction] labels the header (default: the active rotation target's correction). */
    fun start(name: String, correction: String?): TraceStatus {
        val player = mc.player ?: return status(error = "not in a world")
        val level = mc.level ?: return status(error = "not in a world")
        if (!NAME.matches(name)) return status(error = "invalid name '$name'")
        if (session != null) return status(error = "already recording '${session?.name}'")
        val cx = player.blockX shr 4
        val cz = player.blockZ shr 4
        val label = correction ?: RotationManager.activeRotationTarget?.movementCorrection?.name ?: "OFF"
        val header = TraceHeader(
            name, label, level.minY, ((level.height + SECTION_HEIGHT - 1) / SECTION_HEIGHT) * SECTION_HEIGHT, player.id,
            TraceSectionPacker.around(level, cx, cz), TraceSectionPacker.archetypes(),
            TraceSectionPacker.scene(level, player.position()),
        )
        session = TraceSession(name, header, level, cx, cz)
        return status()
    }

    fun stop(): FinishedTrace? {
        val s = session ?: return null
        session = null
        return FinishedTrace(s.name, s.lines.toList(), s.ticks, s.truncated)
    }

    /** Replaces the scripted input; an empty list hands the keys back to the player. */
    fun script(steps: List<TraceScriptStep>): TraceStatus {
        script.replace(steps)
        return status()
    }

    /** Any thread: writes [trace] and returns its path. */
    fun write(trace: FinishedTrace): Path {
        Files.createDirectories(directory)
        val path = directory.resolve("${trace.name}.jsonl")
        Files.write(path, trace.lines)
        return path
    }

    @Suppress("unused")
    private val inputOverride = handler<MovementInputEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) { ev ->
        val step = script.advance() ?: return@handler
        ev.directionalInput = DirectionalInput(step.forward, step.back, step.left, step.right)
        ev.jump = step.jump
        ev.sneak = step.sneak
    }

    @Suppress("unused")
    private val sprintOverride = handler<SprintEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) { ev ->
        if (ev.source != SprintEvent.Source.INPUT) return@handler
        script.current?.let { ev.sprint = it.sprint }
    }

    /** POST_MOVE: the tick's FINAL_INPUT capture (sprint event or Baritone's network-tick fallback) is complete. */
    @Suppress("unused")
    private val postMove = handler<PlayerNetworkMovementTickEvent> { ev ->
        if (ev.state != EventState.POST) return@handler
        val s = session ?: return@handler
        val player = mc.player ?: return@handler
        val control = PredictionInputTracker.currentFinalControl ?: return@handler
        val pre = PredictionInputTracker.preTickStart ?: return@handler
        val prePos = PredictionInputTracker.preTickPos ?: return@handler
        val v = player.deltaMovement
        val post = TracePost(player.x, player.y, player.z, v.x, v.y, v.z, player.onGround())
        s.record(PredictionEpoch.epoch, TraceControl.of(control), PredictionInputTracker.finalYaw, pre, prePos, post)
    }

    @Suppress("unused")
    private val blockChange = handler<BlockChangeEvent> { ev ->
        session?.markDirty(ev.blockPos.x, ev.blockPos.y, ev.blockPos.z)
    }

    @Suppress("unused")
    private val sectionDelta = handler<ChunkDeltaUpdateEvent> { ev ->
        val s = session ?: return@handler
        ev.packet.runUpdates { pos, _ -> s.markDirty(pos.x, pos.y, pos.z) }
    }

    /** Leaving the world ends the recording; what was buffered is still written. */
    @Suppress("unused")
    private val worldChange = handler<WorldChangeEvent> { stopAndWrite() }

    @Suppress("unused")
    private val disconnect = handler<DisconnectEvent> { stopAndWrite() }

    private fun stopAndWrite() {
        script.replace(emptyList())
        stop()?.let { trace -> Thread({ runCatching { write(trace) } }, "prediction-trace-writer").start() }
    }

    private const val SECTION_HEIGHT = 16
}
