#include "../../include/tungsten/PhysicsKernels.hpp"

namespace frankenstein::tungsten {

namespace {

// Ported from unionclef/tungsten Agent.java + adapted from GrimAC (GPL-3.0) and oxidized-mc/physics (MIT)
// for exact MC 1.21.11 / 26.2 LivingEntity / ClientPlayerEntity physics parity.
constexpr float PLAYER_HALF_WIDTH = 0.3f;
constexpr float STANDING_HEIGHT = 1.8f;
constexpr float CROUCHING_HEIGHT = 1.5f;
constexpr float SWIMMING_HEIGHT = 0.6f;
constexpr float STEP_HEIGHT = 0.6f;

inline float poseHeight(PlayerSimPose pose) noexcept {
    switch (pose) {
        case PlayerSimPose::CROUCHING: return CROUCHING_HEIGHT;
        case PlayerSimPose::SWIMMING:  return SWIMMING_HEIGHT;
        default:                       return STANDING_HEIGHT;
    }
}

inline float poseEyeHeight(PlayerSimPose pose) noexcept {
    switch (pose) {
        case PlayerSimPose::CROUCHING: return 1.27f;
        case PlayerSimPose::SWIMMING:  return 0.4f;
        default:                       return 1.62f;
    }
}

inline SimBox makePlayerBox(float x, float y, float z, float height) noexcept {
    return {x - PLAYER_HALF_WIDTH, y, z - PLAYER_HALF_WIDTH,
            x + PLAYER_HALF_WIDTH, y + height, z + PLAYER_HALF_WIDTH};
}

// MC 26.2 FlowingFluid.getHeight: 1.0 when the same fluid is directly above, else getOwnHeight = amount / 9.
// fluidLevel encodes the amount (8 = source / full falling).
inline float fluidSurfaceHeight(const WorldViewPod& world, int32_t x, int32_t y, int32_t z,
                                const VoxelPhysicsProps& vp, uint32_t fluidFlag) noexcept {
    if ((world.getPropsWorld(x, y + 1, z).flags & fluidFlag) != 0u) return 1.0f;
    const uint8_t amount = vp.fluidLevel > 0 ? vp.fluidLevel : 8;
    return static_cast<float>(amount) / 9.0f;
}

// MC 26.2 LocalPlayer.modifyInputSpeedForSquareMovement: rescale to length min(len * distanceToUnitSquare, 1).
inline void squareMovementInput(float& sideways, float& forward) noexcept {
    const float len = std::sqrt(sideways * sideways + forward * forward);
    if (len <= 0.0f) return;
    const float ux = sideways / len, uz = forward / len;
    const float ax = std::abs(ux), az = std::abs(uz);
    const float ratio = az > ax ? ax / az : az / ax;
    const float scale = std::min(len * std::sqrt(1.0f + ratio * ratio), 1.0f);
    sideways = ux * scale;
    forward = uz * scale;
}

// Agent.java:1105-1174 — fused water + lava fluid submersion & flow velocity push (single voxel scan)
inline void updateWaterAndLavaState(
    PlayerSimState& s,
    const SimBox& box,
    const WorldViewPod& world,
    float lavaPushScale,
    const SceneViewPod* scene,
    float& outWaterDepth,
    float& outLavaDepth
) noexcept {
    const SimBox contracted{
        box.minX + 0.001f, box.minY + 0.001f, box.minZ + 0.001f,
        box.maxX - 0.001f, box.maxY - 0.001f, box.maxZ - 0.001f
    };
    const int32_t i = detail::fastFloor(contracted.minX);
    const int32_t j = detail::fastFloor(contracted.maxX);
    const int32_t k = detail::fastFloor(contracted.minY);
    const int32_t l = detail::fastFloor(contracted.maxY);
    const int32_t m = detail::fastFloor(contracted.minZ);
    const int32_t n = detail::fastFloor(contracted.maxZ);

    const bool airNoFluid = (world.archetypes[0].flags & (VF_WATER | VF_LAVA)) == 0u;
    float maxWaterDepth = 0.0f, maxLavaDepth = 0.0f;
    bool waterTouched = false, lavaTouched = false;
    float wFlowSumX = 0.0f, wFlowSumZ = 0.0f;
    float lFlowSumX = 0.0f, lFlowSumZ = 0.0f;
    int wFlowCount = 0, lFlowCount = 0;

    for (int32_t q = k; q <= l; ++q) {
        for (int32_t r = m; r <= n; ++r) {
            for (int32_t p = i; p <= j; ++p) {
                const uint16_t aid = world.getArchetypeWorld(p, q, r);
                if (aid == 0u && airNoFluid) continue;
                const VoxelPhysicsProps& vp = world.archetypes[(aid < world.archetypeCount) ? aid : 0u];
                const uint32_t fl = vp.flags;
                if ((fl & (VF_WATER | VF_LAVA)) == 0u) continue;

                int8_t rawFX = vp.flowX;
                int8_t rawFZ = vp.flowZ;
                if (scene != nullptr) {
                    scene->lookupFluidFlow(p, q, r, rawFX, rawFZ);
                }
                if ((fl & VF_WATER) != 0u) {
                    const float fluidTop = static_cast<float>(q) + fluidSurfaceHeight(world, p, q, r, vp, VF_WATER);
                    if (fluidTop >= contracted.minY) {
                        waterTouched = true;
                        const float depth = fluidTop - contracted.minY;
                        if (depth > maxWaterDepth) maxWaterDepth = depth;
                        float fx = static_cast<float>(rawFX) * 0.01f;
                        float fz = static_cast<float>(rawFZ) * 0.01f;
                        if (depth < 0.4f) { fx *= depth; fz *= depth; }
                        wFlowSumX += fx;
                        wFlowSumZ += fz;
                        ++wFlowCount;
                    }
                }
                if ((fl & VF_LAVA) != 0u) {
                    const float fluidTop = static_cast<float>(q) + fluidSurfaceHeight(world, p, q, r, vp, VF_LAVA);
                    if (fluidTop >= contracted.minY) {
                        lavaTouched = true;
                        const float depth = fluidTop - contracted.minY;
                        if (depth > maxLavaDepth) maxLavaDepth = depth;
                        float fx = static_cast<float>(rawFX) * 0.01f;
                        float fz = static_cast<float>(rawFZ) * 0.01f;
                        if (depth < 0.4f) { fx *= depth; fz *= depth; }
                        lFlowSumX += fx;
                        lFlowSumZ += fz;
                        ++lFlowCount;
                    }
                }
            }
        }
    }

    auto applyPush = [&](int flowCount, float flowSumX, float flowSumZ, float pushScale) noexcept {
        if (flowCount > 0 && (flowSumX != 0.0f || flowSumZ != 0.0f)) {
            const float inv = 1.0f / static_cast<float>(flowCount);
            float px = flowSumX * inv * pushScale;
            float pz = flowSumZ * inv * pushScale;
            const float len = std::hypot(px, pz);
            if (std::abs(s.vx) < 0.003f && std::abs(s.vz) < 0.003f && len > 0.0f && len < 0.0045f) {
                const float scale = 0.0045f / len;
                px *= scale;
                pz *= scale;
            }
            s.vx += px;
            s.vz += pz;
        }
    };
    applyPush(wFlowCount, wFlowSumX, wFlowSumZ, 0.014f);
    applyPush(lFlowCount, lFlowSumX, lFlowSumZ, lavaPushScale);

    outWaterDepth = waterTouched ? maxWaterDepth : -1.0f;
    outLavaDepth  = lavaTouched  ? maxLavaDepth  : -1.0f;
}

// Adapted from GrimAC Collisions.java:canFallAtLeast (GPL-3.0, MC 1.20.5+)
// Probes ONLY the thin slab strictly underneath the player's feet (inset 1e-6 horizontally)
// so chest-high walls/fences beside a ledge never defeat ledge-clipping.
inline bool canFallAtLeast(
    const WorldViewPod& world,
    const SimBox& box,
    float dx, float dz,
    float height,
    bool hasLeatherBoots,
    const SceneViewPod* scene,
    int32_t ignoreEntityId
) noexcept {
    constexpr float INSET = 1e-6f;
    const SimBox footSlab{
        box.minX + dx + INSET, box.minY - height - INSET, box.minZ + dz + INSET,
        box.maxX + dx - INSET, box.minY - INSET,          box.maxZ + dz - INSET
    };
    return detail::isSpaceEmpty(world, footSlab, hasLeatherBoots, scene, ignoreEntityId);
}

// MC 1.20.5+ sneak/SafeWalk ledge overhang clamp along X, Z, then XZ (GrimAC Collisions.maybeBackOffFromEdge)
inline void adjustMovementForSneaking(
    const WorldViewPod& world,
    const SimBox& box,
    bool onGround,
    float fallDistance,
    float stepHeight,
    bool ledgeClamp,
    bool hasLeatherBoots,
    const SceneViewPod* scene,
    int32_t ignoreEntityId,
    float& movX, float movY, float& movZ,
    bool& outClipped
) noexcept {
    outClipped = false;
    // Vanilla maybeBackOffFromEdge only acts while not moving up (jumping off a ledge is never clamped)
    if (movY > 0.0f) return;
    // Without clamping only report the ledge (SimulatedPlayer.clipLedged): probe only when the target lacks support
    if (!ledgeClamp && !canFallAtLeast(world, box, movX, movZ, stepHeight, hasLeatherBoots, scene, ignoreEntityId)) {
        return;
    }
    const bool groundedOrNear = onGround ||
        (fallDistance < stepHeight &&
         !canFallAtLeast(world, box, 0.0f, 0.0f, stepHeight - fallDistance, hasLeatherBoots, scene, ignoreEntityId));
    if (!groundedOrNear) return;

    const float origX = movX;
    const float origZ = movZ;
    float d = movX;
    float e = movZ;
    int guard = 0;
    while (d != 0.0f && canFallAtLeast(world, box, d, 0.0f, stepHeight, hasLeatherBoots, scene, ignoreEntityId) && ++guard < 64) {
        if (d < 0.05f && d >= -0.05f) d = 0.0f;
        else if (d > 0.0f) d -= 0.05f;
        else d += 0.05f;
    }
    guard = 0;
    while (e != 0.0f && canFallAtLeast(world, box, 0.0f, e, stepHeight, hasLeatherBoots, scene, ignoreEntityId) && ++guard < 64) {
        if (e < 0.05f && e >= -0.05f) e = 0.0f;
        else if (e > 0.0f) e -= 0.05f;
        else e += 0.05f;
    }
    guard = 0;
    while (d != 0.0f && e != 0.0f && canFallAtLeast(world, box, d, e, stepHeight, hasLeatherBoots, scene, ignoreEntityId) && ++guard < 64) {
        if (d < 0.05f && d >= -0.05f) d = 0.0f;
        else if (d > 0.0f) d -= 0.05f;
        else d += 0.05f;

        if (e < 0.05f && e >= -0.05f) e = 0.0f;
        else if (e > 0.0f) e -= 0.05f;
        else e += 0.05f;
    }
    outClipped = (d != origX) || (e != origZ);
    if (ledgeClamp) {
        movX = d;
        movZ = e;
    }
}

// Yaw-rotated velocity update using vanilla 65536 Sin/Cos LUT (GrimAC ModernVanillaMath)
inline void updateVelocity(PlayerSimState& s, float sideways, float forward, float speed) noexcept {
    const float sq = sideways * sideways + forward * forward;
    if (sq < 1e-7f) return;
    float sx = sideways;
    float fz = forward;
    if (sq > 1.0f) {
        const float inv = 1.0f / std::sqrt(sq);
        sx *= inv;
        fz *= inv;
    }
    sx *= speed;
    fz *= speed;
    const float rad = s.yaw * detail::DEG_TO_RAD_F;
    const float sinY = detail::vanillaSin(rad);
    const float cosY = detail::vanillaCos(rad);
    s.vx += sx * cosY - fz * sinY;
    s.vz += fz * cosY + sx * sinY;
}

inline void stuckMultipliersOf(uint8_t stuckMask, float& outXZ, float& outY) noexcept {
    bool any = false;
    float mxz = 1.0f, my = 1.0f;
    auto combine = [&](float xz, float y) noexcept {
        if (!any) { mxz = xz; my = y; any = true; }
        else { mxz = std::min(mxz, xz); my = std::min(my, y); }
    };
    if ((stuckMask & PEF_STUCK_WEB) != 0u)    combine(0.25f, 0.05f);
    if ((stuckMask & PEF_STUCK_BERRY) != 0u)  combine(0.8f, 0.75f);
    if ((stuckMask & PEF_STUCK_POWDER) != 0u) combine(0.9f, 1.5f);
    outXZ = mxz;
    outY = my;
}

// Block.speedFactor (GrimAC BlockProperties.java:225-238 & oxidized-mc/physics slow_blocks.rs)
// Cobweb, SweetBerryBush, and PowderSnow use stuckSpeedMultiplier instead of Block.speedFactor.
inline float blockSpeedFactorOf(const VoxelPhysicsProps& p) noexcept {
    if ((p.flags & (VF_COBWEB | VF_BERRY_BUSH | VF_POWDER_SNOW)) != 0u) return 1.0f;
    if ((p.flags & (VF_SOUL_SAND | VF_HONEY)) != 0u) {
        return (p.velMulXZ > 0.0f && p.velMulXZ < 0.999f) ? p.velMulXZ : 0.4f;
    }
    return (p.velMulXZ > 0.0f) ? p.velMulXZ : 1.0f;
}

// MC 1.20+ / 1.21.11 Entity.findSupportingBlock: scans full player AABB footprint instead of single feet center
inline const VoxelPhysicsProps* findSupportingBlock(
    const WorldViewPod& world,
    float x, float y, float z,
    bool hasLeatherBoots,
    float yOffset
) noexcept {
    const int32_t by = detail::fastFloor(y - yOffset);
    const int32_t fx0 = detail::fastFloor(x - PLAYER_HALF_WIDTH + 1e-4f);
    const int32_t fx1 = detail::fastFloor(x + PLAYER_HALF_WIDTH - 1e-4f);
    const int32_t fz0 = detail::fastFloor(z - PLAYER_HALF_WIDTH + 1e-4f);
    const int32_t fz1 = detail::fastFloor(z + PLAYER_HALF_WIDTH - 1e-4f);
    // O(1) fast path: when player AABB sits inside a single XZ column over a FULL_CUBE,
    // the 1-cell footprint loop and center fallback always resolve to that exact block.
    if (fx0 == fx1 && fz0 == fz1) {
        const uint16_t aid = world.getArchetypeWorld(fx0, by, fz0);
        const VoxelPhysicsProps& direct = world.archetypes[(aid < world.archetypeCount) ? aid : 0u];
        if (static_cast<VoxelShapeType>(direct.shapeType) == VoxelShapeType::FULL_CUBE) {
            return &direct;
        }
    }
    const SimBox probe{
        x - PLAYER_HALF_WIDTH, y - yOffset - 0.05f, z - PLAYER_HALF_WIDTH,
        x + PLAYER_HALF_WIDTH, y + 0.001f, z + PLAYER_HALF_WIDTH
    };
    const VoxelPhysicsProps* best = nullptr;
    float bestDistSq = 1e30f;
    SimBox vb[2];
    for (int32_t iz = fz0; iz <= fz1; ++iz) {
        for (int32_t ix = fx0; ix <= fx1; ++ix) {
            int32_t cy = by;
            const VoxelPhysicsProps* cand = &world.getPropsWorld(ix, cy, iz);
            if (static_cast<VoxelShapeType>(cand->shapeType) == VoxelShapeType::EMPTY &&
                (cand->flags & VF_POWDER_SNOW) == 0u) {
                const VoxelPhysicsProps& below = world.getPropsWorld(ix, cy - 1, iz);
                if (static_cast<VoxelShapeType>(below.shapeType) == VoxelShapeType::FENCE_WALL_1_5) {
                    --cy;
                    cand = &below;
                }
            }
            const int n = detail::getVoxelCollisionBoxes(*cand, ix, cy, iz, hasLeatherBoots, y, vb);
            bool hits = false;
            for (int i = 0; i < n; ++i) {
                if (probe.intersects(vb[i])) {
                    hits = true;
                    break;
                }
            }
            if (hits) {
                const float dx = (static_cast<float>(ix) + 0.5f) - x;
                const float dz = (static_cast<float>(iz) + 0.5f) - z;
                const float dSq = dx * dx + dz * dz;
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = cand;
                }
            }
        }
    }
    if (best != nullptr) return best;
    const int32_t cx = detail::fastFloor(x);
    const int32_t cz = detail::fastFloor(z);
    const VoxelPhysicsProps* center = &world.getPropsWorld(cx, by, cz);
    if (static_cast<VoxelShapeType>(center->shapeType) == VoxelShapeType::EMPTY) {
        const VoxelPhysicsProps& below = world.getPropsWorld(cx, by - 1, cz);
        if (static_cast<VoxelShapeType>(below.shapeType) == VoxelShapeType::FENCE_WALL_1_5) {
            return &below;
        }
    }
    return center;
}

// Agent.java:794-889 — full move + collision + landing/slime/hazard evaluation
inline void movePlayer(
    PlayerSimState& s,
    const WorldViewPod& world,
    bool keySneak,
    bool ledgeClamp,
    const SceneViewPod* scene,
    int32_t ignoreEntityId,
    float movX, float movY, float movZ,
    float stepHeight = STEP_HEIGHT
) noexcept {
    const bool boots = s.hasLeatherBoots != 0;
    PlayerSimPose pose = static_cast<PlayerSimPose>(s.pose);
    const float pHeight = poseHeight(pose);
    const float startX = s.x, startY = s.y, startZ = s.z;
    SimBox box = makePlayerBox(s.x, s.y, s.z, pHeight);

    const bool airClean = (world.archetypes[0].flags &
        (VF_COBWEB | VF_BERRY_BUSH | VF_POWDER_SNOW | VF_HAZARD_LETHAL | VF_LAVA |
         VF_HONEY | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u;

    // Swept stuckSpeedMultiplier (GrimAC Collisions.java:498-514 & BlockEffectsResolverV1_21_10):
    // Apply carried PEF_STUCK_* flags pre-move; if unset on tick 0, probe start position as fallback
    // (WebBlock 0.25/0.05, SweetBerryBush 0.8/0.75 over AABB; PowderSnow 0.9/1.5 at feet center ONLY).
    {
        uint8_t stuckMask = static_cast<uint8_t>(s.effectFlags & (PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER));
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
                        const uint16_t aid = world.getArchetypeWorld(ix, iy, iz);
                        if (aid == 0u && airClean) continue;
                        const VoxelPhysicsProps& sp = world.archetypes[(aid < world.archetypeCount) ? aid : 0u];
                        if ((sp.flags & VF_COBWEB) != 0u)     stuckMask |= PEF_STUCK_WEB;
                        if ((sp.flags & VF_BERRY_BUSH) != 0u) stuckMask |= PEF_STUCK_BERRY;
                    }
                }
            }
            const uint16_t fAid = world.getArchetypeWorld(detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
            if (fAid != 0u || !airClean) {
                const VoxelPhysicsProps& feetP = world.archetypes[(fAid < world.archetypeCount) ? fAid : 0u];
                if ((feetP.flags & VF_POWDER_SNOW) != 0u) {
                    stuckMask |= PEF_STUCK_POWDER;
                }
            }
        }
        if (stuckMask != 0u) {
            float stuckXZ = 1.0f, stuckY = 1.0f;
            stuckMultipliersOf(stuckMask, stuckXZ, stuckY);
            s.fallDistance = 0.0f;
            movX *= stuckXZ;
            movY *= stuckY;
            movZ *= stuckXZ;
            s.vx = 0.0f;
            s.vy = 0.0f;
            s.vz = 0.0f;
        }
    }

