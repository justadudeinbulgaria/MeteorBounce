#include "../../include/hotpoint/HotpointSolver.hpp"
#include <limits>
#include <algorithm>

namespace frankenstein::hotpoint {

bool HotpointSolver::isLineOfSightClear(
    const Vec3& from,
    const Vec3& to,
    const std::vector<AABB>& obstacles
) noexcept {
    Vec3 diff = to - from;
    double dist = diff.length();
    if (dist < 1e-6) return true;

    Ray ray(from, diff);
    double hitDist = 0.0;
    Vec3 hitPoint;

    for (const auto& box : obstacles) {
        // Test if ray intersects block before reaching target point
        if (box.intersectsRay(ray, dist - 0.05, hitDist, hitPoint)) {
            // Ignore if collision is right at target
            if (hitDist < dist - 0.05) {
                return false;
            }
        }
    }
    return true;
}

float HotpointSolver::calculateScore(const Hotpoint& hp) const noexcept {
    switch (config_.strategy) {
        case TargetStrategy::LEAST_ROTATION_DELTA:
            // Primary metric: minimum cursor deviation
            return 1000.0f - (hp.angularDelta * 10.0f) + (hp.isVisible ? 50.0f : -200.0f);

        case TargetStrategy::MAX_DAMAGE_WEIGHT:
            // Primary metric: anatomical damage multiplier (head/chest)
            return (hp.weight * 50.0f) + (hp.isVisible ? 100.0f : -150.0f) - (hp.angularDelta * 0.5f);

        case TargetStrategy::NEAREST_DISTANCE:
            // Primary metric: shortest physical distance
            return 1000.0f - static_cast<float>(hp.distance * 100.0) + (hp.isVisible ? 50.0f : -200.0f);

        case TargetStrategy::HYBRID_TACTICAL:
        default: {
            float visibilityScore = hp.isVisible ? 80.0f : (config_.throughWallsAllowed ? -30.0f : -1000.0f);
            float weightBonus = hp.weight * config_.weightMultiplier;
            float anglePenalty = hp.angularDelta * config_.deltaAnglePenalty;
            float distancePenalty = static_cast<float>(hp.distance) * config_.distancePenalty;

            return visibilityScore + weightBonus - anglePenalty - distancePenalty;
        }
    }
}

SolvedHotpointResult HotpointSolver::solve(
    const Vec3& eyesPos,
    const Rotation& currentRotation,
    std::vector<Hotpoint>& hotpoints,
    const std::vector<AABB>& obstacles
) const {
    SolvedHotpointResult result;
    if (hotpoints.empty()) return result;

    double maxRangeSqr = config_.maxRange * config_.maxRange;
    double maxWallRangeSqr = config_.maxWallRange * config_.maxWallRange;

    Hotpoint* bestHotpoint = nullptr;
    float bestScore = -1e30f;

    for (auto& hp : hotpoints) {
        double distSqr = eyesPos.distanceToSqr(hp.position);
        hp.distance = std::sqrt(distSqr);

        // 1. Line-of-sight visibility check
        hp.isVisible = isLineOfSightClear(eyesPos, hp.position, obstacles);

        // 2. Range filtering
        if (hp.isVisible) {
            if (distSqr > maxRangeSqr) continue;
        } else {
            if (!config_.throughWallsAllowed || distSqr > maxWallRangeSqr) continue;
        }

        // 3. Aim angle & delta calculations
        Rotation rotToPoint = Rotation::lookingAt(hp.position, eyesPos);
        hp.angularDelta = currentRotation.deltaLengthTo(rotToPoint);

        // 4. FOV check
        if (hp.angularDelta > config_.maxFov) continue;

        // 5. Score evaluation
        hp.finalScore = calculateScore(hp);

        if (hp.finalScore > bestScore) {
            bestScore = hp.finalScore;
            bestHotpoint = &hp;
        }
    }

    if (bestHotpoint != nullptr) {
        result.hasTarget = true;
        result.selectedHotpoint = *bestHotpoint;
        
        Rotation aim = Rotation::lookingAt(bestHotpoint->position, eyesPos);
        if (config_.gcdSensitivity > 0.0f) {
            aim = aim.snapToGcd(config_.gcdSensitivity);
        }

        result.targetRotation = aim;
        result.rotationDelta = currentRotation.deltaTo(aim);
        result.targetDistance = bestHotpoint->distance;
        result.isVisible = bestHotpoint->isVisible;
    }

    return result;
}

SolvedHotpointResult HotpointSolver::solveTarget(
    const Vec3& eyesPos,
    const Rotation& currentRotation,
    const AABB& targetBox,
    const Vec3& targetVelocity,
    double targetEyeHeight,
    const std::vector<AABB>& obstacles
) const {
    std::vector<Hotpoint> hotpoints = generator_.generate(
        targetBox,
        eyesPos,
        targetEyeHeight,
        targetVelocity,
        config_.predictionTicks,
        config_.generatorMode
    );

    return solve(eyesPos, currentRotation, hotpoints, obstacles);
}

} // namespace frankenstein::hotpoint
