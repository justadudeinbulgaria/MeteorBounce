#include "../../include/tungsten/PhysicsKernels.hpp"
#include <cmath>

namespace frankenstein::tungsten {

void stepBallisticTick(
    PlayerSimState& s,
    const WorldViewPod& world,
    float gravity,
    float drag,
    float groundFriction,
    float halfWidth,
    float height
) noexcept {
    s.hazardBits = 0;
    s.vy -= gravity;
    const SimBox box{s.x - halfWidth, s.y, s.z - halfWidth, s.x + halfWidth, s.y + height, s.z + halfWidth};
    float dx = 0.0f, dy = 0.0f, dz = 0.0f;
    detail::sweepAABB(world, box, s.vx, s.vy, s.vz, false, dx, dy, dz);
    const bool hitX = std::abs(dx - s.vx) > 1e-7f;
    const bool hitY = std::abs(dy - s.vy) > 1e-7f;
    const bool hitZ = std::abs(dz - s.vz) > 1e-7f;
    const bool landed = hitY && s.vy < 0.0f;
    s.x += dx; s.y += dy; s.z += dz;
    if (hitX) s.vx = 0.0f;
    if (hitY) s.vy = 0.0f;
    if (hitZ) s.vz = 0.0f;
    if (landed) {
        s.flags |= (PSF_ON_GROUND | PSF_SUPPORTED);
        s.fallDistance = 0.0f;
    } else {
        if (hitY) {
            // ceiling hit: keep ground state as it was
        } else {
            s.flags &= ~(PSF_ON_GROUND | PSF_SUPPORTED);
        }
        if (dy < 0.0f) s.fallDistance -= dy;
    }
    const bool grounded = (s.flags & PSF_ON_GROUND) != 0u;
    const float horiz = grounded ? drag * groundFriction : drag;
    s.vx *= horiz;
    s.vz *= horiz;
    s.vy *= drag;
    if (std::abs(s.vx) < 0.003f) s.vx = 0.0f;
    if (std::abs(s.vy) < 0.003f) s.vy = 0.0f;
    if (std::abs(s.vz) < 0.003f) s.vz = 0.0f;
}

} // namespace frankenstein::tungsten