    const bool wasOnGround = (s.flags & PSF_ON_GROUND) != 0u;
    bool clippedAtLedge = false;
    adjustMovementForSneaking(world, box, wasOnGround, s.fallDistance, stepHeight, ledgeClamp, boots, scene, ignoreEntityId, movX, movY, movZ, clippedAtLedge);
    if (clippedAtLedge) {
        s.flags |= PSF_CLIP_LEDGED;
    }

    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    detail::collideWithStepUp(world, box, movX, movY, movZ, wasOnGround, stepHeight, boots, ajuX, ajuY, ajuZ, scene, ignoreEntityId);

    if (ajuX * ajuX + ajuY * ajuY + ajuZ * ajuZ > 1e-7f) {
        s.x += ajuX;
        s.y += ajuY;
        s.z += ajuZ;
    }

    const bool xBlocked = std::abs(movX - ajuX) > 1e-5f;
    const bool zBlocked = std::abs(movZ - ajuZ) > 1e-5f;
    const bool yBlocked = std::abs(movY - ajuY) > 1e-5f;
    const bool onGround = yBlocked && movY < 0.0f;

    s.flags &= ~(PSF_HORIZ_COLLISION | PSF_VERT_COLLISION | PSF_ON_GROUND | PSF_SLIME_BOUNCE);
    if (xBlocked || zBlocked) s.flags |= PSF_HORIZ_COLLISION;
    if (yBlocked) s.flags |= PSF_VERT_COLLISION;
    if (onGround) s.flags |= PSF_ON_GROUND;

