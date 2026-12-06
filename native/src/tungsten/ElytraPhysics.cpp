#include "../../include/tungsten/PhysicsKernels.hpp"

namespace frankenstein::tungsten {

namespace {

// Ported from frankenstein/elytra/FlightModel.kt (Baritone ElytraBehavior.step + FireworkRocketEntity)
constexpr float GLIDE_HALF_WIDTH = 0.3f;
constexpr float GLIDE_HEIGHT = 0.6f;

inline void lookVec(float yawDeg, float pitchDeg, float& lx, float& ly, float& lz) noexcept {
    const float y = yawDeg * detail::DEG_TO_RAD_F;
    const float p = pitchDeg * detail::DEG_TO_RAD_F;
    const float cp = std::cos(p);
    lx = -std::sin(y) * cp;
    ly = -std::sin(p);
    lz =  std::cos(y) * cp;
}

} // namespace

void stepElytraTick(
    ElytraSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    float minSafeY,
    const SceneViewPod* scene
) noexcept {
    // Rocket boost pushes along the previous tick's look vector before the player's next fall-flying step
    // (FlightModel.kt:80-84)
    float prevLx, prevLy, prevLz;
    lookVec(s.yaw, s.pitch, prevLx, prevLy, prevLz);

    if ((u.flags & CI_BOOST) != 0u && s.boostTicks == 0) {
        s.boostTicks = 20;
        if (s.rocketsUsed < 255u) ++s.rocketsUsed;
    }

    float mx = s.vx;
    float my = s.vy;
    float mz = s.vz;

    if (s.boostTicks > 0) {
        mx += prevLx * 0.1f + (prevLx * 1.5f - mx) * 0.5f;
        my += prevLy * 0.1f + (prevLy * 1.5f - my) * 0.5f;
        mz += prevLz * 0.1f + (prevLz * 1.5f - mz) * 0.5f;
        --s.boostTicks;
    }

    s.yaw = detail::wrapDegreesF(s.yaw + u.yawDelta);
    s.pitch = std::clamp(s.pitch + u.pitchDelta, -90.0f, 90.0f);

    float lx, ly, lz;
    lookVec(s.yaw, s.pitch, lx, ly, lz);

    const float pitchRad = s.pitch * detail::DEG_TO_RAD_F;
    const float hLook = std::sqrt(lx * lx + lz * lz);
    const float flat = std::sqrt(mx * mx + mz * mz);
    const float lookLen = std::sqrt(lx * lx + ly * ly + lz * lz);

    float lift = std::cos(pitchRad);
    lift = lift * lift * std::min(1.0f, lookLen / 0.4f);
    my += -0.08f + lift * 0.06f;

    if (my < 0.0f && hLook > 0.0f) {
        const float speedUp = my * -0.1f * lift;
        my += speedUp;
        mx += lx * speedUp / hLook;
        mz += lz * speedUp / hLook;
    }

    if (pitchRad < 0.0f && hLook > 0.0f) {
        const float climb = flat * (-std::sin(pitchRad)) * 0.04f;
        my += climb * 3.2f;
        mx -= lx * climb / hLook;
        mz -= lz * climb / hLook;
    }

    if (hLook > 0.0f) {
        mx += (lx / hLook * flat - mx) * 0.1f;
        mz += (lz / hLook * flat - mz) * 0.1f;
    }

    mx *= 0.99f;
    my *= 0.98f;
    mz *= 0.99f;

    const float prevX = s.x;
    const float prevY = s.y;
    const float prevZ = s.z;
    const SimBox box{
        s.x - GLIDE_HALF_WIDTH, s.y, s.z - GLIDE_HALF_WIDTH,
        s.x + GLIDE_HALF_WIDTH, s.y + GLIDE_HEIGHT, s.z + GLIDE_HALF_WIDTH
    };
    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    detail::sweepAABB(world, box, mx, my, mz, false, ajuX, ajuY, ajuZ, scene, 0);

    const bool hitWall = std::abs(mx - ajuX) > 1e-5f ||
                         std::abs(my - ajuY) > 1e-5f ||
                         std::abs(mz - ajuZ) > 1e-5f;
    if (hitWall) s.collided = 1u;

    s.x += ajuX;
    s.y += ajuY;
    s.z += ajuZ;
    s.vx = std::abs(mx - ajuX) > 1e-5f ? 0.0f : mx;
    s.vy = std::abs(my - ajuY) > 1e-5f ? 0.0f : my;
    s.vz = std::abs(mz - ajuZ) > 1e-5f ? 0.0f : mz;

    if (s.y < minSafeY) {
        s.belowMinY = 1u;
    }
    constexpr uint32_t ELYTRA_HAZARD_FLAGS = VF_WATER | VF_LAVA | VF_HAZARD_LETHAL;
    const VoxelPhysicsProps& curProps = world.getPropsWorld(detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
    if ((curProps.flags & ELYTRA_HAZARD_FLAGS) != 0u) {
        s.collided = 1u;
    }
    if (s.collided == 0u && (ajuX * ajuX + ajuY * ajuY + ajuZ * ajuZ) > (0.75f * 0.75f)) {
        const float midX = 0.5f * (prevX + s.x);
        const float midY = 0.5f * (prevY + s.y);
        const float midZ = 0.5f * (prevZ + s.z);
        const VoxelPhysicsProps& midProps = world.getPropsWorld(detail::fastFloor(midX), detail::fastFloor(midY), detail::fastFloor(midZ));
        if ((midProps.flags & ELYTRA_HAZARD_FLAGS) != 0u ||
            static_cast<VoxelShapeType>(midProps.shapeType) == VoxelShapeType::FULL_CUBE) {
            s.collided = 1u;
        }
    }
}

} // namespace frankenstein::tungsten
