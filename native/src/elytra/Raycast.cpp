#include "Raycast.hpp"
#include "../../include/elytra/ElytraPathfinder.hpp"

#include <cmath>
#include <limits>

namespace frankenstein::elytra {

bool raycast(const Context& context, int mode, const double* a, const double* b, double* hitPos) {
    constexpr double LIMIT = 3.2e7;  // beyond the world border; also keeps the int casts defined
    for (int i = 0; i < 3; ++i) {
        if (!std::isfinite(a[i]) || !std::isfinite(b[i]) || std::fabs(a[i]) > LIMIT || std::fabs(b[i]) > LIMIT) {
            if (hitPos) {
                for (int k = 0; k < 3; ++k) hitPos[k] = a[k];
            }
            return true;
        }
    }
    const double d[3] = {b[0] - a[0], b[1] - a[1], b[2] - a[2]};
    int cell[3] = {static_cast<int>(std::floor(a[0])), static_cast<int>(std::floor(a[1])),
                   static_cast<int>(std::floor(a[2]))};
    const int end[3] = {static_cast<int>(std::floor(b[0])), static_cast<int>(std::floor(b[1])),
                        static_cast<int>(std::floor(b[2]))};

    int step[3];
    double tMax[3], tDelta[3];
    constexpr double INF = std::numeric_limits<double>::infinity();
    for (int i = 0; i < 3; ++i) {
        if (d[i] > 0) {
            step[i] = 1;
            tDelta[i] = 1.0 / d[i];
            tMax[i] = (cell[i] + 1 - a[i]) / d[i];
        } else if (d[i] < 0) {
            step[i] = -1;
            tDelta[i] = -1.0 / d[i];
            tMax[i] = (cell[i] - a[i]) / d[i];
        } else {
            step[i] = 0;
            tDelta[i] = INF;
            tMax[i] = INF;
        }
    }

    double tEntry = 0.0;
    // Generous bound: every step moves one cell along one axis
    const int maxSteps = std::abs(end[0] - cell[0]) + std::abs(end[1] - cell[1]) + std::abs(end[2] - cell[2]) + 1;
    for (int n = 0; n <= maxSteps; ++n) {
        if (solidAt(context, cell[0], cell[1], cell[2], mode)) {
            if (hitPos) {
                for (int i = 0; i < 3; ++i) hitPos[i] = a[i] + d[i] * tEntry;
            }
            return true;
        }
        const int axis = tMax[0] < tMax[1] ? (tMax[0] < tMax[2] ? 0 : 2) : (tMax[1] < tMax[2] ? 1 : 2);
        // Entering a block exactly where the segment ends does not count
        if (tMax[axis] >= 1.0) return false;
        tEntry = tMax[axis];
        cell[axis] += step[axis];
        tMax[axis] += tDelta[axis];
    }
    return false;
}

}  // namespace frankenstein::elytra

using frankenstein::elytra::Context;

extern "C" {

FRANKEN_EXPORT int32_t elytra_is_visible(int64_t ctx, int32_t mode, double x1, double y1, double z1,
                                         double x2, double y2, double z2) {
    if (!ctx) return 0;
    const double a[3] = {x1, y1, z1}, b[3] = {x2, y2, z2};
    const auto& context = *reinterpret_cast<const Context*>(ctx);
    const auto lock = context.readLock();
    return frankenstein::elytra::raycast(context, mode, a, b, nullptr) ? 0 : 1;
}

FRANKEN_EXPORT int32_t elytra_is_visible_multi(int64_t ctx, int32_t mode, int32_t count, const double* src,
                                               const double* dst, int32_t anyIfTrueElseAll) {
    if (!ctx || !src || !dst) return -1;
    const auto& context = *reinterpret_cast<const Context*>(ctx);
    const auto lock = context.readLock();
    for (int32_t i = 0; i < count; ++i) {
        const bool visible = !frankenstein::elytra::raycast(context, mode, src + 3 * i, dst + 3 * i, nullptr);
        // any: first visible segment; all: first segment that is not visible
        if (visible == (anyIfTrueElseAll != 0)) return i;
    }
    return -1;
}

FRANKEN_EXPORT void elytra_raytrace(int64_t ctx, int32_t mode, int32_t count, const double* src, const double* dst,
                                    uint8_t* hitsOut, double* hitPosOutOrNull) {
    if (!ctx || !src || !dst || !hitsOut) return;
    const auto& context = *reinterpret_cast<const Context*>(ctx);
    const auto lock = context.readLock();
    for (int32_t i = 0; i < count; ++i) {
        double* hitPos = hitPosOutOrNull ? hitPosOutOrNull + 3 * i : nullptr;
        double scratch[3];
        const bool hit = frankenstein::elytra::raycast(context, mode, src + 3 * i, dst + 3 * i, hitPos ? scratch : nullptr);
        hitsOut[i] = hit ? 1 : 0;
        if (hit && hitPos) {
            for (int k = 0; k < 3; ++k) hitPos[k] = scratch[k];
        }
    }
}

}  // extern "C"
