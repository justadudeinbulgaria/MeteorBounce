#pragma once

#include "Vec3.hpp"
#include <optional>
#include <limits>
#include <cmath>

namespace frankenstein::math {

struct Ray {
    Vec3 origin;
    Vec3 direction;
    Vec3 invDirection;
    int sign[3];

    Ray(const Vec3& orig, const Vec3& dir) noexcept
        : origin(orig), direction(dir.normalize()) {
        invDirection = {
            std::abs(direction.x) > 1e-12 ? 1.0 / direction.x : (direction.x >= 0 ? 1e12 : -1e12),
            std::abs(direction.y) > 1e-12 ? 1.0 / direction.y : (direction.y >= 0 ? 1e12 : -1e12),
            std::abs(direction.z) > 1e-12 ? 1.0 / direction.z : (direction.z >= 0 ? 1e12 : -1e12)
        };
        sign[0] = invDirection.x < 0 ? 1 : 0;
        sign[1] = invDirection.y < 0 ? 1 : 0;
        sign[2] = invDirection.z < 0 ? 1 : 0;
    }

    [[nodiscard]] Vec3 pointAt(double t) const noexcept {
        return origin + direction * t;
    }
};

} // namespace frankenstein::math
