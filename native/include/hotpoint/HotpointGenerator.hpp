#pragma once

#include "Hotpoint.hpp"
#include "../math/Vec3.hpp"
#include "../math/AABB.hpp"
#include <vector>

namespace frankenstein::hotpoint {

using math::Vec3;
using math::AABB;

enum class GeneratorMode {
    MINIMAL = 0,    // Head, Chest, Pelvis, ClosestSurface (4 points - fastest)
    STANDARD = 1,   // Full 12-point anatomical skeletal distribution
    AGGRESSIVE = 2  // Anatomical points + Face center & perimeter grid samples (28+ points)
};

class HotpointGenerator {
public:
    HotpointGenerator() = default;

    /**
     * Generates candidate aim hotpoints for an entity bounding box.
     * 
     * @param box Target entity's Axis-Aligned Bounding Box
     * @param eyesPos Player eye position (for computing dynamic closest surface point)
     * @param eyeHeight Entity eye height relative to its base
     * @param velocity Entity velocity vector for motion prediction
     * @param predictionTicks Interpolation/extrapolation ticks ahead
     * @param mode Detail level of generated hotpoints
     * @return Vector of candidate Hotpoint objects
     */
    [[nodiscard]] std::vector<Hotpoint> generate(
        const AABB& box,
        const Vec3& eyesPos,
        double eyeHeight = 1.62,
        const Vec3& velocity = Vec3::ZERO,
        double predictionTicks = 0.0,
        GeneratorMode mode = GeneratorMode::STANDARD
    ) const;

    /**
     * Samples dense volumetric points within an AABB.
     */
    [[nodiscard]] std::vector<Vec3> sampleVolumeGrid(const AABB& box, int subdivisions = 3) const;

    /**
     * Samples points on the perimeter surfaces facing the observer.
     */
    [[nodiscard]] std::vector<Vec3> sampleVisibleFaces(const AABB& box, const Vec3& eyesPos, int samplesPerFace = 4) const;
};

} // namespace frankenstein::hotpoint
