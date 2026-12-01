#include "../../include/tungsten/PhysicsKernels.hpp"

namespace frankenstein::tungsten {

namespace {

// Ported from unionclef/tungsten/src/main/java/kaptainwutax/tungsten/agent/Agent.java
// (MC 1.21.11 LivingEntity / ClientPlayerEntity physics).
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

// Agent.java:1105-1174 — fluid submersion & flow velocity push
inline float updateFluidState(
    PlayerSimState& s,
    const SimBox& box,
    const WorldViewPod& world,
    uint32_t fluidFlag,
    float pushScale,
    const SceneViewPod* scene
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

    float maxFluidDepth = 0.0f;
    bool touched = false;
    float flowSumX = 0.0f, flowSumZ = 0.0f;
    int flowCount = 0;

    for (int32_t p = i; p <= j; ++p) {
        for (int32_t q = k; q <= l; ++q) {
            for (int32_t r = m; r <= n; ++r) {
                const VoxelPhysicsProps& vp = world.getPropsWorld(p, q, r);
                if ((vp.flags & fluidFlag) == 0u) continue;
                const float fluidTop = static_cast<float>(q) + fluidSurfaceHeight(world, p, q, r, vp, fluidFlag);
                if (fluidTop < contracted.minY) continue;
                touched = true;
                const float depth = fluidTop - contracted.minY;
                if (depth > maxFluidDepth) maxFluidDepth = depth;

                int8_t rawFX = vp.flowX;
                int8_t rawFZ = vp.flowZ;
                if (scene != nullptr) {
                    scene->lookupFluidFlow(p, q, r, rawFX, rawFZ);
                }
                float fx = static_cast<float>(rawFX) * 0.01f;
                float fz = static_cast<float>(rawFZ) * 0.01f;
                if (depth < 0.4f) {
                    fx *= depth;
                    fz *= depth;
                }
                flowSumX += fx;
                flowSumZ += fz;
                ++flowCount;
            }
        }
    }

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

    return touched ? maxFluidDepth : -1.0f;
}

// Agent.java:909-939 — sneak/SafeWalk ledge overhang clamp along X, Z, then XZ
inline void adjustMovementForSneaking(
    const WorldViewPod& world,
    const SimBox& box,
    bool onGround,
    float fallDistance,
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
    if (!ledgeClamp && !detail::isSpaceEmpty(world, box.offset(movX, -STEP_HEIGHT, movZ), hasLeatherBoots, scene, ignoreEntityId)) {
        return;
    }
    const bool groundedOrNear = onGround ||
        (fallDistance < STEP_HEIGHT &&
         !detail::isSpaceEmpty(world, box.offset(0.0f, fallDistance - STEP_HEIGHT, 0.0f), hasLeatherBoots, scene, ignoreEntityId));
    if (!groundedOrNear) return;

    const float origX = movX;
    const float origZ = movZ;
    float d = movX;
    float e = movZ;
    int guard = 0;
    while (d != 0.0f && detail::isSpaceEmpty(world, box.offset(d, -STEP_HEIGHT, 0.0f), hasLeatherBoots, scene, ignoreEntityId) && ++guard < 64) {
        if (d < 0.05f && d >= -0.05f) d = 0.0f;
        else if (d > 0.0f) d -= 0.05f;
        else d += 0.05f;
    }
    guard = 0;
    while (e != 0.0f && detail::isSpaceEmpty(world, box.offset(0.0f, -STEP_HEIGHT, e), hasLeatherBoots, scene, ignoreEntityId) && ++guard < 64) {
        if (e < 0.05f && e >= -0.05f) e = 0.0f;
        else if (e > 0.0f) e -= 0.05f;
        else e += 0.05f;
    }
    guard = 0;
    while (d != 0.0f && e != 0.0f && detail::isSpaceEmpty(world, box.offset(d, -STEP_HEIGHT, e), hasLeatherBoots, scene, ignoreEntityId) && ++guard < 64) {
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

// Agent.java:564-586 — yaw-rotated velocity update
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
    const float sinY = std::sin(rad);
    const float cosY = std::cos(rad);
    s.vx += sx * cosY - fz * sinY;
    s.vz += fz * cosY + sx * sinY;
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
    SimBox box = makePlayerBox(s.x, s.y, s.z, poseHeight(pose));

    // Block inside-multipliers (cobweb, powder snow, berry bush — Agent.java:799-803, 1275-1296)
    const int32_t feetBX = detail::fastFloor(s.x);
    const int32_t feetBY = detail::fastFloor(s.y);
    const int32_t feetBZ = detail::fastFloor(s.z);
    const VoxelPhysicsProps& feetProps = world.getPropsWorld(feetBX, feetBY, feetBZ);
    if ((feetProps.flags & (VF_COBWEB | VF_POWDER_SNOW)) != 0u) {
        s.fallDistance = 0.0f;
        const float mxz = feetProps.velMulXZ > 0.0f ? feetProps.velMulXZ : 0.25f;
        const float my = feetProps.velMulY > 0.0f ? feetProps.velMulY : 0.05f;
        movX *= mxz;
        movY *= my;
        movZ *= mxz;
        s.vx = 0.0f;
        s.vy = 0.0f;
        s.vz = 0.0f;
    }

    const bool wasOnGround = (s.flags & PSF_ON_GROUND) != 0u;
    bool clippedAtLedge = false;
    adjustMovementForSneaking(world, box, wasOnGround, s.fallDistance, ledgeClamp, boots, scene, ignoreEntityId, movX, movY, movZ, clippedAtLedge);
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

    // Landing block lookup (Agent.java:1370-1386)
    const int32_t lx = detail::fastFloor(s.x);
    int32_t ly = detail::fastFloor(s.y - 0.2f);
    const int32_t lz = detail::fastFloor(s.z);
    const VoxelPhysicsProps* landed = &world.getPropsWorld(lx, ly, lz);
    if (static_cast<VoxelShapeType>(landed->shapeType) == VoxelShapeType::EMPTY) {
        const VoxelPhysicsProps& below = world.getPropsWorld(lx, ly - 1, lz);
        if (static_cast<VoxelShapeType>(below.shapeType) == VoxelShapeType::FENCE_WALL_1_5) {
            --ly;
            landed = &below;
        }
    }

    // Fall distance & fall damage (Agent.java:1176-1232)
    if (onGround) {
        if (s.fallDistance > 0.0f) {
            const float dmgMul = ((landed->flags & VF_SLIME) != 0u && !keySneak) ? 0.0f : 1.0f;
            const float jb = s.jumpBoostAmp >= 0 ? static_cast<float>(s.jumpBoostAmp + 1) : 0.0f;
            const int dmg = static_cast<int>(std::ceil((s.fallDistance - 3.0f - jb) * dmgMul));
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

    // Vertical collision & slime restitution (Agent.java:848-873)
    if (yBlocked) {
        if ((landed->flags & VF_SLIME) != 0u && !keySneak && s.vy < 0.0f) {
            s.vy = -s.vy;
            s.flags |= PSF_SLIME_BOUNCE;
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

    // Check intersecting block hazards & velocity multipliers (Agent.java:1234-1329)
    const SimBox finalBox = makePlayerBox(s.x, s.y, s.z, poseHeight(pose));
    const int32_t bx0 = detail::fastFloor(finalBox.minX + 0.001f);
    const int32_t bx1 = detail::fastFloor(finalBox.maxX - 0.001f);
    const int32_t by0 = detail::fastFloor(finalBox.minY + 0.001f);
    const int32_t by1 = detail::fastFloor(finalBox.maxY - 0.001f);
    const int32_t bz0 = detail::fastFloor(finalBox.minZ + 0.001f);
    const int32_t bz1 = detail::fastFloor(finalBox.maxZ - 0.001f);
    for (int32_t iy = by0; iy <= by1; ++iy) {
        for (int32_t iz = bz0; iz <= bz1; ++iz) {
            for (int32_t ix = bx0; ix <= bx1; ++ix) {
                const VoxelPhysicsProps& bp = world.getPropsWorld(ix, iy, iz);
                s.hazardBits |= hazardBitsOfVoxel(bp.flags);
                if ((bp.flags & (VF_HAZARD_LETHAL | VF_LAVA)) != 0u) {
                    s.flags |= PSF_HIT_LETHAL_HAZARD;
                    if ((bp.flags & VF_LAVA) != 0u) s.flags |= PSF_TOUCHED_LAVA;
                    s.hurtTicks = 10;
                }
            }
        }
    }

    const VoxelPhysicsProps& curFeet = world.getPropsWorld(detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
    float velMul = (curFeet.velMulXZ > 0.0f) ? curFeet.velMulXZ : 1.0f;
    if (std::abs(velMul - 1.0f) < 1e-4f && landed->velMulXZ > 0.0f) {
        velMul = landed->velMulXZ;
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

    if ((s.flags & PSF_GLIDING) != 0u) {
        ElytraSimState es{};
        es.x = s.x; es.y = s.y; es.z = s.z;
        es.vx = s.vx; es.vy = s.vy; es.vz = s.vz;
        es.yaw = s.yaw; es.pitch = s.pitch;
        es.boostTicks = s.boostTicks;
        stepElytraTick(es, u, world, static_cast<float>(world.minY - 64), scene);
        s.boostTicks = es.boostTicks;
        const float prevY = s.y;
        s.x = es.x; s.y = es.y; s.z = es.z;
        s.vx = es.vx; s.vy = es.vy; s.vz = es.vz;
        s.yaw = es.yaw; s.pitch = es.pitch;
        s.fallDistance = 0.0f;
        if (es.collided != 0u) {
            if (es.vy == 0.0f && es.y <= prevY) {
                s.flags |= PSF_ON_GROUND;
                s.flags &= ~PSF_GLIDING;
            } else {
                s.flags |= PSF_HORIZ_COLLISION;
            }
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
    const float waterDepth = updateFluidState(s, curBox, world, VF_WATER, 0.014f, scene);
    const float lavaDepth  = updateFluidState(s, curBox, world, VF_LAVA, lavaPushScale, scene);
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

    const float eyeY = s.y + poseEyeHeight(curPose);
    const VoxelPhysicsProps& eyeProps = world.getPropsWorld(detail::fastFloor(s.x), detail::fastFloor(eyeY), detail::fastFloor(s.z));
    if ((eyeProps.flags & VF_WATER) != 0u) {
        // MC 26.2 EntityFluidInteraction.update: eyes inside when blockY <= eyeY <= blockY + getHeight
        const int32_t eyeBlockY = detail::fastFloor(eyeY);
        if (static_cast<float>(eyeBlockY) + fluidSurfaceHeight(world, detail::fastFloor(s.x), eyeBlockY,
                                                               detail::fastFloor(s.z), eyeProps, VF_WATER) >= eyeY) {
            s.flags |= PSF_SUBMERGED_WATER;
        }
    }
    const bool submergedWater = (s.flags & PSF_SUBMERGED_WATER) != 0u;

    // 2. Input speed & MC 1.21.11 diagonal normalization (Agent.java:1397-1435, MC-271065)
    // Note: In Minecraft, left strafe is +sideways and right strafe is -sideways; ControlInput.strafe uses -1=left, +1=right.
    float inSideways = static_cast<float>(-u.strafe);
    float inForward  = static_cast<float>(u.forward);
    const float rawLen = std::hypot(inSideways, inForward);
    if (rawLen > 1.0f) {
        inSideways /= rawLen;
        inForward  /= rawLen;
    }
    inSideways *= 0.98f;
    inForward  *= 0.98f;
    if (keySneak) {
        inSideways *= 0.3f;
        inForward  *= 0.3f;
        s.flags |= PSF_SNEAKING;
    } else {
        s.flags &= ~PSF_SNEAKING;
    }
    squareMovementInput(inSideways, inForward);

    // 3. Sprint & swim transitions (Agent.java:335-342, 442-456, 1437-1461)
    bool sprinting = (s.flags & PSF_SPRINTING) != 0u;
    if (sprinting) {
        if (inForward <= 0.0f || (keySneak && !submergedWater) ||
            ((s.flags & PSF_HORIZ_COLLISION) != 0u) || (touchingWater && !submergedWater)) {
            sprinting = false;
        }
    }
    if (!sprinting && keySprint && inForward > 0.0f && (!keySneak || submergedWater) &&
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

    // 4. Movement speed with sprint (+30%) & Speed status effect (Agent.java:1548-1560)
    float movementSpeed = 0.1f;
    if (sprinting) movementSpeed *= 1.3f;
    if (s.speedAmp >= 0) {
        movementSpeed *= (1.0f + 0.2f * static_cast<float>(s.speedAmp + 1));
    }

    // 5. MC 1.21.11 vector velocity threshold (Agent.java:490-498)
    if (s.vx * s.vx + s.vz * s.vz < 9.0e-6f) {
        s.vx = 0.0f;
        s.vz = 0.0f;
    }
    if (std::abs(s.vy) < 0.003f) {
        s.vy = 0.0f;
    }

    // 6. Jump / fluid swim rise (Agent.java:500-550)
    if (keyJump) {
        const float fluidH = inLava ? lavaDepth : (touchingWater ? waterDepth : 0.0f);
        const float swimThresh = poseEyeHeight(curPose) < 0.4f ? 0.0f : 0.4f;
        if (touchingWater && fluidH > 0.0f && ((s.flags & PSF_ON_GROUND) == 0u || fluidH > swimThresh)) {
            s.vy += 0.04f;
        } else if (inLava && ((s.flags & PSF_ON_GROUND) == 0u || fluidH > swimThresh)) {
            s.vy += 0.04f;
        } else if (((s.flags & PSF_ON_GROUND) != 0u || (touchingWater && fluidH > 0.0f)) &&
                   s.jumpCooldown == 0 && s.hurtTicks <= 8) {
            float jumpVel = baseJump;
            const VoxelPhysicsProps& belowJump = world.getPropsWorld(
                detail::fastFloor(s.x), detail::fastFloor(s.y - 0.500001f), detail::fastFloor(s.z));
            if ((belowJump.flags & VF_HONEY) != 0u) jumpVel *= 0.5f;
            if (s.jumpBoostAmp >= 0) {
                jumpVel += 0.1f * static_cast<float>(s.jumpBoostAmp + 1);
            }
            s.vy = jumpVel;
            if (sprinting) {
                const float g = s.yaw * detail::DEG_TO_RAD_F;
                s.vx += -std::sin(g) * 0.2f;
                s.vz +=  std::cos(g) * 0.2f;
            }
            s.jumpCooldown = 10;
        }
    } else {
        s.jumpCooldown = 0;
    }

    // 7. Swimming pitch steering (Agent.java:589-598)
    if (swimming) {
        const float g = -std::sin(s.pitch * detail::DEG_TO_RAD_F);
        const float h = g < -0.2f ? 0.085f : 0.06f;
        const VoxelPhysicsProps& above = world.getPropsWorld(
            detail::fastFloor(s.x), detail::fastFloor(s.y + 0.9f), detail::fastFloor(s.z));
        if (g <= 0.0f || keyJump || (above.flags & VF_WATER) != 0u) {
            s.vy += (g - s.vy) * h;
        }
    }

    // 8. Travel (water / lava / ground+air — Agent.java:603-764)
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
        updateVelocity(s, inSideways, inForward, accel);
        movePlayer(s, world, keySneak, ledgeClamp, scene, ignoreEntityId, s.vx, s.vy, s.vz, stepHeight);
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u && checkClimbing()) {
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
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u &&
            detail::isSpaceEmpty(world, postBox.offset(s.vx, s.vy + 0.6f - s.y + startY, s.vz), boots, scene, ignoreEntityId)) {
            s.vy = 0.3f;
        }
    } else if (inLava) {
        updateVelocity(s, inSideways, inForward, 0.02f);
        movePlayer(s, world, keySneak, ledgeClamp, scene, ignoreEntityId, s.vx, s.vy, s.vz, stepHeight);
        s.vx *= 0.5f;
        s.vy *= 0.5f;
        s.vz *= 0.5f;
        const float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
        s.vy -= effFall / 4.0f;
    } else {
        // Supporting block slipperiness (Agent.java:712-714, 1357-1368)
        float slip = 0.6f;
        const bool wasOnGround = (s.flags & PSF_ON_GROUND) != 0u;
        if (wasOnGround) {
            const int32_t sx = detail::fastFloor(s.x);
            const int32_t sy = detail::fastFloor(s.y - 0.5000001f);
            const int32_t sz = detail::fastFloor(s.z);
            const VoxelPhysicsProps& sp = world.getPropsWorld(sx, sy, sz);
            slip = sp.slipperiness > 0.0f ? sp.slipperiness : 0.6f;
        }
        const float xzDrag = wasOnGround ? (slip * 0.91f) : 0.91f;
        const float accel = wasOnGround
            ? (movementSpeed * (0.21600002f / (slip * slip * slip)))
            : (sprinting ? 0.025999999f : 0.02f);

        updateVelocity(s, inSideways, inForward, accel);

        if (checkClimbing()) {
            s.flags |= PSF_CLIMBING;
            s.fallDistance = 0.0f;
            s.vx = std::clamp(s.vx, -0.15000001f, 0.15000001f);
            s.vy = std::max(s.vy, -0.15000001f);
            s.vz = std::clamp(s.vz, -0.15000001f, 0.15000001f);
            if (s.vy < 0.0f && keySneak) s.vy = 0.0f;
        }

        movePlayer(s, world, keySneak, ledgeClamp, scene, ignoreEntityId, s.vx, s.vy, s.vz, stepHeight);
        if ((s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
            s.flags &= ~PSF_FALL_DAMAGED;
            s.fallDistance = 0.0f;
        }

        float ajuVelY = s.vy;
        if ((((s.flags & PSF_HORIZ_COLLISION) != 0u) || keyJump) && checkClimbing()) {
            s.flags |= PSF_CLIMBING;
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
