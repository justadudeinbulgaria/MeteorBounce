#include "../../include/tungsten/PhysicsKernels.hpp"

namespace frankenstein::tungsten {

namespace {

// Ported from frankenstein/boat/BoatModel.kt (vanilla AbstractBoat horizontal physics)
constexpr float BOAT_HALF_WIDTH = 0.6875f; // 1.375 / 2
constexpr float BOAT_HEIGHT = 0.5625f;
constexpr float FORWARD_ACCEL = 0.04f;
constexpr float BACKWARD_ACCEL = -0.005f;
constexpr float TURN_ONLY_ACCEL = 0.005f;

inline float boatSurfaceFriction(BoatSimSurface surface) noexcept {
    switch (surface) {
        case BoatSimSurface::BLUE_ICE: return 0.989f;
        case BoatSimSurface::ICE:      return 0.98f;
        case BoatSimSurface::WATER:    return 0.90f;
        default:                       return 0.60f;
    }
}

inline BoatSimSurface classifyBoatSurface(const WorldViewPod& world, float x, float y, float z) noexcept {
    const int32_t bx = detail::fastFloor(x);
    const int32_t bz = detail::fastFloor(z);
    const VoxelPhysicsProps& inBlock = world.getPropsWorld(bx, detail::fastFloor(y), bz);
    if ((inBlock.flags & VF_WATER) != 0u) return BoatSimSurface::WATER;

    const VoxelPhysicsProps& below = world.getPropsWorld(bx, detail::fastFloor(y - 0.2f), bz);
    if ((below.flags & VF_WATER) != 0u) return BoatSimSurface::WATER;
    if (below.slipperiness >= 0.985f) return BoatSimSurface::BLUE_ICE;
    if (below.slipperiness >= 0.95f)  return BoatSimSurface::ICE;
    return BoatSimSurface::LAND;
}

} // namespace

void stepBoatTick(
    BoatSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    const SceneViewPod* scene,
    int32_t ignoreEntityId
) noexcept {
    const BoatSimSurface curSurf = static_cast<BoatSimSurface>(s.surface);
    const float momentum = boatSurfaceFriction(curSurf);

    const bool up    = u.forward > 0;
    const bool down  = u.forward < 0;
    const bool left  = (u.flags & CI_PADDLE_L) != 0u || u.strafe < 0;
    const bool right = (u.flags & CI_PADDLE_R) != 0u || u.strafe > 0;

    float nextDeltaRot = s.deltaRot * momentum;
    if (left)  nextDeltaRot -= 1.0f;
    if (right) nextDeltaRot += 1.0f;
    const float nextYaw = detail::wrapDegreesF(s.yaw + nextDeltaRot);

    float accel = 0.0f;
    if (left != right && !up && !down) {
        accel += TURN_ONLY_ACCEL;
    }
    if (up)   accel += FORWARD_ACCEL;
    if (down) accel += BACKWARD_ACCEL;

    const float rad = nextYaw * detail::DEG_TO_RAD_F;
    const float noseX = -std::sin(rad);
    const float noseZ =  std::cos(rad);

    float dampedVx = s.vx * momentum + noseX * accel;
    float dampedVz = s.vz * momentum + noseZ * accel;
    float dampedVy = (curSurf == BoatSimSurface::WATER) ? 0.0f : (s.vy - 0.04f);

    const SimBox hull{
        s.x - BOAT_HALF_WIDTH, s.y, s.z - BOAT_HALF_WIDTH,
        s.x + BOAT_HALF_WIDTH, s.y + BOAT_HEIGHT, s.z + BOAT_HALF_WIDTH
    };

    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    detail::sweepAABB(world, hull, dampedVx, dampedVy, dampedVz, false, ajuX, ajuY, ajuZ, scene, ignoreEntityId);

    const bool xBlocked = std::abs(dampedVx - ajuX) > 1e-5f;
    const bool zBlocked = std::abs(dampedVz - ajuZ) > 1e-5f;
    if (xBlocked) dampedVx = 0.0f;
    if (zBlocked) dampedVz = 0.0f;
    if (std::abs(dampedVy - ajuY) > 1e-5f) dampedVy = 0.0f;

    s.x += ajuX;
    s.y += ajuY;
    s.z += ajuZ;
    s.vx = dampedVx;
    s.vy = dampedVy;
    s.vz = dampedVz;
    s.yaw = nextYaw;
    s.deltaRot = nextDeltaRot;
    s.collided = (xBlocked || zBlocked) ? 1u : 0u;

    const VoxelPhysicsProps& curProps = world.getPropsWorld(detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
    if ((curProps.flags & (VF_LAVA | VF_HAZARD_LETHAL)) != 0u) {
        s.hitHazard = 1u;
    }

    s.surface = static_cast<uint8_t>(classifyBoatSurface(world, s.x, s.y, s.z));
}

} // namespace frankenstein::tungsten
