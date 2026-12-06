#pragma once

#include "TungstenTypes.hpp"
#include "WorldMirror.hpp"
#include <cmath>
#include <limits>
#include <algorithm>

namespace frankenstein::tungsten {

// Ported from unionclef/tungsten/src/main/java/kaptainwutax/tungsten/path/RouteHazards.java
// andkaptainwutax/tungsten/path/BreakRules.java, citing upstream Baritone MovementHelper / PathExecutor.

constexpr int32_t LAVA_COLUMN_DEPTH = 32;     // RouteHazards.java:44
constexpr double LAVA_MARGIN_MULT = 12.0;     // RouteHazards.java:114

/**
 * Baritone MovementHelper.avoidWalkingInto (MovementHelper.java:420-431) minus water,
 * ported via unionclef RouteHazards.java:60-71.
 * Note: VF_POWDER_SNOW is intentionally NOT in hazard() (RouteHazards.java:79-85) so a trapped
 * player can plan a cheap break out rather than treating every adjacent snow cell as lethal.
 */
inline bool isHazardProps(const VoxelPhysicsProps& p, bool swimmableLavaAllowed = false) noexcept {
    if ((p.flags & VF_LAVA) != 0u) {
        return !swimmableLavaAllowed;
    }
    if ((p.flags & (VF_HAZARD_LETHAL | VF_COBWEB)) != 0u) {
        return true;
    }
    return false;
}

/**
 * RouteHazards.java:132-142 (Baritone AltoClefSettings.canSwimThroughLava, MovementHelper.java:166).
 */
inline bool isHazardAt(const WorldMirror& w, int32_t x, int32_t y, int32_t z, bool canSwimLava) noexcept {
    const VoxelPhysicsProps p = w.getProps(x, y, z);
    if ((p.flags & VF_LAVA) != 0u && canSwimLava) {
        const VoxelPhysicsProps above = w.getProps(x, y + 1, z);
        if ((above.flags & (VF_LAVA | VF_WATER)) == 0u) {
            return false;
        }
    }
    return isHazardProps(p, false);
}

/**
 * Maximum collision Y height [0..1.5] inside cell (x, y, z), or 0.0f if passable/empty.
 * Powder snow returns 0.0f for floor support (Baritone MovementHelper.canWalkOn, RouteHazards.java:83-85).
 */
inline float voxelCollisionHeight(const VoxelPhysicsProps& p) noexcept {
    if ((p.flags & VF_POWDER_SNOW) != 0u) return 0.0f;
    switch (static_cast<VoxelShapeType>(p.shapeType)) {
        case VoxelShapeType::EMPTY:           return 0.0f;
        case VoxelShapeType::FULL_CUBE:       return 1.0f;
        case VoxelShapeType::BOTTOM_SLAB:     return 0.5f;
        case VoxelShapeType::TOP_SLAB:        return 1.0f;
        case VoxelShapeType::STAIR:           return 1.0f;
        case VoxelShapeType::FENCE_WALL_1_5:  return 1.5f;
        case VoxelShapeType::CARPET:          return 0.0625f;
        case VoxelShapeType::SNOW_LAYER: {
            const int layers = std::clamp<int>(static_cast<int>(p.shapeMeta), 1, 8);
            return layers <= 1 ? 0.0f : static_cast<float>(layers - 1) * 0.125f;
        }
        case VoxelShapeType::TRAPDOOR_BOTTOM: return 0.1875f;
        case VoxelShapeType::TRAPDOOR_TOP:    return 1.0f;
        case VoxelShapeType::TRAPDOOR_OPEN:   return 0.0f; // vertical sheet on wall edge, passable like ladder
        case VoxelShapeType::LADDER:          return 0.0f; // climbable sheet on wall edge
        case VoxelShapeType::CUSTOM_AABB:
            return static_cast<float>(p.customBounds16[4]) / 16.0f;
    }
    return 0.0f;
}

/**
 * Baritone MovementHelper.canWalkThroughBlockState (MovementHelper.java:182-230),
 * ported via unionclef RouteHazards.java:86-89:
 * anything with collision > thin carpet height OR VF_POWDER_SNOW (:193) blocks the body unless mined.
 */
inline bool blocksBodyPassage(const VoxelPhysicsProps& p) noexcept {
    if ((p.flags & VF_POWDER_SNOW) != 0u) return true;
    const auto st = static_cast<VoxelShapeType>(p.shapeType);
    if (st == VoxelShapeType::EMPTY || st == VoxelShapeType::CARPET ||
        st == VoxelShapeType::LADDER || st == VoxelShapeType::TRAPDOOR_OPEN) {
        return false;
    }
    if (st == VoxelShapeType::SNOW_LAYER && p.shapeMeta <= 1) {
        return false;
    }
    return voxelCollisionHeight(p) > 0.0625f;
}

/**
 * Can a player stand on cell (x, y, z) as a solid floor?
 * Refuses VF_POWDER_SNOW, hazards, and empty shapes (Baritone MovementHelper.canWalkOn).
 */
inline bool canStandOnFloor(const VoxelPhysicsProps& p) noexcept {
    if ((p.flags & (VF_POWDER_SNOW | VF_LAVA | VF_HAZARD_LETHAL)) != 0u) return false;
    const auto st = static_cast<VoxelShapeType>(p.shapeType);
    if (st == VoxelShapeType::FULL_CUBE || st == VoxelShapeType::TOP_SLAB ||
        st == VoxelShapeType::BOTTOM_SLAB || st == VoxelShapeType::STAIR ||
        st == VoxelShapeType::TRAPDOOR_TOP || st == VoxelShapeType::TRAPDOOR_BOTTOM) {
        return true;
    }
    if (st == VoxelShapeType::SNOW_LAYER) return p.shapeMeta >= 2;
    if (st == VoxelShapeType::CUSTOM_AABB) return p.customBounds16[4] >= 8;
    return false;
}

/**
 * Can a player ASCEND (+1Y) onto cell (x, y, z) so standing feetY reaches y + 1?
 * Rejects low surfaces like TRAPDOOR_BOTTOM (0.1875) and thin SNOW_LAYER (< 5 layers)
 * that leave feet well below the target Y cell.
 */
inline bool canAscendOntoFloor(const VoxelPhysicsProps& p) noexcept {
    return canStandOnFloor(p) && voxelCollisionHeight(p) >= 0.45f;
}

/**
 * Baritone MovementHelper.avoidAdjacentBreaking (MovementHelper.java:440+),
 * ported via unionclef BreakRules.java:28-36:
 * returns true if lava is directly above or horizontally adjacent to (x, y, z) (not below).
 */
inline bool holdsLavaBack(const WorldMirror& w, int32_t x, int32_t y, int32_t z) noexcept {
    if ((w.getProps(x, y + 1, z).flags & VF_LAVA) != 0u) return true;
    if ((w.getProps(x + 1, y, z).flags & VF_LAVA) != 0u) return true;
    if ((w.getProps(x - 1, y, z).flags & VF_LAVA) != 0u) return true;
    if ((w.getProps(x, y, z + 1).flags & VF_LAVA) != 0u) return true;
    if ((w.getProps(x, y, z - 1).flags & VF_LAVA) != 0u) return true;
    return false;
}

/**
 * Central mining permission check (unionclef BreakRules.java:38-77).
 */
inline bool canBreakBlock(const WorldMirror& w, int32_t x, int32_t y, int32_t z, bool allowBreak) noexcept {
    if (!allowBreak) return false;
    const VoxelPhysicsProps p = w.getProps(x, y, z);
    if (static_cast<VoxelShapeType>(p.shapeType) == VoxelShapeType::EMPTY &&
        (p.flags & VF_POWDER_SNOW) == 0u) {
        return true;
    }
    if (!std::isfinite(p.breakTicks) || p.breakTicks < 0.0f || p.breakTicks >= 100000.0f) return false;
    if ((p.flags & (VF_AVOID_BREAKING | VF_WATER | VF_LAVA)) != 0u) return false;
    if (holdsLavaBack(w, x, y, z)) return false;
    return true;
}

/**
 * RouteHazards.java:120-129 — lava in any of the 8 neighbor columns at feet or floor level.
 */
inline bool lavaBeside(const WorldMirror& w, int32_t x, int32_t y, int32_t z) noexcept {
    for (int32_t dx = -1; dx <= 1; ++dx) {
        for (int32_t dz = -1; dz <= 1; ++dz) {
            if (dx == 0 && dz == 0) continue;
            if ((w.getProps(x + dx, y, z + dz).flags & VF_LAVA) != 0u) return true;
            if ((w.getProps(x + dx, y - 1, z + dz).flags & VF_LAVA) != 0u) return true;
        }
    }
    return false;
}

/**
 * RouteHazards.java:150-163 — true if feet/head is a hazard, or column below ends in lava/powder-snow
 * before reaching solid support within LAVA_COLUMN_DEPTH (Baritone Descend/Fall & Parkour gap-floor rule).
 */
inline bool lethalColumn(const WorldMirror& w, int32_t x, int32_t feetY, int32_t z, bool canSwimLava = false) noexcept {
    if (isHazardAt(w, x, feetY, z, canSwimLava)) return true;
    if (isHazardAt(w, x, feetY + 1, z, canSwimLava)) return true;
    const int32_t bottom = std::max(w.minY(), feetY - LAVA_COLUMN_DEPTH);
    for (int32_t y = feetY - 1; y >= bottom; --y) {
        if (isHazardAt(w, x, y, z, canSwimLava)) return true;
        const VoxelPhysicsProps st = w.getProps(x, y, z);
        if ((st.flags & VF_POWDER_SNOW) != 0u) return true;
        if (voxelCollisionHeight(st) > 0.0f || (st.flags & VF_WATER) != 0u) return false;
    }
    return false;
}

/**
 * Baritone PathExecutor.java:196-210 + MovementDiagonal.java:158-162,
 * ported via unionclef RouteHazards.java:171-192:
 * samples straight segment every 0.3 blocks AND checks both corner columns on diagonal cell transitions.
 */
inline bool segmentLethal(
    const WorldMirror& w,
    double ax, double ay, double az,
    double bx, double by, double bz,
    bool canSwimLava = false
) noexcept {
    const int32_t srcX = static_cast<int32_t>(std::floor(ax));
    const int32_t srcY = static_cast<int32_t>(std::floor(ay + 0.01));
    const int32_t srcZ = static_cast<int32_t>(std::floor(az));
    const int32_t destX = static_cast<int32_t>(std::floor(bx));
    const int32_t destY = static_cast<int32_t>(std::floor(by + 0.01));
    const int32_t destZ = static_cast<int32_t>(std::floor(bz));

    if (srcX == destX && srcZ == destZ) {
        if (lethalColumn(w, destX, destY, destZ, canSwimLava)) return true;
        if (destY > srcY) {
            for (int32_t y = srcY + 1; y <= destY; ++y) {
                if (lethalColumn(w, destX, y, destZ, canSwimLava)) return true;
                if (isHazardAt(w, destX, y + 1, destZ, canSwimLava)) return true;
            }
            if (isHazardAt(w, srcX, srcY + 2, srcZ, canSwimLava)) return true;
        } else if (destY < srcY) {
            for (int32_t y = srcY - 1; y >= destY; --y) {
                if (lethalColumn(w, destX, y, destZ, canSwimLava)) return true;
            }
        }
        return false;
    }

    const double dx = bx - ax;
    const double dz = bz - az;
    const double len = std::hypot(dx, dz);
    const int n = std::max(1, static_cast<int>(std::ceil(len / 0.3)));
    const int32_t minFeetY = static_cast<int32_t>(std::floor(std::min(ay, by) + 0.01));
    int32_t px = srcX;
    int32_t pz = srcZ;
    for (int i = 1; i <= n; ++i) {
        const double t = static_cast<double>(i) / static_cast<double>(n);
        const double sx = (i == n) ? bx : (ax + dx * t);
        const double sy = (i == n) ? by : (ay + (by - ay) * t);
        const double sz = (i == n) ? bz : (az + dz * t);
        const int32_t x = static_cast<int32_t>(std::floor(sx));
        const int32_t z = static_cast<int32_t>(std::floor(sz));
        const int32_t y = std::max(minFeetY, static_cast<int32_t>(std::floor(sy + 0.01)));
        if (x == px && z == pz) continue;
        if (lethalColumn(w, x, y, z, canSwimLava)) return true;
        if (x != px && z != pz) {
            if (lethalColumn(w, x, y, pz, canSwimLava)) return true;
            if (lethalColumn(w, px, y, z, canSwimLava)) return true;
        }
        px = x;
        pz = z;
    }
    return false;
}

} // namespace frankenstein::tungsten
