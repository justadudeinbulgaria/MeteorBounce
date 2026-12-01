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

    // Collect up to 96 nearby voxel + dynamic collider boxes on the stack (zero heap allocations)
    SimBox obstacles[96];
    int obsCount = 0;
    SimBox tmp[2];
    for (int32_t by = minBY; by <= maxBY && obsCount < 62; ++by) {
        for (int32_t bz = minBZ; bz <= maxBZ && obsCount < 62; ++bz) {
            for (int32_t bx = minBX; bx <= maxBX && obsCount < 62; ++bx) {
                const VoxelPhysicsProps& p = world.getPropsWorld(bx, by, bz);
                const int n = getVoxelCollisionBoxes(p, bx, by, bz, hasLeatherBoots, startBox.minY, tmp);
                for (int i = 0; i < n && obsCount < 64; ++i) {
                    obstacles[obsCount++] = tmp[i];
                }
            }
        }
    }

    if (scene != nullptr) {
        for (uint32_t i = 0; i < scene->colliderCount && obsCount < 96; ++i) {
            const auto& c = scene->colliders[i];
            if (c.entityId != 0 && c.entityId == scene->effectiveIgnore(ignoreEntityId)) continue;
            const SimBox cb{c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
            if (broad.intersects(cb)) {
                obstacles[obsCount++] = cb;
            }
        }
    }

    float rdx = dx, rdy = dy, rdz = dz;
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

    if (scene != nullptr) {
        const float bMinX = static_cast<float>(scene->borderMinX);
        const float bMaxX = static_cast<float>(scene->borderMaxX);
        const float bMinZ = static_cast<float>(scene->borderMinZ);
        const float bMaxZ = static_cast<float>(scene->borderMaxZ);
        if (rdx > 0.0f && startBox.maxX <= bMaxX + 1e-5f) {
            rdx = std::min(rdx, bMaxX - startBox.maxX);
        } else if (rdx < 0.0f && startBox.minX >= bMinX - 1e-5f) {
            rdx = std::max(rdx, bMinX - startBox.minX);
        }
        if (rdz > 0.0f && startBox.maxZ <= bMaxZ + 1e-5f) {
            rdz = std::min(rdz, bMaxZ - startBox.maxZ);
        } else if (rdz < 0.0f && startBox.minZ >= bMinZ - 1e-5f) {
            rdz = std::max(rdz, bMinZ - startBox.minZ);
        }
    }

    outDX = rdx; outDY = rdy; outDZ = rdz;
}

/**
 * Sweep + 0.6f step-up matching unionclef Agent.java:941-985.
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
        float upX = 0.0f, upY = 0.0f, upZ = 0.0f;
        sweepAABB(world, groundedBox, 0.0f, stepHeight, 0.0f, hasLeatherBoots, upX, upY, upZ, scene, ignoreEntityId);
        if (upY > 1e-5f) {
            const SimBox raised = groundedBox.offset(0.0f, upY, 0.0f);
            float stepX = 0.0f, stepY = 0.0f, stepZ = 0.0f;
            sweepAABB(world, raised, movX, 0.0f, movZ, hasLeatherBoots, stepX, stepY, stepZ, scene, ignoreEntityId);
            if ((stepX * stepX + stepZ * stepZ) > (outX * outX + outZ * outZ) + 1e-7f) {
                const SimBox movedRaised = raised.offset(stepX, 0.0f, stepZ);
                float downX = 0.0f, downY = 0.0f, downZ = 0.0f;
                sweepAABB(world, movedRaised, 0.0f, -upY, 0.0f, hasLeatherBoots, downX, downY, downZ, scene, ignoreEntityId);
                const float baseDeltaY = groundedBox.minY - box.minY;
                outX = stepX;
                outY = baseDeltaY + upY + downY;
                outZ = stepZ;
            }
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
    const SceneViewPod* scene = nullptr
) noexcept;

} // namespace frankenstein::tungsten
