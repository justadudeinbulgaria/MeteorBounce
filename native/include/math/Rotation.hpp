#pragma once

#include "Vec3.hpp"
#include <cmath>
#include <algorithm>
#include <string>
#include <sstream>

namespace frankenstein::math {

constexpr double PI = 3.14159265358979323846;
constexpr double RAD_TO_DEG = 180.0 / PI;
constexpr double DEG_TO_RAD = PI / 180.0;

/**
 * Wraps an angle in degrees to the [-180.0, 180.0) range.
 */
inline double wrapDegrees(double angle) noexcept {
    angle = std::fmod(angle + 180.0, 360.0);
    if (angle < 0.0) angle += 360.0;
    return angle - 180.0;
}

inline float wrapDegrees(float angle) noexcept {
    return static_cast<float>(wrapDegrees(static_cast<double>(angle)));
}

/**
 * Euler Angle Rotation representation (Yaw, Pitch) matching Minecraft client conventions.
 * Yaw: Horizontal rotation around Y-axis (degrees, wrapped -180 to 180).
 * Pitch: Vertical rotation around X-axis (degrees, clamped -90 to 90).
 */
struct Rotation {
    float yaw{0.0f};
    float pitch{0.0f};
    bool isNormalized{false};

    constexpr Rotation() noexcept = default;
    constexpr Rotation(float yaw_, float pitch_, bool normalized = false) noexcept
        : yaw(yaw_), pitch(pitch_), isNormalized(normalized) {}

    /**
     * Constructs a Rotation aiming from [from] position towards [target] position.
     */
    static Rotation lookingAt(const Vec3& target, const Vec3& from) noexcept {
        Vec3 diff = target - from;
        double diffX = diff.x;
        double diffY = diff.y;
        double diffZ = diff.z;
        double distXZ = std::sqrt(diffX * diffX + diffZ * diffZ);

        auto yawDeg = static_cast<float>(wrapDegrees(std::atan2(diffZ, diffX) * RAD_TO_DEG - 90.0));
        auto pitchDeg = static_cast<float>(wrapDegrees(-std::atan2(diffY, distXZ) * RAD_TO_DEG));

        return {yawDeg, std::clamp(pitchDeg, -90.0f, 90.0f), true};
    }

    /**
     * Converts Yaw and Pitch to a 3D unit direction vector.
     */
    [[nodiscard]] Vec3 toDirectionVector() const noexcept {
        double yawRad = yaw * DEG_TO_RAD;
        double pitchRad = pitch * DEG_TO_RAD;

        double cosPitch = std::cos(pitchRad);
        double sinPitch = std::sin(pitchRad);
        double cosYaw = std::cos(yawRad);
        double sinYaw = std::sin(yawRad);

        return {
            -sinYaw * cosPitch,
            -sinPitch,
            cosYaw * cosPitch
        };
    }

    /**
     * Calculates the wrapped difference between this rotation and another.
     */
    [[nodiscard]] Rotation deltaTo(const Rotation& target) const noexcept {
        return {
            wrapDegrees(target.yaw - yaw),
            target.pitch - pitch
        };
    }

    /**
     * Angular Euclidean distance between rotations.
     */
    [[nodiscard]] float deltaLengthTo(const Rotation& target) const noexcept {
        Rotation d = deltaTo(target);
        return std::sqrt(d.yaw * d.yaw + d.pitch * d.pitch);
    }

    /**
     * Calculates great-circle angle difference in degrees between direction vectors.
     */
    [[nodiscard]] float directionAngleTo(const Rotation& other) const noexcept {
        Vec3 dir1 = toDirectionVector();
        Vec3 dir2 = other.toDirectionVector();
        double dotProd = std::clamp(dir1.dot(dir2), -1.0, 1.0);
        return static_cast<float>(std::acos(dotProd) * RAD_TO_DEG);
    }

    /**
     * Linear interpolation towards another rotation.
     */
    [[nodiscard]] Rotation lerp(const Rotation& target, float factor) const noexcept {
        Rotation d = deltaTo(target);
        return {
            wrapDegrees(yaw + d.yaw * factor),
            std::clamp(pitch + d.pitch * factor, -90.0f, 90.0f),
            true
        };
    }

    /**
     * Quantizes rotation angles to the Minecraft mouse sensitivity GCD grid.
     */
    [[nodiscard]] Rotation snapToGcd(float gcd) const noexcept {
        if (gcd <= 0.0f) return *this;
        float snappedYaw = std::round(yaw / gcd) * gcd;
        float snappedPitch = std::round(pitch / gcd) * gcd;
        return {wrapDegrees(snappedYaw), std::clamp(snappedPitch, -90.0f, 90.0f), true};
    }

    [[nodiscard]] std::string toString() const {
        std::ostringstream ss;
        ss << "Rot(yaw=" << yaw << ", pitch=" << pitch << ")";
        return ss.str();
    }
};

} // namespace frankenstein::math
