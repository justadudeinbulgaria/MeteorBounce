#pragma once

#include <cstdint>
#include <cstddef>

namespace frankenstein::tungsten {

enum class VoxelShapeType : uint8_t {
    EMPTY = 0,
    FULL_CUBE = 1,
    BOTTOM_SLAB = 2,
    TOP_SLAB = 3,
    STAIR = 4,
    FENCE_WALL_1_5 = 5,
    CARPET = 6,
    SNOW_LAYER = 7,
    TRAPDOOR_BOTTOM = 8,
    TRAPDOOR_TOP = 9,
    TRAPDOOR_OPEN = 10,
    LADDER = 11,
    CUSTOM_AABB = 12
};

enum VoxelFlags : uint32_t {
    VF_NONE              = 0u,
    VF_WATER             = 1u << 0,
    VF_LAVA              = 1u << 1,
    VF_CLIMBABLE         = 1u << 2,
    VF_SLIME             = 1u << 3,
    VF_HONEY             = 1u << 4,
    VF_SOUL_SAND         = 1u << 5,
    VF_COBWEB            = 1u << 6,
    VF_POWDER_SNOW       = 1u << 7,
    VF_HAZARD_LETHAL     = 1u << 8,
    VF_AVOID_BREAKING    = 1u << 9,
    VF_REPLACEABLE       = 1u << 10,
    VF_CAN_PLACE_AGAINST = 1u << 11,
    VF_FALLING_BLOCK     = 1u << 12,
    VF_CACTUS            = 1u << 13,
    VF_BERRY_BUSH        = 1u << 14,
    VF_FIRE              = 1u << 15,
    VF_PRESSURE_PLATE    = 1u << 16,
    VF_MAGMA             = 1u << 17,
    VF_WITHER_ROSE       = 1u << 18,
    VF_BUBBLE_UP         = 1u << 19,
    VF_BUBBLE_DOWN       = 1u << 20,
    VF_SCAFFOLDING       = 1u << 21,
    VF_LILY_PAD          = 1u << 22,
    VF_BED               = 1u << 23
};

enum PlayerEffectFlags : uint8_t {
    PEF_NONE           = 0u,
    PEF_DOLPHINS_GRACE = 1u << 0,
    PEF_USING_ITEM     = 1u << 1,
    PEF_STUCK_WEB      = 1u << 2,
    PEF_STUCK_BERRY    = 1u << 3,
    PEF_STUCK_POWDER   = 1u << 4
};

struct alignas(64) VoxelPhysicsProps {
    uint8_t shapeType;          // VoxelShapeType
    uint8_t shapeMeta;          // facing (0..3: N,S,W,E), layers (1..8), half, etc.
    uint8_t fluidLevel;         // 0..8 (8 = source/falling full)
    int8_t flowX;               // quantized [-100..100] -> [-1.0..1.0]
    int8_t flowZ;               // quantized [-100..100] -> [-1.0..1.0]
    uint8_t customBounds16[6];  // minX, minY, minZ, maxX, maxY, maxZ in 1/16th block units [0..24]
    uint8_t reserved0;
    uint32_t flags;             // VoxelFlags bitmask
    float slipperiness;         // 0.6 standard, 0.8 slime, 0.98 ice, 0.989 blue ice
    float velMulXZ;             // 1.0 standard, 0.4 soul sand / honey, 0.25 cobweb
    float velMulY;              // 1.0 standard, 0.05 cobweb, 1.5 powder snow
    float breakTicks;           // tool-adjusted mining duration in ticks, or INFINITY
    uint8_t reservedPad[32];    // pad to exact 64-byte cache line
};
static_assert(sizeof(VoxelPhysicsProps) == 64, "VoxelPhysicsProps must be 64 bytes");

enum PlayerStateFlags : uint32_t {
    PSF_ON_GROUND         = 1u << 0,
    PSF_SPRINTING         = 1u << 1,
    PSF_SNEAKING          = 1u << 2,
    PSF_TOUCHING_WATER    = 1u << 3,
    PSF_SUBMERGED_WATER   = 1u << 4,
    PSF_SWIMMING          = 1u << 5,
    PSF_HORIZ_COLLISION   = 1u << 6,
    PSF_VERT_COLLISION    = 1u << 7,
    PSF_SLIME_BOUNCE      = 1u << 8,
    PSF_HIT_LETHAL_HAZARD = 1u << 9,
    PSF_TOUCHED_LAVA      = 1u << 10,
    PSF_CLIMBING          = 1u << 11,
    PSF_FALL_DAMAGED      = 1u << 12,
    PSF_CLIP_LEDGED       = 1u << 13,
    PSF_SLOW_FALLING      = 1u << 14,
    PSF_GLIDING           = 1u << 15,
    PSF_HAS_LEVITATION    = 1u << 16,
    PSF_SUPPORTED         = 1u << 17  // solid support within 0.05 below the feet after this tick
};

// PlayerSimState::hazardBits: this tick's contacts
enum HazardBit : uint16_t {
    HZ_CACTUS       = 1u << 0,
    HZ_BERRY        = 1u << 1,
    HZ_FIRE         = 1u << 2,
    HZ_COBWEB       = 1u << 3,
    HZ_PLATE        = 1u << 4,
    HZ_MAGMA        = 1u << 5,
    HZ_LAVA         = 1u << 6,
    HZ_WITHER_ROSE  = 1u << 7,
    HZ_POWDER_SNOW  = 1u << 8,
    HZ_CLIMB_ENTER  = 1u << 9
};

inline uint16_t hazardBitsOfVoxel(uint32_t f) noexcept {
    uint16_t h = 0;
    if ((f & VF_CACTUS) != 0u) h |= HZ_CACTUS;
    if ((f & VF_BERRY_BUSH) != 0u) h |= HZ_BERRY;
    if ((f & VF_FIRE) != 0u) h |= HZ_FIRE;
    if ((f & VF_COBWEB) != 0u) h |= HZ_COBWEB;
    if ((f & VF_PRESSURE_PLATE) != 0u) h |= HZ_PLATE;
    if ((f & VF_LAVA) != 0u) h |= HZ_LAVA;
    if ((f & VF_WITHER_ROSE) != 0u) h |= HZ_WITHER_ROSE;
    if ((f & VF_POWDER_SNOW) != 0u) h |= HZ_POWDER_SNOW;
    return h;
}

enum class PlayerSimPose : uint8_t {
    STANDING = 0,
    CROUCHING = 1,
    SWIMMING = 2
};

struct alignas(64) PlayerSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw, pitch;
    float fallDistance;
    uint32_t flags;
    uint8_t pose;
    uint8_t jumpCooldown;
    uint8_t hurtTicks;
    int8_t speedAmp;        // -1 = none, 0 = Speed I, 1 = Speed II ...
    int8_t jumpBoostAmp;    // -1 = none, 0 = Jump I ...
    uint8_t depthStrider;   // 0..3
    uint8_t hasLeatherBoots;
    int8_t levitationAmp;   // active only when PSF_HAS_LEVITATION is set (0 = Levitation I, 1 = II ...)
    // Prediction-core per-tick extras (byte 48..63). CPU/SIMD fill them; the Metal kernel leaves them zero and
    // MPPI must not read them.
    uint16_t hazardBits;     // 48  this tick's hazard contacts (HazardBit)
    uint8_t boostTicks;      // 50  elytra rocket boost ticks remaining (glide branch)
    uint8_t pad51;           // 51
    float eyeHeight;         // 52  pose-aware eye height
    uint8_t slownessLevel;   // 56  0 = none, 1 = Slowness I, 2 = Slowness II, ...
    uint8_t swiftSneakLevel; // 57  0..3
    uint8_t effectFlags;     // 58  PlayerEffectFlags bitmask
    uint8_t soulSpeedLevel;  // 59  0..3
    uint8_t reservedPad[4];  // 60..63
};
static_assert(sizeof(PlayerSimState) == 64, "PlayerSimState must be 64 bytes");
static_assert(offsetof(PlayerSimState, hazardBits) == 48 && offsetof(PlayerSimState, boostTicks) == 50 &&
              offsetof(PlayerSimState, eyeHeight) == 52, "PlayerSimState prediction fields layout");
