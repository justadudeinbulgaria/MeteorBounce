#pragma once

#include "TungstenTypes.hpp"
#include "WorldMirror.hpp"
#include "SceneSnapshot.hpp"
#include <cmath>
#include <algorithm>

namespace frankenstein::tungsten {

struct SimBox {
    float minX, minY, minZ;
    float maxX, maxY, maxZ;

    inline SimBox offset(float dx, float dy, float dz) const noexcept {
        return {minX + dx, minY + dy, minZ + dz, maxX + dx, maxY + dy, maxZ + dz};
    }

    inline SimBox expandToInclude(float dx, float dy, float dz) const noexcept {
        return {
            dx < 0.0f ? minX + dx : minX,
            dy < 0.0f ? minY + dy : minY,
            dz < 0.0f ? minZ + dz : minZ,
            dx > 0.0f ? maxX + dx : maxX,
            dy > 0.0f ? maxY + dy : maxY,
            dz > 0.0f ? maxZ + dz : maxZ
        };
    }

    inline bool intersects(const SimBox& o) const noexcept {
        constexpr float EPS = 1e-6f;
        return maxX > o.minX + EPS && minX < o.maxX - EPS &&
               maxY > o.minY + EPS && minY < o.maxY - EPS &&
               maxZ > o.minZ + EPS && minZ < o.maxZ - EPS;
    }
};

namespace detail {

constexpr float PI_F = 3.14159265358979323846f;
constexpr float DEG_TO_RAD_F = PI_F / 180.0f;

// Adapted from GrimAC ModernVanillaMath.java (GPL-3.0) — MC 1.21.11+ 65536-entry sin/cos LUT
inline const float* vanillaSinTable() noexcept {
    static const struct Table {
        float data[65536];
        Table() noexcept {
            for (int i = 0; i < 65536; ++i) {
                data[i] = static_cast<float>(std::sin(static_cast<double>(i) / 10430.378350470453));
            }
        }
    } tbl;
    return tbl.data;
}

inline float vanillaSin(float rad) noexcept {
    const int64_t idx = static_cast<int64_t>(static_cast<double>(rad) * 10430.378350470453);
    return vanillaSinTable()[static_cast<uint32_t>(idx) & 65535u];
}

inline float vanillaCos(float rad) noexcept {
    const int64_t idx = static_cast<int64_t>(static_cast<double>(rad) * 10430.378350470453 + 16384.0);
    return vanillaSinTable()[static_cast<uint32_t>(idx) & 65535u];
}

inline int32_t fastFloor(float v) noexcept {
    int32_t i = static_cast<int32_t>(v);
    return (v < static_cast<float>(i)) ? (i - 1) : i;
}

inline float wrapDegreesF(float angle) noexcept {
    float d = std::fmod(angle, 360.0f);
    if (d >= 180.0f) d -= 360.0f;
    if (d < -180.0f) d += 360.0f;
    return d;
}

/**
 * Emits up to 2 collision sub-boxes for a block at world (bx, by, bz) (stairs emit base slab + step).
 * Returns number of collision boxes written (0, 1, or 2).
 */
inline int getVoxelCollisionBoxes(
    const VoxelPhysicsProps& p,
    int32_t bx, int32_t by, int32_t bz,
    bool hasLeatherBoots,
    float entityMinY,
    SimBox outBoxes[2]
) noexcept {
    const float x0 = static_cast<float>(bx);
    const float y0 = static_cast<float>(by);
    const float z0 = static_cast<float>(bz);

    if ((p.flags & VF_POWDER_SNOW) != 0u) {
        if (hasLeatherBoots && entityMinY >= y0 + 0.999f) {
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            return 1;
        }
        return 0;
    }

    switch (static_cast<VoxelShapeType>(p.shapeType)) {
        case VoxelShapeType::EMPTY:
            return 0;
        case VoxelShapeType::FULL_CUBE:
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::BOTTOM_SLAB:
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::TOP_SLAB:
            outBoxes[0] = {x0, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::STAIR: {
            // shapeMeta bit 2: upside-down (top half); bits 0..1: facing (0=N/-Z, 1=S/+Z, 2=W/-X, 3=E/+X)
            const bool topHalf = (p.shapeMeta & 4u) != 0u;
            const uint8_t facing = p.shapeMeta & 3u;
            if (!topHalf) {
                outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f};
                switch (facing) {
                    case 0: outBoxes[1] = {x0, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 0.5f}; break;
                    case 1: outBoxes[1] = {x0, y0 + 0.5f, z0 + 0.5f, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; break;
                    case 2: outBoxes[1] = {x0, y0 + 0.5f, z0, x0 + 0.5f, y0 + 1.0f, z0 + 1.0f}; break;
                    default: outBoxes[1] = {x0 + 0.5f, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; break;
                }
            } else {
                outBoxes[0] = {x0, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
                switch (facing) {
                    case 0: outBoxes[1] = {x0, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 0.5f}; break;
                    case 1: outBoxes[1] = {x0, y0, z0 + 0.5f, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f}; break;
                    case 2: outBoxes[1] = {x0, y0, z0, x0 + 0.5f, y0 + 0.5f, z0 + 1.0f}; break;
                    default: outBoxes[1] = {x0 + 0.5f, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f}; break;
                }
            }
            return 2;
        }
        case VoxelShapeType::FENCE_WALL_1_5:
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.5f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::CARPET:
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.0625f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::SNOW_LAYER: {
            const int layers = std::clamp<int>(static_cast<int>(p.shapeMeta), 1, 8);
            if (layers <= 1) return 0; // 1-layer snow has empty collision shape in vanilla
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + static_cast<float>(layers - 1) * 0.125f, z0 + 1.0f};
            return 1;
        }
        case VoxelShapeType::TRAPDOOR_BOTTOM:
            outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.1875f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::TRAPDOOR_TOP:
            outBoxes[0] = {x0, y0 + 0.8125f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            return 1;
        case VoxelShapeType::TRAPDOOR_OPEN:
        case VoxelShapeType::LADDER: {
            const float t = (static_cast<VoxelShapeType>(p.shapeType) == VoxelShapeType::LADDER) ? 0.1875f : 0.1875f;
            switch (p.shapeMeta & 3u) {
                case 0: outBoxes[0] = {x0, y0, z0 + 1.0f - t, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; break; // North
                case 1: outBoxes[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + t}; break;               // South
                case 2: outBoxes[0] = {x0 + 1.0f - t, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; break; // West
                default: outBoxes[0] = {x0, y0, z0, x0 + t, y0 + 1.0f, z0 + 1.0f}; break;              // East
            }
            return 1;
        }
        case VoxelShapeType::CUSTOM_AABB: {
            constexpr float INV16 = 1.0f / 16.0f;
            outBoxes[0] = {
                x0 + static_cast<float>(p.customBounds16[0]) * INV16,
                y0 + static_cast<float>(p.customBounds16[1]) * INV16,
                z0 + static_cast<float>(p.customBounds16[2]) * INV16,
                x0 + static_cast<float>(p.customBounds16[3]) * INV16,
                y0 + static_cast<float>(p.customBounds16[4]) * INV16,
                z0 + static_cast<float>(p.customBounds16[5]) * INV16
            };
            return (outBoxes[0].maxX > outBoxes[0].minX && outBoxes[0].maxY > outBoxes[0].minY && outBoxes[0].maxZ > outBoxes[0].minZ) ? 1 : 0;
        }
    }
    return 0;
}

inline bool isSpaceEmpty(
    const WorldViewPod& world,
    const SimBox& box,
    bool hasLeatherBoots,
    const SceneViewPod* scene = nullptr,
    int32_t ignoreEntityId = 0
) noexcept {
    if (scene != nullptr) {
        // Vanilla: the border only collides with entities whose centre is inside it
        const float cx = (box.minX + box.maxX) * 0.5f;
        const float cz = (box.minZ + box.maxZ) * 0.5f;
        const bool centreInside = cx >= static_cast<float>(scene->borderMinX) && cx <= static_cast<float>(scene->borderMaxX) &&
                                  cz >= static_cast<float>(scene->borderMinZ) && cz <= static_cast<float>(scene->borderMaxZ);
        if (centreInside &&
            (box.minX < static_cast<float>(scene->borderMinX) - 1e-6f ||
             box.maxX > static_cast<float>(scene->borderMaxX) + 1e-6f ||
             box.minZ < static_cast<float>(scene->borderMinZ) - 1e-6f ||
             box.maxZ > static_cast<float>(scene->borderMaxZ) + 1e-6f)) {
            return false;
        }
        const int32_t ignoreId = scene->effectiveIgnore(ignoreEntityId);
        for (uint32_t i = 0; i < scene->colliderCount; ++i) {
            const auto& c = scene->colliders[i];
            if (c.entityId != 0 && c.entityId == ignoreId) continue;
            const SimBox cb{c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
            if (box.intersects(cb)) return false;
        }
    }

    const int32_t minBX = fastFloor(box.minX + 1e-6f);
    const int32_t maxBX = fastFloor(box.maxX - 1e-6f);
    const int32_t minBY = fastFloor(box.minY + 1e-6f) - 1; // -1 catches 1.5m fences below
    const int32_t maxBY = fastFloor(box.maxY - 1e-6f);
    const int32_t minBZ = fastFloor(box.minZ + 1e-6f);
    const int32_t maxBZ = fastFloor(box.maxZ - 1e-6f);

    SimBox vBoxes[2];
    for (int32_t by = minBY; by <= maxBY; ++by) {
        for (int32_t bz = minBZ; bz <= maxBZ; ++bz) {
            for (int32_t bx = minBX; bx <= maxBX; ++bx) {
                const VoxelPhysicsProps& p = world.getPropsWorld(bx, by, bz);
                const int n = getVoxelCollisionBoxes(p, bx, by, bz, hasLeatherBoots, box.minY, vBoxes);
                for (int i = 0; i < n; ++i) {
                    if (box.intersects(vBoxes[i])) return false;
                }
            }
        }
    }
    return true;
}

// Vanilla Level.containsAnyLiquid(AABB): checks whether any cell overlapping `box` contains water or lava
inline bool containsAnyLiquid(const WorldViewPod& world, const SimBox& box) noexcept {
    const int32_t minBX = fastFloor(box.minX + 1e-6f);
    const int32_t maxBX = fastFloor(box.maxX - 1e-6f);
    const int32_t minBY = fastFloor(box.minY + 1e-6f);
    const int32_t maxBY = fastFloor(box.maxY - 1e-6f);
    const int32_t minBZ = fastFloor(box.minZ + 1e-6f);
    const int32_t maxBZ = fastFloor(box.maxZ - 1e-6f);
    for (int32_t by = minBY; by <= maxBY; ++by) {
        for (int32_t bz = minBZ; bz <= maxBZ; ++bz) {
            for (int32_t bx = minBX; bx <= maxBX; ++bx) {
                if ((world.getPropsWorld(bx, by, bz).flags & (VF_WATER | VF_LAVA)) != 0u) {
                    return true;
                }
            }
        }
    }
    return false;
}

inline float clipAxisX(const SimBox& moving, const SimBox& obstacle, float dx) noexcept {
    constexpr float EPS = 1e-6f;
    if (moving.maxY <= obstacle.minY + EPS || moving.minY >= obstacle.maxY - EPS) return dx;
    if (moving.maxZ <= obstacle.minZ + EPS || moving.minZ >= obstacle.maxZ - EPS) return dx;
    if (dx > 0.0f && moving.maxX <= obstacle.minX + EPS) {
        const float maxAllowed = obstacle.minX - moving.maxX;
        if (maxAllowed < dx) dx = maxAllowed;
    } else if (dx < 0.0f && moving.minX >= obstacle.maxX - EPS) {
        const float maxAllowed = obstacle.maxX - moving.minX;
        if (maxAllowed > dx) dx = maxAllowed;
    }
    return dx;
}

inline float clipAxisY(const SimBox& moving, const SimBox& obstacle, float dy) noexcept {
    constexpr float EPS = 1e-6f;
    if (moving.maxX <= obstacle.minX + EPS || moving.minX >= obstacle.maxX - EPS) return dy;
    if (moving.maxZ <= obstacle.minZ + EPS || moving.minZ >= obstacle.maxZ - EPS) return dy;
    if (dy > 0.0f && moving.maxY <= obstacle.minY + EPS) {
        const float maxAllowed = obstacle.minY - moving.maxY;
        if (maxAllowed < dy) dy = maxAllowed;
    } else if (dy < 0.0f && moving.minY >= obstacle.maxY - EPS) {
        const float maxAllowed = obstacle.maxY - moving.minY;
        if (maxAllowed > dy) dy = maxAllowed;
    }
    return dy;
}

inline float clipAxisZ(const SimBox& moving, const SimBox& obstacle, float dz) noexcept {
    constexpr float EPS = 1e-6f;
    if (moving.maxX <= obstacle.minX + EPS || moving.minX >= obstacle.maxX - EPS) return dz;
    if (moving.maxY <= obstacle.minY + EPS || moving.minY >= obstacle.maxY - EPS) return dz;
    if (dz > 0.0f && moving.maxZ <= obstacle.minZ + EPS) {
        const float maxAllowed = obstacle.minZ - moving.maxZ;
        if (maxAllowed < dz) dz = maxAllowed;
    } else if (dz < 0.0f && moving.minZ >= obstacle.maxZ - EPS) {
        const float maxAllowed = obstacle.maxZ - moving.minZ;
        if (maxAllowed > dz) dz = maxAllowed;
    }
    return dz;
}

/**
 * Axis-ordered voxel sweep matching unionclef Agent.java:1030-1060:
 * Y first, then Z-before-X when |dx| < |dz| else X-before-Z.
 */
inline void sweepAABB(
    const WorldViewPod& world,
    const SimBox& startBox,
    float dx, float dy, float dz,
    bool hasLeatherBoots,
    float& outDX, float& outDY, float& outDZ,
    const SceneViewPod* scene = nullptr,
    int32_t ignoreEntityId = 0
) noexcept {
    if (dx == 0.0f && dy == 0.0f && dz == 0.0f) {
        outDX = outDY = outDZ = 0.0f;
        return;
    }
    const SimBox broad = startBox.expandToInclude(dx, dy, dz);
    const int32_t minBX = fastFloor(broad.minX - 1e-4f);
    const int32_t maxBX = fastFloor(broad.maxX + 1e-4f);
    const int32_t minBY = fastFloor(broad.minY - 1e-4f) - 1;
    const int32_t maxBY = fastFloor(broad.maxY + 1e-4f);
    const int32_t minBZ = fastFloor(broad.minZ - 1e-4f);
    const int32_t maxBZ = fastFloor(broad.maxZ + 1e-4f);

    // Collect nearby voxel + dynamic collider boxes on the stack (fast path); if the swept volume
    // exceeds the cache capacity, fall back to unbounded per-axis streaming so no solid wall is ever dropped.
    SimBox obstacles[96];
    int obsCount = 0;
    bool overflowed = false;
    SimBox tmp[2];
    for (int32_t by = minBY; by <= maxBY && !overflowed; ++by) {
        for (int32_t bz = minBZ; bz <= maxBZ && !overflowed; ++bz) {
            for (int32_t bx = minBX; bx <= maxBX; ++bx) {
                const VoxelPhysicsProps& p = world.getPropsWorld(bx, by, bz);
                const int n = getVoxelCollisionBoxes(p, bx, by, bz, hasLeatherBoots, startBox.minY, tmp);
                if (obsCount + n > 64) {
                    overflowed = true;
                    break;
                }
                for (int i = 0; i < n; ++i) {
                    obstacles[obsCount++] = tmp[i];
                }
            }
        }
    }

    const int32_t ignoreId = (scene != nullptr) ? scene->effectiveIgnore(ignoreEntityId) : 0;
    if (scene != nullptr && !overflowed) {
        for (uint32_t i = 0; i < scene->colliderCount; ++i) {
            const auto& c = scene->colliders[i];
            if (c.entityId != 0 && c.entityId == ignoreId) continue;
            const SimBox cb{c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
            if (broad.intersects(cb)) {
                if (obsCount >= 96) {
                    overflowed = true;
                    break;
                }
                obstacles[obsCount++] = cb;
            }
        }
    }

    float rdx = dx, rdy = dy, rdz = dz;
    if (!overflowed) {
        if (obsCount > 0) {
            SimBox cur = startBox;
            const bool zFirst = std::abs(rdx) < std::abs(rdz);

            if (rdy != 0.0f) {
                for (int i = 0; i < obsCount; ++i) rdy = clipAxisY(cur, obstacles[i], rdy);
                if (rdy != 0.0f) cur = cur.offset(0.0f, rdy, 0.0f);
            }

            if (zFirst && rdz != 0.0f) {
                for (int i = 0; i < obsCount; ++i) rdz = clipAxisZ(cur, obstacles[i], rdz);
                if (rdz != 0.0f) cur = cur.offset(0.0f, 0.0f, rdz);
            }

            if (rdx != 0.0f) {
                for (int i = 0; i < obsCount; ++i) rdx = clipAxisX(cur, obstacles[i], rdx);
                if (!zFirst && rdx != 0.0f) cur = cur.offset(rdx, 0.0f, 0.0f);
            }

            if (!zFirst && rdz != 0.0f) {
                for (int i = 0; i < obsCount; ++i) rdz = clipAxisZ(cur, obstacles[i], rdz);
            }
        }
    } else {
        auto streamAxis = [&](const SimBox& curBox, float adx, float ady, float adz, int axis, float& delta) noexcept {
            const SimBox ab = curBox.expandToInclude(adx, ady, adz);
            const int32_t x0 = fastFloor(ab.minX - 1e-4f);
            const int32_t x1 = fastFloor(ab.maxX + 1e-4f);
            const int32_t y0 = fastFloor(ab.minY - 1e-4f) - 1;
            const int32_t y1 = fastFloor(ab.maxY + 1e-4f);
            const int32_t z0 = fastFloor(ab.minZ - 1e-4f);
            const int32_t z1 = fastFloor(ab.maxZ + 1e-4f);
            SimBox vb[2];
            for (int32_t by = y0; by <= y1; ++by) {
                for (int32_t bz = z0; bz <= z1; ++bz) {
                    for (int32_t bx = x0; bx <= x1; ++bx) {
                        const VoxelPhysicsProps& p = world.getPropsWorld(bx, by, bz);
                        const int n = getVoxelCollisionBoxes(p, bx, by, bz, hasLeatherBoots, startBox.minY, vb);
                        for (int i = 0; i < n; ++i) {
                            if (axis == 1) delta = clipAxisY(curBox, vb[i], delta);
                            else if (axis == 0) delta = clipAxisX(curBox, vb[i], delta);
                            else delta = clipAxisZ(curBox, vb[i], delta);
                        }
                    }
                }
            }
            if (scene != nullptr) {
                for (uint32_t i = 0; i < scene->colliderCount; ++i) {
                    const auto& c = scene->colliders[i];
                    if (c.entityId != 0 && c.entityId == ignoreId) continue;
                    const SimBox cb{c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
                    if (axis == 1) delta = clipAxisY(curBox, cb, delta);
                    else if (axis == 0) delta = clipAxisX(curBox, cb, delta);
                    else delta = clipAxisZ(curBox, cb, delta);
                }
            }
        };

        SimBox cur = startBox;
        const bool zFirst = std::abs(rdx) < std::abs(rdz);
        if (rdy != 0.0f) {
            streamAxis(cur, 0.0f, rdy, 0.0f, 1, rdy);
            if (rdy != 0.0f) cur = cur.offset(0.0f, rdy, 0.0f);
        }
        if (zFirst && rdz != 0.0f) {
            streamAxis(cur, 0.0f, 0.0f, rdz, 2, rdz);
            if (rdz != 0.0f) cur = cur.offset(0.0f, 0.0f, rdz);
        }
        if (rdx != 0.0f) {
            streamAxis(cur, rdx, 0.0f, 0.0f, 0, rdx);
            if (!zFirst && rdx != 0.0f) cur = cur.offset(rdx, 0.0f, 0.0f);
        }
        if (!zFirst && rdz != 0.0f) {
            streamAxis(cur, 0.0f, 0.0f, rdz, 2, rdz);
        }
    }

    if (scene != nullptr) {
        const float bMinX = static_cast<float>(scene->borderMinX);
        const float bMaxX = static_cast<float>(scene->borderMaxX);
        const float bMinZ = static_cast<float>(scene->borderMinZ);
        const float bMaxZ = static_cast<float>(scene->borderMaxZ);
        const float cx = (startBox.minX + startBox.maxX) * 0.5f;
        const float cz = (startBox.minZ + startBox.maxZ) * 0.5f;
        const bool centreInside = cx >= bMinX && cx <= bMaxX && cz >= bMinZ && cz <= bMaxZ;
        if (centreInside) {
            if (rdx > 0.0f) {
                rdx = std::min(rdx, std::max(0.0f, bMaxX - startBox.maxX));
            } else if (rdx < 0.0f) {
                rdx = std::max(rdx, std::min(0.0f, bMinX - startBox.minX));
            }
            if (rdz > 0.0f) {
                rdz = std::min(rdz, std::max(0.0f, bMaxZ - startBox.maxZ));
            } else if (rdz < 0.0f) {
                rdz = std::max(rdz, std::min(0.0f, bMinZ - startBox.minZ));
            }
        }
    }

    outDX = rdx; outDY = rdy; outDZ = rdz;
}

/**
 * Sweep + MC 1.21+ step-up with collectStepHeights Y-first candidate evaluation.
 * Adapted from GrimAC Collisions.java:134-210 (GPL-3.0).
 */
inline void collideWithStepUp(
    const WorldViewPod& world,
    const SimBox& box,
    float movX, float movY, float movZ,
    bool onGround,
    float stepHeight,
    bool hasLeatherBoots,
    float& outX, float& outY, float& outZ,
    const SceneViewPod* scene = nullptr,
    int32_t ignoreEntityId = 0
) noexcept {
    sweepAABB(world, box, movX, movY, movZ, hasLeatherBoots, outX, outY, outZ, scene, ignoreEntityId);
    const bool xBlocked = std::abs(movX - outX) > 1e-6f;
    const bool yBlocked = std::abs(movY - outY) > 1e-6f;
    const bool zBlocked = std::abs(movZ - outZ) > 1e-6f;
    const bool landedThisTick = yBlocked && movY < 0.0f;
    if (stepHeight > 0.0f && (onGround || landedThisTick) && (xBlocked || zBlocked)) {
        const SimBox groundedBox = landedThisTick ? box.offset(0.0f, outY, 0.0f) : box;
        const float baseDeltaY = groundedBox.minY - box.minY;
        const float origHorizSq = outX * outX + outZ * outZ;

        // Collect unique sorted obstacle top heights in (0, stepHeight] (GrimAC Collisions.collectStepHeights)
        const SimBox stepBroad = groundedBox.expandToInclude(movX, stepHeight, movZ);
        const int32_t sMinBX = fastFloor(stepBroad.minX - 1e-4f);
        const int32_t sMaxBX = fastFloor(stepBroad.maxX + 1e-4f);
        const int32_t sMinBY = fastFloor(stepBroad.minY - 1e-4f) - 1;
        const int32_t sMaxBY = fastFloor(stepBroad.maxY + 1e-4f);
        const int32_t sMinBZ = fastFloor(stepBroad.minZ - 1e-4f);
        const int32_t sMaxBZ = fastFloor(stepBroad.maxZ + 1e-4f);

        float candHeights[12];
        int candCount = 0;
        auto addCandHeight = [&](float h) noexcept {
            if (h <= 1e-5f || h > stepHeight + 1e-5f) return;
            const float ch = std::min(h, stepHeight);
            for (int i = 0; i < candCount; ++i) {
                if (std::abs(candHeights[i] - ch) < 1e-5f) return;
            }
            if (candCount < 11) {
                candHeights[candCount++] = ch;
            }
        };

        SimBox vb[2];
        for (int32_t by = sMinBY; by <= sMaxBY; ++by) {
            for (int32_t bz = sMinBZ; bz <= sMaxBZ; ++bz) {
                for (int32_t bx = sMinBX; bx <= sMaxBX; ++bx) {
                    const VoxelPhysicsProps& p = world.getPropsWorld(bx, by, bz);
                    const int n = getVoxelCollisionBoxes(p, bx, by, bz, hasLeatherBoots, groundedBox.minY, vb);
                    for (int i = 0; i < n; ++i) {
                        addCandHeight(vb[i].maxY - groundedBox.minY);
                    }
                }
            }
        }
        if (scene != nullptr) {
            const int32_t ignoreId = scene->effectiveIgnore(ignoreEntityId);
            for (uint32_t i = 0; i < scene->colliderCount; ++i) {
                const auto& c = scene->colliders[i];
                if (c.entityId != 0 && c.entityId == ignoreId) continue;
                const SimBox cb{c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
                if (stepBroad.intersects(cb)) {
                    addCandHeight(cb.maxY - groundedBox.minY);
                }
            }
        }
        {
            bool dup = false;
            for (int i = 0; i < candCount; ++i) {
                if (std::abs(candHeights[i] - stepHeight) < 1e-5f) { dup = true; break; }
            }
            if (!dup && candCount < 12) candHeights[candCount++] = stepHeight;
        }

        for (int i = 1; i < candCount; ++i) {
            const float key = candHeights[i];
            int j = i - 1;
            while (j >= 0 && candHeights[j] > key) {
                candHeights[j + 1] = candHeights[j];
                --j;
            }
            candHeights[j + 1] = key;
        }

        // Evaluate candidate Y-first step heights in ascending order so low overhangs never fail
        for (int i = 0; i < candCount; ++i) {
            const float h = candHeights[i];
            float stepX = 0.0f, stepY = 0.0f, stepZ = 0.0f;
            sweepAABB(world, groundedBox, movX, h, movZ, hasLeatherBoots, stepX, stepY, stepZ, scene, ignoreEntityId);
            if ((stepX * stepX + stepZ * stepZ) > origHorizSq + 1e-7f) {
                const SimBox afterStep = groundedBox.offset(stepX, stepY, stepZ);
                float downX = 0.0f, downY = 0.0f, downZ = 0.0f;
                sweepAABB(world, afterStep, 0.0f, -stepY, 0.0f, hasLeatherBoots, downX, downY, downZ, scene, ignoreEntityId);
                outX = stepX;
                outY = baseDeltaY + stepY + downY;
                outZ = stepZ;
                break;
            }
        }
    }
}

// Vanilla ServerExplosion.hurtEntities radial blast knockback impulse on detonation tick `tick`
inline void applyExplosiveKnockbackForTick(
    PlayerSimState& s,
    const SceneViewPod* scene,
    int32_t tick
) noexcept {
    if (scene == nullptr || scene->explosiveCount == 0u || scene->explosives == nullptr) return;
    const float eyeH = (s.pose == static_cast<uint8_t>(PlayerSimPose::CROUCHING)) ? 1.27f
                     : ((s.pose == static_cast<uint8_t>(PlayerSimPose::SWIMMING)) ? 0.4f : 1.62f);
    for (uint32_t i = 0; i < scene->explosiveCount; ++i) {
        const auto& ex = scene->explosives[i];
        if (ex.fuseTicks != tick || !(ex.power > 0.0f)) continue;
        const float doublePower = ex.power * 2.0f;
        const float fdx = s.x - ex.x;
        const float fdy = s.y - ex.y;
        const float fdz = s.z - ex.z;
        const float dist = std::sqrt(fdx * fdx + fdy * fdy + fdz * fdz);
        const float distRatio = dist / doublePower;
        if (distRatio > 1.0f) continue;
        const float rx = s.x - ex.x;
        const float ry = (s.y + eyeH) - ex.y;
        const float rz = s.z - ex.z;
        const float rLen = std::sqrt(rx * rx + ry * ry + rz * rz);
        if (rLen > 1e-6f) {
            const float impact = (1.0f - distRatio) / rLen;
            s.vx += rx * impact;
            s.vy += ry * impact;
            s.vz += rz * impact;
        }
    }
}

} // namespace detail

void stepPlayerTick(
    PlayerSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    const SceneViewPod* scene = nullptr,
    int32_t ignoreEntityId = 0,
    const SimOverridesPod* ov = nullptr
) noexcept;
// Input-free entity (items, falling blocks, airborne mobs): gravity, swept collision of a halfWidth x height box,
// air drag and ground friction (horizontal *= drag * groundFriction while on ground). Uses PlayerSimState fields
// x/y/z, vx/vy/vz and PSF_ON_GROUND / PSF_SUPPORTED.
void stepBallisticTick(
    PlayerSimState& s,
    const WorldViewPod& world,
    float gravity,
    float drag,
    float groundFriction,
    float halfWidth,
    float height
) noexcept;
void stepBoatTick(
    BoatSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    const SceneViewPod* scene = nullptr,
    int32_t ignoreEntityId = 0
) noexcept;
void stepElytraTick(
    ElytraSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    float minSafeY,
    const SceneViewPod* scene = nullptr,
    int32_t ignoreEntityId = 0,
    uint8_t carriedStuckFlags = 0u
) noexcept;

} // namespace frankenstein::tungsten
