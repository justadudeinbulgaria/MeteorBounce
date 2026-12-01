#pragma once

#include <cstdint>
#include <cstddef>
#include <vector>
#include <shared_mutex>

namespace frankenstein::tungsten {

constexpr double DANGER_FORBID = 1000000.0;
constexpr double DANGER_MAX_COST = 1000.0;

struct DangerZone {
    int32_t minX, minY, minZ;
    int32_t maxX, maxY, maxZ; // for sphere: minX..Z = center, maxX = radius
    uint8_t isSphere;
    uint8_t pad[3]{};
    double factor;
};

struct DangerEntityInput {
    double x, y, z;
    double vx, vy, vz;
    int32_t threatLevel; // 0..3
    uint8_t isPlayer;
    uint8_t isCreeper;
    uint8_t pad[2]{};
};

struct DangerCapsule {
    float x, y, z;
    float dx, dy, dz;
    float radiusSq;
    float cost;
};

struct DangerKeepAwayPoint {
    int32_t x, y, z;
    int32_t radius; // Chebyshev or Euclidean block radius matching KeepAwayRules
    float cost;
};

struct DangerProjectile {
    float x, y, z;
    float vx, vy, vz;
    float gravity; // e.g. 0.05f for arrows
    float pad{0.0f};
};

struct DangerPod {
    const DangerZone* zones{nullptr};
    uint32_t zoneCount{0};
    const DangerCapsule* playerCapsules{nullptr};
    uint32_t playerCapsuleCount{0};
    const DangerCapsule* mobCapsules{nullptr};
    uint32_t mobCapsuleCount{0};
    const DangerKeepAwayPoint* keepAwayPoints{nullptr};
    uint32_t keepAwayCount{0};
    const DangerProjectile* projectiles{nullptr};
    uint32_t projectileCount{0};

    float costFactorBlock(int32_t x, int32_t y, int32_t z) const noexcept;
    float arrowThreatCost(float bx, float by, float bz, int tick, float bodyWidth, float bodyHeight) const noexcept;
};

class DangerSnapshot {
public:
    DangerSnapshot() = default;

    void rebuild(
        const DangerZone* zones, uint32_t zoneCount,
        const DangerEntityInput* players, uint32_t playerCount, int32_t playerBaseRadius, double playerBaseCost,
        const DangerEntityInput* mobs, uint32_t mobCount, int32_t mobBaseRadius, double mobBaseCost,
        const DangerKeepAwayPoint* keepAway, uint32_t keepAwayCount,
        const DangerProjectile* projectiles, uint32_t projectileCount
    );

    double costFactor(int32_t x, int32_t y, int32_t z) const;
    float arrowThreatCost(float bx, float by, float bz, int tick, float bodyWidth, float bodyHeight) const;

    DangerPod buildPod(
        std::vector<DangerZone>& zBuf,
        std::vector<DangerCapsule>& pBuf,
        std::vector<DangerCapsule>& mBuf,
        std::vector<DangerKeepAwayPoint>& kBuf,
        std::vector<DangerProjectile>& projBuf
    ) const;

private:
    mutable std::shared_mutex mutex_;
    std::vector<DangerZone> zones_;
    std::vector<DangerCapsule> playerCapsules_;
    std::vector<DangerCapsule> mobCapsules_;
    std::vector<DangerKeepAwayPoint> keepAway_;
    std::vector<DangerProjectile> projectiles_;
};

} // namespace frankenstein::tungsten
