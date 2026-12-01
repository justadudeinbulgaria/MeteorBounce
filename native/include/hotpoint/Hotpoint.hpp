#pragma once

#include "HotpointType.hpp"
#include "../math/Vec3.hpp"
#include "../math/Rotation.hpp"
#include <string>
#include <sstream>

namespace frankenstein::hotpoint {

using math::Vec3;
using math::Rotation;

/**
 * Represents a single anatomical or geometric aim hotpoint on an entity.
 */
struct Hotpoint {
    Vec3 position;              // Absolute world coordinates
    Vec3 relativeOffset;        // Offset relative to entity bounding box min [0..1 range]
    HotpointType type{HotpointType::CHEST};
    float weight{1.0f};         // Priority / strategic score weight
    bool isVisible{false};      // Line of sight unobstructed
    double distance{0.0};       // Distance to player eyes
    float angularDelta{0.0f};   // Angular distance (deg) from player's current crosshair
    float finalScore{0.0f};     // Evaluated score for target selection

    constexpr Hotpoint() noexcept = default;
    constexpr Hotpoint(const Vec3& pos, HotpointType type_, const Vec3& relOffset = Vec3::ZERO, float w = 1.0f) noexcept
        : position(pos), relativeOffset(relOffset), type(type_), weight(w) {}

    [[nodiscard]] std::string toString() const {
        std::ostringstream ss;
        ss << "Hotpoint(" << getHotpointTypeName(type)
           << " @ " << position.toString()
           << ", score=" << finalScore
           << ", visible=" << (isVisible ? "true" : "false")
           << ", delta=" << angularDelta << " deg)";
        return ss.str();
    }
};

/**
 * Result of solving the best target hotpoint for an attack tick.
 */
struct SolvedHotpointResult {
    bool hasTarget{false};
    Hotpoint selectedHotpoint;
    Rotation targetRotation;
    Rotation rotationDelta;
    double targetDistance{0.0};
    bool isVisible{false};

    [[nodiscard]] std::string toString() const {
        if (!hasTarget) return "SolvedHotpointResult(NO_TARGET)";
        std::ostringstream ss;
        ss << "SolvedHotpointResult(Type=" << getHotpointTypeName(selectedHotpoint.type)
           << ", Target=" << selectedHotpoint.position.toString()
           << ", AimYaw=" << targetRotation.yaw << ", AimPitch=" << targetRotation.pitch
           << ", DeltaLength=" << rotationDelta.deltaLengthTo(Rotation(0,0))
           << ", Dist=" << targetDistance
           << ", Visible=" << (isVisible ? "YES" : "NO") << ")";
        return ss.str();
    }
};

} // namespace frankenstein::hotpoint