static_assert(offsetof(PlayerSimState, slownessLevel) == 56 &&
              offsetof(PlayerSimState, swiftSneakLevel) == 57 &&
              offsetof(PlayerSimState, effectFlags) == 58 &&
              offsetof(PlayerSimState, soulSpeedLevel) == 59,
              "PlayerSimState Track 2 effect fields layout");

enum SimOverrideFlags : uint32_t {
    OV_JUMP_IMPULSE = 1u,
    OV_STEP_HEIGHT  = 2u,
    OV_VELOCITY     = 4u
};

// Per-rollout physics overrides (jump impulse / step height); velocity is applied by the caller before tick 0.
struct SimOverridesPod {
    uint32_t flags{0};
    float jumpImpulse{0.42f};
    float stepHeight{0.6f};
};

enum class BoatSimSurface : uint8_t {
    WATER = 0,
    ICE = 1,
    BLUE_ICE = 2,
    LAND = 3
};

enum class BoatSimStatus : uint8_t {
    AUTO = 0,
    IN_WATER = 1,
    UNDER_WATER = 2,
    UNDER_FLOWING_WATER = 3,
    ON_LAND = 4,
    IN_AIR = 5
};

struct alignas(64) BoatSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw;
    float deltaRot;
    uint8_t surface;
    uint8_t collided;
    uint8_t hitHazard;
    uint8_t boatStatus;      // 35  BoatSimStatus (0 = AUTO)
    uint8_t oldBoatStatus;   // 36  previous tick BoatSimStatus
    uint8_t reservedPad[27]; // 37..63
};
static_assert(sizeof(BoatSimState) == 64, "BoatSimState must be 64 bytes");
static_assert(offsetof(BoatSimState, boatStatus) == 35 &&
              offsetof(BoatSimState, oldBoatStatus) == 36,
              "BoatSimState status fields layout");

