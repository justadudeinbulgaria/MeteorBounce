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

/**
 * Builds snapshots A and B (spec §5.4) on the game thread: every unexpired interest at the horizon the governor
 * allows, all memo misses in one native batch (spec §8). An interest the governor degraded runs at exactly its
 * reduced tick count (not that count's memo bucket, which could equal the full horizon's and undo the degrade).
 *
 * An entry the governor turned STALE_SHIFTED is carried over ([PredictionCore.fromSnapshots]: this epoch's entry,
 * else the previous epoch's shifted) while its subject generation is unchanged and it still holds `minHorizon`
 * ticks; otherwise it is recomputed at `bucket(horizon + STALE_REFRESH_SLACK)`, so the refresh can be carried for
 * many epochs (level 5 then costs a fraction of level 4) instead of being recomputed every epoch.
 * CONSTANT answers (unknown entity, no player) are never published: a snapshot entry always is a prediction.
 */
internal class SnapshotPublisher(
    private val core: PredictionCore,
    private val locals: LocalPredictor,
    private val entities: EntityPredictor,
    private val interests: PredictionInterests,
) {

    fun publish(): PredictionSnapshot {
        core.sync()
        val epochs = core.epochs
        val entries = HashMap<SnapshotKey, SnapshotEntry>()
        val keys = ArrayList<SnapshotKey>()
        val prepared = ArrayList<PreparedRollout>()
        for (interest in wanted()) {
            val key = interest.key
            val ticks = core.governor.interestTicks(interest)
            val stale = ticks == PredictionGovernor.STALE
            val carried = if (stale) core.fromSnapshots(key, Horizons.clamp(interest.minHorizon)) else null
            if (carried != null) {
                entries[key] = SnapshotEntry(carried, epochs.subjectGeneration(key.subject))
            } else {
                keys += key
                prepared += if (stale) prepareStaleRefresh(key, interest) else prepare(key, interest, ticks)
            }
        }
        core.complete(prepared).forEachIndexed { i, trajectory ->
            val key = keys[i]
            if (trajectory.source != TrajectorySource.CONSTANT) {
                entries[key] = SnapshotEntry(trajectory, epochs.subjectGeneration(key.subject))
            }
        }
        val snapshot = PredictionSnapshot.of(epochs.epoch, epochs.globalGeneration, entries)
        core.snapshots.publish(snapshot)
        return snapshot
    }

    /** The declared interests, plus on Compare sample epochs the local FINAL_INPUT rollout Compare measures. */
    private fun wanted(): List<PredictionInterest> {
        val active = interests.active()
        if (!core.comparing || active.any { it.key == COMPARE_INTEREST.key }) return active
        return active + COMPARE_INTEREST
    }

    /** [interest] at [requested] ticks: a degraded (shorter than declared) entry simulates exactly that many. */
    private fun prepare(key: SnapshotKey, interest: PredictionInterest, requested: Int): PreparedRollout {
        val ticks = Horizons.clamp(requested)
        val bucket = if (ticks < Horizons.clamp(interest.horizon)) ticks else Horizons.bucket(ticks)
        return when (val subject = key.subject) {
            Subject.Local -> locals.prepare(key.phase, ticks, ControlPlan.Observed, SimOverrides.NONE, bucket)
            is Subject.Entity -> entities.prepare(subject.id, ticks, EntityModel.AUTO, bucket)
        }
    }

    /** A level-5 refresh: longer than declared so later epochs can carry it shifted. */
    private fun prepareStaleRefresh(key: SnapshotKey, interest: PredictionInterest): PreparedRollout {
        val ticks = Horizons.bucket(Horizons.clamp(interest.horizon + STALE_REFRESH_SLACK))
        return when (val subject = key.subject) {
            Subject.Local -> locals.prepare(key.phase, ticks, ControlPlan.Observed, SimOverrides.NONE, ticks)
            is Subject.Entity -> entities.prepare(subject.id, ticks, EntityModel.AUTO, ticks)
        }
    }

    private companion object {
        const val STALE_REFRESH_SLACK = 20

        val COMPARE_INTEREST = PredictionInterest(
            Subject.Local, horizon = 20, phase = PredictionPhase.FINAL_INPUT, priority = InterestPriority.HIGH,
        )
    }
}
