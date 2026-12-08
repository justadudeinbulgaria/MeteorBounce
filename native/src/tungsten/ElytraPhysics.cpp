#include "../../include/tungsten/PhysicsKernels.hpp"

namespace frankenstein::tungsten {

namespace {

// Ported from frankenstein/elytra/FlightModel.kt + adapted from GrimAC PredictionEngineElytra.java (GPL-3.0, MC 1.21.5+)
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
    const SceneViewPod* scene,
    int32_t ignoreEntityId,
    uint8_t carriedStuckFlags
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

    // MC 1.21.2+ (GrimAC PredictionEngineElytra.java:32-36): obsolete lookLen / 0.4f clamp removed
    const float cosP = std::cos(pitchRad);
    const float lift = cosP * cosP;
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

    // Apply stuck-block slowdowns in glide (GrimAC PredictionEngineElytra.java:111-118)
    uint8_t stuckMask = static_cast<uint8_t>(carriedStuckFlags & (PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER));
    if (stuckMask == 0u) {
        constexpr float CONTRACT = 1e-5f;
        const int32_t sx0 = detail::fastFloor(box.minX + CONTRACT);
        const int32_t sx1 = detail::fastFloor(box.maxX - CONTRACT);
        const int32_t sy0 = detail::fastFloor(box.minY + CONTRACT);
        const int32_t sy1 = detail::fastFloor(box.maxY - CONTRACT);
        const int32_t sz0 = detail::fastFloor(box.minZ + CONTRACT);
        const int32_t sz1 = detail::fastFloor(box.maxZ - CONTRACT);
        for (int32_t iy = sy0; iy <= sy1; ++iy) {
            for (int32_t iz = sz0; iz <= sz1; ++iz) {
                for (int32_t ix = sx0; ix <= sx1; ++ix) {
                    const VoxelPhysicsProps& sp = world.getPropsWorld(ix, iy, iz);
                    if ((sp.flags & VF_COBWEB) != 0u)     stuckMask |= PEF_STUCK_WEB;
                    if ((sp.flags & VF_BERRY_BUSH) != 0u) stuckMask |= PEF_STUCK_BERRY;
                }
            }
        }
        const VoxelPhysicsProps& feetP = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
        if ((feetP.flags & VF_POWDER_SNOW) != 0u) {
            stuckMask |= PEF_STUCK_POWDER;
        }
    }
    bool wasStuck = false;
    if (stuckMask != 0u) {
        wasStuck = true;
        bool any = false;
        float stuckXZ = 1.0f, stuckY = 1.0f;
        auto combine = [&](float xz, float y) noexcept {
            if (!any) { stuckXZ = xz; stuckY = y; any = true; }
            else { stuckXZ = std::min(stuckXZ, xz); stuckY = std::min(stuckY, y); }
        };
        if ((stuckMask & PEF_STUCK_WEB) != 0u)    combine(0.25f, 0.05f);
        if ((stuckMask & PEF_STUCK_BERRY) != 0u)  combine(0.8f, 0.75f);
        if ((stuckMask & PEF_STUCK_POWDER) != 0u) combine(0.9f, 1.5f);
        mx *= stuckXZ;
        my *= stuckY;
        mz *= stuckXZ;
    }

    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    detail::sweepAABB(world, box, mx, my, mz, false, ajuX, ajuY, ajuZ, scene, ignoreEntityId);

    const bool hitWall = std::abs(mx - ajuX) > 1e-5f ||
                         std::abs(my - ajuY) > 1e-5f ||
                         std::abs(mz - ajuZ) > 1e-5f;
    if (hitWall) s.collided = 1u;

    s.x += ajuX;
    s.y += ajuY;
    s.z += ajuZ;
    if (wasStuck) {
        s.vx = 0.0f;
        s.vy = 0.0f;
        s.vz = 0.0f;
    } else {
        s.vx = std::abs(mx - ajuX) > 1e-5f ? 0.0f : mx;
        s.vy = std::abs(my - ajuY) > 1e-5f ? 0.0f : my;
        s.vz = std::abs(mz - ajuZ) > 1e-5f ? 0.0f : mz;
    }

    if (s.y < minSafeY) {
        s.belowMinY = 1u;
    }
    constexpr uint32_t ELYTRA_HAZARD_FLAGS = VF_WATER | VF_LAVA | VF_HAZARD_LETHAL;
    auto probeGlideBoxHazard = [&](float cx, float cy, float cz, bool checkSolid) noexcept -> bool {
        const int32_t x0 = detail::fastFloor(cx - GLIDE_HALF_WIDTH + 0.001f);
        const int32_t x1 = detail::fastFloor(cx + GLIDE_HALF_WIDTH - 0.001f);
        const int32_t y0 = detail::fastFloor(cy + 0.001f);
        const int32_t y1 = detail::fastFloor(cy + GLIDE_HEIGHT - 0.001f);
        const int32_t z0 = detail::fastFloor(cz - GLIDE_HALF_WIDTH + 0.001f);
        const int32_t z1 = detail::fastFloor(cz + GLIDE_HALF_WIDTH - 0.001f);
        for (int32_t iy = y0; iy <= y1; ++iy) {
            for (int32_t iz = z0; iz <= z1; ++iz) {
                for (int32_t ix = x0; ix <= x1; ++ix) {
                    const VoxelPhysicsProps& vp = world.getPropsWorld(ix, iy, iz);
                    if ((vp.flags & ELYTRA_HAZARD_FLAGS) != 0u) return true;
                    if (checkSolid && static_cast<VoxelShapeType>(vp.shapeType) == VoxelShapeType::FULL_CUBE) return true;
                }
            }
        }
        return false;
    };
    if (s.collided == 0u) {
        const float stepDist = std::sqrt(ajuX * ajuX + ajuY * ajuY + ajuZ * ajuZ);
        const int subSteps = std::clamp(static_cast<int>(std::ceil(stepDist / 0.75f)), 1, 4);
        for (int i = 1; i <= subSteps; ++i) {
            const float t = static_cast<float>(i) / static_cast<float>(subSteps);
            const bool isIntermediate = (i < subSteps);
            if (probeGlideBoxHazard(prevX + ajuX * t, prevY + ajuY * t, prevZ + ajuZ * t, isIntermediate)) {
                s.collided = 1u;
                break;
            }
        }
    }
}

} // namespace frankenstein::tungsten