    // Landing block lookup over full player AABB footprint (MC 1.21.11 Entity.findSupportingBlock)
    const VoxelPhysicsProps* landed = findSupportingBlock(world, s.x, s.y, s.z, boots, 0.2f);

    // Fall distance & fall damage (MC 1.21.11 LivingEntity.calculateFallDamage: Slime 0x, Honey 0.2x, Bed 0.5x)
    if (onGround) {
        if (s.fallDistance > 0.0f) {
            float dmgMul = 1.0f;
            if ((landed->flags & VF_SLIME) != 0u && !keySneak) dmgMul = 0.0f;
            else if ((landed->flags & VF_HONEY) != 0u) dmgMul = 0.2f;
            else if ((landed->flags & VF_BED) != 0u) dmgMul = 0.5f;
            const float jb = s.jumpBoostAmp >= 0 ? static_cast<float>(s.jumpBoostAmp + 1) : 0.0f;
            const int dmg = static_cast<int>(std::floor((s.fallDistance + 1e-4f - 3.0f - jb) * dmgMul));
            if (dmg > 0) {
                s.flags |= PSF_FALL_DAMAGED;
                s.vx = 0.0f;
                s.vz = 0.0f;
            }
        }
        s.fallDistance = 0.0f;
    } else if (ajuY < 0.0f) {
        s.fallDistance -= ajuY;
    }
    if ((s.flags & PSF_TOUCHING_WATER) != 0u) {
        s.fallDistance = 0.0f;
    }

    if (xBlocked) s.vx = 0.0f;
    if (zBlocked) s.vz = 0.0f;

    // Vertical collision & slime (1.0) / bed (0.66) bounce restitution (GrimAC BlockProperties.java:320-344)
    if (yBlocked) {
        if ((landed->flags & VF_SLIME) != 0u && !keySneak && s.vy < 0.0f) {
            s.vy = -s.vy;
            s.flags |= PSF_SLIME_BOUNCE;
        } else if ((landed->flags & VF_BED) != 0u && !keySneak && s.vy < 0.0f) {
            s.vy = -s.vy * 0.66f;
        } else {
            s.vy = 0.0f;
        }
    }

