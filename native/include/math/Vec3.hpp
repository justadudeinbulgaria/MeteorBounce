#pragma once

#include <cmath>
#include <string>
#include <sstream>
#include <algorithm>

namespace frankenstein::math {

/**
 * High-performance 3D Vector with SIMD-friendly layout.
 */
struct Vec3 {
    double x{0.0};
    double y{0.0};
    double z{0.0};

    constexpr Vec3() noexcept = default;
    constexpr Vec3(double x_, double y_, double z_) noexcept : x(x_), y(y_), z(z_) {}

    // Vector arithmetic
    constexpr Vec3 operator+(const Vec3& o) const noexcept { return {x + o.x, y + o.y, z + o.z}; }
    constexpr Vec3 operator-(const Vec3& o) const noexcept { return {x - o.x, y - o.y, z - o.z}; }
    constexpr Vec3 operator*(double s) const noexcept { return {x * s, y * s, z * s}; }
    constexpr Vec3 operator/(double s) const noexcept { double inv = 1.0 / s; return {x * inv, y * inv, z * inv}; }
    constexpr Vec3 operator-() const noexcept { return {-x, -y, -z}; }

    Vec3& operator+=(const Vec3& o) noexcept { x += o.x; y += o.y; z += o.z; return *this; }
    Vec3& operator-=(const Vec3& o) noexcept { x -= o.x; y -= o.y; z -= o.z; return *this; }
    Vec3& operator*=(double s) noexcept { x *= s; y *= s; z *= s; return *this; }
    Vec3& operator/=(double s) noexcept { double inv = 1.0 / s; x *= inv; y *= inv; z *= inv; return *this; }

    constexpr bool operator==(const Vec3& o) const noexcept {
        constexpr double eps = 1e-7;
        return std::abs(x - o.x) < eps && std::abs(y - o.y) < eps && std::abs(z - o.z) < eps;
    }
    constexpr bool operator!=(const Vec3& o) const noexcept { return !(*this == o); }

    // Linear algebra
    [[nodiscard]] constexpr double dot(const Vec3& o) const noexcept {
        return x * o.x + y * o.y + z * o.z;
    }

    [[nodiscard]] constexpr Vec3 cross(const Vec3& o) const noexcept {
        return {
            y * o.z - z * o.y,
            z * o.x - x * o.z,
            x * o.y - y * o.x
        };
    }

    [[nodiscard]] constexpr double lengthSqr() const noexcept {
        return x * x + y * y + z * z;
    }

    [[nodiscard]] double length() const noexcept {
        return std::sqrt(lengthSqr());
    }

    [[nodiscard]] double distanceTo(const Vec3& o) const noexcept {
        return (*this - o).length();
    }

    [[nodiscard]] constexpr double distanceToSqr(const Vec3& o) const noexcept {
        return (*this - o).lengthSqr();
    }

    [[nodiscard]] constexpr double horizontalDistanceToSqr(const Vec3& o) const noexcept {
        double dx = x - o.x;
        double dz = z - o.z;
        return dx * dx + dz * dz;
    }

    [[nodiscard]] double horizontalDistanceTo(const Vec3& o) const noexcept {
        return std::sqrt(horizontalDistanceToSqr(o));
    }

    [[nodiscard]] Vec3 normalize() const noexcept {
        double lenSq = lengthSqr();
        if (lenSq < 1e-12) return {0.0, 0.0, 0.0};
        double invLen = 1.0 / std::sqrt(lenSq);
        return {x * invLen, y * invLen, z * invLen};
    }

    [[nodiscard]] Vec3 lerp(const Vec3& target, double t) const noexcept {
        return {
            x + (target.x - x) * t,
            y + (target.y - y) * t,
            z + (target.z - z) * t
        };
    }

    [[nodiscard]] constexpr Vec3 fma(double scale, const Vec3& other) const noexcept {
        return {
            x + scale * other.x,
            y + scale * other.y,
            z + scale * other.z
        };
    }

    [[nodiscard]] std::string toString() const {
        std::ostringstream ss;
        ss << "(" << x << ", " << y << ", " << z << ")";
        return ss.str();
    }

    static const Vec3 ZERO;
    static const Vec3 UP;
    static const Vec3 DOWN;
    static const Vec3 NORTH;
    static const Vec3 SOUTH;
    static const Vec3 EAST;
    static const Vec3 WEST;
};

inline constexpr Vec3 Vec3::ZERO{0.0, 0.0, 0.0};
inline constexpr Vec3 Vec3::UP{0.0, 1.0, 0.0};
inline constexpr Vec3 Vec3::DOWN{0.0, -1.0, 0.0};
inline constexpr Vec3 Vec3::NORTH{0.0, 0.0, -1.0};
inline constexpr Vec3 Vec3::SOUTH{0.0, 0.0, 1.0};
inline constexpr Vec3 Vec3::EAST{1.0, 0.0, 0.0};
inline constexpr Vec3 Vec3::WEST{-1.0, 0.0, 0.0};

} // namespace frankenstein::math
