#pragma once

#include "Rotation.hpp"
#include "Vec3.hpp"
#include <cmath>
#include <random>
#include <algorithm>

namespace frankenstein::math {

/**
 * High-performance native humanized rotation engine.
 * Generates natural mouse movement trajectories using cubic Bezier curves,
 * Perlin micro-jitter, and Minecraft mouse sensitivity GCD quantization.
 */
class RotationEngine {
public:
    RotationEngine() : m_rng(1337) {}

    /**
     * Calculates the Minecraft camera GCD (Greatest Common Divisor) step size from mouse sensitivity.
     * Matches Minecraft's MouseHandler sensitivity calculation:
     * f = sensitivity * 0.6 + 0.2
     * gcd = f * f * f * 8.0 * 0.15 = f^3 * 1.2
     */
    static float calculateGcd(float sensitivity) noexcept {
        if (sensitivity < 0.0f) sensitivity = 0.5f;
        float f = sensitivity * 0.6f + 0.2f;
        return f * f * f * 1.2f;
    }

    /**
     * Evaluates a 1D cubic Bezier curve at parameter t in [0.0, 1.0].
     * Control points: P0=0.0, P1=c1, P2=c2, P3=1.0.
     */
    static float evaluateBezier(float t, float c1, float c2) noexcept {
        t = std::clamp(t, 0.0f, 1.0f);
        float u = 1.0f - t;
        float tt = t * t;
        float uu = u * u;
        float ttt = tt * t;

        // B(t) = (1-t)^3 * 0 + 3(1-t)^2 * t * c1 + 3(1-t) * t^2 * c2 + t^3 * 1
        return (3.0f * uu * t * c1) + (3.0f * u * tt * c2) + ttt;
    }

    /**
     * Computes the next humanized rotation step between current rotation and target.
     *
     * @param current: Current player camera rotation.
     * @param target: Desired target rotation.
     * @param progress: Normalized aim progress [0.0, 1.0].
     * @param sensitivity: Player's Minecraft mouse sensitivity [0.0, 1.0].
     * @param jitterAmplitude: Micro-jitter scale (0.0 to 1.0, e.g. 0.05).
     * @return Snapped, smoothed Rotation.
     */
    Rotation stepHumanRotation(
        const Rotation& current,
        const Rotation& target,
        float progress,
        float sensitivity,
        float jitterAmplitude
    ) {
        Rotation delta = current.deltaTo(target);

        // Natural Bezier ease-in, peak velocity, ease-out curve
        // P1=0.25 (gradual start), P2=0.85 (smooth settling)
        float smoothT = evaluateBezier(progress, 0.25f, 0.85f);

        // Base interpolated delta
        float interpYawDelta = delta.yaw * smoothT;
        float interpPitchDelta = delta.pitch * smoothT;

        // Apply micro-jitter (human motor noise) if enabled and not already at destination
        if (jitterAmplitude > 0.001f && (std::abs(delta.yaw) > 0.5f || std::abs(delta.pitch) > 0.5f)) {
            // Pseudo-random harmonic jitter based on progress and tick phase
            float phase = progress * 6.2831853f * 3.0f;
            float jitterYaw = std::sin(phase) * jitterAmplitude * 0.15f;
            float jitterPitch = std::cos(phase * 1.3f) * jitterAmplitude * 0.12f;

            interpYawDelta += jitterYaw;
            interpPitchDelta += jitterPitch;
        }

        // Apply GCD quantization to mimic physical optical mouse sensor counts
        float gcd = calculateGcd(sensitivity);
        if (gcd > 0.0f) {
            float snappedDeltaYaw = std::round(interpYawDelta / gcd) * gcd;
            float snappedDeltaPitch = std::round(interpPitchDelta / gcd) * gcd;

            return Rotation(
                wrapDegrees(current.yaw + snappedDeltaYaw),
                std::clamp(current.pitch + snappedDeltaPitch, -90.0f, 90.0f),
                true
            );
        }

        return Rotation(
            wrapDegrees(current.yaw + interpYawDelta),
            std::clamp(current.pitch + interpPitchDelta, -90.0f, 90.0f),
            true
        );
    }

private:
    std::mt19937 m_rng;
};

} // namespace frankenstein::math
