#pragma once

#include "Hotpoint.hpp"
#include "HotpointGenerator.hpp"
#include "../math/Vec3.hpp"
#include "../math/Rotation.hpp"
#include "../math/AABB.hpp"
#include "../math/Ray.hpp"
#include <vector>
#include <span>
#include <functional>

namespace frankenstein::hotpoint {

using math::Vec3;
using math::Rotation;
using math::AABB;
using math::Ray;

enum class TargetStrategy {
    LEAST_ROTATION_DELTA = 0,   // Minimizes cursor movement for smooth / bypass aiming
    MAX_DAMAGE_WEIGHT = 1,      // Prioritizes high-value anatomical spots (Head, Chest)
    NEAREST_DISTANCE = 2,       // Closest 3D euclidean distance
    HYBRID_TACTICAL = 3         // Combined score: visibility, angular delta, weight, and distance
};

struct SolverConfig {
    double maxRange{6.0};               // Maximum direct line-of-sight attack range
    double maxWallRange{3.0};           // Maximum through-wall attack range
    float maxFov{180.0f};               // Max angular deviation from current aim (degrees)
    TargetStrategy strategy{TargetStrategy::HYBRID_TACTICAL};
    GeneratorMode generatorMode{GeneratorMode::STANDARD};
    bool throughWallsAllowed{false};
    float gcdSensitivity{0.0f};         // Minecraft mouse GCD quantization (0 to disable)
    double predictionTicks{0.0};        // Velocity prediction lead in ticks
    float weightMultiplier{20.0f};      // Score weighting factor
    float deltaAnglePenalty{1.2f};      // Angular deviation penalty factor
    float distancePenalty{1.5f};        // Distance penalty factor
};

class HotpointSolver {
public:
    explicit HotpointSolver(SolverConfig config = SolverConfig{}) : config_(config) {}

    void setConfig(const SolverConfig& config) noexcept { config_ = config; }
    [[nodiscard]] const SolverConfig& getConfig() const noexcept { return config_; }

    /**
     * Solves for the optimal hotpoint to aim at given candidate hotpoints and environmental occluders.
     *
     * @param eyesPos Player eye position
     * @param currentRotation Current player/server rotation
     * @param hotpoints Candidate hotpoints
     * @param obstacles Bounding boxes of world blocks/colliders between player and target
     * @return SolvedHotpointResult containing chosen point and calculated aim angles
     */
    [[nodiscard]] SolvedHotpointResult solve(
        const Vec3& eyesPos,
        const Rotation& currentRotation,
        std::vector<Hotpoint>& hotpoints,
        const std::vector<AABB>& obstacles
    ) const;

    /**
     * Convenience method: Generates hotpoints from target AABB and solves in one pass.
     */
    [[nodiscard]] SolvedHotpointResult solveTarget(
        const Vec3& eyesPos,
        const Rotation& currentRotation,
        const AABB& targetBox,
        const Vec3& targetVelocity,
        double targetEyeHeight,
        const std::vector<AABB>& obstacles
    ) const;

    /**
     * Tests if line of sight between two points is clear of obstacles.
     */
    [[nodiscard]] static bool isLineOfSightClear(
        const Vec3& from,
        const Vec3& to,
        const std::vector<AABB>& obstacles
    ) noexcept;

private:
    SolverConfig config_;
    HotpointGenerator generator_;

    [[nodiscard]] float calculateScore(const Hotpoint& hp) const noexcept;
};

} // namespace frankenstein::hotpoint
