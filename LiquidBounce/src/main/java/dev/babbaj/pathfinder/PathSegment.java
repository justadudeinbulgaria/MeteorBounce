/*
 * This file is part of MeteorBounce, licensed under the GNU General Public License v3.0.
 */
package dev.babbaj.pathfinder;

/** A path found by {@link NetherPathfinder#pathFind}. */
public final class PathSegment {

    /** Block positions, start first, encoded like Baritone's BetterBlockPos.serializeToLong */
    public final long[] packed;

    /** Whether the path reaches the goal; false for a partial path that ended at the time limit */
    public final boolean finished;

    public PathSegment(long[] packed, boolean finished) {
        this.packed = packed;
        this.finished = finished;
    }
}
