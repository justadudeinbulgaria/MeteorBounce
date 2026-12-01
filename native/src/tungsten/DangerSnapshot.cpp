#include "../../include/tungsten/DangerSnapshot.hpp"
#include <cmath>
#include <algorithm>
#include <mutex>

namespace frankenstein::tungsten {

namespace {
constexpr double PLAYER_LOOKAHEAD_TICKS = 30.0;
constexpr double PLAYER_MAX_PROJECTION = 12.0;
constexpr double MOB_LOOKAHEAD_TICKS = 20.0;
constexpr double MOB_MAX_PROJECTION = 8.0;
constexpr double CREEPER_RADIUS_SCALE = 1.5;
constexpr double PLAYER_RADIUS_SCALE[4] = {0.75, 1.0, 1.25, 1.5};
constexpr double PLAYER_COST_SCALE[4] = {0.5, 1.0, 1.75, 2.5};

void clampedDisplacement(double vx, double vz, double ticks, double maxBlocks, float& outDx, float& outDz) {
    const double svx = std::isfinite(vx) ? vx : 0.0;
    const double svz = std::isfinite(vz) ? vz : 0.0;
    double dx = svx * ticks;
    double dz = svz * ticks;
    const double lenSq = dx * dx + dz * dz;
    if (lenSq > maxBlocks * maxBlocks) {
        const double scale = maxBlocks / std::sqrt(lenSq);
        dx *= scale;
        dz *= scale;
    }
    outDx = static_cast<float>(dx);
    outDz = static_cast<float>(dz);
}

bool zoneContains(const DangerZone& z, int32_t x, int32_t y, int32_t zCoord) noexcept {
    if (z.isSphere) {
        const int64_t dx = static_cast<int64_t>(x) - z.minX;
        const int64_t dy = static_cast<int64_t>(y) - z.minY;
        const int64_t dz = static_cast<int64_t>(zCoord) - z.minZ;
        const int64_t r = z.maxX;
        return dx * dx + dy * dy + dz * dz <= r * r;
    }
    return x >= z.minX && x <= z.maxX &&
           y >= z.minY && y <= z.maxY &&
           zCoord >= z.minZ && zCoord <= z.maxZ;
}

float evalCapsules(const DangerCapsule* caps, uint32_t count, int32_t x, int32_t y, int32_t z) noexcept {
    const float px = static_cast<float>(x) + 0.5f;
    const float py = static_cast<float>(y);
    const float pz = static_cast<float>(z) + 0.5f;
    float best = 1.0f;
    for (uint32_t i = 0; i < count; ++i) {
        const DangerCapsule& c = caps[i];
        if (c.cost <= best) continue;
        const float rx = px - c.x;
        const float ry = py - c.y;
        const float rz = pz - c.z;
        const float lenSq = c.dx * c.dx + c.dy * c.dy + c.dz * c.dz;
        float distSq = 0.0f;
        if (lenSq <= 1e-8f) {
            distSq = rx * rx + ry * ry + rz * rz;
        } else {
            float t = (rx * c.dx + ry * c.dy + rz * c.dz) / lenSq;
            t = std::clamp(t, 0.0f, 1.0f);
            const float cx = rx - t * c.dx;
            const float cy = ry - t * c.dy;
            const float cz = rz - t * c.dz;
            distSq = cx * cx + cy * cy + cz * cz;
        }
        if (distSq <= c.radiusSq) best = c.cost;
    }
    return best;
}
} // namespace

float DangerPod::costFactorBlock(int32_t x, int32_t y, int32_t z) const noexcept {
    double factor = 1.0;
    for (uint32_t i = 0; i < zoneCount; ++i) {
        if (zoneContains(zones[i], x, y, z)) {
            factor = std::max(factor, zones[i].factor);
        }
    }
    if (factor >= DANGER_FORBID) return static_cast<float>(DANGER_FORBID);
    if (playerCapsuleCount > 0) {
        factor *= static_cast<double>(evalCapsules(playerCapsules, playerCapsuleCount, x, y, z));
    }
    if (mobCapsuleCount > 0) {
        factor *= static_cast<double>(evalCapsules(mobCapsules, mobCapsuleCount, x, y, z));
    }
    if (keepAwayCount > 0) {
        float bestKeep = 1.0f;
        for (uint32_t i = 0; i < keepAwayCount; ++i) {
            const auto& kp = keepAwayPoints[i];
            if (kp.cost <= bestKeep) continue;
            const int32_t dx = std::abs(x - kp.x);
            const int32_t dy = std::abs(y - kp.y);
            const int32_t dz = std::abs(z - kp.z);
            if (std::max({dx, dy, dz}) <= kp.radius) {
                bestKeep = kp.cost;
            }
        }
        factor *= static_cast<double>(bestKeep);
    }
    return static_cast<float>(std::min(factor, DANGER_MAX_COST));
}

float DangerPod::arrowThreatCost(float bx, float by, float bz, int tick, float bodyWidth, float bodyHeight) const noexcept {
    if (projectileCount == 0 || tick < 0) return 0.0f;
    const float halfW = bodyWidth * 0.5f + 0.35f; // +0.35m arrow hitbox margin (ProjectileDodge.java)
    const float minY = by - 0.15f;
    const float maxY = by + bodyHeight + 0.25f;
    float penalty = 0.0f;

    for (uint32_t i = 0; i < projectileCount; ++i) {
        const auto& p = projectiles[i];
        float ax = p.x, ay = p.y, az = p.z;
        float vx = p.vx, vy = p.vy, vz = p.vz;
        // Advance arrow cleanly to `tick` using vanilla drag 0.99 and gravity
        float prevAx = ax, prevAy = ay, prevAz = az;
        for (int t = 0; t < tick; ++t) {
            prevAx = ax; prevAy = ay; prevAz = az;
            ax += vx;
            ay += vy;
            az += vz;
            vx *= 0.99f;
            vy = vy * 0.99f - p.gravity;
            vz *= 0.99f;
        }
        // Check closest point on segment [prevA -> A] to body vertical column
        const float segX = ax - prevAx;
        const float segY = ay - prevAy;
        const float segZ = az - prevAz;
        const float segLenSq = segX * segX + segY * segY + segZ * segZ;
        float u = 0.0f;
        if (segLenSq > 1e-6f) {
            u = ((bx - prevAx) * segX + ((by + bodyHeight * 0.5f) - prevAy) * segY + (bz - prevAz) * segZ) / segLenSq;
            u = std::clamp(u, 0.0f, 1.0f);
        }
        const float cx = prevAx + u * segX;
        const float cy = prevAy + u * segY;
        const float cz = prevAz + u * segZ;
        if (cy < minY - 0.6f || cy > maxY + 0.6f) continue;

        const float dx = bx - cx;
        const float dz = bz - cz;
        const float horizDist = std::sqrt(dx * dx + dz * dz);
        if (horizDist <= halfW && cy >= minY && cy <= maxY) {
            penalty += 500.0f; // Direct body hit
        } else if (horizDist < 1.25f) {
            const float margin = 1.25f - horizDist;
            penalty += margin * margin * 40.0f;
        }
    }
    return penalty;
}

void DangerSnapshot::rebuild(
    const DangerZone* zones, uint32_t zoneCount,
    const DangerEntityInput* players, uint32_t playerCount, int32_t playerBaseRadius, double playerBaseCost,
    const DangerEntityInput* mobs, uint32_t mobCount, int32_t mobBaseRadius, double mobBaseCost,
    const DangerKeepAwayPoint* keepAway, uint32_t keepAwayCount,
    const DangerProjectile* projectiles, uint32_t projectileCount
) {
    std::unique_lock<std::shared_mutex> lock(mutex_);
    zones_.assign(zones ? zones : nullptr, zones ? zones + zoneCount : nullptr);
    keepAway_.assign(keepAway ? keepAway : nullptr, keepAway ? keepAway + keepAwayCount : nullptr);
    projectiles_.assign(projectiles ? projectiles : nullptr, projectiles ? projectiles + projectileCount : nullptr);

    playerCapsules_.clear();
    if (players && playerCount > 0 && playerBaseRadius > 0) {
        playerCapsules_.reserve(playerCount);
        for (uint32_t i = 0; i < playerCount; ++i) {
            const auto& p = players[i];
            const int tier = std::clamp<int>(p.threatLevel, 0, 3);
            const double radius = static_cast<double>(playerBaseRadius) * PLAYER_RADIUS_SCALE[tier];
            const double scaledCost = (playerBaseCost <= 1.0)
                ? playerBaseCost
                : (1.0 + (playerBaseCost - 1.0) * PLAYER_COST_SCALE[tier]);
            DangerCapsule cap{};
            cap.x = static_cast<float>(p.x);
            cap.y = static_cast<float>(p.y);
            cap.z = static_cast<float>(p.z);
            clampedDisplacement(p.vx, p.vz, PLAYER_LOOKAHEAD_TICKS, PLAYER_MAX_PROJECTION, cap.dx, cap.dz);
            cap.dy = 0.0f;
            cap.radiusSq = static_cast<float>(radius * radius);
            cap.cost = static_cast<float>(scaledCost);
            playerCapsules_.push_back(cap);
        }
    }

    mobCapsules_.clear();
    if (mobs && mobCount > 0 && mobBaseRadius > 0) {
        mobCapsules_.reserve(mobCount);
        for (uint32_t i = 0; i < mobCount; ++i) {
            const auto& m = mobs[i];
            const double radius = static_cast<double>(mobBaseRadius) * (m.isCreeper ? CREEPER_RADIUS_SCALE : 1.0);
            DangerCapsule cap{};
            cap.x = static_cast<float>(m.x);
            cap.y = static_cast<float>(m.y);
            cap.z = static_cast<float>(m.z);
            clampedDisplacement(m.vx, m.vz, MOB_LOOKAHEAD_TICKS, MOB_MAX_PROJECTION, cap.dx, cap.dz);
            cap.dy = 0.0f;
            cap.radiusSq = static_cast<float>(radius * radius);
            cap.cost = static_cast<float>(mobBaseCost);
            mobCapsules_.push_back(cap);
        }
    }
}

double DangerSnapshot::costFactor(int32_t x, int32_t y, int32_t z) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    DangerPod pod{};
    pod.zones = zones_.data();
    pod.zoneCount = static_cast<uint32_t>(zones_.size());
    pod.playerCapsules = playerCapsules_.data();
    pod.playerCapsuleCount = static_cast<uint32_t>(playerCapsules_.size());
    pod.mobCapsules = mobCapsules_.data();
    pod.mobCapsuleCount = static_cast<uint32_t>(mobCapsules_.size());
    pod.keepAwayPoints = keepAway_.data();
    pod.keepAwayCount = static_cast<uint32_t>(keepAway_.size());
    return static_cast<double>(pod.costFactorBlock(x, y, z));
}

