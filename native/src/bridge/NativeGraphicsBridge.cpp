#include "../../include/bridge/NativeGraphicsBridge.hpp"
#include <cmath>
#include <algorithm>

extern "C" {

FRANKEN_EXPORT int32_t batch_cull_entities_native(
    double px, double py, double pz,
    const double* coords,
    int32_t count,
    double maxDistSq,
    uint8_t* outVisible
) {
    if (!coords || !outVisible || count <= 0 || maxDistSq <= 0.0) return 0;

    int32_t visibleCount = 0;

    #pragma clang loop vectorize(enable) interleave(enable)
    for (int32_t i = 0; i < count; ++i) {
        int32_t base = i * 3;
        double dx = coords[base] - px;
        double dz = coords[base + 2] - pz;
        double dx2 = dx * dx;
        double dz2 = dz * dz;

        // Early reject on 2D horizontal bounds before computing vertical delta
        if (dx2 > maxDistSq || dz2 > maxDistSq) {
            outVisible[i] = 0;
            continue;
        }

        double dy = coords[base + 1] - py;
        double distSq = dx2 + (dy * dy) + dz2;

        if (distSq <= maxDistSq) {
            outVisible[i] = 1;
            visibleCount++;
        } else {
            outVisible[i] = 0;
        }
    }

    return visibleCount;
}

FRANKEN_EXPORT void batch_sin_cos_fast_native(
    const float* angles,
    int32_t count,
    float* outSin,
    float* outCos
) {
    if (!angles || !outSin || !outCos || count <= 0) return;

    #pragma clang loop vectorize(enable) interleave(enable)
    for (int32_t i = 0; i < count; ++i) {
        float a = angles[i];
        outSin[i] = std::sin(a);
        outCos[i] = std::cos(a);
    }
}

FRANKEN_EXPORT int32_t batch_frustum_cull_native(
    const float* planes,
    const double* boxes,
    int32_t count,
    uint8_t* outVisible
) {
    if (!planes || !boxes || !outVisible || count <= 0) return 0;

    int32_t visibleCount = 0;

    for (int32_t i = 0; i < count; ++i) {
        int32_t bBase = i * 6;
        double minX = boxes[bBase + 0];
        double minY = boxes[bBase + 1];
        double minZ = boxes[bBase + 2];
        double maxX = boxes[bBase + 3];
        double maxY = boxes[bBase + 4];
        double maxZ = boxes[bBase + 5];

        bool inside = true;

        // 6 Frustum planes: normal (nx, ny, nz) + d
        for (int32_t p = 0; p < 6; ++p) {
            int32_t pBase = p * 4;
            float nx = planes[pBase + 0];
            float ny = planes[pBase + 1];
            float nz = planes[pBase + 2];
            float d  = planes[pBase + 3];

            // Positive vertex calculation
            double px = (nx > 0.0f) ? maxX : minX;
            double py = (ny > 0.0f) ? maxY : minY;
            double pz = (nz > 0.0f) ? maxZ : minZ;

            if (nx * px + ny * py + nz * pz + d < 0.0) {
                inside = false;
                break;
            }
        }

        if (inside) {
            outVisible[i] = 1;
            visibleCount++;
        } else {
            outVisible[i] = 0;
        }
    }

    return visibleCount;
}

FRANKEN_EXPORT int32_t batch_project_entities_simd(
    const float* viewProjMatrix,
    int32_t isRowMajor,
    int32_t viewportWidth,
    int32_t viewportHeight,
    const double* entityCoords,
    int32_t count,
    float* outScreenCoords,
    uint8_t* outVisible
) {
    if (!viewProjMatrix || !entityCoords || !outScreenCoords || !outVisible || count <= 0) return 0;
    if (viewportWidth <= 0 || viewportHeight <= 0) return 0;

    int32_t visibleCount = 0;
    float m00, m01, m02, m03;
    float m10, m11, m12, m13;
    float m20, m21, m22, m23;
    float m30, m31, m32, m33;

    if (isRowMajor) {
        // Row-Major array: M[0..3] is Row 0
        m00 = viewProjMatrix[0];  m10 = viewProjMatrix[1];  m20 = viewProjMatrix[2];  m30 = viewProjMatrix[3];
        m01 = viewProjMatrix[4];  m11 = viewProjMatrix[5];  m21 = viewProjMatrix[6];  m31 = viewProjMatrix[7];
        m02 = viewProjMatrix[8];  m12 = viewProjMatrix[9];  m22 = viewProjMatrix[10]; m32 = viewProjMatrix[11];
        m03 = viewProjMatrix[12]; m13 = viewProjMatrix[13]; m23 = viewProjMatrix[14]; m33 = viewProjMatrix[15];
    } else {
        // Column-Major array (OpenGL / JOML standard): M[0, 4, 8, 12] is Row 0
        m00 = viewProjMatrix[0];  m10 = viewProjMatrix[4];  m20 = viewProjMatrix[8];  m30 = viewProjMatrix[12];
        m01 = viewProjMatrix[1];  m11 = viewProjMatrix[5];  m21 = viewProjMatrix[9];  m31 = viewProjMatrix[13];
        m02 = viewProjMatrix[2];  m12 = viewProjMatrix[6];  m22 = viewProjMatrix[10]; m32 = viewProjMatrix[14];
        m03 = viewProjMatrix[3];  m13 = viewProjMatrix[7];  m23 = viewProjMatrix[11]; m33 = viewProjMatrix[15];
    }
    (void)m02; (void)m12; (void)m22; (void)m32;

    float halfW = static_cast<float>(viewportWidth) * 0.5f;
    float halfH = static_cast<float>(viewportHeight) * 0.5f;

    #pragma clang loop vectorize(enable) interleave(enable)
    for (int32_t i = 0; i < count; ++i) {
        int32_t inBase = i * 3;
        int32_t outBase = i * 3;

        float x = static_cast<float>(entityCoords[inBase + 0]);
        float y = static_cast<float>(entityCoords[inBase + 1]);
        float z = static_cast<float>(entityCoords[inBase + 2]);

        float clipX = x * m00 + y * m10 + z * m20 + m30;
        float clipY = x * m01 + y * m11 + z * m21 + m31;
        float clipW = x * m03 + y * m13 + z * m23 + m33;

        outScreenCoords[outBase + 2] = clipW;

        if (clipW > 0.05f) {
            float invW = 1.0f / clipW;
            float ndcX = clipX * invW;
            float ndcY = clipY * invW;

            float screenX = (ndcX + 1.0f) * halfW;
            float screenY = (1.0f - ndcY) * halfH;

            outScreenCoords[outBase + 0] = screenX;
            outScreenCoords[outBase + 1] = screenY;

            if (ndcX >= -1.2f && ndcX <= 1.2f && ndcY >= -1.2f && ndcY <= 1.2f) {
                outVisible[i] = 1;
                visibleCount++;
            } else {
                outVisible[i] = 0;
            }
        } else {
            outScreenCoords[outBase + 0] = -9999.0f;
            outScreenCoords[outBase + 1] = -9999.0f;
            outVisible[i] = 0;
        }
    }

    return visibleCount;
}

}
