#pragma once

#include "Vec3.hpp"
#include "Ray.hpp"
#include <vector>
#include <array>
#include <algorithm>
#include <optional>
#include <string>
#include <sstream>

namespace frankenstein::math {

enum class Direction {
    DOWN = 0,
    UP = 1,
    NORTH = 2,
    SOUTH = 3,
    WEST = 4,
    EAST = 5
};

/**
 * Axis-Aligned Bounding Box (AABB) with high-performance raycasting and geometric sampling.
 */
struct AABB {
    double minX{0.0};
    double minY{0.0};
    double minZ{0.0};
    double maxX{0.0};
    double maxY{0.0};
    double maxZ{0.0};

    constexpr AABB() noexcept = default;
    constexpr AABB(double x1, double y1, double z1, double x2, double y2, double z2) noexcept
        : minX(std::min(x1, x2)), minY(std::min(y1, y2)), minZ(std::min(z1, z2)),
          maxX(std::max(x1, x2)), maxY(std::max(y1, y2)), maxZ(std::max(z1, z2)) {}

    static AABB fromCenterAndExtents(const Vec3& center, double halfX, double halfY, double halfZ) noexcept {
        return {
            center.x - halfX, center.y - halfY, center.z - halfZ,
            center.x + halfX, center.y + halfY, center.z + halfZ
        };
    }

    [[nodiscard]] constexpr Vec3 getCenter() const noexcept {
        return {
            (minX + maxX) * 0.5,
            (minY + maxY) * 0.5,
            (minZ + maxZ) * 0.5
        };
    }

    [[nodiscard]] constexpr Vec3 getSize() const noexcept {
        return {maxX - minX, maxY - minY, maxZ - minZ};
    }

    [[nodiscard]] constexpr double getWidth() const noexcept { return maxX - minX; }
    [[nodiscard]] constexpr double getHeight() const noexcept { return maxY - minY; }
    [[nodiscard]] constexpr double getDepth() const noexcept { return maxZ - minZ; }

    [[nodiscard]] constexpr bool contains(const Vec3& p) const noexcept {
        return p.x >= minX && p.x <= maxX &&
               p.y >= minY && p.y <= maxY &&
               p.z >= minZ && p.z <= maxZ;
    }

    [[nodiscard]] constexpr AABB offset(const Vec3& off) const noexcept {
        return {
            minX + off.x, minY + off.y, minZ + off.z,
            maxX + off.x, maxY + off.y, maxZ + off.z
        };
    }

    [[nodiscard]] constexpr AABB expand(double dx, double dy, double dz) const noexcept {
        return {
            minX - dx, minY - dy, minZ - dz,
            maxX + dx, maxY + dy, maxZ + dz
        };
    }

    [[nodiscard]] constexpr AABB expand(double amount) const noexcept {
        return expand(amount, amount, amount);
    }

    [[nodiscard]] Vec3 getNearestPoint(const Vec3& from) const noexcept {
        return {
            std::clamp(from.x, minX, maxX),
            std::clamp(from.y, minY, maxY),
            std::clamp(from.z, minZ, maxZ)
        };
    }

    [[nodiscard]] double distanceToSqr(const Vec3& p) const noexcept {
        double dx = std::max({minX - p.x, p.x - maxX, 0.0});
        double dy = std::max({minY - p.y, p.y - maxY, 0.0});
        double dz = std::max({minZ - p.z, p.z - maxZ, 0.0});
        return dx * dx + dy * dy + dz * dz;
    }

    [[nodiscard]] std::array<Vec3, 8> getVertices() const noexcept {
        return {
            Vec3{minX, minY, minZ},
            Vec3{minX, minY, maxZ},
            Vec3{minX, maxY, minZ},
            Vec3{minX, maxY, maxZ},
            Vec3{maxX, minY, minZ},
            Vec3{maxX, minY, maxZ},
            Vec3{maxX, maxY, minZ},
            Vec3{maxX, maxY, maxZ}
        };
    }

    [[nodiscard]] Vec3 getFaceCenter(Direction dir) const noexcept {
        Vec3 c = getCenter();
        switch (dir) {
            case Direction::DOWN:  return {c.x, minY, c.z};
            case Direction::UP:    return {c.x, maxY, c.z};
            case Direction::NORTH: return {c.x, c.y, minZ};
            case Direction::SOUTH: return {c.x, c.y, maxZ};
            case Direction::WEST:  return {minX, c.y, c.z};
            case Direction::EAST:  return {maxX, c.y, c.z};
        }
        return c;
    }

    /**
     * Highly optimized branchless slab ray-AABB intersection algorithm.
     * Returns true if ray intersects this box within [0, maxDistance], writing entry distance to outDistance.
     */
    [[nodiscard]] bool intersectsRay(const Ray& ray, double maxDistance, double& outDistance, Vec3& outHitPoint) const noexcept {
        double bounds[2][3] = {
            {minX, minY, minZ},
            {maxX, maxY, maxZ}
        };

        double tmin = (bounds[ray.sign[0]][0] - ray.origin.x) * ray.invDirection.x;
        double tmax = (bounds[1 - ray.sign[0]][0] - ray.origin.x) * ray.invDirection.x;

        double tymin = (bounds[ray.sign[1]][1] - ray.origin.y) * ray.invDirection.y;
        double tymax = (bounds[1 - ray.sign[1]][1] - ray.origin.y) * ray.invDirection.y;

        if ((tmin > tymax) || (tymin > tmax)) return false;
        if (tymin > tmin) tmin = tymin;
        if (tymax < tmax) tmax = tymax;

        double tzmin = (bounds[ray.sign[2]][2] - ray.origin.z) * ray.invDirection.z;
        double tzmax = (bounds[1 - ray.sign[2]][2] - ray.origin.z) * ray.invDirection.z;

        if ((tmin > tzmax) || (tzmin > tmax)) return false;
        if (tzmin > tmin) tmin = tzmin;
        if (tzmax < tmax) tmax = tzmax;

        // Intersection behind ray start or beyond maxDistance
        if (tmax < 0.0) return false;
        
        // If inside the box, entry t is 0 or tmax
        double tHit = (tmin >= 0.0) ? tmin : tmax;
        if (tHit > maxDistance) return false;

        outDistance = tHit;
        outHitPoint = ray.pointAt(tHit);
        return true;
    }

    [[nodiscard]] std::string toString() const {
        std::ostringstream ss;
        ss << "AABB([" << minX << ", " << minY << ", " << minZ << "] -> [" << maxX << ", " << maxY << ", " << maxZ << "])";
        return ss.str();
    }
};

} // namespace frankenstein::math