float DangerSnapshot::arrowThreatCost(float bx, float by, float bz, int tick, float bodyWidth, float bodyHeight) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    DangerPod pod{};
    pod.projectiles = projectiles_.data();
    pod.projectileCount = static_cast<uint32_t>(projectiles_.size());
    return pod.arrowThreatCost(bx, by, bz, tick, bodyWidth, bodyHeight);
}

DangerPod DangerSnapshot::buildPod(
    std::vector<DangerZone>& zBuf,
    std::vector<DangerCapsule>& pBuf,
    std::vector<DangerCapsule>& mBuf,
    std::vector<DangerKeepAwayPoint>& kBuf,
    std::vector<DangerProjectile>& projBuf
) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    zBuf = zones_;
    pBuf = playerCapsules_;
    mBuf = mobCapsules_;
    kBuf = keepAway_;
    projBuf = projectiles_;

    DangerPod pod{};
    pod.zones = zBuf.data();
    pod.zoneCount = static_cast<uint32_t>(zBuf.size());
    pod.playerCapsules = pBuf.data();
    pod.playerCapsuleCount = static_cast<uint32_t>(pBuf.size());
    pod.mobCapsules = mBuf.data();
    pod.mobCapsuleCount = static_cast<uint32_t>(mBuf.size());
    pod.keepAwayPoints = kBuf.data();
    pod.keepAwayCount = static_cast<uint32_t>(kBuf.size());
    pod.projectiles = projBuf.data();
    pod.projectileCount = static_cast<uint32_t>(projBuf.size());
    return pod;
}

} // namespace frankenstein::tungsten
