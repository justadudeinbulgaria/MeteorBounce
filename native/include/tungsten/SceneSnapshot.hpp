#pragma once

#include "TungstenTypes.hpp"
#include "WorldMirror.hpp"
#include <cstdint>
#include <cstddef>
#include <vector>
#include <shared_mutex>
#include <cmath>
#include <algorithm>
#include <unordered_map>

namespace frankenstein::tungsten {

constexpr uint32_t MAX_SCENE_COLLIDERS = 64u;
constexpr uint32_t MAX_SCENE_FLUID_CELLS = 256u;
constexpr uint32_t MAX_SCENE_PUSH_ENTITIES = 64u;
constexpr uint32_t MAX_SCENE_PROJECTILES = 64u;
constexpr uint32_t MAX_SCENE_EXPLOSIVES = 64u;
constexpr uint32_t MAX_SCENE_TRACKED_PLAYERS = 32u;
constexpr int32_t  MAX_PROJECTILE_SIM_TICKS = 80;

enum SceneColliderFlags : uint32_t {
    SCF_BOAT          = 1u,
    SCF_SHULKER       = 2u,
    SCF_PISTON_MOVING = 3u
};

enum SceneProjectileKind : uint32_t {
    SPK_ARROW       = 1u,
    SPK_TRIDENT     = 2u,
    SPK_ENDER_PEARL = 3u,
    SPK_POTION      = 4u,
    SPK_FIREBALL    = 5u
};

enum SceneExplosiveKind : uint32_t {
    SEK_END_CRYSTAL    = 1u,
    SEK_PRIMED_TNT     = 2u,
    SEK_RESPAWN_ANCHOR = 3u,
    SEK_BED            = 4u
};

struct alignas(8) WorldSceneHeader {
    double borderMinX;
    double borderMaxX;
    double borderMinZ;
    double borderMaxZ;
    uint32_t colliderCount;
    uint32_t fluidCellCount;
    uint32_t projectileCount;
    uint32_t explosiveCount;
    uint32_t trackedPlayerCount;
    uint32_t pushEntityCount;
    uint8_t ultrawarm;
    uint8_t pad[3];
    int32_t selfEntityId; // local player: its own pusher / collider entry is ignored by self rollouts (ignoreEntityId == 0)
};
static_assert(sizeof(WorldSceneHeader) == 64, "WorldSceneHeader must be 64 bytes");

struct alignas(4) SceneColliderBox {
    float minX, minY, minZ;
    float maxX, maxY, maxZ;
    int32_t entityId;
    uint32_t flags;
};
static_assert(sizeof(SceneColliderBox) == 32, "SceneColliderBox must be 32 bytes");

struct alignas(4) SceneFluidFlowCell {
    int32_t x, y, z;
    int8_t flowX;
    int8_t flowZ;
    uint8_t level;
    uint8_t isLava;
};
static_assert(sizeof(SceneFluidFlowCell) == 16, "SceneFluidFlowCell must be 16 bytes");

struct alignas(4) ScenePushEntity {
    float minX, minY, minZ;
    float maxX, maxY, maxZ;
    int32_t entityId;
    uint32_t pad;
};
static_assert(sizeof(ScenePushEntity) == 32, "ScenePushEntity must be 32 bytes");

struct alignas(4) SceneProjectile {
    float x, y, z;
    float vx, vy, vz;
    float gravity;
    float drag;
    float waterDrag;
    float radius;
    int32_t entityId;
    int32_t ownerAndKind; // bits 0..7 = SceneProjectileKind, bits 8..31 = signed ownerEntityId
};
static_assert(sizeof(SceneProjectile) == 48, "SceneProjectile must be 48 bytes");

struct alignas(4) SceneExplosive {
    float x, y, z;
    float power;
    int32_t fuseTicks;
    int32_t entityOrBlockId;
    uint32_t kind;
    uint32_t pad;
};
static_assert(sizeof(SceneExplosive) == 32, "SceneExplosive must be 32 bytes");

struct alignas(8) SceneTrackedPlayer {
    int32_t entityId;
    float x, y, z;
    float vx, vy, vz;
    float yaw, pitch;
    float fallDistance;
    uint32_t flags;
    int8_t forward;
    int8_t strafe;
    uint8_t inputFlags;
    uint8_t pose;
    int8_t speedAmp;
    int8_t jumpBoostAmp;
    int8_t levitationAmp;
    uint8_t depthStrider;
    uint8_t hasLeatherBoots;
    uint8_t pad[7];
};
static_assert(sizeof(SceneTrackedPlayer) == 64, "SceneTrackedPlayer must be 64 bytes");

struct PrecomputedProjectilePath {
    int32_t entityId{0};
    int32_t ownerId{0};
    uint32_t kind{0};
    int32_t stopTick{0}; // tick [1..MAX_PROJECTILE_SIM_TICKS] where projectile hits block/collider/border, or MAX_PROJECTILE_SIM_TICKS
    float radius{0.3f};
    float initialSpeed{0.0f};
    float posXYZ[(MAX_PROJECTILE_SIM_TICKS + 1) * 3]{}; // tick 0 .. stopTick positions
};

struct SceneScratchBuffers {
    std::vector<SceneColliderBox> colliders;
    std::vector<SceneFluidFlowCell> fluidCells;
    std::vector<ScenePushEntity> pushEntities;
    std::vector<PrecomputedProjectilePath> projectiles;
    std::vector<SceneExplosive> explosives;
    std::vector<SceneTrackedPlayer> trackedPlayers;
};

struct SceneViewPod {
    double borderMinX{-3.0e7};
    double borderMaxX{ 3.0e7};
    double borderMinZ{-3.0e7};
    double borderMaxZ{ 3.0e7};
    uint8_t ultrawarm{0};
    int32_t selfEntityId{0};

