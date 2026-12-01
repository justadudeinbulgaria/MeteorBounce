#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32) || defined(__CYGWIN__)
  #define FRANKEN_EXPORT __declspec(dllexport)
#else
  #define FRANKEN_EXPORT __attribute__((visibility("default")))
#endif

/**
 * High-performance C-ABI Interface for Native Graphics & Math Calculations.
 * Designed to eliminate unnecessary JVM object churn and offload heavy vector math.
 */

/**
 * Vectorized batch entity distance culler.
 * @param px, py, pz: Center position (camera/player).
 * @param coords: Flat double array [x0, y0, z0, x1, y1, z1, ...] of size count * 3.
 * @param count: Number of entities.
 * @param maxDistSq: Maximum allowable distance squared.
 * @param outVisible: Byte array of size count (1 = visible, 0 = culled).
 * @return Number of visible entities.
 */
FRANKEN_EXPORT int32_t batch_cull_entities_native(
    double px, double py, double pz,
    const double* coords,
    int32_t count,
    double maxDistSq,
    uint8_t* outVisible
);

/**
 * Fast batch trigonometric calculation (sin + cos) for rotation matrices & rendering.
 */
FRANKEN_EXPORT void batch_sin_cos_fast_native(
    const float* angles,
    int32_t count,
    float* outSin,
    float* outCos
);

/**
 * Vectorized AABB box vs 6-plane frustum intersection.
 * @param planes: 6 planes * 4 coefficients = 24 floats.
 * @param boxes: count * 6 doubles [minX, minY, minZ, maxX, maxY, maxZ].
 * @param outVisible: Byte array of size count (1 = visible/intersecting, 0 = culled).
 * @return Number of intersecting boxes.
 */
FRANKEN_EXPORT int32_t batch_frustum_cull_native(
    const float* planes,
    const double* boxes,
    int32_t count,
    uint8_t* outVisible
);

/**
 * Vectorized World-to-Screen batch projection using 4x4 View-Projection Matrix.
 * Transforms 3D world coordinates into normalized device coordinates (NDC) and screen space pixels.
 *
 * @param viewProjMatrix: 16 floats.
 * @param isRowMajor: 1 if row-major, 0 if column-major (OpenGL standard).
 * @param viewportWidth: Display width in pixels.
 * @param viewportHeight: Display height in pixels.
 * @param entityCoords: Flat double array of size count * 3 [x0, y0, z0, ...].
 * @param count: Number of entities to project.
 * @param outScreenCoords: Flat float array of size count * 3 [screenX, screenY, clipW].
 * @param outVisible: Byte array of size count (1 if in front and inside viewport, 0 otherwise).
 * @return Number of visible entities projected on screen.
 */
FRANKEN_EXPORT int32_t batch_project_entities_simd(
    const float* viewProjMatrix,
    int32_t isRowMajor,
    int32_t viewportWidth,
    int32_t viewportHeight,
    const double* entityCoords,
    int32_t count,
    float* outScreenCoords,
    uint8_t* outVisible
);

#ifdef __cplusplus
}
#endif
