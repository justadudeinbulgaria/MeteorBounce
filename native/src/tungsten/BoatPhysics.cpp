#include "../../include/tungsten/PhysicsKernels.hpp"

namespace frankenstein::tungsten {

namespace {

// Ported from frankenstein/boat/BoatModel.kt + adapted from GrimAC PredictionEngineBoat.java & Collisions.java (GPL-3.0)
constexpr float BOAT_HALF_WIDTH = 0.6875f; // 1.375 / 2
constexpr float BOAT_HEIGHT = 0.5625f;
constexpr float FORWARD_ACCEL = 0.04f;
constexpr float BACKWARD_ACCEL = -0.005f;
constexpr float TURN_ONLY_ACCEL = 0.005f;
constexpr float AIR_MOMENTUM = 0.90f;
constexpr float WATER_MOMENTUM = 0.90f;
constexpr float UNDERWATER_MOMENTUM = 0.45f;
constexpr float BOAT_GRAVITY = 0.04f;
constexpr float BOAT_BUOYANCY_SCALE = 0.06153846016296973f;

inline float boatFluidSurfaceHeight(const WorldViewPod& world, int32_t x, int32_t y, int32_t z,
                                    const VoxelPhysicsProps& vp, uint32_t fluidFlag = VF_WATER) noexcept {
    if ((world.getPropsWorld(x, y + 1, z).flags & fluidFlag) != 0u) return 1.0f;
    const uint8_t amount = vp.fluidLevel > 0 ? vp.fluidLevel : 8;
    return static_cast<float>(amount) / 9.0f;
}

struct BoatHullContact {
    bool inWater{false};
    bool underwater{false};
    bool underFlowingWater{false};
    bool onGround{false};
    bool hitHazard{false};
    bool hasBubbleUp{false};
    bool hasBubbleDown{false};
    float waterLevel{-1.0e9f};
    float groundSlip{0.60f};
    BoatSimSurface surface{BoatSimSurface::LAND};
    BoatSimStatus status{BoatSimStatus::IN_AIR};
};

// Scans the full 1.375m boat hull footprint for water depth, flowing water, bubble columns,
// 0.001f land friction (ignoring VF_LILY_PAD), and hazards (GrimAC PredictionEngineBoat.java).
inline BoatHullContact inspectBoatHull(const WorldViewPod& world, float x, float y, float z, const SceneViewPod* scene) noexcept {
    BoatHullContact c{};
    const int32_t bx0 = detail::fastFloor(x - BOAT_HALF_WIDTH + 0.001f);
    const int32_t bx1 = detail::fastFloor(x + BOAT_HALF_WIDTH - 0.001f);
    const int32_t bz0 = detail::fastFloor(z - BOAT_HALF_WIDTH + 0.001f);
    const int32_t bz1 = detail::fastFloor(z + BOAT_HALF_WIDTH - 0.001f);
    const int32_t byBot = detail::fastFloor(y + 0.001f);
    const int32_t byTop = detail::fastFloor(y + BOAT_HEIGHT - 0.001f);
    const int32_t byFloorMin = detail::fastFloor(y - 0.001f) - 1; // -1 catches 1.5m fences below
    const int32_t byFloorMax = detail::fastFloor(y + 0.0001f);

    const SimBox hullProbe{
        x - BOAT_HALF_WIDTH - 0.001f, y - 0.001f, z - BOAT_HALF_WIDTH - 0.001f,
        x + BOAT_HALF_WIDTH + 0.001f, y + BOAT_HEIGHT + 0.001f, z + BOAT_HALF_WIDTH + 0.001f
    };
    // GrimAC PredictionEngineBoat.getGroundFriction: 0.001f probe strictly below hull minY
    const SimBox groundProbe{
        x - BOAT_HALF_WIDTH, y - 0.001f, z - BOAT_HALF_WIDTH,
        x + BOAT_HALF_WIDTH, y + 0.0001f, z + BOAT_HALF_WIDTH
    };

    float slipSum = 0.0f;
    int solidCount = 0;
    SimBox vb[2];

    for (int32_t iz = bz0; iz <= bz1; ++iz) {
        for (int32_t ix = bx0; ix <= bx1; ++ix) {
            // Water, bubble columns & body hazards across the hull vertical span
            for (int32_t iy = byBot; iy <= byTop + 1; ++iy) {
                const VoxelPhysicsProps& p = world.getPropsWorld(ix, iy, iz);
                if (iy <= byTop && (p.flags & (VF_LAVA | VF_HAZARD_LETHAL)) != 0u) {
                    if ((p.flags & VF_LAVA) != 0u) {
                        const float lavaSurf = static_cast<float>(iy) + boatFluidSurfaceHeight(world, ix, iy, iz, p, VF_LAVA);
                        if (lavaSurf > y) c.hitHazard = true;
                    } else {
                        const int hn = detail::getVoxelCollisionBoxes(p, ix, iy, iz, false, y, vb);
                        if (hn == 0) {
                            c.hitHazard = true;
                        } else {
                            for (int i = 0; i < hn; ++i) {
                                if (hullProbe.intersects(vb[i])) {
                                    c.hitHazard = true;
                                    break;
                                }
                            }
                        }
                    }
                }
                if (iy <= byTop && (p.flags & (VF_BUBBLE_UP | VF_BUBBLE_DOWN)) != 0u) {
                    // GrimAC Collisions.java:528-535: boat bubble-column impulses apply only when block above is not air
                    const VoxelPhysicsProps& aboveB = world.getPropsWorld(ix, iy + 1, iz);
                    const bool airAbove = static_cast<VoxelShapeType>(aboveB.shapeType) == VoxelShapeType::EMPTY &&
                                          (aboveB.flags & (VF_WATER | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u;
                    if (!airAbove) {
                        if ((p.flags & VF_BUBBLE_UP) != 0u)   c.hasBubbleUp = true;
                        if ((p.flags & VF_BUBBLE_DOWN) != 0u) c.hasBubbleDown = true;
                    }
                }
                if ((p.flags & VF_WATER) != 0u) {
                    const float surfY = static_cast<float>(iy) + boatFluidSurfaceHeight(world, ix, iy, iz, p);
                    if (surfY > y + BOAT_HEIGHT + 0.001f) {
                        int8_t rawFX = p.flowX;
                        int8_t rawFZ = p.flowZ;
                        if (scene != nullptr) {
                            scene->lookupFluidFlow(ix, iy, iz, rawFX, rawFZ);
                        }
                        const bool isFlowing = (p.fluidLevel > 0u && p.fluidLevel < 8u) || rawFX != 0 || rawFZ != 0;
                        if (isFlowing) c.underFlowingWater = true;
                        else c.underwater = true;
                    }
                    if (surfY > y) {
                        c.inWater = true;
                        if (surfY > c.waterLevel) c.waterLevel = surfY;
                    }
                }
            }

            // Ground friction & lava/hazards in 0.001f slab underneath the 1.375m hull (ignores VF_LILY_PAD)
            for (int32_t fy = byFloorMin; fy <= byFloorMax; ++fy) {
                const VoxelPhysicsProps& fp = world.getPropsWorld(ix, fy, iz);
                if ((fp.flags & VF_LILY_PAD) != 0u) continue;
                const int n = detail::getVoxelCollisionBoxes(fp, ix, fy, iz, false, y, vb);
                bool touchesGround = false;
                for (int i = 0; i < n; ++i) {
                    if (groundProbe.intersects(vb[i])) {
                        touchesGround = true;
                        break;
                    }
                }
                if (touchesGround) {
                    slipSum += (fp.slipperiness > 0.0f ? fp.slipperiness : 0.60f);
                    ++solidCount;
                    if ((fp.flags & (VF_LAVA | VF_HAZARD_LETHAL)) != 0u) {
                        c.hitHazard = true;
                    }
                } else if ((fp.flags & VF_LAVA) != 0u) {
                    const float lavaSurf = static_cast<float>(fy) + boatFluidSurfaceHeight(world, ix, fy, iz, fp, VF_LAVA);
                    if (lavaSurf > y - 0.001f) {
                        c.hitHazard = true;
                    }
                }
            }
        }
    }

    if (solidCount > 0) {
        c.onGround = true;
        c.groundSlip = slipSum / static_cast<float>(solidCount);
    }

    if (c.underFlowingWater) {
        c.status = BoatSimStatus::UNDER_FLOWING_WATER;
        c.surface = BoatSimSurface::WATER;
    } else if (c.underwater) {
        c.status = BoatSimStatus::UNDER_WATER;
        c.surface = BoatSimSurface::WATER;
    } else if (c.inWater) {
        c.status = BoatSimStatus::IN_WATER;
        c.surface = BoatSimSurface::WATER;
    } else if (c.onGround) {
        c.status = BoatSimStatus::ON_LAND;
        if (c.groundSlip >= 0.985f) c.surface = BoatSimSurface::BLUE_ICE;
        else if (c.groundSlip >= 0.95f) c.surface = BoatSimSurface::ICE;
        else c.surface = BoatSimSurface::LAND;
    } else {
        c.status = BoatSimStatus::IN_AIR;
        c.surface = BoatSimSurface::LAND;
    }
    return c;
}

// Adapted from GrimAC PredictionEngineBoat.getWaterLevelAbove (GPL-3.0)
inline float getBoatWaterLevelAbove(const WorldViewPod& world, float x, float y, float z, float vy, float fallback) noexcept {
    const int32_t bx0 = detail::fastFloor(x - BOAT_HALF_WIDTH + 0.001f);
    const int32_t bx1 = detail::fastFloor(x + BOAT_HALF_WIDTH - 0.001f);
    const int32_t bz0 = detail::fastFloor(z - BOAT_HALF_WIDTH + 0.001f);
    const int32_t bz1 = detail::fastFloor(z + BOAT_HALF_WIDTH - 0.001f);
    const int32_t k0 = detail::fastFloor(y + BOAT_HEIGHT);
    const int32_t k1 = std::max(k0 + 1, detail::fastFloor(y + BOAT_HEIGHT + std::max(0.0f, -vy)) + 1);
    for (int32_t ky = k0; ky <= k1; ++ky) {
        float maxLvl = 0.0f;
        for (int32_t iz = bz0; iz <= bz1; ++iz) {
            for (int32_t ix = bx0; ix <= bx1; ++ix) {
                const VoxelPhysicsProps& wp = world.getPropsWorld(ix, ky, iz);
                if ((wp.flags & VF_WATER) != 0u) {
                    const float lvl = boatFluidSurfaceHeight(world, ix, ky, iz, wp, VF_WATER);
                    if (lvl > maxLvl) maxLvl = lvl;
                }
            }
        }
        if (maxLvl < 1.0f) {
            return std::max(static_cast<float>(ky) + maxLvl, fallback);
        }
    }
    return std::max(static_cast<float>(k1 + 1), fallback);
}

} // namespace

void stepBoatTick(
    BoatSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    const SceneViewPod* scene,
    int32_t ignoreEntityId
) noexcept {
    const BoatHullContact pre = inspectBoatHull(world, s.x, s.y, s.z, scene);
    BoatSimStatus curStatus = pre.status;
    const BoatSimStatus prevStatus = (s.boatStatus != static_cast<uint8_t>(BoatSimStatus::AUTO))
        ? static_cast<BoatSimStatus>(s.boatStatus)
        : curStatus;

    float momentum = AIR_MOMENTUM;
    float dampedVy = s.vy - BOAT_GRAVITY;
    bool snappedToWater = false;

    // GrimAC PredictionEngineBoat.floatBoat: IN_AIR -> water transition snaps boat to surface with vy = 0
    if (prevStatus == BoatSimStatus::IN_AIR &&
        curStatus != BoatSimStatus::IN_AIR &&
        curStatus != BoatSimStatus::ON_LAND) {
        const float waterAbove = getBoatWaterLevelAbove(world, s.x, s.y, s.z, s.vy, pre.waterLevel);
        s.y = waterAbove - BOAT_HEIGHT + 0.101f;
        dampedVy = 0.0f;
        curStatus = BoatSimStatus::IN_WATER;
        momentum = 1.0f;
        snappedToWater = true;
    } else if (curStatus == BoatSimStatus::UNDER_FLOWING_WATER) {
        momentum = 0.90f;
        dampedVy = s.vy - 7.0e-4f;
    } else if (curStatus == BoatSimStatus::UNDER_WATER) {
        momentum = UNDERWATER_MOMENTUM;
        dampedVy = (dampedVy + 0.01f * BOAT_BUOYANCY_SCALE) * 0.75f;
    } else if (curStatus == BoatSimStatus::IN_WATER) {
        momentum = WATER_MOMENTUM;
        const float buoyancy = (pre.waterLevel - s.y) / BOAT_HEIGHT;
        if (buoyancy > 0.0f) {
            dampedVy = (dampedVy + buoyancy * BOAT_BUOYANCY_SCALE) * 0.75f;
        }
    } else if (curStatus == BoatSimStatus::ON_LAND) {
        momentum = pre.groundSlip;
    } else {
        // Vanilla AbstractBoat.Status.IN_AIR -> 0.90f horizontal drag (not 0.60f land drag)
        momentum = AIR_MOMENTUM;
    }

    const bool up    = u.forward > 0;
    const bool down  = u.forward < 0;
    const bool left  = (u.flags & CI_PADDLE_L) != 0u || u.strafe < 0;
    const bool right = (u.flags & CI_PADDLE_R) != 0u || u.strafe > 0;

    const float rotMomentum = snappedToWater ? 0.05f : momentum;
    float nextDeltaRot = s.deltaRot * rotMomentum;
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

    const BoatHullContact post = inspectBoatHull(world, s.x, s.y, s.z, scene);
    // Boat bubble-column vertical impulses (GrimAC Collisions.java:528-535): -0.03 / +0.06 clamped [-0.3, 0.7]
    if (post.hasBubbleDown) {
        s.vy = std::max(-0.3f, s.vy - 0.03f);
    } else if (post.hasBubbleUp) {
        s.vy = std::min(0.7f, s.vy + 0.06f);
    }
    if (pre.hitHazard || post.hitHazard) {
        s.hitHazard = 1u;
    }
    s.surface = static_cast<uint8_t>(post.surface);
    s.oldBoatStatus = static_cast<uint8_t>(prevStatus);
    s.boatStatus = static_cast<uint8_t>(curStatus);
}

} // namespace frankenstein::tungsten