    /** ignoreEntityId 0 means "the local player": skip its own uploaded pusher / collider box */
    inline int32_t effectiveIgnore(int32_t ignoreEntityId) const noexcept {
        return ignoreEntityId != 0 ? ignoreEntityId : selfEntityId;
    }

    const SceneColliderBox* colliders{nullptr};
    uint32_t colliderCount{0};

    const SceneFluidFlowCell* fluidCells{nullptr};
    uint32_t fluidCellCount{0};

    const ScenePushEntity* pushEntities{nullptr};
    uint32_t pushEntityCount{0};

    const PrecomputedProjectilePath* projectiles{nullptr};
    uint32_t projectileCount{0};

    const SceneExplosive* explosives{nullptr};
    uint32_t explosiveCount{0};

    const SceneTrackedPlayer* trackedPlayers{nullptr};
    uint32_t trackedPlayerCount{0};

    inline bool lookupFluidFlow(int32_t wx, int32_t wy, int32_t wz, int8_t& outFX, int8_t& outFZ) const noexcept {
        for (uint32_t i = 0; i < fluidCellCount; ++i) {
            const auto& c = fluidCells[i];
            if (c.x == wx && c.y == wy && c.z == wz) {
                outFX = c.flowX;
                outFZ = c.flowZ;
                return true;
            }
        }
        return false;
    }

    /** Slab test: does segment a + t*d, t in [0, 1], touch the box? */
    static inline bool segmentHitsBox(
        float ax, float ay, float az, float dx, float dy, float dz,
        float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) noexcept {
        float t0 = 0.0f, t1 = 1.0f;
        const float o[3] = {ax, ay, az};
        const float d[3] = {dx, dy, dz};
        const float mn[3] = {minX, minY, minZ};
        const float mx[3] = {maxX, maxY, maxZ};
        for (int i = 0; i < 3; ++i) {
            if (std::abs(d[i]) < 1e-8f) {
                if (o[i] < mn[i] || o[i] > mx[i]) return false;
                continue;
            }
            float ta = (mn[i] - o[i]) / d[i];
            float tb = (mx[i] - o[i]) / d[i];
            if (ta > tb) std::swap(ta, tb);
            t0 = std::max(t0, ta);
            t1 = std::min(t1, tb);
            if (t0 > t1) return false;
        }
        return true;
    }

