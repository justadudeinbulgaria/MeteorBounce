#include "../../include/tungsten/MppiController.hpp"
#include <cmath>
#include <cstring>
#include <algorithm>

namespace frankenstein::tungsten {

namespace {

inline uint32_t xorshift32(uint32_t& state) noexcept {
    uint32_t x = state ? state : 0xA341316Cu;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    state = x;
    return x;
}

inline float randSym(uint32_t& state) noexcept {
    // Uniform in [-1, +1]
    return (static_cast<float>(xorshift32(state) & 0x00FFFFFFu) / 8388607.5f) - 1.0f;
}

inline float randGaussApprox(uint32_t& state) noexcept {
    // Irwin-Hall 3-sample bell curve in [-1.73, +1.73], unit-ish variance
    return (randSym(state) + randSym(state) + randSym(state)) * 0.57735027f;
}

inline float quantizeGcd(float deg, float gcdStep) noexcept {
    if (gcdStep <= 1e-5f) return deg;
    return std::round(deg / gcdStep) * gcdStep;
}

constexpr float RAD_TO_DEG_LOCAL = 57.29577951308232f;

inline float shortestAngleDeg(float fromYaw, float toYaw) noexcept {
    return detail::wrapDegreesF(toYaw - fromYaw);
}

inline float yawTowardXZ(float x, float z, float tx, float tz) noexcept {
    const float dx = tx - x;
    const float dz = tz - z;
    if (dx * dx + dz * dz < 1e-6f) return 0.0f;
    // Minecraft yaw: 0 = +Z, -90 = +X, +90 = -X, 180 = -Z -> atan2(-dx, dz)
    return std::atan2(-dx, dz) * RAD_TO_DEG_LOCAL;
}

inline float pitchTowardXYZ(float x, float y, float z, float tx, float ty, float tz) noexcept {
    const float dx = tx - x;
    const float dy = ty - y;
    const float dz = tz - z;
    const float horiz = std::hypot(dx, dz);
    if (horiz < 1e-5f && std::abs(dy) < 1e-5f) return 0.0f;
    // Minecraft pitch: negative = up, positive = down
    return -std::atan2(dy, std::max(horiz, 1e-4f)) * RAD_TO_DEG_LOCAL;
}

inline void buildTrajectoryRef(
    const float* corridorXYZ,
    int32_t count,
    float curX, float curY, float curZ,
    float curSpeed,
    uint32_t horizonTicks,
    const MppiConfig& cfg,
    bool hasArrows,
    TrajectoryRef& ref
) noexcept {
    ref = TrajectoryRef{};
    ref.originX = detail::fastFloor(curX);
    ref.originY = detail::fastFloor(curY);
    ref.originZ = detail::fastFloor(curZ);
    ref.minSafeY = cfg.minSafeY;

    // Scale chunk window radius cleanly for high-speed Boat/Elytra horizons so 64-tick rollouts
    // never fly out of the mirrored window into unmirrored fake air.
    float maxReach = std::max(0.6f, curSpeed) * static_cast<float>(horizonTicks) + 16.0f;
    if (cfg.mode == RolloutMode::BOAT) {
        maxReach = std::max(1.5f, curSpeed * 1.15f + 0.5f) * static_cast<float>(horizonTicks) + 16.0f;
    } else if (cfg.mode == RolloutMode::ELYTRA) {
        maxReach = std::max(1.8f, curSpeed * 1.1f + 0.3f) * static_cast<float>(horizonTicks) + 16.0f;
    }
    ref.chunkRadius = std::clamp<int32_t>(static_cast<int32_t>(std::ceil(maxReach / 16.0f)) + 1, 4, 12);

    if (corridorXYZ != nullptr && count >= 1) {
        const int32_t n = std::min<int32_t>(count, static_cast<int32_t>(MAX_REF_POLYLINE_POINTS));
        if (n >= 2) {
            ref.refCount = static_cast<uint32_t>(n);
            float cum = 0.0f;
            for (int32_t i = 0; i < n; ++i) {
                const float px = corridorXYZ[i * 3 + 0];
                const float py = corridorXYZ[i * 3 + 1];
                const float pz = corridorXYZ[i * 3 + 2];
                if (i > 0) {
                    const float dx = px - ref.refXYZ[i - 1][0];
                    const float dy = py - ref.refXYZ[i - 1][1];
                    const float dz = pz - ref.refXYZ[i - 1][2];
                    cum += std::sqrt(dx * dx + dy * dy + dz * dz);
                }
                ref.refXYZ[i][0] = px;
                ref.refXYZ[i][1] = py;
                ref.refXYZ[i][2] = pz;
                ref.refXYZ[i][3] = cum;
            }
        } else {
            ref.refCount = 2;
            ref.refXYZ[0][0] = curX; ref.refXYZ[0][1] = curY; ref.refXYZ[0][2] = curZ; ref.refXYZ[0][3] = 0.0f;
            ref.refXYZ[1][0] = corridorXYZ[0]; ref.refXYZ[1][1] = corridorXYZ[1]; ref.refXYZ[1][2] = corridorXYZ[2];
            ref.refXYZ[1][3] = std::sqrt(
                (ref.refXYZ[1][0] - curX) * (ref.refXYZ[1][0] - curX) +
                (ref.refXYZ[1][1] - curY) * (ref.refXYZ[1][1] - curY) +
                (ref.refXYZ[1][2] - curZ) * (ref.refXYZ[1][2] - curZ));
        }
        ref.goalX = corridorXYZ[(n - 1) * 3 + 0];
        ref.goalY = corridorXYZ[(n - 1) * 3 + 1];
        ref.goalZ = corridorXYZ[(n - 1) * 3 + 2];
    } else {
        ref.refCount = 0;
        ref.goalX = curX;
        ref.goalY = curY;
        ref.goalZ = curZ;
    }

    if (cfg.mode == RolloutMode::PLAYER) {
        ref.wTrack = hasArrows ? 0.6f : 3.2f;
        ref.wProgress = hasArrows ? 2.0f : 7.5f;
        ref.wDanger = 10.0f;
        ref.wArrow = 2.0f;
        ref.wControl = 0.02f;
        ref.wTerminal = hasArrows ? 0.5f : 5.5f;
        ref.settleTicks = 6u; // ProjectileDodge.java:78 SETTLE_TICKS = 6 coast check
    } else if (cfg.mode == RolloutMode::BOAT) {
        ref.wTrack = 5.5f;
        ref.wProgress = 10.0f;
        ref.wDanger = 8.0f;
        ref.wControl = 0.01f;
        ref.wTerminal = 6.0f;
        ref.settleTicks = 0u;
    } else {
        ref.wTrack = 2.5f;
        ref.wProgress = 9.0f;
        ref.wDanger = 8.0f;
        ref.wControl = 0.03f;
        ref.wTerminal = 4.5f;
        ref.settleTicks = 0u;
    }
}

inline void sampleLookaheadPoint(
    const TrajectoryRef& ref,
    float curX, float curY, float curZ,
    float lookaheadDist,
    float& outX, float& outY, float& outZ
) noexcept {
    if (ref.refCount < 2) {
        outX = ref.goalX; outY = ref.goalY; outZ = ref.goalZ;
        return;
    }
    float curArc = 0.0f;
    computeRibbonTrackSq(ref, curX, curY, curZ, curArc);
    const float targetArc = std::min(curArc + lookaheadDist, ref.refXYZ[ref.refCount - 1][3]);
    for (uint32_t i = 0; i + 1 < ref.refCount; ++i) {
        if (targetArc <= ref.refXYZ[i + 1][3] || i + 2 == ref.refCount) {
            const float segLen = std::max(ref.refXYZ[i + 1][3] - ref.refXYZ[i][3], 1e-4f);
            const float t = std::clamp((targetArc - ref.refXYZ[i][3]) / segLen, 0.0f, 1.0f);
            outX = ref.refXYZ[i][0] + (ref.refXYZ[i + 1][0] - ref.refXYZ[i][0]) * t;
            outY = ref.refXYZ[i][1] + (ref.refXYZ[i + 1][1] - ref.refXYZ[i][1]) * t;
            outZ = ref.refXYZ[i][2] + (ref.refXYZ[i + 1][2] - ref.refXYZ[i][2]) * t;
            return;
        }
    }
    outX = ref.goalX; outY = ref.goalY; outZ = ref.goalZ;
}

inline void sanitizeControl(ControlInput& u, const MppiConfig& cfg) noexcept {
    if (cfg.lockYaw) {
        u.yawDelta = 0.0f;
        u.pitchDelta = 0.0f;
    } else {
        u.yawDelta = quantizeGcd(std::clamp(u.yawDelta, -35.0f, 35.0f), cfg.gcdStepDeg);
        u.pitchDelta = quantizeGcd(std::clamp(u.pitchDelta, -25.0f, 25.0f), cfg.gcdStepDeg);
    }
    if (!cfg.allowJump) {
        u.flags &= static_cast<uint8_t>(~CI_JUMP);
    }
    if (!cfg.allowSprint) {
        u.flags &= static_cast<uint8_t>(~CI_SPRINT);
    }
    u.forward = std::clamp<int8_t>(u.forward, -1, 1);
    u.strafe = std::clamp<int8_t>(u.strafe, -1, 1);
}

inline void populateAnchors(
    ControlInput* allSeqs,
    uint32_t K,
    uint32_t H,
    const std::vector<ControlInput>& nominal,
    const void* currentState,
    const TrajectoryRef& ref,
    const MppiConfig& cfg,
    bool hasArrows,
    bool onClimbable
) noexcept {
    const uint32_t anchorCount = std::min<uint32_t>(K, 16u);
    if (anchorCount == 0) return;

    const bool suppressPlayerPitch =
        (cfg.mode == RolloutMode::PLAYER) &&
        ((static_cast<const PlayerSimState*>(currentState)->flags & (PSF_SWIMMING | PSF_TOUCHING_WATER | PSF_GLIDING)) == 0u);

    // Anchor 0: warm-started nominal sequence
    for (uint32_t t = 0; t < H; ++t) {
        ControlInput u = (t < nominal.size()) ? nominal[t] : ControlInput{};
        if (suppressPlayerPitch) u.pitchDelta = 0.0f;
        sanitizeControl(u, cfg);
        allSeqs[t] = u;
    }
    if (anchorCount == 1) return;

    if (cfg.mode == RolloutMode::PLAYER) {
        const auto& ps = *static_cast<const PlayerSimState*>(currentState);
        const bool inWater = (ps.flags & (PSF_TOUCHING_WATER | PSF_SWIMMING)) != 0u;
        float lx = ref.goalX, ly = ref.goalY, lz = ref.goalZ;
        sampleLookaheadPoint(ref, ps.x, ps.y, ps.z, 3.8f, lx, ly, lz);
        const float desiredYaw = yawTowardXZ(ps.x, ps.z, lx, lz);
        const float desiredPitch = std::clamp(pitchTowardXYZ(ps.x, ps.y, ps.z, lx, ly, lz), -65.0f, 65.0f);
        const float yawErr = shortestAngleDeg(ps.yaw, desiredYaw);
        const float lockRad = (desiredYaw - ps.yaw) * detail::DEG_TO_RAD_F;
        const float fwdComp = std::cos(lockRad);
        const float rightComp = std::sin(lockRad); // +yawDiff is right in MC (-X when facing +Z)

        // Anchor 1: analytical pursuit (with horizon-aware goal braking inside 6.5m when on target Y level)
        float simYaw = ps.yaw;
        float simPitch = ps.pitch;
        float sim1X = ps.x, sim1Z = ps.z;
        float sim1Vx = ps.vx, sim1Vz = ps.vz;
        const float remGoalDist = std::hypot(ref.goalX - ps.x, ref.goalZ - ps.z);
        const bool anchor1GoalBrake = !cfg.lockYaw && !hasArrows && !inWater && !onClimbable &&
                                      remGoalDist > 0.08f && remGoalDist < 6.5f && std::abs(ref.goalY - ps.y) < 0.65f;
        for (uint32_t t = 0; t < H; ++t) {
            ControlInput u{};
            if (cfg.lockYaw) {
                u.forward = (fwdComp > 0.35f) ? 1 : ((fwdComp < -0.35f) ? -1 : 0);
                u.strafe = (rightComp > 0.35f) ? 1 : ((rightComp < -0.35f) ? -1 : 0);
                if (cfg.allowSprint && u.forward > 0) u.flags |= CI_SPRINT;
            } else if (inWater) {
                const float remErr = shortestAngleDeg(simYaw, desiredYaw);
                u.yawDelta = std::clamp(remErr * 0.45f, -24.0f, 24.0f);
                u.pitchDelta = std::clamp((desiredPitch - simPitch) * 0.45f, -15.0f, 15.0f);
                u.forward = 1;
                if (cfg.allowSprint) u.flags |= CI_SPRINT;
                if (ly > ps.y + 0.35f && cfg.allowJump) u.flags |= CI_JUMP;
                else if (ly < ps.y - 0.35f && (t < 6u || (ps.flags & PSF_SUBMERGED_WATER) == 0u)) u.flags |= CI_SNEAK;
                simPitch = std::clamp(simPitch + u.pitchDelta, -90.0f, 90.0f);
            } else if (onClimbable && std::abs(ref.goalY - ps.y) > 0.45f) {
                const float remErr = shortestAngleDeg(simYaw, desiredYaw);
                u.yawDelta = std::clamp(remErr * 0.35f, -18.0f, 18.0f);
                if (ref.goalY > ps.y + 0.45f) {
                    u.forward = (remGoalDist > 0.35f) ? 1 : 0;
                    if (cfg.allowJump) u.flags |= CI_JUMP;
                } else {
                    u.forward = 0;
                }
            } else if (anchor1GoalBrake) {
                const float rem = std::hypot(ref.goalX - sim1X, ref.goalZ - sim1Z);
                const float goalYaw = (rem > 0.08f) ? yawTowardXZ(sim1X, sim1Z, ref.goalX, ref.goalZ) : simYaw;
                const float remErr = shortestAngleDeg(simYaw, goalYaw);
                const float speedXZ = std::hypot(sim1Vx, sim1Vz);
                const float stopDist = speedXZ * 2.20f + 0.105f;
                if (rem <= stopDist) {
                    u.forward = 0;
                    u.flags = CI_SNEAK;
                    u.yawDelta = 0.0f;
                } else if (std::abs(remErr) >= 55.0f) {
                    const float dirErr = (t == 0 && std::abs(remErr) > 150.0f) ? 180.0f : remErr;
                    u.yawDelta = std::clamp(dirErr * 0.65f, -35.0f, 35.0f);
                    u.forward = 0;
                } else {
                    u.yawDelta = (std::abs(remErr) < 0.8f) ? remErr : std::clamp(remErr * 0.45f, -24.0f, 24.0f);
                    u.forward = 1;
                    if (cfg.allowSprint && rem > 1.35f) u.flags |= CI_SPRINT;
                }
            } else {
                const float remErr = shortestAngleDeg(simYaw, desiredYaw);
                if (std::abs(remErr) >= 55.0f) {
                    const float dirErr = (t == 0 && std::abs(yawErr) > 150.0f) ? 180.0f : remErr;
                    u.yawDelta = std::clamp(dirErr * 0.65f, -35.0f, 35.0f);
                    u.forward = 0;
                } else {
                    const float stepYaw = (std::abs(remErr) < 0.8f)
                        ? remErr
                        : std::clamp(remErr * 0.45f, -24.0f, 24.0f);
                    u.yawDelta = stepYaw;
                    u.forward = 1;
                    if (cfg.allowSprint) u.flags |= CI_SPRINT;
                }
            }
            if (cfg.allowJump && (ly > ps.y + 0.45f) && t == 0 && u.forward > 0) u.flags |= CI_JUMP;
            sanitizeControl(u, cfg);
            simYaw = detail::wrapDegreesF(simYaw + u.yawDelta);
            if (anchor1GoalBrake) {
                const float rad = simYaw * detail::DEG_TO_RAD_F;
                const float acc = ((u.flags & CI_SNEAK) != 0u || u.forward <= 0)
                    ? 0.0f
                    : (((u.flags & CI_SPRINT) != 0u) ? 0.1274f : 0.098f);
                sim1Vx += -std::sin(rad) * acc;
                sim1Vz +=  std::cos(rad) * acc;
                sim1X  += sim1Vx;
                sim1Z  += sim1Vz;
                sim1Vx *= 0.546f;
                sim1Vz *= 0.546f;
            }
            allSeqs[1u * H + t] = u;
        }

        // Anchors 2..9: 8-way WASD strafe/dodge primitives (critical for lockYaw projectile evasion & lip alignment!)
        static constexpr int8_t kDirs[8][2] = {
            { 1,  0}, { 1, -1}, { 1,  1}, { 0, -1},
            { 0,  1}, {-1, -1}, {-1,  1}, {-1,  0}
        };
        for (uint32_t d = 0; d < 8 && (2u + d) < anchorCount; ++d) {
            // Fast-pivot-and-sprint anchor on d == 7 (Anchor 9) during normal ground travel (>= 2.0m):
            // breaks 180-deg symmetry opposite Anchor 1 (-35 deg/tick) with forward = 0 until aligned!
            if (d == 7 && !cfg.lockYaw && !hasArrows && !inWater && !onClimbable && remGoalDist >= 2.0f) {
                float simYaw9 = ps.yaw;
                for (uint32_t t = 0; t < H; ++t) {
                    ControlInput u{};
                    const float remErr = shortestAngleDeg(simYaw9, desiredYaw);
                    if (std::abs(remErr) >= 40.0f) {
                        const float dirErr = (t == 0 && std::abs(yawErr) > 150.0f) ? -180.0f : remErr;
                        u.yawDelta = std::clamp(dirErr * 0.65f, -35.0f, 35.0f);
                        u.forward = 0;
                    } else {
                        const float stepYaw = (std::abs(remErr) < 0.8f)
                            ? remErr
                            : std::clamp(remErr * 0.45f, -24.0f, 24.0f);
                        u.yawDelta = stepYaw;
                        u.forward = 1;
                        if (cfg.allowSprint) u.flags |= CI_SPRINT;
                    }
                    if (cfg.allowJump && (ly > ps.y + 0.45f) && t == 0 && u.forward > 0) u.flags |= CI_JUMP;
                    sanitizeControl(u, cfg);
                    simYaw9 = detail::wrapDegreesF(simYaw9 + u.yawDelta);
                    allSeqs[(2u + d) * H + t] = u;
                }
                continue;
            }
            // Horizon-aware (< 6.5m) straight arrival & braking anchors:
            // - d == 6: walk-then-sneak-brake kinematically timed for sub-block precision
            // - d == 7: when overshot (> 115 deg behind within 2.0m), back-step then sneak-brake
            if (((d == 6 && !inWater && !onClimbable && remGoalDist < 6.5f) ||
                 (d == 7 && !inWater && !onClimbable && remGoalDist < 2.0f && std::abs(yawErr) > 115.0f)) &&
                !cfg.lockYaw && !hasArrows && remGoalDist > 0.08f) {
                if (d == 6) {
                    float simX = ps.x, simZ = ps.z;
                    float simVx = ps.vx, simVz = ps.vz;
                    float pulseYaw = ps.yaw;
                    for (uint32_t t = 0; t < H; ++t) {
                        ControlInput u{};
                        const float rem = std::hypot(ref.goalX - simX, ref.goalZ - simZ);
                        const float goalYaw = (rem > 0.08f) ? yawTowardXZ(simX, simZ, ref.goalX, ref.goalZ) : pulseYaw;
                        const float errDeg = shortestAngleDeg(pulseYaw, goalYaw);
                        const float speedXZ = std::hypot(simVx, simVz);
                        const float stopDist = speedXZ * 2.20f + 0.105f;
                        if (rem <= stopDist) {
                            u.forward = 0;
                            u.flags = CI_SNEAK;
                            u.yawDelta = 0.0f;
                        } else if (std::abs(errDeg) >= 50.0f) {
                            u.yawDelta = std::clamp(errDeg * 0.50f, -25.0f, 25.0f);
                            u.forward = 0;
                        } else {
                            u.yawDelta = (std::abs(errDeg) < 0.8f)
                                ? errDeg
                                : std::clamp(errDeg * 0.50f, -22.0f, 22.0f);
                            u.forward = 1;
                        }
                        if (cfg.allowJump && (ly > ps.y + 0.45f) && t == 0 && u.forward > 0) {
                            u.flags |= CI_JUMP;
                        }
                        sanitizeControl(u, cfg);
                        pulseYaw = detail::wrapDegreesF(pulseYaw + u.yawDelta);
                        const float rad = pulseYaw * detail::DEG_TO_RAD_F;
                        const float acc = ((u.flags & CI_SNEAK) != 0u || u.forward <= 0) ? 0.0f : 0.098f;
                        simVx += -std::sin(rad) * acc;
                        simVz +=  std::cos(rad) * acc;
                        simX  += simVx;
                        simZ  += simVz;
                        simVx *= 0.546f;
                        simVz *= 0.546f;
                        allSeqs[(2u + d) * H + t] = u;
                    }
                } else {
                    const uint32_t pulseTicks = std::clamp<uint32_t>(
                        static_cast<uint32_t>(remGoalDist / 0.195f) + 1u, 1u, std::min<uint32_t>(H, 10u));
                    for (uint32_t t = 0; t < H; ++t) {
                        ControlInput u{};
                        if (t < pulseTicks) {
                            u.forward = -1;
                        } else {
                            u.forward = 0;
                            u.flags = CI_SNEAK;
                        }
                        sanitizeControl(u, cfg);
                        allSeqs[(2u + d) * H + t] = u;
                    }
                }
                continue;
            }
            for (uint32_t t = 0; t < H; ++t) {
                ControlInput u{};
                u.forward = kDirs[d][0];
                u.strafe = kDirs[d][1];
                if (cfg.allowSprint && u.forward > 0) u.flags |= CI_SPRINT;
                if (!cfg.lockYaw && t < 4 && u.forward > 0 && u.strafe == 0) {
                    u.yawDelta = std::clamp(yawErr * 0.25f, -12.0f, 12.0f);
                }
                sanitizeControl(u, cfg);
                allSeqs[(2u + d) * H + t] = u;
            }
        }

        // Anchors 10..15: water swim-rise/dive, ladder climb/descend, or ground sprint-jumps & bypass arcs
        for (uint32_t a = 10; a < anchorCount; ++a) {
            float simYaw = ps.yaw;
            float simPitch = ps.pitch;
            for (uint32_t t = 0; t < H; ++t) {
                ControlInput u{};
                if (inWater && (a == 10 || a == 13 || a == 14 || a == 15)) {
                    const float remErr = shortestAngleDeg(simYaw, desiredYaw);
                    if (!cfg.lockYaw) u.yawDelta = std::clamp(remErr * 0.45f, -24.0f, 24.0f);
                    if (a == 10) {
                        // Swim-rise: pitch up + continuous jump + sprint forward
                        u.forward = 1;
                        if (!cfg.lockYaw) u.pitchDelta = std::clamp((-35.0f - simPitch) * 0.45f, -16.0f, 16.0f);
                        if (cfg.allowSprint) u.flags |= CI_SPRINT;
                        if (cfg.allowJump) u.flags |= CI_JUMP;
                    } else if (a == 13) {
                        // Swim-dive: sneak first ticks to submerge below surface, then sprint-dive along downward pitch
                        const float diveP = std::max(desiredPitch, 42.0f);
                        u.forward = 1;
                        if (!cfg.lockYaw) u.pitchDelta = std::clamp((diveP - simPitch) * 0.45f, -16.0f, 16.0f);
                        if (t < 6u) {
                            u.flags |= CI_SNEAK;
                        } else if (cfg.allowSprint) {
                            u.flags |= CI_SPRINT;
                        }
                    } else if (a == 14) {
                        // Continuous sneak-sink dive + forward
                        u.forward = 1;
                        if (!cfg.lockYaw) u.pitchDelta = std::clamp((48.0f - simPitch) * 0.45f, -16.0f, 16.0f);
                        u.flags |= CI_SNEAK;
                    } else {
                        // Anchor 15 in water: pure vertical sink (dive) or rise (tread)
                        u.forward = 0;
                        if (!cfg.lockYaw) u.pitchDelta = std::clamp((desiredPitch - simPitch) * 0.45f, -16.0f, 16.0f);
                        if (ly < ps.y - 0.25f) u.flags |= CI_SNEAK;
                        else if (cfg.allowJump) u.flags |= CI_JUMP;
                    }
                    simYaw = detail::wrapDegreesF(simYaw + u.yawDelta);
                    simPitch = std::clamp(simPitch + u.pitchDelta, -90.0f, 90.0f);
                } else if (onClimbable && !inWater && (a == 10 || a == 13 || a == 14 || a == 15)) {
                    if (a == 10) {
                        // Forward ladder climb (also steps off top of ladder onto ledge)
                        const float remErr = shortestAngleDeg(simYaw, desiredYaw);
                        if (!cfg.lockYaw) u.yawDelta = std::clamp(remErr * 0.35f, -18.0f, 18.0f);
                        u.forward = 1;
                        if (cfg.allowJump) u.flags |= CI_JUMP;
                        simYaw = detail::wrapDegreesF(simYaw + u.yawDelta);
                    } else if (a == 13) {
                        // Pure vertical ladder climb straight up without horizontal drift
                        u.forward = 0;
                        if (cfg.allowJump) u.flags |= CI_JUMP;
                    } else if (a == 14) {
                        // Controlled ladder descend then sneak-hold near target Y
                        const float dropNeed = std::max(0.0f, ps.y - ref.goalY);
                        const uint32_t descTicks = static_cast<uint32_t>(dropNeed / 0.147f);
                        u.forward = 0;
                        if (t >= descTicks) u.flags |= CI_SNEAK;
                    } else {
                        // Anchor 15: ladder sneak-hold
                        u.forward = 0;
                        u.flags = CI_SNEAK;
                    }
                } else if (a == 10 || (!cfg.lockYaw && !hasArrows && (a == 13 || a == 14))) {
                    // Steered sprint-jump at t=0 (a=10), t=2 (a=13), t=4 (a=14)
                    const uint32_t jTick = (a == 10) ? 0u : ((a == 13) ? 2u : 4u);
                    if (cfg.lockYaw) {
                        u.forward = (fwdComp > 0.35f) ? 1 : ((fwdComp < -0.35f) ? -1 : 0);
                        u.strafe = (rightComp > 0.35f) ? 1 : ((rightComp < -0.35f) ? -1 : 0);
                    } else {
                        const float remErr = shortestAngleDeg(simYaw, desiredYaw);
                        if (std::abs(remErr) >= 55.0f) {
                            const float dirErr = (t == 0 && std::abs(yawErr) > 150.0f)
                                ? ((a == 14) ? -180.0f : 180.0f)
                                : remErr;
                            const float stepYaw = std::clamp(dirErr * 0.65f, -35.0f, 35.0f);
                            u.yawDelta = stepYaw;
                            u.forward = 0;
                        } else {
                            const float stepYaw = (std::abs(remErr) < 0.8f)
                                ? remErr
                                : std::clamp(remErr * 0.45f, -24.0f, 24.0f);
                            u.yawDelta = stepYaw;
                            u.forward = 1;
                        }
                        simYaw = detail::wrapDegreesF(simYaw + u.yawDelta);
                    }
                    if (cfg.allowSprint && u.forward > 0) u.flags |= CI_SPRINT;
                    if (cfg.allowJump && u.forward > 0 && (t == jTick || t == jTick + 12u)) u.flags |= CI_JUMP;
                } else if (a == 13 || a == 14) { // Jump-sidestep left / right for lockYaw or arrow evasion!
                    u.forward = 0;
                    u.strafe = (a == 13) ? -1 : 1;
                    if (cfg.allowJump && t == 0) u.flags |= CI_JUMP;
                } else if (a == 11 || a == 12) { // Crisp bimodal bypass left (a=11) / right (a=12) then re-converge!
                    const float sideSign = (a == 11) ? -1.0f : 1.0f;
                    u.forward = 1;
                    if (cfg.allowSprint) u.flags |= CI_SPRINT;
                    if (cfg.lockYaw) {
                        u.strafe = (t < H / 2) ? static_cast<int8_t>(sideSign) : 0;
                    } else {
                        if (t < 4) u.yawDelta = sideSign * 22.0f;
                        else if (t >= 9 && t < 13) u.yawDelta = -sideSign * 18.0f;
                    }
                } else { // Anchor 15: full sneak brake (safe ledge stop)
                    u.forward = 0;
                    u.strafe = 0;
                    u.flags = CI_SNEAK;
                }
                sanitizeControl(u, cfg);
                allSeqs[a * H + t] = u;
            }
        }
    } else if (cfg.mode == RolloutMode::BOAT) {
        const auto& bs = *static_cast<const BoatSimState*>(currentState);
        // Simulate analytical closed-loop counter-steer rollout across H ticks for k=1..15
        // with varied lookahead distances & corner-braking gains so K=256 CPU-SIMD carves 90° ice turns!
        for (uint32_t a = 1; a < anchorCount; ++a) {
            BoatSimState sim = bs;
            const float lookDist = 3.5f + static_cast<float>(a % 5) * 2.0f;
            const float drotLead = 3.0f + static_cast<float>(a % 4) * 2.2f;
            for (uint32_t t = 0; t < H; ++t) {
                ControlInput u{};
                if (a >= 12) {
                    // Pure primitive anchors: hard left, hard right, coast+countersteer, full brake
                    if (a == 12) { u.forward = 1; u.flags = CI_PADDLE_L; }
                    else if (a == 13) { u.forward = 1; u.flags = CI_PADDLE_R; }
                    else if (a == 14) { u.forward = -1; u.flags = (sim.deltaRot > 0.0f) ? CI_PADDLE_L : CI_PADDLE_R; }
                    else { u.forward = 0; u.flags = (sim.deltaRot > 0.5f) ? CI_PADDLE_L : ((sim.deltaRot < -0.5f) ? CI_PADDLE_R : 0); }
                } else {
                    float lx = ref.goalX, ly = ref.goalY, lz = ref.goalZ;
                    sampleLookaheadPoint(ref, sim.x, sim.y, sim.z, lookDist, lx, ly, lz);
                    const float targetYaw = yawTowardXZ(sim.x, sim.z, lx, lz);
                    const float projectedYaw = detail::wrapDegreesF(sim.yaw + sim.deltaRot * drotLead);
                    const float err = shortestAngleDeg(projectedYaw, targetYaw);
                    const float rawErr = std::abs(shortestAngleDeg(sim.yaw, targetYaw));
                    const float speed = std::hypot(sim.vx, sim.vz);

                    if (err < -2.5f) u.flags |= CI_PADDLE_L;
                    else if (err > 2.5f) u.flags |= CI_PADDLE_R;

                    if (rawErr < 35.0f || speed < 0.22f) {
                        u.forward = 1;
                    } else if (rawErr > 65.0f && speed > 0.45f && (a % 2 == 0)) {
                        u.forward = -1;
                    } else {
                        u.forward = 0;
                    }
                }
                sanitizeControl(u, cfg);
                allSeqs[a * H + t] = u;

                // Lightweight kinematic advance of yaw/pos for multi-step analytical preview
                const float mom = (sim.surface == 2u) ? 0.989f : ((sim.surface == 1u) ? 0.98f : 0.90f);
                sim.deltaRot *= mom;
                if ((u.flags & CI_PADDLE_L) != 0u) sim.deltaRot -= 1.0f;
                if ((u.flags & CI_PADDLE_R) != 0u) sim.deltaRot += 1.0f;
                sim.yaw = detail::wrapDegreesF(sim.yaw + sim.deltaRot);
                float acc = (u.forward > 0) ? 0.04f : ((u.forward < 0) ? -0.005f : (((u.flags & (CI_PADDLE_L | CI_PADDLE_R)) != 0u) ? 0.005f : 0.0f));
                const float rad = sim.yaw * detail::DEG_TO_RAD_F;
                sim.vx = sim.vx * mom - std::sin(rad) * acc;
                sim.vz = sim.vz * mom + std::cos(rad) * acc;
                sim.x += sim.vx;
                sim.z += sim.vz;
            }
        }
    } else {
        // ELYTRA 3D glide + rocket anchors
        const auto& es = *static_cast<const ElytraSimState*>(currentState);
        float lx = ref.goalX, ly = ref.goalY, lz = ref.goalZ;
        sampleLookaheadPoint(ref, es.x, es.y, es.z, 12.0f, lx, ly, lz);
        const float targetYaw = yawTowardXZ(es.x, es.z, lx, lz);
        const float targetPitch = pitchTowardXYZ(es.x, es.y, es.z, lx, ly, lz);
        const float speed = std::sqrt(es.vx * es.vx + es.vy * es.vy + es.vz * es.vz);

        for (uint32_t a = 1; a < anchorCount; ++a) {
            float ySim = es.yaw;
            float pSim = es.pitch;
            const float pitchBias = (a < 6) ? (static_cast<float>(static_cast<int>(a) - 3) * 3.0f) : 0.0f;
            const float yawBias = (a >= 6 && a < 12) ? (static_cast<float>(static_cast<int>(a) - 8) * 12.0f) : 0.0f;
            for (uint32_t t = 0; t < H; ++t) {
                ControlInput u{};
                const float desY = detail::wrapDegreesF(targetYaw + yawBias);
                const float desP = std::clamp(targetPitch + pitchBias, -45.0f, 45.0f);
                u.yawDelta = std::clamp(shortestAngleDeg(ySim, desY) * 0.35f, -16.0f, 16.0f);
                u.pitchDelta = std::clamp((desP - pSim) * 0.35f, -10.0f, 10.0f);
                if ((a == 2 || (a == 14 && speed < 0.75f)) && t == 0) {
                    u.flags |= CI_BOOST;
                }
                sanitizeControl(u, cfg);
                ySim = detail::wrapDegreesF(ySim + u.yawDelta);
                pSim = std::clamp(pSim + u.pitchDelta, -90.0f, 90.0f);
                allSeqs[a * H + t] = u;
            }
        }
    }
}

} // namespace

int32_t TungstenMppiController::step(
    TungstenComputeRouter& router,
    const WorldMirror& world,
    const DangerSnapshot& danger,
    const void* currentState,
    const float* refCorridorXYZ,
    int32_t refPointCount,
    const MppiConfig& cfg,
    MppiStepOutput& outStep,
    float* outFanXYZCost,
    uint32_t maxFanPaths,
    const SceneSnapshot* scene
) {
    outStep = MppiStepOutput{};
    if (currentState == nullptr || cfg.numSamples == 0 || cfg.horizonTicks == 0) {
        return -1;
    }

    const uint32_t K = std::clamp<uint32_t>(cfg.numSamples, 16u, 8192u);
    const uint32_t H = std::clamp<uint32_t>(cfg.horizonTicks, 4u, 64u);

    if (lastMode_ != cfg.mode) {
        lastMode_ = cfg.mode;
        nominalSeq_.assign(H, ControlInput{});
    } else if (nominalSeq_.size() != H) {
        const ControlInput pad = nominalSeq_.empty() ? ControlInput{} : nominalSeq_.back();
        nominalSeq_.resize(H, pad);
    }

    float curX = 0.0f, curY = 0.0f, curZ = 0.0f;
    float curSpeed = 0.0f;
    size_t stateStride = sizeof(PlayerSimState);
    if (cfg.mode == RolloutMode::PLAYER) {
        const auto& s = *static_cast<const PlayerSimState*>(currentState);
        curX = s.x; curY = s.y; curZ = s.z;
        curSpeed = std::sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz);
        stateStride = sizeof(PlayerSimState);
    } else if (cfg.mode == RolloutMode::BOAT) {
        const auto& s = *static_cast<const BoatSimState*>(currentState);
        curX = s.x; curY = s.y; curZ = s.z;
        curSpeed = std::sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz);
        stateStride = sizeof(BoatSimState);
    } else {
        const auto& s = *static_cast<const ElytraSimState*>(currentState);
        curX = s.x; curY = s.y; curZ = s.z;
        curSpeed = std::sqrt(s.vx * s.vx + s.vy * s.vy + s.vz * s.vz);
        stateStride = sizeof(ElytraSimState);
    }

    std::vector<DangerZone> zBuf;
    std::vector<DangerCapsule> pBuf, mBuf;
    std::vector<DangerKeepAwayPoint> kBuf;
    std::vector<DangerProjectile> projBuf;
    const DangerPod dView = danger.buildPod(zBuf, pBuf, mBuf, kBuf, projBuf);
    TrajectoryRef ref{};
    const bool sceneHasProjectiles = (scene != nullptr && scene->projectileCount() > 0u);
    const bool anyProjectiles = (dView.projectileCount > 0u) || sceneHasProjectiles;
    buildTrajectoryRef(refCorridorXYZ, refPointCount, curX, curY, curZ, curSpeed, H, cfg, anyProjectiles, ref);

    seqScratch_.resize(static_cast<size_t>(K) * H);
    costScratch_.assign(K, LETHAL_ROLLOUT_COST);
    termScratch_.resize(static_cast<size_t>(K) * stateStride);

    const uint32_t fanCount = (outFanXYZCost != nullptr) ? std::min<uint32_t>(K, std::min<uint32_t>(maxFanPaths, 32u)) : 0u;
    if (fanCount > 0) {
        fanPosScratch_.assign(static_cast<size_t>(fanCount) * H * 3u, 0.0f);
    }

    float playerCorridorYawErr = 0.0f;
    float playerRemGoalDist = std::hypot(ref.goalX - curX, ref.goalZ - curZ);
    bool playerCleanGroundNav = false;
    bool playerSuppressPitch = false;
    bool playerAnchor9Pivot = false;
    bool playerInWater = false;
    bool playerOnClimbable = false;
    if (cfg.mode == RolloutMode::PLAYER) {
        const auto& ps = *static_cast<const PlayerSimState*>(currentState);
        float lx = ref.goalX, ly = ref.goalY, lz = ref.goalZ;
        sampleLookaheadPoint(ref, ps.x, ps.y, ps.z, 3.8f, lx, ly, lz);
        const float lookYaw = yawTowardXZ(ps.x, ps.z, lx, lz);
        playerCorridorYawErr = shortestAngleDeg(ps.yaw, lookYaw);
        const bool groundedWallStuck = ((ps.flags & PSF_HORIZ_COLLISION) != 0u) &&
                                       ((ps.flags & PSF_ON_GROUND) != 0u) &&
                                       (std::hypot(ps.vx, ps.vz) < 0.03f);
        playerInWater = (ps.flags & (PSF_TOUCHING_WATER | PSF_SWIMMING)) != 0u;
        const int32_t fx = detail::fastFloor(ps.x);
        const int32_t fy = detail::fastFloor(ps.y);
        const int32_t fz = detail::fastFloor(ps.z);
        playerOnClimbable = ((ps.flags & PSF_CLIMBING) != 0u) ||
                            ((world.getProps(fx, fy, fz).flags & VF_CLIMBABLE) != 0u) ||
                            ((world.getProps(fx, fy - 1, fz).flags & VF_CLIMBABLE) != 0u);
        playerCleanGroundNav = !cfg.lockYaw && !anyProjectiles && !groundedWallStuck && !playerInWater && !playerOnClimbable;
        playerSuppressPitch = ((ps.flags & (PSF_SWIMMING | PSF_TOUCHING_WATER | PSF_GLIDING)) == 0u);
        playerAnchor9Pivot = !cfg.lockYaw && !anyProjectiles && !playerInWater && !playerOnClimbable && playerRemGoalDist >= 2.0f;
        if (playerAnchor9Pivot) {
            ref.wBackward = 20.0f;
            if (std::abs(playerCorridorYawErr) > 45.0f) {
                ref.wControl = 0.002f;
            }
        }
    }

    // 1. Populate deterministic analytical anchors k = 0..15
    populateAnchors(seqScratch_.data(), K, H, nominalSeq_, currentState, ref, cfg, anyProjectiles, playerOnClimbable);

    // 2. Populate temporally correlated stochastic rollouts k = 16..K-1
    const uint32_t anchorPool = std::min<uint32_t>(K, 16u);
    for (uint32_t k = anchorPool; k < K; ++k) {
        // Half perturb around warm-started nominal (k=0), half perturb around diverse anchors (1..15)
        const uint32_t baseIdx = ((k & 1u) == 0u) ? 0u : (1u + (k % std::max<uint32_t>(1u, anchorPool - 1u)));
        const ControlInput* baseSeq = seqScratch_.data() + static_cast<size_t>(baseIdx) * H;
        ControlInput* dstSeq = seqScratch_.data() + static_cast<size_t>(k) * H;

        float corrYaw = 0.0f;
        float corrPitch = 0.0f;
        int8_t holdStrafe = baseSeq[0].strafe;
        int8_t holdForward = baseSeq[0].forward;

        const bool quietTrackingSample = playerCleanGroundNav &&
            (baseIdx == 0u || baseIdx == 1u || baseIdx == 8u || (playerAnchor9Pivot && baseIdx == 9u) ||
             baseIdx == 10u || baseIdx == 13u || baseIdx == 14u);
        const float effYawNoise = quietTrackingSample
            ? std::min(cfg.yawNoiseDeg, std::clamp(1.2f + 0.32f * std::abs(playerCorridorYawErr), 1.2f, 10.0f))
            : cfg.yawNoiseDeg;
        const float effPitchNoise = playerSuppressPitch ? 0.0f : cfg.pitchNoiseDeg;

        for (uint32_t t = 0; t < H; ++t) {
            ControlInput u = baseSeq[t];
            // OU / AR(1) colored angular noise so rollouts curve smoothly
            corrYaw = 0.72f * corrYaw + 0.69f * randGaussApprox(rngState_) * effYawNoise;
            corrPitch = 0.72f * corrPitch + 0.69f * randGaussApprox(rngState_) * effPitchNoise;
            u.yawDelta += corrYaw;
            u.pitchDelta = playerSuppressPitch ? 0.0f : (u.pitchDelta + corrPitch);

            if (cfg.mode == RolloutMode::PLAYER) {
                const bool parkourOrPursuit =
                    (baseIdx == 0u || baseIdx == 1u || baseIdx == 8u || (playerAnchor9Pivot && baseIdx == 9u) ||
                     baseIdx == 10u || baseIdx == 13u || baseIdx == 14u ||
                     ((playerInWater || playerOnClimbable) && baseIdx == 15u)) &&
                    !cfg.lockYaw && !anyProjectiles;
                if (parkourOrPursuit) {
                    u.strafe = baseSeq[t].strafe;
                    const bool nudgeBlankNominal = !playerOnClimbable && (baseIdx == 0u) && (baseSeq[t].forward == 0) &&
                        ((baseSeq[t].flags & CI_SNEAK) == 0u) && (std::abs(baseSeq[t].yawDelta) < 1e-3f) &&
                        (std::abs(playerCorridorYawErr) < 55.0f);
                    u.forward = nudgeBlankNominal ? 1 : baseSeq[t].forward;
                } else {
                    if (!playerCleanGroundNav && (t % 5u) == 0u && (xorshift32(rngState_) % 100u) < 35u) {
                        const int r = static_cast<int>(xorshift32(rngState_) % 3u) - 1;
                        holdStrafe = static_cast<int8_t>(r);
                    }
                    if ((t % 6u) == 0u && (xorshift32(rngState_) % 100u) < 20u) {
                        holdForward = (xorshift32(rngState_) % 4u == 0u) ? 0 : 1;
                    }
                    u.strafe = holdStrafe;
                    u.forward = holdForward;
                }
                if (cfg.allowSprint && u.forward > 0 && !playerOnClimbable && (baseSeq[t].flags & CI_SNEAK) == 0u) u.flags |= CI_SPRINT;
                const uint32_t jumpPct = anyProjectiles ? 8u : 12u;
                const bool allowJumpSample = !playerCleanGroundNav || (u.forward > 0);
                if (cfg.allowJump && allowJumpSample && !playerInWater && !playerOnClimbable && (xorshift32(rngState_) % 100u) < jumpPct) {
                    if (anyProjectiles || (baseSeq[t].flags & CI_SNEAK) == 0u) u.flags |= CI_JUMP;
                }
            } else if (cfg.mode == RolloutMode::BOAT) {
                if ((t % 4u) == 0u && (xorshift32(rngState_) % 100u) < 40u) {
                    const uint32_t pick = xorshift32(rngState_) % 4u;
                    u.flags &= static_cast<uint8_t>(~(CI_PADDLE_L | CI_PADDLE_R));
                    if (pick == 1u) u.flags |= CI_PADDLE_L;
                    else if (pick == 2u) u.flags |= CI_PADDLE_R;
                }
                if ((t % 5u) == 0u && (xorshift32(rngState_) % 100u) < 25u) {
                    u.forward = (xorshift32(rngState_) % 3u == 0u) ? 0 : 1;
                }
            } else {
                if (t == 0 && (xorshift32(rngState_) % 100u) < 10u) {
                    u.flags ^= CI_BOOST;
                }
            }

            sanitizeControl(u, cfg);
            dstSeq[t] = u;
        }
    }

    // 3. Evaluate K x H batch via Hybrid Metal 4 GPU / C++20 SIMD Router
    const uint64_t metalBefore = router.telemetry().metalDispatches;
    BatchRolloutRequest batchReq{};
    batchReq.mode = cfg.mode;
    batchReq.numRollouts = K;
    batchReq.horizonTicks = H;
    batchReq.singleInitialState = true;
    batchReq.allowGpuDispatch = cfg.allowGpu;
    batchReq.initialStates = currentState;
    batchReq.controlSequences = seqScratch_.data();
    batchReq.outCosts = costScratch_.data();
    batchReq.outTerminalStates = termScratch_.data();
    batchReq.outSampledPathsXYZ = (fanCount > 0) ? fanPosScratch_.data() : nullptr;
    batchReq.maxExportedPaths = fanCount;

    if (!router.evaluateBatch(world, danger, ref, batchReq, scene)) {
        return -2;
    }
    outStep.usedMetal = (router.telemetry().metalDispatches > metalBefore);

    // 4. Find minimum & mean safe cost
    uint32_t bestK = 0;
    float minCost = costScratch_[0];
    double safeSum = 0.0;
    uint32_t safeCount = 0;
    for (uint32_t k = 0; k < K; ++k) {
        const float c = costScratch_[k];
        if (c < minCost) {
            minCost = c;
            bestK = k;
        }
        if (c < LETHAL_ROLLOUT_COST * 0.5f) {
            safeSum += static_cast<double>(c);
            ++safeCount;
        }
    }

    outStep.minCost = minCost;
    outStep.meanCost = (safeCount > 0) ? static_cast<float>(safeSum / static_cast<double>(safeCount)) : LETHAL_ROLLOUT_COST;

    // Export cost-colored rollout fan (x, y, z, normCost01) for 3D visualization
    if (fanCount > 0 && outFanXYZCost != nullptr) {
        const float span = std::max(outStep.meanCost - minCost, 1.0f);
        for (uint32_t k = 0; k < fanCount; ++k) {
            const float c = costScratch_[k];
            const float normCost = (c >= LETHAL_ROLLOUT_COST * 0.5f)
                ? 1.0f
                : std::clamp((c - minCost) / (2.0f * span), 0.0f, 0.95f);
            for (uint32_t t = 0; t < H; ++t) {
                const size_t srcIdx = (static_cast<size_t>(k) * H + t) * 3u;
                const size_t dstIdx = (static_cast<size_t>(k) * H + t) * 4u;
                outFanXYZCost[dstIdx + 0u] = fanPosScratch_[srcIdx + 0u];
                outFanXYZCost[dstIdx + 1u] = fanPosScratch_[srcIdx + 1u];
                outFanXYZCost[dstIdx + 2u] = fanPosScratch_[srcIdx + 2u];
                outFanXYZCost[dstIdx + 3u] = normCost;
            }
        }
        outStep.exportedFanCount = fanCount;
        outStep.exportedHorizon = H;
    }

    // Emergency brake if every rollout in K hit lethal hazard
    if (safeCount == 0 || minCost >= LETHAL_ROLLOUT_COST * 0.5f) {
        outStep.allUnsafe = true;
        ControlInput brake{};
        if (cfg.mode == RolloutMode::PLAYER) {
            const auto& ps = *static_cast<const PlayerSimState*>(currentState);
            const int32_t fx = detail::fastFloor(ps.x);
            const int32_t fy = detail::fastFloor(ps.y);
            const int32_t fz = detail::fastFloor(ps.z);
            const bool inLavaNow =
                ((ps.flags & PSF_TOUCHED_LAVA) != 0u) ||
                ((world.getProps(fx, fy, fz).flags & VF_LAVA) != 0u) ||
                ((world.getProps(fx, fy + 1, fz).flags & VF_LAVA) != 0u);
            if (inLavaNow) {
                // Never crouch in place inside lava; steer toward goal and swim/jump toward shore
                brake.forward = 1;
                if (cfg.allowJump) brake.flags |= CI_JUMP;
                if (!cfg.lockYaw) {
                    const float dx = ref.goalX - ps.x;
                    const float dz = ref.goalZ - ps.z;
                    if (dx * dx + dz * dz > 1e-6f) {
                        const float targetYaw = yawTowardXZ(ps.x, ps.z, ref.goalX, ref.goalZ);
                        brake.yawDelta = std::clamp(shortestAngleDeg(ps.yaw, targetYaw), -45.0f, 45.0f);
                    }
                }
            } else {
                brake.flags = CI_SNEAK;
            }
        } else if (cfg.mode == RolloutMode::BOAT) {
            brake.forward = -1;
        }
        sanitizeControl(brake, cfg);
        outStep.optimalAction = brake;
        nominalSeq_.assign(H, brake);
        return 0;
    }

    // 5. Softmax path-integral consensus over safe rollouts
    const float invLambda = 1.0f / std::max(cfg.lambda, 0.25f);
    std::vector<ControlInput> consensusSeq(H);
    std::vector<float> weights(K, 0.0f);
    double wSum = 0.0;
    for (uint32_t k = 0; k < K; ++k) {
        if (costScratch_[k] >= LETHAL_ROLLOUT_COST * 0.5f) continue;
        const float w = std::exp(-std::min((costScratch_[k] - minCost) * invLambda, 60.0f));
        weights[k] = w;
        wSum += static_cast<double>(w);
    }

    const float invWSum = (wSum > 1e-12) ? static_cast<float>(1.0 / wSum) : 0.0f;
    for (uint32_t t = 0; t < H; ++t) {
        float accYaw = 0.0f, accPitch = 0.0f;
        float accFwd = 0.0f, accStr = 0.0f;
        float pJump = 0.0f, pSprint = 0.0f, pSneak = 0.0f;
        float pPadL = 0.0f, pPadR = 0.0f, pBoost = 0.0f;

        for (uint32_t k = 0; k < K; ++k) {
            const float wn = weights[k] * invWSum;
            if (wn <= 0.0f) continue;
            const ControlInput& u = seqScratch_[static_cast<size_t>(k) * H + t];
            accYaw += wn * u.yawDelta;
            accPitch += wn * u.pitchDelta;
            accFwd += wn * static_cast<float>(u.forward);
            accStr += wn * static_cast<float>(u.strafe);
            if ((u.flags & CI_JUMP) != 0u)     pJump += wn;
            if ((u.flags & CI_SPRINT) != 0u)   pSprint += wn;
            if ((u.flags & CI_SNEAK) != 0u)    pSneak += wn;
            if ((u.flags & CI_PADDLE_L) != 0u) pPadL += wn;
            if ((u.flags & CI_PADDLE_R) != 0u) pPadR += wn;
            if ((u.flags & CI_BOOST) != 0u)    pBoost += wn;
        }

        ControlInput uc{};
        uc.yawDelta = accYaw;
        if (t == 0 && playerCleanGroundNav && std::hypot(ref.goalX - curX, ref.goalZ - curZ) >= 1.5f) {
            if (std::abs(playerCorridorYawErr) < 1.5f && std::abs(uc.yawDelta) < 2.8f && std::abs(accStr) <= 0.30f) {
                uc.yawDelta = 0.0f;
            } else if (std::abs(playerCorridorYawErr) < 7.0f &&
                       (uc.yawDelta * playerCorridorYawErr) > 0.0f &&
                       std::abs(uc.yawDelta) > std::abs(playerCorridorYawErr)) {
                uc.yawDelta = playerCorridorYawErr;
            }
        }
        uc.pitchDelta = playerSuppressPitch ? 0.0f : accPitch;
        uc.forward = (accFwd > 0.30f) ? 1 : ((accFwd < -0.30f) ? -1 : 0);
        uc.strafe  = (accStr > 0.30f) ? 1 : ((accStr < -0.30f) ? -1 : 0);
        if (pJump > 0.50f)   uc.flags |= CI_JUMP;
        if (pSprint > 0.50f) uc.flags |= CI_SPRINT;
        if (pSneak > 0.50f)  uc.flags |= CI_SNEAK;
        if (pPadL > 0.45f && pPadL > pPadR + 0.1f) uc.flags |= CI_PADDLE_L;
        else if (pPadR > 0.45f && pPadR > pPadL + 0.1f) uc.flags |= CI_PADDLE_R;
        if (pBoost > 0.50f)  uc.flags |= CI_BOOST;
        sanitizeControl(uc, cfg);
        consensusSeq[t] = uc;
    }

    // 6. Bimodal obstacle-split verification (Review Focus #1):
    // Re-simulate consensusSeq once on CPU (< 64 ticks, ~2 microseconds). If averaging left & right
    // paths walked straight into lava or degraded cost beyond J_min + 3*lambda, fall back to bestK!
    float consensusCost = LETHAL_ROLLOUT_COST;
    uint8_t consTermRaw[64]{};
    BatchRolloutRequest verifyReq{};
    verifyReq.mode = cfg.mode;
    verifyReq.numRollouts = 1;
    verifyReq.horizonTicks = H;
    verifyReq.singleInitialState = true;
    verifyReq.allowGpuDispatch = false;
    verifyReq.initialStates = currentState;
    verifyReq.controlSequences = consensusSeq.data();
    verifyReq.outCosts = &consensusCost;
    verifyReq.outTerminalStates = consTermRaw;
    router.evaluateBatch(world, danger, ref, verifyReq, scene);

    const ControlInput* bestSeq = seqScratch_.data() + static_cast<size_t>(bestK) * H;
    const float curGoalDist = std::hypot(ref.goalX - curX, ref.goalZ - curZ);
    const bool discreteImpulseLost =
        ((((bestSeq[0].flags ^ consensusSeq[0].flags) & (CI_JUMP | CI_SNEAK)) != 0u) &&
         (consensusCost > minCost + 4.0f)) ||
        (!cfg.lockYaw &&
         (std::abs(bestSeq[0].yawDelta - consensusSeq[0].yawDelta) > 15.0f) &&
         (consensusCost > minCost + 2.0f)) ||
        (!cfg.lockYaw && playerInWater &&
         (std::abs(bestSeq[0].pitchDelta - consensusSeq[0].pitchDelta) > 4.0f) &&
         (consensusCost > minCost + 1.0f)) ||
        (curGoalDist < 2.0f &&
         ((bestSeq[0].forward != consensusSeq[0].forward) ||
          (std::abs(bestSeq[0].yawDelta - consensusSeq[0].yawDelta) > 8.0f)) &&
         consensusCost > minCost + 1.0f);
    const ControlInput* chosenSeq = consensusSeq.data();
    const uint8_t* chosenTerm = consTermRaw;
    if (consensusCost >= LETHAL_ROLLOUT_COST * 0.5f ||
        consensusCost > minCost + 3.0f * std::max(cfg.lambda, 0.5f) ||
        discreteImpulseLost) {
        chosenSeq = bestSeq;
        chosenTerm = termScratch_.data() + static_cast<size_t>(bestK) * stateStride;
        outStep.usedBestFallback = true;
    }

    outStep.optimalAction = chosenSeq[0];
    if (playerCleanGroundNav && outStep.optimalAction.strafe == 0) {
        if (curGoalDist >= 1.2f) {
            if (std::abs(playerCorridorYawErr) < 1.5f && std::abs(outStep.optimalAction.yawDelta) < 4.0f) {
                outStep.optimalAction.yawDelta = 0.0f;
            } else if (std::abs(playerCorridorYawErr) < 7.0f &&
                       (outStep.optimalAction.yawDelta * playerCorridorYawErr) > 0.0f &&
                       std::abs(outStep.optimalAction.yawDelta) > std::abs(playerCorridorYawErr)) {
                outStep.optimalAction.yawDelta = playerCorridorYawErr;
            }
        } else if (curGoalDist < 0.50f && outStep.optimalAction.forward == 0 &&
                   (outStep.optimalAction.flags & CI_SNEAK) != 0u) {
            outStep.optimalAction.yawDelta = 0.0f;
        }
        sanitizeControl(outStep.optimalAction, cfg);
    }
    if (playerSuppressPitch) {
        outStep.optimalAction.pitchDelta = 0.0f;
    }

    // Compute predicted cross-track drift in centimeters for HUD telemetry
    float termX = curX, termY = curY, termZ = curZ;
    if (cfg.mode == RolloutMode::PLAYER) {
        const auto& ts = *reinterpret_cast<const PlayerSimState*>(chosenTerm);
        termX = ts.x; termY = ts.y; termZ = ts.z;
    } else if (cfg.mode == RolloutMode::BOAT) {
        const auto& ts = *reinterpret_cast<const BoatSimState*>(chosenTerm);
        termX = ts.x; termY = ts.y; termZ = ts.z;
    } else {
        const auto& ts = *reinterpret_cast<const ElytraSimState*>(chosenTerm);
        termX = ts.x; termY = ts.y; termZ = ts.z;
    }
    float dummyArc = 0.0f;
    const float trackSq = computeRibbonTrackSq(ref, termX, termY, termZ, dummyArc);
    outStep.predictedDriftCm = std::sqrt(std::max(trackSq, 0.0f)) * 100.0f;

    // Warm-start shift for next tick
    for (uint32_t t = 0; t + 1 < H; ++t) {
        nominalSeq_[t] = chosenSeq[t + 1];
    }
    nominalSeq_[H - 1] = chosenSeq[H - 1];

    return 0;
}

} // namespace frankenstein::tungsten