struct alignas(64) ElytraSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw, pitch;
    uint8_t boostTicks;
    uint8_t rocketsUsed;
    uint8_t collided;
    uint8_t belowMinY;
    uint8_t reservedPad[28];
};
static_assert(sizeof(ElytraSimState) == 64, "ElytraSimState must be 64 bytes");

enum ControlInputFlags : uint8_t {
    CI_NONE              = 0u,
    CI_JUMP              = 1u << 0,
    CI_SNEAK             = 1u << 1,
    CI_SPRINT            = 1u << 2,
    CI_PADDLE_L          = 1u << 3,
    CI_PADDLE_R          = 1u << 4,
    CI_BOOST             = 1u << 5,
    CI_FORCE_SAFE_WALK   = 1u << 6,
    CI_IGNORE_LEDGE_CLIP = 1u << 7
};

struct ControlInput {
    int8_t forward;   // -1, 0, +1
    int8_t strafe;    // -1 (left), 0, +1 (right)
    uint8_t flags;    // ControlInputFlags
    uint8_t pad0{0};
    float yawDelta;   // degrees delta applied this tick
    float pitchDelta; // degrees delta applied this tick
};
static_assert(sizeof(ControlInput) == 12, "ControlInput must be 12 bytes");

enum class RolloutMode : uint8_t {
    PLAYER = 0,
    BOAT = 1,
    ELYTRA = 2
};

struct ComputeTelemetry {
    uint64_t totalSimTicks{0};
    uint64_t metalSimTicks{0};
    uint64_t simdSimTicks{0};
    uint64_t metalDispatches{0};
    uint64_t simdDispatches{0};
    uint32_t lastDispatchMicros{0};
    uint32_t activeSlabs{0};
    uint8_t metalAvailable{0};
    uint8_t pad[7]{};
};

} // namespace frankenstein::tungsten