    inline float minProjectileClearance(
        float bx, float by, float bz,
        int tick,
        float bodyWidth,
        float bodyHeight
    ) const noexcept {
        if (projectileCount == 0 || tick <= 0) return 1.0e6f;
        const float halfW = bodyWidth * 0.5f;
        const float minY = by;
        const float maxY = by + bodyHeight;
        float bestClearance = 1.0e6f;

        for (uint32_t i = 0; i < projectileCount; ++i) {
            const auto& p = projectiles[i];
            if (tick > p.stopTick) continue;
            const int t0 = tick - 1;
            const int t1 = tick;
            const float ax = p.posXYZ[t0 * 3 + 0];
            const float ay = p.posXYZ[t0 * 3 + 1];
            const float az = p.posXYZ[t0 * 3 + 2];
            const float ex = p.posXYZ[t1 * 3 + 0];
            const float ey = p.posXYZ[t1 * 3 + 1];
            const float ez = p.posXYZ[t1 * 3 + 2];

            const float sx = ex - ax, sy = ey - ay, sz = ez - az;
            if (segmentHitsBox(ax, ay, az, sx, sy, sz,
                               bx - halfW - p.radius, minY - p.radius, bz - halfW - p.radius,
                               bx + halfW + p.radius, maxY + p.radius, bz + halfW + p.radius)) {
                return 0.0f;
            }
            const float lenSq = sx * sx + sy * sy + sz * sz;
            const float midY = by + bodyHeight * 0.5f;
            float u = 0.0f;
            if (lenSq > 1e-8f) {
                u = std::clamp(((bx - ax) * sx + (midY - ay) * sy + (bz - az) * sz) / lenSq, 0.0f, 1.0f);
            }
            const float cx = ax + u * sx;
            const float cy = ay + u * sy;
            const float cz = az + u * sz;

            const float dx = std::max(0.0f, std::abs(bx - cx) - (halfW + p.radius));
            const float dz = std::max(0.0f, std::abs(bz - cz) - (halfW + p.radius));
            float dy = 0.0f;
            if (cy < minY - p.radius) dy = (minY - p.radius) - cy;
            else if (cy > maxY + p.radius) dy = cy - (maxY + p.radius);

            const float dist = std::sqrt(dx * dx + dy * dy + dz * dz);
            if (dist < bestClearance) bestClearance = dist;
        }
        return bestClearance;
    }

    inline float projectileThreatCost(
        float bx, float by, float bz,
        int tick,
        float bodyWidth,
        float bodyHeight,
        float safeMargin = 1.25f
    ) const noexcept {
        const float clearance = minProjectileClearance(bx, by, bz, tick, bodyWidth, bodyHeight);
        if (clearance >= safeMargin) return 0.0f;
        if (clearance <= 0.05f) return 500.0f;
        const float m = safeMargin - clearance;
        return m * m * 45.0f;
    }
};

// One observed tick of a tracked player: position, position delta since the previous tick, yaw, ground state.
struct TrackedHistoryEntry {
    float x{0}, y{0}, z{0};
    float dx{0}, dy{0}, dz{0};
    float yaw{0};
    uint8_t onGround{0};
    uint64_t seq{0};
};
constexpr int32_t TRACK_HISTORY_TICKS = 10;
constexpr uint64_t TRACK_HISTORY_TTL = 40;

class SceneSnapshot {
public:
    SceneSnapshot() = default;

    void clear();
    void rebuild(const void* sceneBlob, size_t byteLen, const WorldMirror& world);
    // includeThreats = false skips projectiles / explosives / tracked players (physics-only consumers).
    SceneViewPod buildPod(SceneScratchBuffers& scratch, bool includeThreats = true) const;
    uint32_t projectileCount() const;
    /** Current uploaded state of a tracked player; false when the id is not in the scene. */
    bool trackedPlayer(int32_t entityId, SceneTrackedPlayer& out) const;
    /** Up to `max` most recent history entries, oldest first; returns the count. */
    int32_t historyFor(int32_t entityId, TrackedHistoryEntry* out, int32_t max) const;

private:
    mutable std::shared_mutex mutex_;
    double borderMinX_{-3.0e7};
    double borderMaxX_{ 3.0e7};
    double borderMinZ_{-3.0e7};
    double borderMaxZ_{ 3.0e7};
    uint8_t ultrawarm_{0};
    int32_t selfEntityId_{0};

    std::vector<SceneColliderBox> colliders_;
    std::vector<SceneFluidFlowCell> fluidCells_;
    std::vector<ScenePushEntity> pushEntities_;
    std::vector<PrecomputedProjectilePath> projectiles_;
    std::vector<SceneExplosive> explosives_;
    std::vector<SceneTrackedPlayer> trackedPlayers_;

    struct HistoryRing {
        TrackedHistoryEntry entries[TRACK_HISTORY_TICKS]{};
        int32_t count{0};
        int32_t head{0}; // next write slot
        uint64_t lastSeq{0};
    };
    std::unordered_map<int32_t, HistoryRing> history_;
    uint64_t rebuildSeq_{0};
    void appendHistoryLocked(const std::vector<SceneTrackedPlayer>& players);
};

} // namespace frankenstein::tungsten