    if (onGround && !keySneak && (landed->flags & VF_SLIME) != 0u) {
        const float ay = std::abs(s.vy);
        if (ay < 0.1f) {
            const float drag = 0.4f + ay * 0.2f;
            s.vx *= drag;
            s.vz *= drag;
        }
    }

    if (onGround && (landed->flags & VF_MAGMA) != 0u) s.hazardBits |= HZ_MAGMA;

    // Post-move swept from -> to block effects (-1e-5 contraction, GrimAC BlockEffectsResolverV1_21_10)
    // Computes next tick's PEF_STUCK_* flags (cobweb/berry swept; powder snow feet-center only),
    // and tracks whether the final AABB contains any non-air voxels so open-air ticks skip checkInsideBlocks.
    uint8_t nextStuck = 0u;
    bool finalBoxNonAir = !airClean;
    {
        constexpr float SWEEP_CONTRACT = 1e-5f;
        const float sdx = s.x - startX;
        const float sdy = s.y - startY;
        const float sdz = s.z - startZ;
        const float sDistSq = sdx * sdx + sdy * sdy + sdz * sdz;
        const int32_t fx0 = detail::fastFloor(s.x - PLAYER_HALF_WIDTH + SWEEP_CONTRACT);
        const int32_t fx1 = detail::fastFloor(s.x + PLAYER_HALF_WIDTH - SWEEP_CONTRACT);
        const int32_t fy0 = detail::fastFloor(s.y + SWEEP_CONTRACT);
        const int32_t fy1 = detail::fastFloor(s.y + pHeight - SWEEP_CONTRACT);
        const int32_t fz0 = detail::fastFloor(s.z - PLAYER_HALF_WIDTH + SWEEP_CONTRACT);
        const int32_t fz1 = detail::fastFloor(s.z + PLAYER_HALF_WIDTH - SWEEP_CONTRACT);

        auto scanStuckBox = [&](int32_t x0, int32_t x1, int32_t y0, int32_t y1, int32_t z0, int32_t z1, bool trackNonAir) noexcept {
            for (int32_t iy = y0; iy <= y1; ++iy) {
                for (int32_t iz = z0; iz <= z1; ++iz) {
                    for (int32_t ix = x0; ix <= x1; ++ix) {
                        const uint16_t aid = world.getArchetypeWorld(ix, iy, iz);
                        if (aid == 0u && airClean) continue;
                        if (trackNonAir) finalBoxNonAir = true;
                        const VoxelPhysicsProps& sp = world.archetypes[(aid < world.archetypeCount) ? aid : 0u];
                        if ((sp.flags & VF_COBWEB) != 0u) {
                            nextStuck |= PEF_STUCK_WEB;
                            s.hazardBits |= HZ_COBWEB;
                        }
                        if ((sp.flags & VF_BERRY_BUSH) != 0u) {
                            nextStuck |= PEF_STUCK_BERRY;
                            s.hazardBits |= HZ_BERRY;
                        }
                    }
                }
            }
        };

        // Always scan the final box (also tells us if checkInsideBlocks can be skipped in O(1))
        scanStuckBox(fx0, fx1, fy0, fy1, fz0, fz1, true);

        if (sDistSq >= 1e-10f) {
            const int32_t sx0 = detail::fastFloor(startX - PLAYER_HALF_WIDTH + SWEEP_CONTRACT);
            const int32_t sx1 = detail::fastFloor(startX + PLAYER_HALF_WIDTH - SWEEP_CONTRACT);
            const int32_t sy0 = detail::fastFloor(startY + SWEEP_CONTRACT);
            const int32_t sy1 = detail::fastFloor(startY + pHeight - SWEEP_CONTRACT);
            const int32_t sz0 = detail::fastFloor(startZ - PLAYER_HALF_WIDTH + SWEEP_CONTRACT);
            const int32_t sz1 = detail::fastFloor(startZ + PLAYER_HALF_WIDTH - SWEEP_CONTRACT);
            const bool sameVoxels = (fx0 == sx0 && fx1 == sx1 && fy0 == sy0 && fy1 == sy1 && fz0 == sz0 && fz1 == sz1);
            if (!sameVoxels) {
                if (sDistSq <= 0.2025f) { // sDist <= 0.45f -> steps == 1, only start + end boxes needed
                    scanStuckBox(sx0, sx1, sy0, sy1, sz0, sz1, false);
                } else {
                    const float sDist = std::sqrt(sDistSq);
                    const int steps = std::clamp(static_cast<int>(std::ceil(sDist / 0.45f)), 2, 16);
                    for (int st = 0; st < steps; ++st) {
                        const float t = static_cast<float>(st) / static_cast<float>(steps);
                        const float cx = startX + sdx * t;
                        const float cy = startY + sdy * t;
                        const float cz = startZ + sdz * t;
                        scanStuckBox(
                            detail::fastFloor(cx - PLAYER_HALF_WIDTH + SWEEP_CONTRACT),
                            detail::fastFloor(cx + PLAYER_HALF_WIDTH - SWEEP_CONTRACT),
                            detail::fastFloor(cy + SWEEP_CONTRACT),
                            detail::fastFloor(cy + pHeight - SWEEP_CONTRACT),
                            detail::fastFloor(cz - PLAYER_HALF_WIDTH + SWEEP_CONTRACT),
                            detail::fastFloor(cz + PLAYER_HALF_WIDTH - SWEEP_CONTRACT),
                            false);
                    }
                }
            }
        }
        // Powder snow stuckSpeedMultiplier applies ONLY when feet center block is powder snow (Collisions.java:511)
        const int32_t feetY = detail::fastFloor(s.y);
        if (finalBoxNonAir || feetY != fy0) {
            const uint16_t fAid = world.getArchetypeWorld(detail::fastFloor(s.x), feetY, detail::fastFloor(s.z));
            if (fAid != 0u || !airClean) {
                const VoxelPhysicsProps& postFeet = world.archetypes[(fAid < world.archetypeCount) ? fAid : 0u];
                if ((postFeet.flags & VF_POWDER_SNOW) != 0u) {
                    nextStuck |= PEF_STUCK_POWDER;
                }
            }
        }
        s.effectFlags = static_cast<uint8_t>(
            (s.effectFlags & ~(PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER)) | nextStuck);
        if (nextStuck != 0u) {
            s.fallDistance = 0.0f;
        }
    }

