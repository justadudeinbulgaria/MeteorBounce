#include "../../include/tungsten/SceneSnapshot.hpp"
#include "../../include/tungsten/PhysicsKernels.hpp"
#include <cstring>
#include <cmath>
#include <algorithm>

namespace frankenstein::tungsten {

namespace {

// Slab-method ray-segment [p0 -> p1] vs AABB intersection test returning parametric t in [0, 1] or >1 if miss
inline float segmentBoxHitT(
    float x0, float y0, float z0,
    float x1, float y1, float z1,
    const SimBox& b,
    float inflate
) noexcept {
    const float minX = b.minX - inflate, maxX = b.maxX + inflate;
    const float minY = b.minY - inflate, maxY = b.maxY + inflate;
    const float minZ = b.minZ - inflate, maxZ = b.maxZ + inflate;

    if (x0 >= minX && x0 <= maxX && y0 >= minY && y0 <= maxY && z0 >= minZ && z0 <= maxZ) {
        return 0.0f;
    }

    const float dx = x1 - x0;
    const float dy = y1 - y0;
    const float dz = z1 - z0;
    float tmin = 0.0f;
    float tmax = 1.0f;

    auto slab = [&](float p, float d, float mn, float mx) noexcept -> bool {
        if (std::abs(d) < 1e-8f) {
            return p >= mn && p <= mx;
        }
        const float inv = 1.0f / d;
        float t1 = (mn - p) * inv;
        float t2 = (mx - p) * inv;
        if (t1 > t2) std::swap(t1, t2);
        tmin = std::max(tmin, t1);
        tmax = std::min(tmax, t2);
        return tmin <= tmax;
    };

    if (!slab(x0, dx, minX, maxX)) return 2.0f;
    if (!slab(y0, dy, minY, maxY)) return 2.0f;
    if (!slab(z0, dz, minZ, maxZ)) return 2.0f;
    return (tmin >= 0.0f && tmin <= 1.0f) ? tmin : 2.0f;
}

constexpr float MAX_SIM_PROJECTILE_SPEED = 10.0f; // b/t; anything faster is a plugin artefact, not a threat to model
constexpr float PROJECTILE_SUBSTEP = 0.5f;        // voxel scan granularity along each tick's segment
constexpr float FIREBALL_ACCEL = 0.1f;            // AbstractHurtingProjectile default accelerationPower
constexpr float FIREBALL_INERTIA = 0.95f;
constexpr float FIREBALL_WATER_INERTIA = 0.8f;

inline bool isThrowable(uint32_t kind) noexcept {
    // ThrowableProjectile order: gravity + drag before the move (arrows / tridents move first)
    return kind == SPK_POTION || kind == SPK_ENDER_PEARL || kind >= 6u;
}

// Earliest hit t in [0, 1] of segment p -> n against voxels and solid scene colliders, scanned in
// <= 0.5-block sub-segments so the visited voxel count grows linearly with speed.
inline float firstSegmentHit(
    float px, float py, float pz, float nx, float ny, float nz,
    const WorldMirror& world,
    const std::vector<SceneColliderBox>& colliders,
    int32_t ownerId
) {
    const float dx = nx - px, dy = ny - py, dz = nz - pz;
    const float len = std::sqrt(dx * dx + dy * dy + dz * dz);
    const int steps = std::max(1, static_cast<int>(std::ceil(len / PROJECTILE_SUBSTEP)));
    SimBox vBoxes[2];
    for (int k = 0; k < steps; ++k) {
        const float ta = static_cast<float>(k) / static_cast<float>(steps);
        const float tb = static_cast<float>(k + 1) / static_cast<float>(steps);
        const float ax = px + dx * ta, ay = py + dy * ta, az = pz + dz * ta;
        const float bx = px + dx * tb, by = py + dy * tb, bz = pz + dz * tb;
        float best = 2.0f;
        const int32_t x0 = detail::fastFloor(std::min(ax, bx) - 0.05f), x1 = detail::fastFloor(std::max(ax, bx) + 0.05f);
        const int32_t y0 = detail::fastFloor(std::min(ay, by) - 0.55f), y1 = detail::fastFloor(std::max(ay, by) + 0.05f);
        const int32_t z0 = detail::fastFloor(std::min(az, bz) - 0.05f), z1 = detail::fastFloor(std::max(az, bz) + 0.05f);
        for (int32_t vy = y0; vy <= y1; ++vy) {
            for (int32_t vz = z0; vz <= z1; ++vz) {
                for (int32_t vx = x0; vx <= x1; ++vx) {
                    const VoxelPhysicsProps vp = world.getProps(vx, vy, vz);
                    const int n = detail::getVoxelCollisionBoxes(vp, vx, vy, vz, false, ay, vBoxes);
                    for (int i = 0; i < n; ++i) best = std::min(best, segmentBoxHitT(ax, ay, az, bx, by, bz, vBoxes[i], 0.02f));
                }
            }
        }
        for (const auto& col : colliders) {
            if (col.entityId != 0 && col.entityId == ownerId) continue;
            const SimBox cb{col.minX, col.minY, col.minZ, col.maxX, col.maxY, col.maxZ};
            best = std::min(best, segmentBoxHitT(ax, ay, az, bx, by, bz, cb, 0.02f));
        }
        if (best <= 1.0f) return ta + (tb - ta) * best;
    }
    return 2.0f;
}

inline void simulateProjectileAgainstWorld(
    const SceneProjectile& in,
    const WorldMirror& world,
    const std::vector<SceneColliderBox>& colliders,
    double borderMinX, double borderMaxX, double borderMinZ, double borderMaxZ,
    PrecomputedProjectilePath& out
) {
    out.entityId = in.entityId;
    out.kind = static_cast<uint32_t>(in.ownerAndKind) & 0xFFu;
    out.ownerId = in.ownerAndKind >> 8;
    out.radius = std::clamp(in.radius > 0.0f ? in.radius : 0.25f, 0.05f, 1.5f);
    out.initialSpeed = std::sqrt(in.vx * in.vx + in.vy * in.vy + in.vz * in.vz);

    float px = in.x, py = in.y, pz = in.z;
    float vx = in.vx, vy = in.vy, vz = in.vz;
    const float drag = (in.drag > 0.0f && in.drag <= 1.0f) ? in.drag : 0.99f;
    const float waterDrag = (in.waterDrag > 0.0f && in.waterDrag <= 1.0f) ? in.waterDrag : 0.60f;
    const float grav = in.gravity >= 0.0f ? in.gravity : 0.05f;

    for (int rem = 0; rem <= MAX_PROJECTILE_SIM_TICKS; ++rem) {
        out.posXYZ[rem * 3 + 0] = px;
        out.posXYZ[rem * 3 + 1] = py;
        out.posXYZ[rem * 3 + 2] = pz;
    }
    // Non-finite or absurd speeds: never a modelled threat (stopTick 0 = ignored by clearance / evasion)
    if (!std::isfinite(out.initialSpeed) || out.initialSpeed > MAX_SIM_PROJECTILE_SPEED) {
        out.stopTick = 0;
        return;
    }
    out.stopTick = MAX_PROJECTILE_SIM_TICKS;
    const bool throwable = isThrowable(out.kind);
    const bool fireball = out.kind == SPK_FIREBALL;

    for (int t = 1; t <= MAX_PROJECTILE_SIM_TICKS; ++t) {
        const bool inWaterBefore =
            (world.getProps(detail::fastFloor(px), detail::fastFloor(py), detail::fastFloor(pz)).flags & VF_WATER) != 0u;
        if (throwable) {
            const float d = inWaterBefore ? waterDrag : drag;
            vy -= grav;
            vx *= d; vy *= d; vz *= d;
        }
        const float nx = px + vx;
        const float ny = py + vy;
        const float nz = pz + vz;

        float bestHitT = 2.0f;
        if (nx < static_cast<float>(borderMinX) || nx > static_cast<float>(borderMaxX) ||
            nz < static_cast<float>(borderMinZ) || nz > static_cast<float>(borderMaxZ) ||
            ny < static_cast<float>(world.minY() - 8)) {
            bestHitT = 1.0f;
        }
        bestHitT = std::min(bestHitT, firstSegmentHit(px, py, pz, nx, ny, nz, world, colliders, out.ownerId));

        if (bestHitT <= 1.0f) {
            px += (nx - px) * bestHitT;
            py += (ny - py) * bestHitT;
            pz += (nz - pz) * bestHitT;
            for (int rem = t; rem <= MAX_PROJECTILE_SIM_TICKS; ++rem) {
                out.posXYZ[rem * 3 + 0] = px;
                out.posXYZ[rem * 3 + 1] = py;
                out.posXYZ[rem * 3 + 2] = pz;
            }
            out.stopTick = t;
            return;
        }

        px = nx; py = ny; pz = nz;
        out.posXYZ[t * 3 + 0] = px;
        out.posXYZ[t * 3 + 1] = py;
        out.posXYZ[t * 3 + 2] = pz;

        const bool inWater =
            (world.getProps(detail::fastFloor(px), detail::fastFloor(py), detail::fastFloor(pz)).flags & VF_WATER) != 0u;
        if (fireball) {
            // AbstractHurtingProjectile: v = (v + normalize(v) * accel) * inertia
            const float sp = std::sqrt(vx * vx + vy * vy + vz * vz);
            const float k = sp > 1e-6f ? FIREBALL_ACCEL / sp : 0.0f;
            const float inertia = inWater ? FIREBALL_WATER_INERTIA : FIREBALL_INERTIA;
            vx = (vx + vx * k) * inertia;
            vy = (vy + vy * k) * inertia;
            vz = (vz + vz * k) * inertia;
        } else if (!throwable) {
            // AbstractArrow: move, then drag, then gravity
            const float d = inWater ? waterDrag : drag;
            vx *= d;
            vy = vy * d - grav;
            vz *= d;
        }
    }
}

} // namespace

void SceneSnapshot::clear() {
    std::unique_lock<std::shared_mutex> lk(mutex_);
    borderMinX_ = -3.0e7;
    borderMaxX_ =  3.0e7;
    borderMinZ_ = -3.0e7;
    borderMaxZ_ =  3.0e7;
    ultrawarm_ = 0;
    selfEntityId_ = 0;
    colliders_.clear();
    fluidCells_.clear();
    pushEntities_.clear();
    projectiles_.clear();
    explosives_.clear();
    trackedPlayers_.clear();
    history_.clear();
}

void SceneSnapshot::rebuild(const void* sceneBlob, size_t byteLen, const WorldMirror& world) {
    if (sceneBlob == nullptr || byteLen < sizeof(WorldSceneHeader)) {
        clear();
        return;
    }

    WorldSceneHeader hdr{};
    std::memcpy(&hdr, sceneBlob, sizeof(WorldSceneHeader));

    const uint32_t colCnt  = std::min(hdr.colliderCount, MAX_SCENE_COLLIDERS);
    const uint32_t flCnt   = std::min(hdr.fluidCellCount, MAX_SCENE_FLUID_CELLS);
    const uint32_t pushCnt = std::min(hdr.pushEntityCount, MAX_SCENE_PUSH_ENTITIES);
    const uint32_t projCnt = std::min(hdr.projectileCount, MAX_SCENE_PROJECTILES);
    const uint32_t expCnt  = std::min(hdr.explosiveCount, MAX_SCENE_EXPLOSIVES);
    const uint32_t plyCnt  = std::min(hdr.trackedPlayerCount, MAX_SCENE_TRACKED_PLAYERS);

    const size_t colBytes  = static_cast<size_t>(hdr.colliderCount) * sizeof(SceneColliderBox);
    const size_t flBytes   = static_cast<size_t>(hdr.fluidCellCount) * sizeof(SceneFluidFlowCell);
    const size_t pushBytes = static_cast<size_t>(hdr.pushEntityCount) * sizeof(ScenePushEntity);
    const size_t projBytes = static_cast<size_t>(hdr.projectileCount) * sizeof(SceneProjectile);
    const size_t expBytes  = static_cast<size_t>(hdr.explosiveCount) * sizeof(SceneExplosive);
    const size_t plyBytes  = static_cast<size_t>(hdr.trackedPlayerCount) * sizeof(SceneTrackedPlayer);
    const size_t needed = sizeof(WorldSceneHeader) + colBytes + flBytes + pushBytes + projBytes + expBytes + plyBytes;
    if (needed > byteLen) {
        return;
    }

    const auto* cursor = static_cast<const uint8_t*>(sceneBlob) + sizeof(WorldSceneHeader);

    std::vector<SceneColliderBox> cols(colCnt);
    if (colCnt > 0) std::memcpy(cols.data(), cursor, colCnt * sizeof(SceneColliderBox));
    cursor += colBytes;

    std::vector<SceneFluidFlowCell> fls(flCnt);
    if (flCnt > 0) std::memcpy(fls.data(), cursor, flCnt * sizeof(SceneFluidFlowCell));
    cursor += flBytes;

    std::vector<ScenePushEntity> pushes(pushCnt);
    if (pushCnt > 0) std::memcpy(pushes.data(), cursor, pushCnt * sizeof(ScenePushEntity));
    cursor += pushBytes;

    std::vector<SceneProjectile> rawProjs(projCnt);
    if (projCnt > 0) std::memcpy(rawProjs.data(), cursor, projCnt * sizeof(SceneProjectile));
    cursor += projBytes;

    std::vector<SceneExplosive> exps(expCnt);
    if (expCnt > 0) std::memcpy(exps.data(), cursor, expCnt * sizeof(SceneExplosive));
    cursor += expBytes;

    std::vector<SceneTrackedPlayer> plys(plyCnt);
    if (plyCnt > 0) std::memcpy(plys.data(), cursor, plyCnt * sizeof(SceneTrackedPlayer));

    const double bMinX = (hdr.borderMaxX > hdr.borderMinX) ? hdr.borderMinX : -3.0e7;
    const double bMaxX = (hdr.borderMaxX > hdr.borderMinX) ? hdr.borderMaxX :  3.0e7;
    const double bMinZ = (hdr.borderMaxZ > hdr.borderMinZ) ? hdr.borderMinZ : -3.0e7;
    const double bMaxZ = (hdr.borderMaxZ > hdr.borderMinZ) ? hdr.borderMaxZ :  3.0e7;

    std::vector<PrecomputedProjectilePath> preProjs(projCnt);
    for (uint32_t i = 0; i < projCnt; ++i) {
        simulateProjectileAgainstWorld(rawProjs[i], world, cols, bMinX, bMaxX, bMinZ, bMaxZ, preProjs[i]);
    }

    std::unique_lock<std::shared_mutex> lk(mutex_);
    borderMinX_ = bMinX;
    borderMaxX_ = bMaxX;
    borderMinZ_ = bMinZ;
    borderMaxZ_ = bMaxZ;
    ultrawarm_  = hdr.ultrawarm;
    selfEntityId_ = hdr.selfEntityId;
    colliders_      = std::move(cols);
    fluidCells_     = std::move(fls);
    pushEntities_   = std::move(pushes);
    projectiles_    = std::move(preProjs);
    explosives_     = std::move(exps);
    trackedPlayers_ = std::move(plys);
    appendHistoryLocked(trackedPlayers_);
}

void SceneSnapshot::appendHistoryLocked(const std::vector<SceneTrackedPlayer>& players) {
    ++rebuildSeq_;
    for (const auto& p : players) {
        HistoryRing& ring = history_[p.entityId];
        TrackedHistoryEntry e{};
        e.x = p.x; e.y = p.y; e.z = p.z; e.yaw = p.yaw;
        e.onGround = (p.flags & PSF_ON_GROUND) != 0u ? 1 : 0;
        e.seq = rebuildSeq_;
        if (ring.count > 0 && ring.lastSeq + 1 == rebuildSeq_) {
            const TrackedHistoryEntry& prev = ring.entries[(ring.head + TRACK_HISTORY_TICKS - 1) % TRACK_HISTORY_TICKS];
            e.dx = p.x - prev.x; e.dy = p.y - prev.y; e.dz = p.z - prev.z;
        } else {
            ring.count = 0; // a gap breaks continuity
            ring.head = 0;
        }
        ring.entries[ring.head] = e;
        ring.head = (ring.head + 1) % TRACK_HISTORY_TICKS;
        ring.count = std::min(ring.count + 1, TRACK_HISTORY_TICKS);
        ring.lastSeq = rebuildSeq_;
    }
    for (auto it = history_.begin(); it != history_.end();) {
        if (it->second.lastSeq + TRACK_HISTORY_TTL < rebuildSeq_) it = history_.erase(it);
        else ++it;
    }
}

bool SceneSnapshot::trackedPlayer(int32_t entityId, SceneTrackedPlayer& out) const {
    std::shared_lock<std::shared_mutex> lk(mutex_);
    for (const auto& p : trackedPlayers_) {
        if (p.entityId == entityId) { out = p; return true; }
    }
    return false;
}

int32_t SceneSnapshot::historyFor(int32_t entityId, TrackedHistoryEntry* out, int32_t max) const {
    std::shared_lock<std::shared_mutex> lk(mutex_);
    const auto it = history_.find(entityId);
    if (it == history_.end() || max <= 0) return 0;
    const HistoryRing& ring = it->second;
    const int32_t n = std::min(ring.count, max);
    for (int32_t i = 0; i < n; ++i) {
        const int32_t idx = (ring.head - n + i + 2 * TRACK_HISTORY_TICKS) % TRACK_HISTORY_TICKS;
        out[i] = ring.entries[idx];
    }
    return n;
}

uint32_t SceneSnapshot::projectileCount() const {
    std::shared_lock<std::shared_mutex> lk(mutex_);
    return static_cast<uint32_t>(projectiles_.size());
}

SceneViewPod SceneSnapshot::buildPod(SceneScratchBuffers& scratch, bool includeThreats) const {
    std::shared_lock<std::shared_mutex> lk(mutex_);
    scratch.colliders      = colliders_;
    scratch.fluidCells     = fluidCells_;
    scratch.pushEntities   = pushEntities_;
    if (includeThreats) {
        scratch.projectiles    = projectiles_;
        scratch.explosives     = explosives_;
        scratch.trackedPlayers = trackedPlayers_;
    } else {
        scratch.projectiles.clear();
        scratch.explosives.clear();
        scratch.trackedPlayers.clear();
    }

    SceneViewPod pod{};
    pod.borderMinX = borderMinX_;
    pod.borderMaxX = borderMaxX_;
    pod.borderMinZ = borderMinZ_;
    pod.borderMaxZ = borderMaxZ_;
    pod.ultrawarm  = ultrawarm_;
    pod.selfEntityId = selfEntityId_;

    pod.colliders          = scratch.colliders.empty() ? nullptr : scratch.colliders.data();
    pod.colliderCount      = static_cast<uint32_t>(scratch.colliders.size());
    pod.fluidCells         = scratch.fluidCells.empty() ? nullptr : scratch.fluidCells.data();
    pod.fluidCellCount     = static_cast<uint32_t>(scratch.fluidCells.size());
    pod.pushEntities       = scratch.pushEntities.empty() ? nullptr : scratch.pushEntities.data();
    pod.pushEntityCount    = static_cast<uint32_t>(scratch.pushEntities.size());
    pod.projectiles        = scratch.projectiles.empty() ? nullptr : scratch.projectiles.data();
    pod.projectileCount    = static_cast<uint32_t>(scratch.projectiles.size());
    pod.explosives         = scratch.explosives.empty() ? nullptr : scratch.explosives.data();
    pod.explosiveCount     = static_cast<uint32_t>(scratch.explosives.size());
    pod.trackedPlayers     = scratch.trackedPlayers.empty() ? nullptr : scratch.trackedPlayers.data();
    pod.trackedPlayerCount = static_cast<uint32_t>(scratch.trackedPlayers.size());
    return pod;
}

} // namespace frankenstein::tungsten