    // Check intersecting block hazards, honey wall-slide & bubble columns (Entity.checkInsideBlocks)
    // Fast-path: [min + 0.001, max - 0.001] is a strict subset of [min + 1e-5, max - 1e-5],
    // so if finalBoxNonAir is false (open air), skip this entire loop in O(1).
    if (finalBoxNonAir) {
        const SimBox finalBox = makePlayerBox(s.x, s.y, s.z, pHeight);
        const int32_t bx0 = detail::fastFloor(finalBox.minX + 0.001f);
        const int32_t bx1 = detail::fastFloor(finalBox.maxX - 0.001f);
        const int32_t by0 = detail::fastFloor(finalBox.minY + 0.001f);
        const int32_t by1 = detail::fastFloor(finalBox.maxY - 0.001f);
        const int32_t bz0 = detail::fastFloor(finalBox.minZ + 0.001f);
        const int32_t bz1 = detail::fastFloor(finalBox.maxZ - 0.001f);
        bool appliedBubble = false;
        for (int32_t iy = by0; iy <= by1; ++iy) {
            for (int32_t iz = bz0; iz <= bz1; ++iz) {
                for (int32_t ix = bx0; ix <= bx1; ++ix) {
                    const uint16_t aid = world.getArchetypeWorld(ix, iy, iz);
                    if (aid == 0u && airClean) continue;
                    const VoxelPhysicsProps& bp = world.archetypes[(aid < world.archetypeCount) ? aid : 0u];
                    s.hazardBits |= hazardBitsOfVoxel(bp.flags);
                    if ((bp.flags & (VF_HAZARD_LETHAL | VF_LAVA)) != 0u) {
                        s.flags |= PSF_HIT_LETHAL_HAZARD;
                        if ((bp.flags & VF_LAVA) != 0u) s.flags |= PSF_TOUCHED_LAVA;
                        s.hurtTicks = 10;
                    }
                    // Vanilla HoneyBlock.isSlidingDown / doSlideMovement (-0.05 / -0.13 clamp + fallDistance reset)
                    if ((bp.flags & VF_HONEY) != 0u && !onGround &&
                        s.y <= static_cast<float>(iy) + 0.9375f - 1e-6f && s.vy < -0.08f) {
                        const float hdx = std::abs((static_cast<float>(ix) + 0.5f) - s.x);
                        const float hdz = std::abs((static_cast<float>(iz) + 0.5f) - s.z);
                        constexpr float HONEY_SLIDE_THRESH = 0.4375f + PLAYER_HALF_WIDTH;
                        if (hdx + 1e-5f > HONEY_SLIDE_THRESH || hdz + 1e-5f > HONEY_SLIDE_THRESH) {
                            if (s.vy < -0.13f) {
                                const float scale = -0.05f / s.vy;
                                s.vx *= scale;
                                s.vz *= scale;
                            }
                            s.vy = -0.05f;
                            s.fallDistance = 0.0f;
                        }
                    }
                    // Vanilla BubbleColumnBlock.entityInside (onInsideBubbleColumn / onAboveBubbleCol)
                    if (!appliedBubble && (bp.flags & (VF_BUBBLE_UP | VF_BUBBLE_DOWN)) != 0u) {
                        appliedBubble = true;
                        const bool dragDown = (bp.flags & VF_BUBBLE_DOWN) != 0u;
                        const VoxelPhysicsProps& aboveB = world.getPropsWorld(ix, iy + 1, iz);
                        const bool airAbove = static_cast<VoxelShapeType>(aboveB.shapeType) == VoxelShapeType::EMPTY &&
                                              (aboveB.flags & (VF_WATER | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u;
                        if (airAbove) {
                            s.vy = dragDown ? std::max(-0.9f, s.vy - 0.03f) : std::min(1.8f, s.vy + 0.1f);
                        } else {
                            s.vy = dragDown ? std::max(-0.3f, s.vy - 0.03f) : std::min(0.7f, s.vy + 0.06f);
                            s.fallDistance = 0.0f;
                        }
                    }
                }
            }
        }
    }

    // Adapted from GrimAC BlockProperties.getBlockSpeedFactor (GPL-3.0, MC 1.21+):
    // Check inBlock first: return 1.0f immediately for WATER / BUBBLE_COLUMN;
    // otherwise probe y - 0.500001f and apply Soul Speed lerp ONLY on VF_SOUL_SAND (never cancels VF_HONEY).
    float velMul = 1.0f;
    const VoxelPhysicsProps& inBlock = world.getPropsWorld(
        detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
    if ((inBlock.flags & (VF_WATER | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u) {
        const float inFactor = blockSpeedFactorOf(inBlock);
        uint32_t speedBlockFlags = inBlock.flags;
        if (std::abs(inFactor - 1.0f) > 1e-4f) {
            velMul = inFactor;
        } else {
            const VoxelPhysicsProps* underMove = findSupportingBlock(world, s.x, s.y, s.z, boots, 0.500001f);
            velMul = blockSpeedFactorOf(*underMove);
            speedBlockFlags = underMove->flags;
        }
        if (s.soulSpeedLevel > 0u && velMul < 1.0f && (speedBlockFlags & VF_SOUL_SAND) != 0u) {
            const float eff = std::min(1.0f, static_cast<float>(s.soulSpeedLevel) * 0.35f);
            velMul = velMul + eff * (1.0f - velMul);
        }
    }
    s.vx *= velMul;
    s.vz *= velMul;
}

} // namespace

namespace {
void stepPlayerTickCore(
    PlayerSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    const SceneViewPod* scene,
    int32_t ignoreEntityId,
    const SimOverridesPod* ov
) noexcept {
    s.flags &= ~PSF_CLIP_LEDGED;
    const float stepHeight = (ov != nullptr && (ov->flags & OV_STEP_HEIGHT) != 0u) ? ov->stepHeight : STEP_HEIGHT;
    const float baseJump = (ov != nullptr && (ov->flags & OV_JUMP_IMPULSE) != 0u) ? ov->jumpImpulse : 0.42f;
    if (s.hurtTicks > 0) --s.hurtTicks;
    if (s.jumpCooldown > 0) --s.jumpCooldown;

    if ((s.flags & PSF_ON_GROUND) != 0u) {
        s.flags &= ~PSF_GLIDING;
    }

    // MC 1.21.5+: entering a climbable exits Elytra glide and falls through to normal climbable movement
    // (GrimAC MovementTicker.java:514-522)
    if ((s.flags & PSF_GLIDING) != 0u) {
        const VoxelPhysicsProps& glideClimb = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
        if ((glideClimb.flags & VF_CLIMBABLE) != 0u) {
            s.flags &= ~PSF_GLIDING;
        }
    }

    if ((s.flags & PSF_GLIDING) != 0u) {
        const float prevX = s.x, prevY = s.y, prevZ = s.z;
        const bool keySneakG = (u.flags & CI_SNEAK) != 0u;
        const bool bootsG = s.hasLeatherBoots != 0;
        // MC 1.21.5+ (GrimAC MovementTicker.java:526-528): reset fallDistance = 1.0f ONLY when vy > -0.5f,
        // preserving accumulated fallDistance during steep nose-dives!
        if (s.vy > -0.5f) {
            s.fallDistance = 1.0f;
        }
        const uint8_t carriedStuck = static_cast<uint8_t>(
            s.effectFlags & (PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER));
        ElytraSimState es{};
        es.x = s.x; es.y = s.y; es.z = s.z;
        es.vx = s.vx; es.vy = s.vy; es.vz = s.vz;
        es.yaw = s.yaw; es.pitch = s.pitch;
        es.boostTicks = s.boostTicks;
        stepElytraTick(es, u, world, static_cast<float>(world.minY - 64), scene, ignoreEntityId, carriedStuck);
        s.boostTicks = es.boostTicks;
        s.x = es.x; s.y = es.y; s.z = es.z;
        s.vx = es.vx; s.vy = es.vy; s.vz = es.vz;
        s.yaw = es.yaw; s.pitch = es.pitch;
        s.flags &= ~(PSF_TOUCHING_WATER | PSF_SUBMERGED_WATER | PSF_SWIMMING | PSF_TOUCHED_LAVA |
                     PSF_HORIZ_COLLISION | PSF_VERT_COLLISION | PSF_CLIMBING);

        bool touchedWater = false;
        bool touchedLava = false;
        bool hitLethal = false;
        uint8_t nextStuckG = 0u;
        auto inspectGlideVoxel = [&](const VoxelPhysicsProps& bp) noexcept {
            s.hazardBits |= hazardBitsOfVoxel(bp.flags);
            if ((bp.flags & VF_WATER) != 0u) touchedWater = true;
            if ((bp.flags & VF_LAVA) != 0u) {
                touchedLava = true;
                hitLethal = true;
            }
            if ((bp.flags & VF_HAZARD_LETHAL) != 0u) hitLethal = true;
            if ((bp.flags & VF_COBWEB) != 0u) nextStuckG |= PEF_STUCK_WEB;
            if ((bp.flags & VF_BERRY_BUSH) != 0u) nextStuckG |= PEF_STUCK_BERRY;
        };
        const float gdx = s.x - prevX, gdy = s.y - prevY, gdz = s.z - prevZ;
        const float gDist = std::sqrt(gdx * gdx + gdy * gdy + gdz * gdz);
        const int gSubSteps = std::clamp(static_cast<int>(std::ceil(gDist / 0.75f)), 1, 4);
        for (int step = 1; step <= gSubSteps; ++step) {
            const float t = static_cast<float>(step) / static_cast<float>(gSubSteps);
            const float cx = prevX + gdx * t;
            const float cy = prevY + gdy * t;
            const float cz = prevZ + gdz * t;
            const int32_t gbx0 = detail::fastFloor(cx - PLAYER_HALF_WIDTH + 1e-5f);
            const int32_t gbx1 = detail::fastFloor(cx + PLAYER_HALF_WIDTH - 1e-5f);
            const int32_t gby0 = detail::fastFloor(cy + 1e-5f);
            const int32_t gby1 = detail::fastFloor(cy + 0.6f - 1e-5f);
            const int32_t gbz0 = detail::fastFloor(cz - PLAYER_HALF_WIDTH + 1e-5f);
            const int32_t gbz1 = detail::fastFloor(cz + PLAYER_HALF_WIDTH - 1e-5f);
            for (int32_t iy = gby0; iy <= gby1; ++iy) {
                for (int32_t iz = gbz0; iz <= gbz1; ++iz) {
                    for (int32_t ix = gbx0; ix <= gbx1; ++ix) {
                        inspectGlideVoxel(world.getPropsWorld(ix, iy, iz));
                    }
                }
            }
        }
        const VoxelPhysicsProps& postGlideFeet = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
        if ((postGlideFeet.flags & VF_POWDER_SNOW) != 0u) {
            nextStuckG |= PEF_STUCK_POWDER;
        }
        s.effectFlags = static_cast<uint8_t>(
            (s.effectFlags & ~(PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER)) | nextStuckG);
        if (carriedStuck != 0u || nextStuckG != 0u || (s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
            s.fallDistance = 0.0f;
        }

        if (touchedWater) {
            s.flags |= PSF_TOUCHING_WATER;
            s.flags &= ~PSF_GLIDING;
            s.fallDistance = 0.0f;
            const float eyeY = s.y + 0.4f - 0.11111111f;
            const int32_t ex = detail::fastFloor(s.x);
            const int32_t ey = detail::fastFloor(eyeY);
            const int32_t ez = detail::fastFloor(s.z);
            const VoxelPhysicsProps& eyeP = world.getPropsWorld(ex, ey, ez);
            if ((eyeP.flags & VF_WATER) != 0u &&
                static_cast<float>(ey) + fluidSurfaceHeight(world, ex, ey, ez, eyeP, VF_WATER) >= eyeY) {
                s.flags |= PSF_SUBMERGED_WATER;
            }
        }
        if (touchedLava) {
            s.flags |= (PSF_TOUCHED_LAVA | PSF_HIT_LETHAL_HAZARD);
            s.hurtTicks = 10;
        } else if (hitLethal) {
            s.flags |= PSF_HIT_LETHAL_HAZARD;
            s.hurtTicks = 10;
        }
        bool landedGlide = false;
        if (es.collided != 0u) {
            const SimBox floorProbe{
                s.x - PLAYER_HALF_WIDTH, s.y - 0.05f, s.z - PLAYER_HALF_WIDTH,
                s.x + PLAYER_HALF_WIDTH, s.y,         s.z + PLAYER_HALF_WIDTH
            };
            const bool floorSupported = !detail::isSpaceEmpty(world, floorProbe, bootsG, scene, ignoreEntityId);
            if (es.vy == 0.0f && es.y <= prevY + 1e-4f && floorSupported && !touchedWater && !touchedLava) {
                landedGlide = true;
                s.flags |= (PSF_ON_GROUND | PSF_VERT_COLLISION);
                s.flags &= ~PSF_GLIDING;
                if (s.fallDistance > 0.0f) {
                    const VoxelPhysicsProps* landedG = findSupportingBlock(world, s.x, s.y, s.z, bootsG, 0.2f);
                    float dmgMul = 1.0f;
                    if ((landedG->flags & VF_SLIME) != 0u && !keySneakG) dmgMul = 0.0f;
                    else if ((landedG->flags & VF_HONEY) != 0u) dmgMul = 0.2f;
                    else if ((landedG->flags & VF_BED) != 0u) dmgMul = 0.5f;
                    const float jb = s.jumpBoostAmp >= 0 ? static_cast<float>(s.jumpBoostAmp + 1) : 0.0f;
                    const int dmg = static_cast<int>(std::floor((s.fallDistance + 1e-4f - 3.0f - jb) * dmgMul));
                    if (dmg > 0) {
                        s.flags |= PSF_FALL_DAMAGED;
                    }
                }
                s.fallDistance = 0.0f;
            } else if (!touchedWater && !touchedLava && !hitLethal) {
                s.flags |= PSF_HORIZ_COLLISION;
            }
        }
        if (!landedGlide && !touchedWater && gdy < 0.0f &&
            carriedStuck == 0u && nextStuckG == 0u &&
            (s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) == 0u) {
            s.fallDistance -= gdy;
        }
        return;
    }

    s.yaw = detail::wrapDegreesF(s.yaw + u.yawDelta);
    s.pitch = std::clamp(s.pitch + u.pitchDelta, -90.0f, 90.0f);

    const bool keyJump   = (u.flags & CI_JUMP) != 0u;
    const bool keySneak  = (u.flags & CI_SNEAK) != 0u;
    const bool keySprint = (u.flags & CI_SPRINT) != 0u;
    // SimulatedPlayer.shouldClipAtLedge: !ignoreClippingAtLedge && (sneak || forceSafeWalk)
    const bool ledgeClamp = (u.flags & CI_IGNORE_LEDGE_CLIP) == 0u &&
                            (keySneak || (u.flags & CI_FORCE_SAFE_WALK) != 0u);
    const bool boots     = s.hasLeatherBoots != 0;

    PlayerSimPose curPose = static_cast<PlayerSimPose>(s.pose);
    SimBox curBox = makePlayerBox(s.x, s.y, s.z, poseHeight(curPose));

    // 1. Water & Lava state (Agent.java:294-342)
    const float lavaPushScale = (scene != nullptr && scene->ultrawarm != 0u) ? 0.007f : 0.002333333f;
    float waterDepth = -1.0f, lavaDepth = -1.0f;
    updateWaterAndLavaState(s, curBox, world, lavaPushScale, scene, waterDepth, lavaDepth);
    const bool touchingWater = waterDepth > 0.0f;
    const bool inLava = lavaDepth > 0.0f;

    s.flags &= ~(PSF_TOUCHING_WATER | PSF_SUBMERGED_WATER | PSF_TOUCHED_LAVA | PSF_CLIMBING);
    if (touchingWater) {
        s.flags |= PSF_TOUCHING_WATER;
        s.fallDistance = 0.0f;
    }
    if (inLava) {
        s.hazardBits |= HZ_LAVA;
        s.flags |= (PSF_TOUCHED_LAVA | PSF_HIT_LETHAL_HAZARD);
        s.fallDistance *= 0.5f;
    }

    // Vanilla Entity.updateFluidOnEyes (GrimAC EntityFluidInteraction.java:71):
    // eye probe offset is eyeHeight - 0.11111111f (1/9th block)
    const float eyeY = s.y + poseEyeHeight(curPose) - 0.11111111f;
    const int32_t eyeBX = detail::fastFloor(s.x);
    const int32_t eyeBY = detail::fastFloor(eyeY);
    const int32_t eyeBZ = detail::fastFloor(s.z);
    const VoxelPhysicsProps& eyeProps = world.getPropsWorld(eyeBX, eyeBY, eyeBZ);
    if ((eyeProps.flags & VF_WATER) != 0u) {
        if (static_cast<float>(eyeBY) + fluidSurfaceHeight(world, eyeBX, eyeBY, eyeBZ, eyeProps, VF_WATER) >= eyeY) {
            s.flags |= PSF_SUBMERGED_WATER;
        }
    }
    const bool submergedWater = (s.flags & PSF_SUBMERGED_WATER) != 0u;

    // 2. Input transform (GrimAC ModernInputTransformer.java, MC 1.21.5+ / 1.21.11 / 26.2):
    // normalize any non-zero input -> * 0.98 -> PEF_USING_ITEM (0.2) -> Swift Sneak -> squareMovementInput
    // Note: In Minecraft, left strafe is +sideways and right strafe is -sideways; ControlInput.strafe uses -1=left, +1=right.
    const bool usingItem = (s.effectFlags & PEF_USING_ITEM) != 0u;
    float inSideways = static_cast<float>(-u.strafe);
    float inForward  = static_cast<float>(u.forward);
    const float rawLen = std::hypot(inSideways, inForward);
    if (rawLen > 0.0f) {
        inSideways /= rawLen;
        inForward  /= rawLen;
        inSideways *= 0.98f;
        inForward  *= 0.98f;
        if (usingItem) {
            inSideways *= 0.2f;
            inForward  *= 0.2f;
        }
        if (keySneak) {
            const float sneakMul = std::min(1.0f, 0.3f + 0.15f * static_cast<float>(s.swiftSneakLevel));
            inSideways *= sneakMul;
            inForward  *= sneakMul;
        }
        squareMovementInput(inSideways, inForward);
    }
    if (keySneak) {
        s.flags |= PSF_SNEAKING;
    } else {
        s.flags &= ~PSF_SNEAKING;
    }

    // 3. Sprint & swim transitions (Agent.java:335-342, 442-456, 1437-1461)
    bool sprinting = (s.flags & PSF_SPRINTING) != 0u;
    if (sprinting) {
        if (inForward <= 0.0f || usingItem || (keySneak && !submergedWater) ||
            ((s.flags & PSF_HORIZ_COLLISION) != 0u) || (touchingWater && !submergedWater)) {
            sprinting = false;
        }
    }
    if (!sprinting && keySprint && !usingItem && inForward > 0.0f && (!keySneak || submergedWater) &&
        ((s.flags & PSF_HORIZ_COLLISION) == 0u) && (!touchingWater || submergedWater)) {
        sprinting = true;
    }
    if (sprinting) s.flags |= PSF_SPRINTING;
    else s.flags &= ~PSF_SPRINTING;

    bool swimming = (s.flags & PSF_SWIMMING) != 0u;
    if (swimming) {
        swimming = sprinting && touchingWater;
    } else {
        swimming = sprinting && submergedWater;
    }
    if (swimming) s.flags |= PSF_SWIMMING;
    else s.flags &= ~PSF_SWIMMING;

    if (touchingWater && keySneak) {
        s.vy -= 0.04f;
    }

    // 4. Movement speed with sprint (+30%), Speed (+20%/lvl), & Slowness (-15%/lvl, floored at 0)
    float movementSpeed = 0.1f;
    if (sprinting) movementSpeed *= 1.3f;
    if (s.speedAmp >= 0) {
        movementSpeed *= (1.0f + 0.2f * static_cast<float>(s.speedAmp + 1));
    }
    if (s.slownessLevel > 0u) {
        movementSpeed *= std::max(0.0f, 1.0f - 0.15f * static_cast<float>(s.slownessLevel));
    }

    // 5. MC 1.21.11 vector velocity threshold (Agent.java:490-498)
    if (s.vx * s.vx + s.vz * s.vz < 9.0e-6f) {
        s.vx = 0.0f;
        s.vz = 0.0f;
    }
    if (std::abs(s.vy) < 0.003f) {
        s.vy = 0.0f;
    }

    // 6. Jump / fluid swim rise (GrimAC JumpPower.java & LivingEntity.aiStep, MC 1.21.2+)
    // No hurtTicks lockout; shallow fluid (<= 0.4) requires PSF_ON_GROUND; vy = max(jumpVel, s.vy).
    if (keyJump) {
        const float swimThresh = poseEyeHeight(curPose) < 0.4f ? 0.0f : 0.4f;
        if (touchingWater && waterDepth > 0.0f && ((s.flags & PSF_ON_GROUND) == 0u || waterDepth > swimThresh)) {
            s.vy += 0.04f;
        } else if (inLava && lavaDepth > 0.0f && ((s.flags & PSF_ON_GROUND) == 0u || lavaDepth > swimThresh)) {
            s.vy += 0.04f;
        } else if ((s.flags & PSF_ON_GROUND) != 0u && s.jumpCooldown == 0) {
            float jumpVel = baseJump;
            const VoxelPhysicsProps& inJ = world.getPropsWorld(
                detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
            const VoxelPhysicsProps* belowJump = findSupportingBlock(world, s.x, s.y, s.z, boots, 0.500001f);
            if ((inJ.flags & VF_HONEY) != 0u || (belowJump->flags & VF_HONEY) != 0u) jumpVel *= 0.5f;
            if (s.jumpBoostAmp >= 0) {
                jumpVel += 0.1f * static_cast<float>(s.jumpBoostAmp + 1);
            }
            if (jumpVel > 1e-5f) {
                s.vy = std::max(jumpVel, s.vy);
                if (sprinting) {
                    const float g = s.yaw * detail::DEG_TO_RAD_F;
                    s.vx += -detail::vanillaSin(g) * 0.2f;
                    s.vz +=  detail::vanillaCos(g) * 0.2f;
                }
                s.jumpCooldown = 10;
            }
        }
    } else {
        s.jumpCooldown = 0;
    }

    // 7. Swimming pitch steering (Agent.java:589-598)
    if (swimming) {
        const float g = -detail::vanillaSin(s.pitch * detail::DEG_TO_RAD_F);
        const float h = g < -0.2f ? 0.085f : 0.06f;
        const VoxelPhysicsProps& above = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y + 0.9f), detail::fastFloor(s.z));
        if (g <= 0.0f || keyJump || (above.flags & VF_WATER) != 0u) {
            s.vy += (g - s.vy) * h;
        }
    }

    // 8. Travel (water / lava / ground+air — GrimAC MovementTicker.java:435-539)
    if ((s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
        s.fallDistance = 0.0f;
    }
    const bool falling = s.vy <= 0.0f;
    constexpr float FALL_SPEED = 0.08f;

    auto checkClimbing = [&]() noexcept -> bool {
        const VoxelPhysicsProps& fp = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
        return (fp.flags & VF_CLIMBABLE) != 0u;
    };
    auto checkPowderClimb = [&]() noexcept -> bool {
        if (!boots) return false;
        const VoxelPhysicsProps& fp = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
        return (fp.flags & VF_POWDER_SNOW) != 0u;
    };

    if (touchingWater) {
        const float startY = s.y;
        float swimDrag = sprinting ? 0.9f : 0.8f;
        float accel = 0.02f;
        float ds = static_cast<float>(std::min<uint8_t>(s.depthStrider, 3u));
        if ((s.flags & PSF_ON_GROUND) == 0u) ds *= 0.5f;
        if (ds > 0.0f) {
            swimDrag += (0.54600006f - swimDrag) * (ds / 3.0f);
            accel += (movementSpeed - accel) * (ds / 3.0f);
        }
        // Dolphin's Grace overrides swimFriction after Depth Strider (GrimAC MovementTicker.java:476-478)
        if ((s.effectFlags & PEF_DOLPHINS_GRACE) != 0u) {
            swimDrag = 0.96f;
        }
        updateVelocity(s, inSideways, inForward, accel);
        const float preMoveVx = s.vx;
        const float preMoveVz = s.vz;
        movePlayer(s, world, keySneak, ledgeClamp, scene, ignoreEntityId, s.vx, s.vy, s.vz, stepHeight);
        if ((((s.flags & PSF_HORIZ_COLLISION) != 0u) || keyJump) && checkClimbing()) {
            s.flags |= PSF_CLIMBING;
            s.vy = 0.2f;
        }
        s.vx *= swimDrag;
        s.vy *= 0.8f;
        s.vz *= swimDrag;
        if (!sprinting) {
            const float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
            const bool snap = falling && std::abs(s.vy - 0.005f) >= 0.003f && std::abs(s.vy - effFall / 16.0f) < 0.003f;
            s.vy = snap ? -0.003f : (s.vy - effFall / 16.0f);
        }
        const SimBox postBox = makePlayerBox(s.x, s.y, s.z, poseHeight(curPose));
        const SimBox hopBox = postBox.offset(preMoveVx, s.vy + 0.6f - s.y + startY, preMoveVz);
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u &&
            detail::isSpaceEmpty(world, hopBox, boots, scene, ignoreEntityId) &&
            !detail::containsAnyLiquid(world, hopBox)) {
            s.vy = 0.3f;
        }
    } else if (inLava) {
        const float startY = s.y;
        updateVelocity(s, inSideways, inForward, 0.02f);
        const float preMoveVx = s.vx;
        const float preMoveVz = s.vz;
        movePlayer(s, world, keySneak, ledgeClamp, scene, ignoreEntityId, s.vx, s.vy, s.vz, stepHeight);
        const float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
        // GrimAC MovementTicker.java:500-508: lavaHeight <= 0.4 uses (0.5, 0.8, 0.5) + FluidFallingAdjustedMovement
        if (lavaDepth <= 0.4f) {
            s.vx *= 0.5f;
            s.vy *= 0.800000011920929f;
            s.vz *= 0.5f;
            if (!sprinting) {
                const bool snap = falling && std::abs(s.vy - 0.005f) >= 0.003f && std::abs(s.vy - effFall / 16.0f) < 0.003f;
                s.vy = snap ? -0.003f : (s.vy - effFall / 16.0f);
            }
        } else {
            s.vx *= 0.5f;
            s.vy *= 0.5f;
            s.vz *= 0.5f;
        }
        s.vy -= effFall / 4.0f;
        const SimBox postBox = makePlayerBox(s.x, s.y, s.z, poseHeight(curPose));
        const SimBox hopBox = postBox.offset(preMoveVx, s.vy + 0.6f - s.y + startY, preMoveVz);
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u &&
            detail::isSpaceEmpty(world, hopBox, boots, scene, ignoreEntityId) &&
            !detail::containsAnyLiquid(world, hopBox)) {
            s.vy = 0.3f;
        }
    } else {
        // Supporting block slipperiness (Agent.java:712-714, 1357-1368)
        float slip = 0.6f;
        const bool wasOnGround = (s.flags & PSF_ON_GROUND) != 0u;
        if (wasOnGround) {
            const VoxelPhysicsProps* sp = findSupportingBlock(world, s.x, s.y, s.z, boots, 0.5000001f);
            slip = sp->slipperiness > 0.0f ? sp->slipperiness : 0.6f;
        }
        const float xzDrag = wasOnGround ? (slip * 0.91f) : 0.91f;
        const float accel = wasOnGround
            ? (movementSpeed * (0.21600002f / (slip * slip * slip)))
            : (sprinting ? 0.025999999f : 0.02f);

        updateVelocity(s, inSideways, inForward, accel);

        const VoxelPhysicsProps& climbPre = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
        if ((climbPre.flags & VF_CLIMBABLE) != 0u) {
            s.flags |= PSF_CLIMBING;
            s.fallDistance = 0.0f;
            s.vx = std::clamp(s.vx, -0.15000001f, 0.15000001f);
            s.vy = std::max(s.vy, -0.15000001f);
            s.vz = std::clamp(s.vz, -0.15000001f, 0.15000001f);
            // GrimAC PredictionEngineNormal.java:124: VF_SCAFFOLDING is exempt from sneak vy=0 clamp
            if (s.vy < 0.0f && keySneak && (climbPre.flags & VF_SCAFFOLDING) == 0u) {
                s.vy = 0.0f;
            }
        }

        movePlayer(s, world, keySneak, ledgeClamp, scene, ignoreEntityId, s.vx, s.vy, s.vz, stepHeight);
        if ((s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
            s.flags &= ~PSF_FALL_DAMAGED;
            s.fallDistance = 0.0f;
        }

        float ajuVelY = s.vy;
        const bool onClimbPost = checkClimbing();
        const bool onPowderClimb = checkPowderClimb();
        if ((((s.flags & PSF_HORIZ_COLLISION) != 0u) || keyJump) && (onClimbPost || onPowderClimb)) {
            if (onClimbPost) s.flags |= PSF_CLIMBING;
            ajuVelY = 0.2f;
        }
        if ((s.flags & PSF_HAS_LEVITATION) != 0u) {
            const float amp = static_cast<float>(static_cast<int>(s.levitationAmp) + 1);
            ajuVelY += (0.05f * amp - ajuVelY) * 0.2f;
        } else {
            const float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
            ajuVelY -= effFall;
        }

        s.vx *= xzDrag;
        s.vy = ajuVelY * 0.98f;
        s.vz *= xzDrag;
    }

    // 9. Update pose size at end of tick (Agent.java:267, 348-380)
    PlayerSimPose desired = swimming ? PlayerSimPose::SWIMMING
                          : (keySneak ? PlayerSimPose::CROUCHING : PlayerSimPose::STANDING);
    if (!detail::isSpaceEmpty(world, makePlayerBox(s.x, s.y, s.z, poseHeight(desired)), boots, scene, ignoreEntityId)) {
        if (detail::isSpaceEmpty(world, makePlayerBox(s.x, s.y, s.z, CROUCHING_HEIGHT), boots, scene, ignoreEntityId)) {
            desired = PlayerSimPose::CROUCHING;
        } else {
            desired = PlayerSimPose::SWIMMING;
        }
    }
    s.pose = static_cast<uint8_t>(desired);

    // 10. LivingEntity.pushEntities() horizontal cramming repulsion
    if (scene != nullptr && scene->pushEntityCount > 0) {
        const SimBox pushBox = makePlayerBox(s.x, s.y, s.z, poseHeight(desired));
        for (uint32_t i = 0; i < scene->pushEntityCount; ++i) {
            const auto& pe = scene->pushEntities[i];
            if (pe.entityId != 0 && pe.entityId == scene->effectiveIgnore(ignoreEntityId)) continue;
            const SimBox pb{pe.minX, pe.minY, pe.minZ, pe.maxX, pe.maxY, pe.maxZ};
            if (!pushBox.intersects(pb)) continue;
            const float cx = 0.5f * (pe.minX + pe.maxX);
            const float cz = 0.5f * (pe.minZ + pe.maxZ);
            float dx = s.x - cx;
            float dz = s.z - cz;
            float maxDiff = std::max(std::abs(dx), std::abs(dz));
            if (maxDiff >= 0.01f) {
                maxDiff = std::sqrt(maxDiff);
                dx /= maxDiff;
                dz /= maxDiff;
                const float scale = std::min(1.0f, 1.0f / maxDiff);
                s.vx += dx * scale * 0.05f;
                s.vz += dz * scale * 0.05f;
            }
        }
    }
}

} // namespace

void stepPlayerTick(
    PlayerSimState& s,
    const ControlInput& u,
    const WorldViewPod& world,
    const SceneViewPod* scene,
    int32_t ignoreEntityId,
    const SimOverridesPod* ov
) noexcept {
    const bool wasClimbing = (s.flags & PSF_CLIMBING) != 0u;
    s.hazardBits = 0;
    stepPlayerTickCore(s, u, world, scene, ignoreEntityId, ov);
    if (!wasClimbing && (s.flags & PSF_CLIMBING) != 0u) s.hazardBits |= HZ_CLIMB_ENTER;
    const PlayerSimPose pose = static_cast<PlayerSimPose>(s.pose);
    s.eyeHeight = poseEyeHeight(pose);
    const SimBox under{s.x - 0.3f, s.y - 0.05f, s.z - 0.3f, s.x + 0.3f, s.y, s.z + 0.3f};
    if (!detail::isSpaceEmpty(world, under, s.hasLeatherBoots != 0u, scene, ignoreEntityId)) {
        s.flags |= PSF_SUPPORTED;
    } else {
        s.flags &= ~PSF_SUPPORTED;
    }
}

} // namespace frankenstein::tungsten
