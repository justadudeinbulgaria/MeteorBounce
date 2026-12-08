R"MSL(
#include <metal_stdlib>
using namespace metal;

constant uint VF_WATER         = 1u << 0;
constant uint VF_LAVA          = 1u << 1;
constant uint VF_CLIMBABLE     = 1u << 2;
constant uint VF_SLIME         = 1u << 3;
constant uint VF_HONEY         = 1u << 4;
constant uint VF_SOUL_SAND     = 1u << 5;
constant uint VF_COBWEB        = 1u << 6;
constant uint VF_POWDER_SNOW   = 1u << 7;
constant uint VF_HAZARD_LETHAL = 1u << 8;
constant uint VF_CACTUS        = 1u << 13;
constant uint VF_BERRY_BUSH    = 1u << 14;
constant uint VF_FIRE          = 1u << 15;
constant uint VF_PRESSURE_PLATE= 1u << 16;
constant uint VF_MAGMA         = 1u << 17;
constant uint VF_WITHER_ROSE   = 1u << 18;
constant uint VF_BUBBLE_UP     = 1u << 19;
constant uint VF_BUBBLE_DOWN   = 1u << 20;
constant uint VF_SCAFFOLDING   = 1u << 21;
constant uint VF_LILY_PAD      = 1u << 22;
constant uint VF_BED           = 1u << 23;

constant uchar PEF_NONE           = 0u;
constant uchar PEF_DOLPHINS_GRACE = 1u << 0;
constant uchar PEF_USING_ITEM     = 1u << 1;
constant uchar PEF_STUCK_WEB      = 1u << 2;
constant uchar PEF_STUCK_BERRY    = 1u << 3;
constant uchar PEF_STUCK_POWDER   = 1u << 4;

constant uchar BOAT_STATUS_AUTO                = 0u;
constant uchar BOAT_STATUS_IN_WATER            = 1u;
constant uchar BOAT_STATUS_UNDER_WATER         = 2u;
constant uchar BOAT_STATUS_UNDER_FLOWING_WATER = 3u;
constant uchar BOAT_STATUS_ON_LAND             = 4u;
constant uchar BOAT_STATUS_IN_AIR              = 5u;

constant uint PSF_ON_GROUND         = 1u << 0;
constant uint PSF_SPRINTING         = 1u << 1;
constant uint PSF_SNEAKING          = 1u << 2;
constant uint PSF_TOUCHING_WATER    = 1u << 3;
constant uint PSF_SUBMERGED_WATER   = 1u << 4;
constant uint PSF_SWIMMING          = 1u << 5;
constant uint PSF_HORIZ_COLLISION   = 1u << 6;
constant uint PSF_VERT_COLLISION    = 1u << 7;
constant uint PSF_SLIME_BOUNCE      = 1u << 8;
constant uint PSF_HIT_LETHAL_HAZARD = 1u << 9;
constant uint PSF_TOUCHED_LAVA      = 1u << 10;
constant uint PSF_CLIMBING          = 1u << 11;
constant uint PSF_FALL_DAMAGED      = 1u << 12;
constant uint PSF_CLIP_LEDGED       = 1u << 13;
constant uint PSF_SLOW_FALLING      = 1u << 14;
constant uint PSF_GLIDING           = 1u << 15;
constant uint PSF_HAS_LEVITATION    = 1u << 16;
constant uint PSF_SUPPORTED         = 1u << 17;

constant ushort HZ_CACTUS       = 1u << 0;
constant ushort HZ_BERRY        = 1u << 1;
constant ushort HZ_FIRE         = 1u << 2;
constant ushort HZ_COBWEB       = 1u << 3;
constant ushort HZ_PLATE        = 1u << 4;
constant ushort HZ_MAGMA        = 1u << 5;
constant ushort HZ_LAVA         = 1u << 6;
constant ushort HZ_WITHER_ROSE  = 1u << 7;
constant ushort HZ_POWDER_SNOW  = 1u << 8;
constant ushort HZ_CLIMB_ENTER  = 1u << 9;

inline ushort hazardBitsOfVoxelM(uint f) {
    ushort h = 0u;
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

constant uchar CI_JUMP              = 1u << 0;
constant uchar CI_SNEAK             = 1u << 1;
constant uchar CI_SPRINT            = 1u << 2;
constant uchar CI_PADDLE_L          = 1u << 3;
constant uchar CI_PADDLE_R          = 1u << 4;
constant uchar CI_BOOST             = 1u << 5;
constant uchar CI_FORCE_SAFE_WALK   = 1u << 6;
constant uchar CI_IGNORE_LEDGE_CLIP = 1u << 7;

constant float PI_F = 3.14159265358979323846f;
constant float DEG_TO_RAD_F = PI_F / 180.0f;
constant float LETHAL_COST = 1.0e9f;

struct VoxelPhysicsProps {
    uchar shapeType;
    uchar shapeMeta;
    uchar fluidLevel;
    char flowX;
    char flowZ;
    uchar customBounds16[6];
    uchar reserved0;
    uint flags;
    float slipperiness;
    float velMulXZ;
    float velMulY;
    float breakTicks;
    uchar reservedPad[32];
};

struct PlayerSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw, pitch;
    float fallDistance;
    uint flags;
    uchar pose;
    uchar jumpCooldown;
    uchar hurtTicks;
    char speedAmp;
    char jumpBoostAmp;
    uchar depthStrider;
    uchar hasLeatherBoots;
    char levitationAmp;
    // Same layout as TungstenTypes.hpp; the GPU kernel leaves the prediction fields zero (MPPI must not read them)
    ushort hazardBits;
    uchar boostTicks;
    uchar pad51;
    float eyeHeight;
    uchar slownessLevel;
    uchar swiftSneakLevel;
    uchar effectFlags;
    uchar soulSpeedLevel;
    uchar reservedPad[4];
};

struct BoatSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw;
    float deltaRot;
    uchar surface;
    uchar collided;
    uchar hitHazard;
    uchar boatStatus;
    uchar oldBoatStatus;
    uchar reservedPad[27];
};

struct ElytraSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw, pitch;
    uchar boostTicks;
    uchar rocketsUsed;
    uchar collided;
    uchar belowMinY;
    uchar reservedPad[28];
};

struct ControlInput {
    char forward;
    char strafe;
    uchar flags;
    uchar pad0;
    float yawDelta;
    float pitchDelta;
};

struct SlabAddressTable {
    device const ushort* slabs[2048];
};

struct GpuWorldUniforms {
    int minY;
    int height;
    int minChunkX;
    int minChunkZ;
    int gridChunksX;
    int gridChunksZ;
    int sectionsPerChunk;
    uint archetypeCount;
    uint slabCount;
    uint mode; // 0=PLAYER, 1=BOAT, 2=ELYTRA
    uint numRollouts;
    uint horizonTicks;
    uint singleInitialState;
    uint writeTerminalStates;
    uint maxExportedPaths;
    uint settleTicks;

    float goalX;
    float goalY;
    float goalZ;
    float minSafeY;
    float wTrack;
    float wProgress;
    float wDanger;
    float wArrow;
    float wControl;
    float wTerminal;
    float wBackward;

    uint refCount;
    uint zoneCount;
    uint playerCapCount;
    uint mobCapCount;
    uint keepAwayCount;
    uint projectileCount;

    uint hasScene;
    uint ultrawarm;
    int ignoreEntityId;
    uint sceneColliderCount;
    uint sceneFluidCellCount;
    uint scenePushEntityCount;
    uint sceneProjectileCount;
    uint sceneExplosiveCount;
    float borderMinX;
    float borderMaxX;
    float borderMinZ;
    float borderMaxZ;
    uint padUni[3];

    float refXYZ[64][4];
};

struct GpuSceneColliderBox {
    float minX, minY, minZ;
    float maxX, maxY, maxZ;
    int entityId;
    uint flags;
};

struct GpuSceneFluidFlowCell {
    int x, y, z;
    char flowX;
    char flowZ;
    uchar level;
    uchar isLava;
};

struct GpuScenePushEntity {
    float minX, minY, minZ;
    float maxX, maxY, maxZ;
    int entityId;
    uint pad;
};

struct GpuSceneProjectilePath {
    int entityId;
    int ownerId;
    uint kind;
    int stopTick;
    float radius;
    float initialSpeed;
    float posXYZ[81 * 3];
};

struct GpuSceneExplosive {
    float x, y, z;
    float power;
    int fuseTicks;
    int entityOrBlockId;
    uint kind;
    uint pad;
};

struct SceneCtxM {
    device const GpuSceneColliderBox* colliders;
    device const GpuSceneFluidFlowCell* fluidCells;
    device const GpuScenePushEntity* pushEntities;
    device const GpuSceneProjectilePath* projectiles;
    device const GpuSceneExplosive* explosives;
};

struct GpuDangerZone {
    int minX, minY, minZ;
    int maxX, maxY, maxZ;
    uint isSphere;
    float factor;
};

struct GpuDangerCapsule {
    float x, y, z;
    float dx, dy, dz;
    float radiusSq;
    float cost;
};

struct GpuDangerKeepAway {
    int x, y, z;
    int radius;
    float cost;
};

struct GpuDangerProjectile {
    float x, y, z;
    float vx, vy, vz;
    float gravity;
    float pad;
};

struct SimBox {
    float minX, minY, minZ;
    float maxX, maxY, maxZ;
};

inline SimBox boxOffset(SimBox b, float dx, float dy, float dz) {
    return {b.minX + dx, b.minY + dy, b.minZ + dz, b.maxX + dx, b.maxY + dy, b.maxZ + dz};
}

inline SimBox boxExpand(SimBox b, float dx, float dy, float dz) {
    return {
        dx < 0.0f ? b.minX + dx : b.minX,
        dy < 0.0f ? b.minY + dy : b.minY,
        dz < 0.0f ? b.minZ + dz : b.minZ,
        dx > 0.0f ? b.maxX + dx : b.maxX,
        dy > 0.0f ? b.maxY + dy : b.maxY,
        dz > 0.0f ? b.maxZ + dz : b.maxZ
    };
}

inline bool boxIntersects(SimBox a, SimBox o) {
    const float EPS = 1e-6f;
    return a.maxX > o.minX + EPS && a.minX < o.maxX - EPS &&
           a.maxY > o.minY + EPS && a.minY < o.maxY - EPS &&
           a.maxZ > o.minZ + EPS && a.minZ < o.maxZ - EPS;
}

inline int fastFloorM(float v) {
    int i = int(v);
    return (v < float(i)) ? (i - 1) : i;
}

inline float wrapDegM(float angle) {
    float d = fmod(angle, 360.0f);
    if (d >= 180.0f) d -= 360.0f;
    if (d < -180.0f) d += 360.0f;
    return d;
}

// Adapted from GrimAC ModernVanillaMath.java (GPL-3.0) — MC 1.21.11+ 65536-entry sin/cos LUT parity
inline float vanillaSinLutIdxM(uint idx) {
    uint u = idx & 65535u;
    if (u == 0u || u == 32768u) return 0.0f;
    if (u == 16384u) return 1.0f;
    if (u == 49152u) return -1.0f;
    bool neg = (u >= 32768u);
    uint q = u & 32767u;
    if (q > 16384u) q = 32768u - q;
    float ang = float(q) * 9.587379924285257e-5f;
    float s = precise::sin(ang);
    return neg ? -s : s;
}

inline float vanillaSinM(float rad) {
    float scaled = fma(rad, 10430.3779296875f, rad * 0.000420782953f);
    int idx = int(scaled);
    return vanillaSinLutIdxM(uint(idx));
}

inline float vanillaCosM(float rad) {
    float scaled = fma(rad, 10430.3779296875f, rad * 0.000420782953f) + 16384.0f;
    int idx = int(scaled);
    return vanillaSinLutIdxM(uint(idx));
}

inline bool isInWindowM(int wx, int wz, constant GpuWorldUniforms& uni) {
    int gx = (wx >> 4) - uni.minChunkX;
    int gz = (wz >> 4) - uni.minChunkZ;
    return uint(gx) < uint(uni.gridChunksX) && uint(gz) < uint(uni.gridChunksZ);
}

inline VoxelPhysicsProps getPropsWorldM(
    int wx, int wy, int wz,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes
) {
    if (wy < uni.minY || wy >= uni.minY + uni.height) return archetypes[0];
    int cx = wx >> 4;
    int cz = wz >> 4;
    int gx = cx - uni.minChunkX;
    int gz = cz - uni.minChunkZ;
    if (uint(gx) >= uint(uni.gridChunksX) || uint(gz) >= uint(uni.gridChunksZ)) return archetypes[0];
    int sec = (wy - uni.minY) >> 4;
    uint idx = (uint(gz) * uint(uni.gridChunksX) + uint(gx)) * uint(uni.sectionsPerChunk) + uint(sec);
    uint handle = sectionHandles[idx];
    if (handle == 0u) return archetypes[0];
    uint globalSlot = handle - 1u;
    uint slabIdx = globalSlot >> 6u;
    uint slot = globalSlot & 63u;
    if (slabIdx >= uni.slabCount || slabIdx >= 2048u) return archetypes[0];
    uint voxel = (uint((wy - uni.minY) & 15) << 8u) | (uint(wz & 15) << 4u) | uint(wx & 15);
    ushort id = slabTable.slabs[slabIdx][slot * 4096u + voxel];
    if (uint(id) >= uni.archetypeCount) id = 0;
    return archetypes[id];
}

// MC 26.2 FlowingFluid.getHeight: 1.0 with the same fluid above, else amount / 9 (mirrors PlayerPhysics.cpp).
inline float fluidSurfaceHeightM(
    int x, int y, int z, VoxelPhysicsProps vp, uint fluidFlag,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes
) {
    VoxelPhysicsProps above = getPropsWorldM(x, y + 1, z, uni, sectionHandles, slabTable, archetypes);
    if ((above.flags & fluidFlag) != 0u) return 1.0f;
    uchar amount = vp.fluidLevel > 0 ? vp.fluidLevel : 8;
    return float(amount) / 9.0f;
}

// MC 26.2 LocalPlayer.modifyInputSpeedForSquareMovement (mirrors PlayerPhysics.cpp).
inline void squareMovementInputM(thread float& sideways, thread float& forward) {
    float len = sqrt(sideways * sideways + forward * forward);
    if (len <= 0.0f) return;
    float ux = sideways / len, uz = forward / len;
    float ax = fabs(ux), az = fabs(uz);
    float ratio = az > ax ? ax / az : az / ax;
    float scale = min(len * sqrt(1.0f + ratio * ratio), 1.0f);
    sideways = ux * scale;
    forward = uz * scale;
}

inline int getVoxelBoxesM(
    VoxelPhysicsProps p,
    int bx, int by, int bz,
    bool boots,
    float entityMinY,
    thread SimBox outB[2]
) {
    float x0 = float(bx), y0 = float(by), z0 = float(bz);
    if ((p.flags & VF_POWDER_SNOW) != 0u) {
        if (boots && entityMinY >= y0 + 0.999f) {
            outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            return 1;
        }
        return 0;
    }
    switch (p.shapeType) {
        case 0: return 0;
        case 1: outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; return 1;
        case 2: outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f}; return 1;
        case 3: outB[0] = {x0, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; return 1;
        case 4: {
            bool topHalf = (p.shapeMeta & 4u) != 0u;
            uchar facing = p.shapeMeta & 3u;
            if (!topHalf) {
                outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f};
                if (facing == 0)      outB[1] = {x0, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 0.5f};
                else if (facing == 1) outB[1] = {x0, y0 + 0.5f, z0 + 0.5f, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
                else if (facing == 2) outB[1] = {x0, y0 + 0.5f, z0, x0 + 0.5f, y0 + 1.0f, z0 + 1.0f};
                else                  outB[1] = {x0 + 0.5f, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            } else {
                outB[0] = {x0, y0 + 0.5f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
                if (facing == 0)      outB[1] = {x0, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 0.5f};
                else if (facing == 1) outB[1] = {x0, y0, z0 + 0.5f, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f};
                else if (facing == 2) outB[1] = {x0, y0, z0, x0 + 0.5f, y0 + 0.5f, z0 + 1.0f};
                else                  outB[1] = {x0 + 0.5f, y0, z0, x0 + 1.0f, y0 + 0.5f, z0 + 1.0f};
            }
            return 2;
        }
        case 5: outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.5f, z0 + 1.0f}; return 1;
        case 6: outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.0625f, z0 + 1.0f}; return 1;
        case 7: {
            int layers = clamp(int(p.shapeMeta), 1, 8);
            if (layers <= 1) return 0;
            outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + float(layers - 1) * 0.125f, z0 + 1.0f};
            return 1;
        }
        case 8: outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 0.1875f, z0 + 1.0f}; return 1;
        case 9: outB[0] = {x0, y0 + 0.8125f, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f}; return 1;
        case 10:
        case 11: {
            float t = 0.1875f;
            uchar fc = p.shapeMeta & 3u;
            if (fc == 0)      outB[0] = {x0, y0, z0 + 1.0f - t, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            else if (fc == 1) outB[0] = {x0, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + t};
            else if (fc == 2) outB[0] = {x0 + 1.0f - t, y0, z0, x0 + 1.0f, y0 + 1.0f, z0 + 1.0f};
            else              outB[0] = {x0, y0, z0, x0 + t, y0 + 1.0f, z0 + 1.0f};
            return 1;
        }
        case 12: {
            float inv16 = 1.0f / 16.0f;
            outB[0] = {
                x0 + float(p.customBounds16[0]) * inv16,
                y0 + float(p.customBounds16[1]) * inv16,
                z0 + float(p.customBounds16[2]) * inv16,
                x0 + float(p.customBounds16[3]) * inv16,
                y0 + float(p.customBounds16[4]) * inv16,
                z0 + float(p.customBounds16[5]) * inv16
            };
            return (outB[0].maxX > outB[0].minX && outB[0].maxY > outB[0].minY && outB[0].maxZ > outB[0].minZ) ? 1 : 0;
        }
    }
    return 0;
}

inline bool isSpaceEmptyM(
    SimBox box, bool boots,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    int ignoreEnt
) {
    if (uni.hasScene != 0u) {
        float bcx = (box.minX + box.maxX) * 0.5f;
        float bcz = (box.minZ + box.maxZ) * 0.5f;
        bool centreInside = bcx >= uni.borderMinX && bcx <= uni.borderMaxX && bcz >= uni.borderMinZ && bcz <= uni.borderMaxZ;
        if (centreInside &&
            (box.minX < uni.borderMinX - 1e-6f ||
             box.maxX > uni.borderMaxX + 1e-6f ||
             box.minZ < uni.borderMinZ - 1e-6f ||
             box.maxZ > uni.borderMaxZ + 1e-6f)) {
            return false;
        }
        for (uint i = 0; i < uni.sceneColliderCount; ++i) {
            GpuSceneColliderBox c = sc.colliders[i];
            if (c.entityId != 0 && c.entityId == ignoreEnt) continue;
            SimBox cb = {c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
            if (boxIntersects(box, cb)) return false;
        }
    }
    int minBX = fastFloorM(box.minX + 1e-6f);
    int maxBX = fastFloorM(box.maxX - 1e-6f);
    int minBY = fastFloorM(box.minY + 1e-6f) - 1;
    int maxBY = fastFloorM(box.maxY - 1e-6f);
    int minBZ = fastFloorM(box.minZ + 1e-6f);
    int maxBZ = fastFloorM(box.maxZ - 1e-6f);
    SimBox vb[2];
    for (int by = minBY; by <= maxBY; ++by) {
        for (int bz = minBZ; bz <= maxBZ; ++bz) {
            for (int bx = minBX; bx <= maxBX; ++bx) {
                VoxelPhysicsProps p = getPropsWorldM(bx, by, bz, uni, sectionHandles, slabTable, archetypes);
                int n = getVoxelBoxesM(p, bx, by, bz, boots, box.minY, vb);
                for (int i = 0; i < n; ++i) {
                    if (boxIntersects(box, vb[i])) return false;
                }
            }
        }
    }
    return true;
}

inline bool containsAnyLiquidM(
    SimBox box,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes
) {
    int minBX = fastFloorM(box.minX + 1e-6f);
    int maxBX = fastFloorM(box.maxX - 1e-6f);
    int minBY = fastFloorM(box.minY + 1e-6f);
    int maxBY = fastFloorM(box.maxY - 1e-6f);
    int minBZ = fastFloorM(box.minZ + 1e-6f);
    int maxBZ = fastFloorM(box.maxZ - 1e-6f);
    for (int by = minBY; by <= maxBY; ++by) {
        for (int bz = minBZ; bz <= maxBZ; ++bz) {
            for (int bx = minBX; bx <= maxBX; ++bx) {
                VoxelPhysicsProps p = getPropsWorldM(bx, by, bz, uni, sectionHandles, slabTable, archetypes);
                if ((p.flags & (VF_WATER | VF_LAVA)) != 0u) return true;
            }
        }
    }
    return false;
}

inline float clipXM(SimBox m, SimBox o, float dx) {
    const float EPS = 1e-6f;
    if (m.maxY <= o.minY + EPS || m.minY >= o.maxY - EPS) return dx;
    if (m.maxZ <= o.minZ + EPS || m.minZ >= o.maxZ - EPS) return dx;
    if (dx > 0.0f && m.maxX <= o.minX + EPS) {
        float ma = o.minX - m.maxX;
        if (ma < dx) dx = ma;
    } else if (dx < 0.0f && m.minX >= o.maxX + (-EPS)) {
        float ma = o.maxX - m.minX;
        if (ma > dx) dx = ma;
    }
    return dx;
}

inline float clipYM(SimBox m, SimBox o, float dy) {
    const float EPS = 1e-6f;
    if (m.maxX <= o.minX + EPS || m.minX >= o.maxX - EPS) return dy;
    if (m.maxZ <= o.minZ + EPS || m.minZ >= o.maxZ - EPS) return dy;
    if (dy > 0.0f && m.maxY <= o.minY + EPS) {
        float ma = o.minY - m.maxY;
        if (ma < dy) dy = ma;
    } else if (dy < 0.0f && m.minY >= o.maxY - EPS) {
        float ma = o.maxY - m.minY;
        if (ma > dy) dy = ma;
    }
    return dy;
}

inline float clipZM(SimBox m, SimBox o, float dz) {
    const float EPS = 1e-6f;
    if (m.maxX <= o.minX + EPS || m.minX >= o.maxX - EPS) return dz;
    if (m.maxY <= o.minY + EPS || m.minY >= o.maxY - EPS) return dz;
    if (dz > 0.0f && m.maxZ <= o.minZ + EPS) {
        float ma = o.minZ - m.maxZ;
        if (ma < dz) dz = ma;
    } else if (dz < 0.0f && m.minZ >= o.maxZ - EPS) {
        float ma = o.maxZ - m.minZ;
        if (ma > dz) dz = ma;
    }
    return dz;
}

inline float streamAxisM(
    SimBox curBox, float startMinY, float adx, float ady, float adz, int axis, float delta, bool boots,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    int ignoreEnt
) {
    SimBox ab = boxExpand(curBox, adx, ady, adz);
    int x0 = fastFloorM(ab.minX - 1e-4f), x1 = fastFloorM(ab.maxX + 1e-4f);
    int y0 = fastFloorM(ab.minY - 1e-4f) - 1, y1 = fastFloorM(ab.maxY + 1e-4f);
    int z0 = fastFloorM(ab.minZ - 1e-4f), z1 = fastFloorM(ab.maxZ + 1e-4f);
    SimBox vb[2];
    for (int by = y0; by <= y1; ++by) {
        for (int bz = z0; bz <= z1; ++bz) {
            for (int bx = x0; bx <= x1; ++bx) {
                VoxelPhysicsProps p = getPropsWorldM(bx, by, bz, uni, sectionHandles, slabTable, archetypes);
                int n = getVoxelBoxesM(p, bx, by, bz, boots, startMinY, vb);
                for (int i = 0; i < n; ++i) {
                    if (axis == 1) delta = clipYM(curBox, vb[i], delta);
                    else if (axis == 0) delta = clipXM(curBox, vb[i], delta);
                    else delta = clipZM(curBox, vb[i], delta);
                }
            }
        }
    }
    if (uni.hasScene != 0u) {
        for (uint i = 0; i < uni.sceneColliderCount; ++i) {
            GpuSceneColliderBox c = sc.colliders[i];
            if (c.entityId != 0 && c.entityId == ignoreEnt) continue;
            SimBox cb = {c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
            if (axis == 1) delta = clipYM(curBox, cb, delta);
            else if (axis == 0) delta = clipXM(curBox, cb, delta);
            else delta = clipZM(curBox, cb, delta);
        }
    }
    return delta;
}

inline void sweepAABBM(
    SimBox startBox, float dx, float dy, float dz, bool boots,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    int ignoreEnt,
    thread float& outDX, thread float& outDY, thread float& outDZ
) {
    if (dx == 0.0f && dy == 0.0f && dz == 0.0f) {
        outDX = outDY = outDZ = 0.0f;
        return;
    }

    float rdx = dx, rdy = dy, rdz = dz;
    SimBox cur = startBox;
    bool zFirst = fabs(rdx) < fabs(rdz);

    if (rdy != 0.0f) {
        rdy = streamAxisM(cur, startBox.minY, 0.0f, rdy, 0.0f, 1, rdy, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt);
        if (rdy != 0.0f) cur = boxOffset(cur, 0.0f, rdy, 0.0f);
    }
    if (zFirst && rdz != 0.0f) {
        rdz = streamAxisM(cur, startBox.minY, 0.0f, 0.0f, rdz, 2, rdz, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt);
        if (rdz != 0.0f) cur = boxOffset(cur, 0.0f, 0.0f, rdz);
    }
    if (rdx != 0.0f) {
        rdx = streamAxisM(cur, startBox.minY, rdx, 0.0f, 0.0f, 0, rdx, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt);
        if (!zFirst && rdx != 0.0f) cur = boxOffset(cur, rdx, 0.0f, 0.0f);
    }
    if (!zFirst && rdz != 0.0f) {
        rdz = streamAxisM(cur, startBox.minY, 0.0f, 0.0f, rdz, 2, rdz, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt);
    }

    if (uni.hasScene != 0u) {
        float bcx = (startBox.minX + startBox.maxX) * 0.5f;
        float bcz = (startBox.minZ + startBox.maxZ) * 0.5f;
        bool centreInside = bcx >= uni.borderMinX && bcx <= uni.borderMaxX &&
                            bcz >= uni.borderMinZ && bcz <= uni.borderMaxZ;
        if (centreInside) {
            if (rdx > 0.0f) {
                rdx = min(rdx, max(0.0f, uni.borderMaxX - startBox.maxX));
            } else if (rdx < 0.0f) {
                rdx = max(rdx, min(0.0f, uni.borderMinX - startBox.minX));
            }
            if (rdz > 0.0f) {
                rdz = min(rdz, max(0.0f, uni.borderMaxZ - startBox.maxZ));
            } else if (rdz < 0.0f) {
                rdz = max(rdz, min(0.0f, uni.borderMinZ - startBox.minZ));
            }
        }
    }
    outDX = rdx; outDY = rdy; outDZ = rdz;
}

inline void collideWithStepUpM(
    SimBox box, float movX, float movY, float movZ, bool onGround, float stepHeight, bool boots,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    int ignoreEnt,
    thread float& outX, thread float& outY, thread float& outZ
) {
    sweepAABBM(box, movX, movY, movZ, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt, outX, outY, outZ);
    bool xBlocked = fabs(movX - outX) > 1e-6f;
    bool yBlocked = fabs(movY - outY) > 1e-6f;
    bool zBlocked = fabs(movZ - outZ) > 1e-6f;
    bool landedThisTick = yBlocked && movY < 0.0f;
    if (stepHeight > 0.0f && (onGround || landedThisTick) && (xBlocked || zBlocked)) {
        SimBox groundedBox = landedThisTick ? boxOffset(box, 0.0f, outY, 0.0f) : box;
        float baseDeltaY = groundedBox.minY - box.minY;
        float origHorizSq = outX * outX + outZ * outZ;

        SimBox stepBroad = boxExpand(groundedBox, movX, stepHeight, movZ);
        int sMinBX = fastFloorM(stepBroad.minX - 1e-4f), sMaxBX = fastFloorM(stepBroad.maxX + 1e-4f);
        int sMinBY = fastFloorM(stepBroad.minY - 1e-4f) - 1, sMaxBY = fastFloorM(stepBroad.maxY + 1e-4f);
        int sMinBZ = fastFloorM(stepBroad.minZ - 1e-4f), sMaxBZ = fastFloorM(stepBroad.maxZ + 1e-4f);

        float candHeights[12];
        int candCount = 0;
        SimBox vb[2];
        for (int by = sMinBY; by <= sMaxBY; ++by) {
            for (int bz = sMinBZ; bz <= sMaxBZ; ++bz) {
                for (int bx = sMinBX; bx <= sMaxBX; ++bx) {
                    VoxelPhysicsProps p = getPropsWorldM(bx, by, bz, uni, sectionHandles, slabTable, archetypes);
                    int n = getVoxelBoxesM(p, bx, by, bz, boots, groundedBox.minY, vb);
                    for (int i = 0; i < n; ++i) {
                        float h = vb[i].maxY - groundedBox.minY;
                        if (h > 1e-5f && h <= stepHeight + 1e-5f) {
                            float ch = min(h, stepHeight);
                            bool dup = false;
                            for (int ci = 0; ci < candCount; ++ci) {
                                if (fabs(candHeights[ci] - ch) < 1e-5f) { dup = true; break; }
                            }
                            if (!dup && candCount < 11) candHeights[candCount++] = ch;
                        }
                    }
                }
            }
        }
        if (uni.hasScene != 0u) {
            for (uint i = 0; i < uni.sceneColliderCount; ++i) {
                GpuSceneColliderBox c = sc.colliders[i];
                if (c.entityId != 0 && c.entityId == ignoreEnt) continue;
                SimBox cb = {c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
                if (boxIntersects(stepBroad, cb)) {
                    float h = cb.maxY - groundedBox.minY;
                    if (h > 1e-5f && h <= stepHeight + 1e-5f) {
                        float ch = min(h, stepHeight);
                        bool dup = false;
                        for (int ci = 0; ci < candCount; ++ci) {
                            if (fabs(candHeights[ci] - ch) < 1e-5f) { dup = true; break; }
                        }
                        if (!dup && candCount < 11) candHeights[candCount++] = ch;
                    }
                }
            }
        }
        {
            bool dup = false;
            for (int ci = 0; ci < candCount; ++ci) {
                if (fabs(candHeights[ci] - stepHeight) < 1e-5f) { dup = true; break; }
            }
            if (!dup && candCount < 12) candHeights[candCount++] = stepHeight;
        }
        for (int i = 1; i < candCount; ++i) {
            float key = candHeights[i];
            int j = i - 1;
            while (j >= 0 && candHeights[j] > key) {
                candHeights[j + 1] = candHeights[j];
                --j;
            }
            candHeights[j + 1] = key;
        }

        for (int i = 0; i < candCount; ++i) {
            float h = candHeights[i];
            float stepX = 0.0f, stepY = 0.0f, stepZ = 0.0f;
            sweepAABBM(groundedBox, movX, h, movZ, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt, stepX, stepY, stepZ);
            if ((stepX * stepX + stepZ * stepZ) > origHorizSq + 1e-7f) {
                SimBox afterStep = boxOffset(groundedBox, stepX, stepY, stepZ);
                float downX = 0.0f, downY = 0.0f, downZ = 0.0f;
                sweepAABBM(afterStep, 0.0f, -stepY, 0.0f, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt, downX, downY, downZ);
                outX = stepX;
                outY = baseDeltaY + stepY + downY;
                outZ = stepZ;
                break;
            }
        }
    }
}

inline float poseHeightM(uchar pose) {
    return (pose == 1u) ? 1.5f : ((pose == 2u) ? 0.6f : 1.8f);
}

inline float poseEyeM(uchar pose) {
    return (pose == 1u) ? 1.27f : ((pose == 2u) ? 0.4f : 1.62f);
}

inline SimBox makePlayerBoxM(float x, float y, float z, float h) {
    return {x - 0.3f, y, z - 0.3f, x + 0.3f, y + h, z + 0.3f};
}

inline float updateFluidM(
    thread PlayerSimState& s, SimBox box, uint fluidFlag, float pushScale,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    SimBox c = {box.minX + 0.001f, box.minY + 0.001f, box.minZ + 0.001f,
                box.maxX - 0.001f, box.maxY - 0.001f, box.maxZ - 0.001f};
    int i = fastFloorM(c.minX), j = fastFloorM(c.maxX);
    int k = fastFloorM(c.minY), l = fastFloorM(c.maxY);
    int m = fastFloorM(c.minZ), n = fastFloorM(c.maxZ);
    float maxDepth = 0.0f;
    bool touched = false;
    float flowX = 0.0f, flowZ = 0.0f;
    int flowCount = 0;
    for (int p = i; p <= j; ++p) {
        for (int q = k; q <= l; ++q) {
            for (int r = m; r <= n; ++r) {
                VoxelPhysicsProps vp = getPropsWorldM(p, q, r, uni, sectionHandles, slabTable, archetypes);
                if ((vp.flags & fluidFlag) == 0u) continue;
                float top = float(q) + fluidSurfaceHeightM(p, q, r, vp, fluidFlag, uni, sectionHandles, slabTable, archetypes);
                if (top < c.minY) continue;
                touched = true;
                float depth = top - c.minY;
                if (depth > maxDepth) maxDepth = depth;
                char rawFX = vp.flowX;
                char rawFZ = vp.flowZ;
                if (uni.hasScene != 0u) {
                    for (uint fi = 0; fi < uni.sceneFluidCellCount; ++fi) {
                        GpuSceneFluidFlowCell fc = sc.fluidCells[fi];
                        if (fc.x == p && fc.y == q && fc.z == r) {
                            rawFX = fc.flowX;
                            rawFZ = fc.flowZ;
                            break;
                        }
                    }
                }
                float fx = float(rawFX) * 0.01f;
                float fz = float(rawFZ) * 0.01f;
                if (depth < 0.4f) { fx *= depth; fz *= depth; }
                flowX += fx; flowZ += fz;
                ++flowCount;
            }
        }
    }
    if (flowCount > 0 && (flowX != 0.0f || flowZ != 0.0f)) {
        float inv = 1.0f / float(flowCount);
        float px = flowX * inv * pushScale;
        float pz = flowZ * inv * pushScale;
        float len = sqrt(px * px + pz * pz);
        if (fabs(s.vx) < 0.003f && fabs(s.vz) < 0.003f && len > 0.0f && len < 0.0045f) {
            float scl = 0.0045f / len;
            px *= scl; pz *= scl;
        }
        s.vx += px; s.vz += pz;
    }
    return touched ? maxDepth : -1.0f;
}

inline void updateVelPlayerM(
    thread PlayerSimState& s, float inSideways, float inForward, float accel
) {
    float sq = inSideways * inSideways + inForward * inForward;
    if (sq >= 1e-7f) {
        float sx = inSideways, fz = inForward;
        if (sq > 1.0f) { float inv = rsqrt(sq); sx *= inv; fz *= inv; }
        sx *= accel; fz *= accel;
        float rad = s.yaw * DEG_TO_RAD_F;
        float sy = vanillaSinM(rad), cy = vanillaCosM(rad);
        s.vx += sx * cy - fz * sy;
        s.vz += fz * cy + sx * sy;
    }
}

inline void stuckMultipliersOfM(uchar stuckMask, thread float& outXZ, thread float& outY) {
    bool any = false;
    float mxz = 1.0f, my = 1.0f;
    if ((stuckMask & PEF_STUCK_WEB) != 0u) {
        mxz = 0.25f; my = 0.05f; any = true;
    }
    if ((stuckMask & PEF_STUCK_BERRY) != 0u) {
        mxz = any ? min(mxz, 0.8f) : 0.8f;
        my  = any ? min(my, 0.75f) : 0.75f;
        any = true;
    }
    if ((stuckMask & PEF_STUCK_POWDER) != 0u) {
        mxz = any ? min(mxz, 0.9f) : 0.9f;
        my  = any ? min(my, 1.5f) : 1.5f;
        any = true;
    }
    outXZ = mxz;
    outY = my;
}

inline float blockSpeedFactorOfM(VoxelPhysicsProps p) {
    if ((p.flags & (VF_COBWEB | VF_BERRY_BUSH | VF_POWDER_SNOW)) != 0u) return 1.0f;
    if ((p.flags & (VF_SOUL_SAND | VF_HONEY)) != 0u) {
        return (p.velMulXZ > 0.0f && p.velMulXZ < 0.999f) ? p.velMulXZ : 0.4f;
    }
    return p.velMulXZ > 0.0f ? p.velMulXZ : 1.0f;
}

inline bool canFallAtLeastM(
    SimBox box, float dx, float dz, float height, bool boots,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    int ignoreEnt
) {
    const float INSET = 1e-6f;
    SimBox footSlab = {
        box.minX + dx + INSET, box.minY - height - INSET, box.minZ + dz + INSET,
        box.maxX + dx - INSET, box.minY - INSET,          box.maxZ + dz - INSET
    };
    return isSpaceEmptyM(footSlab, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt);
}

inline VoxelPhysicsProps findSupportingBlockM(
    float x, float y, float z, bool boots, float yOffset,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes
) {
    int by = fastFloorM(y - yOffset);
    int fx0 = fastFloorM(x - 0.3f + 1e-4f);
    int fx1 = fastFloorM(x + 0.3f - 1e-4f);
    int fz0 = fastFloorM(z - 0.3f + 1e-4f);
    int fz1 = fastFloorM(z + 0.3f - 1e-4f);
    SimBox probe = {x - 0.3f, y - yOffset - 0.05f, z - 0.3f, x + 0.3f, y + 0.001f, z + 0.3f};
    bool found = false;
    float bestDistSq = 1e30f;
    VoxelPhysicsProps best = archetypes[0];
    SimBox vb[2];
    for (int iz = fz0; iz <= fz1; ++iz) {
        for (int ix = fx0; ix <= fx1; ++ix) {
            int cy = by;
            VoxelPhysicsProps cand = getPropsWorldM(ix, cy, iz, uni, sectionHandles, slabTable, archetypes);
            if (cand.shapeType == 0u && (cand.flags & VF_POWDER_SNOW) == 0u) {
                VoxelPhysicsProps below = getPropsWorldM(ix, cy - 1, iz, uni, sectionHandles, slabTable, archetypes);
                if (below.shapeType == 5u) { --cy; cand = below; }
            }
            int n = getVoxelBoxesM(cand, ix, cy, iz, boots, y, vb);
            bool hits = false;
            for (int i = 0; i < n; ++i) {
                if (boxIntersects(probe, vb[i])) { hits = true; break; }
            }
            if (hits) {
                float dx = (float(ix) + 0.5f) - x;
                float dz = (float(iz) + 0.5f) - z;
                float dSq = dx * dx + dz * dz;
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = cand;
                    found = true;
                }
            }
        }
    }
    if (found) return best;
    int cx = fastFloorM(x), cz = fastFloorM(z);
    VoxelPhysicsProps center = getPropsWorldM(cx, by, cz, uni, sectionHandles, slabTable, archetypes);
    if (center.shapeType == 0u) {
        VoxelPhysicsProps below = getPropsWorldM(cx, by - 1, cz, uni, sectionHandles, slabTable, archetypes);
        if (below.shapeType == 5u) return below;
    }
    return center;
}

inline void scanStuckAtM(
    float cx, float cy, float cz, float pHeight,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    thread uchar& nextStuck,
    thread ushort& hazardBits
) {
    const float SWEEP_CONTRACT = 1e-5f;
    int x0 = fastFloorM(cx - 0.3f + SWEEP_CONTRACT), x1 = fastFloorM(cx + 0.3f - SWEEP_CONTRACT);
    int y0 = fastFloorM(cy + SWEEP_CONTRACT),        y1 = fastFloorM(cy + pHeight - SWEEP_CONTRACT);
    int z0 = fastFloorM(cz - 0.3f + SWEEP_CONTRACT), z1 = fastFloorM(cz + 0.3f - SWEEP_CONTRACT);
    for (int iy = y0; iy <= y1; ++iy) {
        for (int iz = z0; iz <= z1; ++iz) {
            for (int ix = x0; ix <= x1; ++ix) {
                VoxelPhysicsProps sp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                if ((sp.flags & VF_COBWEB) != 0u) {
                    nextStuck |= PEF_STUCK_WEB;
                    hazardBits |= HZ_COBWEB;
                }
                if ((sp.flags & VF_BERRY_BUSH) != 0u) {
                    nextStuck |= PEF_STUCK_BERRY;
                    hazardBits |= HZ_BERRY;
                }
            }
        }
    }
}

inline void doMovePlayerM(
    thread PlayerSimState& s,
    float movX, float movY, float movZ,
    bool keySneak, bool ledgeClamp, bool boots,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    float pHeight = poseHeightM(s.pose);
    float startX = s.x, startY = s.y, startZ = s.z;
    SimBox box = makePlayerBoxM(s.x, s.y, s.z, pHeight);
    {
        uchar stuckMask = s.effectFlags & (PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER);
        if (stuckMask == 0u) {
            const float CONTRACT = 1e-5f;
            int sx0 = fastFloorM(box.minX + CONTRACT), sx1 = fastFloorM(box.maxX - CONTRACT);
            int sy0 = fastFloorM(box.minY + CONTRACT), sy1 = fastFloorM(box.maxY - CONTRACT);
            int sz0 = fastFloorM(box.minZ + CONTRACT), sz1 = fastFloorM(box.maxZ - CONTRACT);
            for (int iy = sy0; iy <= sy1; ++iy) {
                for (int iz = sz0; iz <= sz1; ++iz) {
                    for (int ix = sx0; ix <= sx1; ++ix) {
                        VoxelPhysicsProps sp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                        if ((sp.flags & VF_COBWEB) != 0u)     stuckMask |= PEF_STUCK_WEB;
                        if ((sp.flags & VF_BERRY_BUSH) != 0u) stuckMask |= PEF_STUCK_BERRY;
                    }
                }
            }
            VoxelPhysicsProps feetP = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                     uni, sectionHandles, slabTable, archetypes);
            if ((feetP.flags & VF_POWDER_SNOW) != 0u) stuckMask |= PEF_STUCK_POWDER;
        }
        if (stuckMask != 0u) {
            float stuckXZ = 1.0f, stuckY = 1.0f;
            stuckMultipliersOfM(stuckMask, stuckXZ, stuckY);
            s.fallDistance = 0.0f;
            movX *= stuckXZ; movY *= stuckY; movZ *= stuckXZ;
            s.vx = 0.0f; s.vy = 0.0f; s.vz = 0.0f;
        }
    }

    bool wasGround = (s.flags & PSF_ON_GROUND) != 0u;
    // MC 1.20.5+ thin under-feet slab probe (GrimAC Collisions.canFallAtLeast)
    bool ledgeProbe = movY <= 0.0f &&
        (ledgeClamp || canFallAtLeastM(box, movX, movZ, 0.6f, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId));
    if (ledgeProbe && (wasGround || (s.fallDistance < 0.6f &&
        !canFallAtLeastM(box, 0.0f, 0.0f, 0.6f - s.fallDistance, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId)))) {
        float origX = movX, origZ = movZ;
        float d = movX, e = movZ;
        int g = 0;
        while (d != 0.0f && canFallAtLeastM(box, d, 0.0f, 0.6f, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) && ++g < 64) {
            if (d < 0.05f && d >= -0.05f) d = 0.0f;
            else if (d > 0.0f) d -= 0.05f;
            else d += 0.05f;
        }
        g = 0;
        while (e != 0.0f && canFallAtLeastM(box, 0.0f, e, 0.6f, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) && ++g < 64) {
            if (e < 0.05f && e >= -0.05f) e = 0.0f;
            else if (e > 0.0f) e -= 0.05f;
            else e += 0.05f;
        }
        g = 0;
        while (d != 0.0f && e != 0.0f && canFallAtLeastM(box, d, e, 0.6f, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) && ++g < 64) {
            if (d < 0.05f && d >= -0.05f) d = 0.0f;
            else if (d > 0.0f) d -= 0.05f;
            else d += 0.05f;
            if (e < 0.05f && e >= -0.05f) e = 0.0f;
            else if (e > 0.0f) e -= 0.05f;
            else e += 0.05f;
        }
        if (ledgeClamp) { movX = d; movZ = e; }
        if (d != origX || e != origZ) {
            s.flags |= PSF_CLIP_LEDGED;
        }
    }

    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    collideWithStepUpM(box, movX, movY, movZ, wasGround, 0.6f, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId, ajuX, ajuY, ajuZ);
    if (ajuX * ajuX + ajuY * ajuY + ajuZ * ajuZ > 1e-7f) {
        s.x += ajuX; s.y += ajuY; s.z += ajuZ;
    }
    bool xBlk = fabs(movX - ajuX) > 1e-5f;
    bool zBlk = fabs(movZ - ajuZ) > 1e-5f;
    bool yBlk = fabs(movY - ajuY) > 1e-5f;
    bool onG = yBlk && movY < 0.0f;

    s.flags &= ~(PSF_HORIZ_COLLISION | PSF_VERT_COLLISION | PSF_ON_GROUND | PSF_SLIME_BOUNCE);
    if (xBlk || zBlk) s.flags |= PSF_HORIZ_COLLISION;
    if (yBlk) s.flags |= PSF_VERT_COLLISION;
    if (onG)  s.flags |= PSF_ON_GROUND;

    VoxelPhysicsProps landed = findSupportingBlockM(s.x, s.y, s.z, boots, 0.2f, uni, sectionHandles, slabTable, archetypes);

    if (onG) {
        if (s.fallDistance > 0.0f) {
            float dmgMul = 1.0f;
            if ((landed.flags & VF_SLIME) != 0u && !keySneak) dmgMul = 0.0f;
            else if ((landed.flags & VF_HONEY) != 0u) dmgMul = 0.2f;
            else if ((landed.flags & VF_BED) != 0u) dmgMul = 0.5f;
            float jb = s.jumpBoostAmp >= 0 ? float(int(s.jumpBoostAmp) + 1) : 0.0f;
            int dmg = int(floor((s.fallDistance + 1e-4f - 3.0f - jb) * dmgMul));
            if (dmg > 0) {
                s.flags |= PSF_FALL_DAMAGED;
                s.vx = 0.0f; s.vz = 0.0f;
            }
        }
        s.fallDistance = 0.0f;
    } else if (ajuY < 0.0f) {
        s.fallDistance -= ajuY;
    }
    if ((s.flags & PSF_TOUCHING_WATER) != 0u) s.fallDistance = 0.0f;

    if (xBlk) s.vx = 0.0f;
    if (zBlk) s.vz = 0.0f;
    if (yBlk) {
        if ((landed.flags & VF_SLIME) != 0u && !keySneak && s.vy < 0.0f) {
            s.vy = -s.vy;
            s.flags |= PSF_SLIME_BOUNCE;
        } else if ((landed.flags & VF_BED) != 0u && !keySneak && s.vy < 0.0f) {
            s.vy = -s.vy * 0.66f;
        } else {
            s.vy = 0.0f;
        }
    }
    if (onG && !keySneak && (landed.flags & VF_SLIME) != 0u) {
        float ay = fabs(s.vy);
        if (ay < 0.1f) {
            float drag = 0.4f + ay * 0.2f;
            s.vx *= drag; s.vz *= drag;
        }
    }

    if (onG && (landed.flags & VF_MAGMA) != 0u) s.hazardBits |= HZ_MAGMA;

    // Post-move swept from -> to stuck block detection (GrimAC BlockEffectsResolverV1_21_10)
    {
        uchar nextStuck = 0u;
        float sdx = s.x - startX, sdy = s.y - startY, sdz = s.z - startZ;
        float sDistSq = sdx * sdx + sdy * sdy + sdz * sdz;
        if (sDistSq < 1e-10f) {
            scanStuckAtM(s.x, s.y, s.z, pHeight, uni, sectionHandles, slabTable, archetypes, nextStuck, s.hazardBits);
        } else {
            float sDist = sqrt(sDistSq);
            int steps = clamp(int(ceil(sDist / 0.45f)), 1, 16);
            if (steps == 1) {
                const float SWEEP_CONTRACT = 1e-5f;
                int fx0 = fastFloorM(s.x - 0.3f + SWEEP_CONTRACT), fx1 = fastFloorM(s.x + 0.3f - SWEEP_CONTRACT);
                int fy0 = fastFloorM(s.y + SWEEP_CONTRACT),        fy1 = fastFloorM(s.y + pHeight - SWEEP_CONTRACT);
                int fz0 = fastFloorM(s.z - 0.3f + SWEEP_CONTRACT), fz1 = fastFloorM(s.z + 0.3f - SWEEP_CONTRACT);
                int sx0 = fastFloorM(startX - 0.3f + SWEEP_CONTRACT), sx1 = fastFloorM(startX + 0.3f - SWEEP_CONTRACT);
                int sy0 = fastFloorM(startY + SWEEP_CONTRACT),        sy1 = fastFloorM(startY + pHeight - SWEEP_CONTRACT);
                int sz0 = fastFloorM(startZ - 0.3f + SWEEP_CONTRACT), sz1 = fastFloorM(startZ + 0.3f - SWEEP_CONTRACT);
                if (fx0 != sx0 || fx1 != sx1 || fy0 != sy0 || fy1 != sy1 || fz0 != sz0 || fz1 != sz1) {
                    scanStuckAtM(startX, startY, startZ, pHeight, uni, sectionHandles, slabTable, archetypes, nextStuck, s.hazardBits);
                }
                scanStuckAtM(s.x, s.y, s.z, pHeight, uni, sectionHandles, slabTable, archetypes, nextStuck, s.hazardBits);
            } else {
                for (int st = 0; st <= steps; ++st) {
                    float t = float(st) / float(steps);
                    scanStuckAtM(startX + sdx * t, startY + sdy * t, startZ + sdz * t, pHeight,
                                 uni, sectionHandles, slabTable, archetypes, nextStuck, s.hazardBits);
                }
            }
        }
        VoxelPhysicsProps postFeet = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                    uni, sectionHandles, slabTable, archetypes);
        if ((postFeet.flags & VF_POWDER_SNOW) != 0u) nextStuck |= PEF_STUCK_POWDER;
        s.effectFlags = uchar((s.effectFlags & ~(PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER)) | nextStuck);
        if (nextStuck != 0u) s.fallDistance = 0.0f;
    }

    SimBox fBox = makePlayerBoxM(s.x, s.y, s.z, pHeight);
    int bx0 = fastFloorM(fBox.minX + 0.001f), bx1 = fastFloorM(fBox.maxX - 0.001f);
    int by0 = fastFloorM(fBox.minY + 0.001f), by1 = fastFloorM(fBox.maxY - 0.001f);
    int bz0 = fastFloorM(fBox.minZ + 0.001f), bz1 = fastFloorM(fBox.maxZ - 0.001f);
    bool appliedBubble = false;
    for (int iy = by0; iy <= by1; ++iy) {
        for (int iz = bz0; iz <= bz1; ++iz) {
            for (int ix = bx0; ix <= bx1; ++ix) {
                VoxelPhysicsProps bp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                s.hazardBits |= hazardBitsOfVoxelM(bp.flags);
                if ((bp.flags & (VF_HAZARD_LETHAL | VF_LAVA)) != 0u) {
                    s.flags |= PSF_HIT_LETHAL_HAZARD;
                    if ((bp.flags & VF_LAVA) != 0u) s.flags |= PSF_TOUCHED_LAVA;
                    s.hurtTicks = 10;
                }
                if ((bp.flags & VF_HONEY) != 0u && !onG &&
                    s.y <= float(iy) + 0.9375f - 1e-6f && s.vy < -0.08f) {
                    float hdx = fabs((float(ix) + 0.5f) - s.x);
                    float hdz = fabs((float(iz) + 0.5f) - s.z);
                    if (hdx + 1e-5f > 0.7375f || hdz + 1e-5f > 0.7375f) {
                        if (s.vy < -0.13f) {
                            float scl = -0.05f / s.vy;
                            s.vx *= scl;
                            s.vz *= scl;
                        }
                        s.vy = -0.05f;
                        s.fallDistance = 0.0f;
                    }
                }
                if (!appliedBubble && (bp.flags & (VF_BUBBLE_UP | VF_BUBBLE_DOWN)) != 0u) {
                    appliedBubble = true;
                    bool dragDown = (bp.flags & VF_BUBBLE_DOWN) != 0u;
                    VoxelPhysicsProps aboveB = getPropsWorldM(ix, iy + 1, iz, uni, sectionHandles, slabTable, archetypes);
                    bool airAbove = (aboveB.shapeType == 0u) &&
                                    ((aboveB.flags & (VF_WATER | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u);
                    if (airAbove) {
                        s.vy = dragDown ? max(-0.9f, s.vy - 0.03f) : min(1.8f, s.vy + 0.1f);
                    } else {
                        s.vy = dragDown ? max(-0.3f, s.vy - 0.03f) : min(0.7f, s.vy + 0.06f);
                        s.fallDistance = 0.0f;
                    }
                }
            }
        }
    }

    // GrimAC BlockProperties.getBlockSpeedFactor parity (inBlock water/bubble => 1.0, else y - 0.500001 + Soul Speed lerp on VF_SOUL_SAND)
    float velMul = 1.0f;
    VoxelPhysicsProps inBlock = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                               uni, sectionHandles, slabTable, archetypes);
    if ((inBlock.flags & (VF_WATER | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u) {
        float inFactor = blockSpeedFactorOfM(inBlock);
        uint speedBlockFlags = inBlock.flags;
        if (fabs(inFactor - 1.0f) > 1e-4f) {
            velMul = inFactor;
        } else {
            VoxelPhysicsProps underMove = findSupportingBlockM(s.x, s.y, s.z, boots, 0.500001f, uni, sectionHandles, slabTable, archetypes);
            velMul = blockSpeedFactorOfM(underMove);
            speedBlockFlags = underMove.flags;
        }
        if (s.soulSpeedLevel > 0u && velMul < 1.0f && (speedBlockFlags & VF_SOUL_SAND) != 0u) {
            float eff = min(1.0f, float(s.soulSpeedLevel) * 0.35f);
            velMul = velMul + eff * (1.0f - velMul);
        }
    }
    s.vx *= velMul; s.vz *= velMul;
}

inline bool isClimbPlayerM(
    thread const PlayerSimState& s,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes
) {
    VoxelPhysicsProps fp = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                          uni, sectionHandles, slabTable, archetypes);
    return (fp.flags & VF_CLIMBABLE) != 0u;
}

inline void stepElytraM(
    thread ElytraSimState& s, ControlInput u, float minSafeY,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    uchar carriedStuckFlags = 0u
);

inline void stepPlayerMCore(
    thread PlayerSimState& s, ControlInput u,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    s.flags &= ~PSF_CLIP_LEDGED;
    if (s.hurtTicks > 0) --s.hurtTicks;
    if (s.jumpCooldown > 0) --s.jumpCooldown;

    if ((s.flags & PSF_ON_GROUND) != 0u) {
        s.flags &= ~PSF_GLIDING;
    }
    if ((s.flags & PSF_GLIDING) != 0u) {
        VoxelPhysicsProps glideClimb = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                      uni, sectionHandles, slabTable, archetypes);
        if ((glideClimb.flags & VF_CLIMBABLE) != 0u) {
            s.flags &= ~PSF_GLIDING;
        }
    }
    if ((s.flags & PSF_GLIDING) != 0u) {
        float prevX = s.x, prevY = s.y, prevZ = s.z;
        bool keySneakG = (u.flags & CI_SNEAK) != 0u;
        bool bootsG = s.hasLeatherBoots != 0u;
        if (s.vy > -0.5f) {
            s.fallDistance = 1.0f;
        }
        uchar carriedStuck = s.effectFlags & (PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER);
        ElytraSimState es = {s.x, s.y, s.z, s.vx, s.vy, s.vz, s.yaw, s.pitch, s.boostTicks, 0u, 0u, 0u, {0}};
        stepElytraM(es, u, float(uni.minY - 64), uni, sectionHandles, slabTable, archetypes, sc, carriedStuck);
        s.boostTicks = es.boostTicks;
        s.x = es.x; s.y = es.y; s.z = es.z;
        s.vx = es.vx; s.vy = es.vy; s.vz = es.vz;
        s.yaw = es.yaw; s.pitch = es.pitch;
        s.flags &= ~(PSF_TOUCHING_WATER | PSF_SUBMERGED_WATER | PSF_SWIMMING | PSF_TOUCHED_LAVA |
                     PSF_HORIZ_COLLISION | PSF_VERT_COLLISION | PSF_CLIMBING);

        bool touchedWater = false;
        bool touchedLava = false;
        bool hitLethal = false;
        uchar nextStuckG = 0u;
        float gdx = s.x - prevX, gdy = s.y - prevY, gdz = s.z - prevZ;
        float gDist = sqrt(gdx * gdx + gdy * gdy + gdz * gdz);
        int gSubSteps = clamp(int(ceil(gDist / 0.75f)), 1, 4);
        for (int step = 1; step <= gSubSteps; ++step) {
            float t = float(step) / float(gSubSteps);
            float cx = prevX + gdx * t;
            float cy = prevY + gdy * t;
            float cz = prevZ + gdz * t;
            int gbx0 = fastFloorM(cx - 0.3f + 1e-5f), gbx1 = fastFloorM(cx + 0.3f - 1e-5f);
            int gby0 = fastFloorM(cy + 1e-5f),        gby1 = fastFloorM(cy + 0.6f - 1e-5f);
            int gbz0 = fastFloorM(cz - 0.3f + 1e-5f), gbz1 = fastFloorM(cz + 0.3f - 1e-5f);
            for (int iy = gby0; iy <= gby1; ++iy) {
                for (int iz = gbz0; iz <= gbz1; ++iz) {
                    for (int ix = gbx0; ix <= gbx1; ++ix) {
                        VoxelPhysicsProps bp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                        s.hazardBits |= hazardBitsOfVoxelM(bp.flags);
                        if ((bp.flags & VF_WATER) != 0u) touchedWater = true;
                        if ((bp.flags & VF_LAVA) != 0u) { touchedLava = true; hitLethal = true; }
                        if ((bp.flags & VF_HAZARD_LETHAL) != 0u) hitLethal = true;
                        if ((bp.flags & VF_COBWEB) != 0u) nextStuckG |= PEF_STUCK_WEB;
                        if ((bp.flags & VF_BERRY_BUSH) != 0u) nextStuckG |= PEF_STUCK_BERRY;
                    }
                }
            }
        }
        VoxelPhysicsProps postGlideFeet = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                         uni, sectionHandles, slabTable, archetypes);
        if ((postGlideFeet.flags & VF_POWDER_SNOW) != 0u) nextStuckG |= PEF_STUCK_POWDER;
        s.effectFlags = uchar((s.effectFlags & ~(PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER)) | nextStuckG);
        if (carriedStuck != 0u || nextStuckG != 0u || (s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
            s.fallDistance = 0.0f;
        }

        if (touchedWater) {
            s.flags |= PSF_TOUCHING_WATER;
            s.flags &= ~PSF_GLIDING;
            s.fallDistance = 0.0f;
            float eyeY = s.y + 0.4f - 0.11111111f;
            int ex = fastFloorM(s.x), ey = fastFloorM(eyeY), ez = fastFloorM(s.z);
            VoxelPhysicsProps eyeP = getPropsWorldM(ex, ey, ez, uni, sectionHandles, slabTable, archetypes);
            if ((eyeP.flags & VF_WATER) != 0u &&
                float(ey) + fluidSurfaceHeightM(ex, ey, ez, eyeP, VF_WATER, uni, sectionHandles, slabTable, archetypes) >= eyeY) {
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
            SimBox floorProbe = {s.x - 0.3f, s.y - 0.05f, s.z - 0.3f, s.x + 0.3f, s.y, s.z + 0.3f};
            bool floorSupported = !isSpaceEmptyM(floorProbe, bootsG, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId);
            if (es.vy == 0.0f && es.y <= prevY + 1e-4f && floorSupported && !touchedWater && !touchedLava) {
                landedGlide = true;
                s.flags |= (PSF_ON_GROUND | PSF_VERT_COLLISION);
                s.flags &= ~PSF_GLIDING;
                if (s.fallDistance > 0.0f) {
                    VoxelPhysicsProps landedG = findSupportingBlockM(s.x, s.y, s.z, bootsG, 0.2f, uni, sectionHandles, slabTable, archetypes);
                    float dmgMul = 1.0f;
                    if ((landedG.flags & VF_SLIME) != 0u && !keySneakG) dmgMul = 0.0f;
                    else if ((landedG.flags & VF_HONEY) != 0u) dmgMul = 0.2f;
                    else if ((landedG.flags & VF_BED) != 0u) dmgMul = 0.5f;
                    float jb = s.jumpBoostAmp >= 0 ? float(int(s.jumpBoostAmp) + 1) : 0.0f;
                    int dmg = int(floor((s.fallDistance + 1e-4f - 3.0f - jb) * dmgMul));
                    if (dmg > 0) s.flags |= PSF_FALL_DAMAGED;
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

    s.yaw = wrapDegM(s.yaw + u.yawDelta);
    s.pitch = clamp(s.pitch + u.pitchDelta, -90.0f, 90.0f);

    bool keyJump   = (u.flags & CI_JUMP) != 0u;
    bool keySneak  = (u.flags & CI_SNEAK) != 0u;
    bool keySprint = (u.flags & CI_SPRINT) != 0u;
    bool ledgeClamp = (u.flags & CI_IGNORE_LEDGE_CLIP) == 0u &&
                      (keySneak || (u.flags & CI_FORCE_SAFE_WALK) != 0u);
    bool boots     = s.hasLeatherBoots != 0u;

    uchar curPose = s.pose;
    SimBox curBox = makePlayerBoxM(s.x, s.y, s.z, poseHeightM(curPose));

    float lavaPush = (uni.hasScene != 0u && uni.ultrawarm != 0u) ? 0.007f : 0.002333333f;
    float waterDepth = updateFluidM(s, curBox, VF_WATER, 0.014f, uni, sectionHandles, slabTable, archetypes, sc);
    float lavaDepth  = updateFluidM(s, curBox, VF_LAVA, lavaPush, uni, sectionHandles, slabTable, archetypes, sc);
    bool touchingWater = waterDepth > 0.0f;
    bool inLava = lavaDepth > 0.0f;

    s.flags &= ~(PSF_TOUCHING_WATER | PSF_SUBMERGED_WATER | PSF_TOUCHED_LAVA | PSF_CLIMBING);
    if (touchingWater) { s.flags |= PSF_TOUCHING_WATER; s.fallDistance = 0.0f; }
    if (inLava) { s.hazardBits |= HZ_LAVA; s.flags |= (PSF_TOUCHED_LAVA | PSF_HIT_LETHAL_HAZARD); s.fallDistance *= 0.5f; }

    float eyeY = s.y + poseEyeM(curPose) - 0.11111111f;
    int eyeBX = fastFloorM(s.x), eyeBY = fastFloorM(eyeY), eyeBZ = fastFloorM(s.z);
    VoxelPhysicsProps eyeP = getPropsWorldM(eyeBX, eyeBY, eyeBZ, uni, sectionHandles, slabTable, archetypes);
    if ((eyeP.flags & VF_WATER) != 0u) {
        if (float(eyeBY) + fluidSurfaceHeightM(eyeBX, eyeBY, eyeBZ, eyeP, VF_WATER,
                                               uni, sectionHandles, slabTable, archetypes) >= eyeY) {
            s.flags |= PSF_SUBMERGED_WATER;
        }
    }
    bool submergedWater = (s.flags & PSF_SUBMERGED_WATER) != 0u;

    bool usingItem = (s.effectFlags & PEF_USING_ITEM) != 0u;
    float inSideways = float(-int(u.strafe));
    float inForward  = float(int(u.forward));
    float rawLen = sqrt(inSideways * inSideways + inForward * inForward);
    if (rawLen > 0.0f) {
        inSideways /= rawLen; inForward /= rawLen;
        inSideways *= 0.98f;  inForward *= 0.98f;
        if (usingItem) {
            inSideways *= 0.2f;
            inForward  *= 0.2f;
        }
        if (keySneak) {
            float sneakMul = min(1.0f, 0.3f + 0.15f * float(s.swiftSneakLevel));
            inSideways *= sneakMul;
            inForward  *= sneakMul;
        }
        squareMovementInputM(inSideways, inForward);
    }
    if (keySneak) s.flags |= PSF_SNEAKING;
    else s.flags &= ~PSF_SNEAKING;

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
    if (sprinting) s.flags |= PSF_SPRINTING; else s.flags &= ~PSF_SPRINTING;

    bool swimming = (s.flags & PSF_SWIMMING) != 0u;
    swimming = swimming ? (sprinting && touchingWater) : (sprinting && submergedWater);
    if (swimming) s.flags |= PSF_SWIMMING; else s.flags &= ~PSF_SWIMMING;

    if (touchingWater && keySneak) s.vy -= 0.04f;

    float movementSpeed = 0.1f;
    if (sprinting) movementSpeed *= 1.3f;
    if (s.speedAmp >= 0) movementSpeed *= (1.0f + 0.2f * float(int(s.speedAmp) + 1));
    if (s.slownessLevel > 0u) movementSpeed *= max(0.0f, 1.0f - 0.15f * float(s.slownessLevel));

    if (s.vx * s.vx + s.vz * s.vz < 9.0e-6f) { s.vx = 0.0f; s.vz = 0.0f; }
    if (fabs(s.vy) < 0.003f) s.vy = 0.0f;

    if (keyJump) {
        float swimThresh = poseEyeM(curPose) < 0.4f ? 0.0f : 0.4f;
        if (touchingWater && waterDepth > 0.0f && ((s.flags & PSF_ON_GROUND) == 0u || waterDepth > swimThresh)) {
            s.vy += 0.04f;
        } else if (inLava && lavaDepth > 0.0f && ((s.flags & PSF_ON_GROUND) == 0u || lavaDepth > swimThresh)) {
            s.vy += 0.04f;
        } else if ((s.flags & PSF_ON_GROUND) != 0u && s.jumpCooldown == 0) {
            float jumpVel = 0.42f;
            VoxelPhysicsProps inJ = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                   uni, sectionHandles, slabTable, archetypes);
            VoxelPhysicsProps belowJ = findSupportingBlockM(s.x, s.y, s.z, boots, 0.500001f, uni, sectionHandles, slabTable, archetypes);
            if ((inJ.flags & VF_HONEY) != 0u || (belowJ.flags & VF_HONEY) != 0u) jumpVel *= 0.5f;
            if (s.jumpBoostAmp >= 0) jumpVel += 0.1f * float(int(s.jumpBoostAmp) + 1);
            if (jumpVel > 1e-5f) {
                s.vy = max(jumpVel, s.vy);
                if (sprinting) {
                    float g = s.yaw * DEG_TO_RAD_F;
                    s.vx += -vanillaSinM(g) * 0.2f;
                    s.vz +=  vanillaCosM(g) * 0.2f;
                }
                s.jumpCooldown = 10;
            }
        }
    } else {
        s.jumpCooldown = 0;
    }

    if (swimming) {
        float g = -vanillaSinM(s.pitch * DEG_TO_RAD_F);
        float h = g < -0.2f ? 0.085f : 0.06f;
        VoxelPhysicsProps ab = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y + 0.9f), fastFloorM(s.z),
                                              uni, sectionHandles, slabTable, archetypes);
        if (g <= 0.0f || keyJump || (ab.flags & VF_WATER) != 0u) {
            s.vy += (g - s.vy) * h;
        }
    }

    if ((s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
        s.fallDistance = 0.0f;
    }
    bool falling = s.vy <= 0.0f;
    const float FALL_SPEED = 0.08f;

    if (touchingWater) {
        float startY = s.y;
        float swimDrag = sprinting ? 0.9f : 0.8f;
        float accel = 0.02f;
        float ds = float(min(uint(s.depthStrider), 3u));
        if ((s.flags & PSF_ON_GROUND) == 0u) ds *= 0.5f;
        if (ds > 0.0f) {
            swimDrag += (0.54600006f - swimDrag) * (ds / 3.0f);
            accel += (movementSpeed - accel) * (ds / 3.0f);
        }
        if ((s.effectFlags & PEF_DOLPHINS_GRACE) != 0u) {
            swimDrag = 0.96f;
        }
        updateVelPlayerM(s, inSideways, inForward, accel);
        float preMoveVx = s.vx;
        float preMoveVz = s.vz;
        doMovePlayerM(s, s.vx, s.vy, s.vz, keySneak, ledgeClamp, boots, uni, sectionHandles, slabTable, archetypes, sc);
        if ((((s.flags & PSF_HORIZ_COLLISION) != 0u) || keyJump) && isClimbPlayerM(s, uni, sectionHandles, slabTable, archetypes)) {
            s.flags |= PSF_CLIMBING;
            s.vy = 0.2f;
        }
        s.vx *= swimDrag; s.vy *= 0.8f; s.vz *= swimDrag;
        if (!sprinting) {
            float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
            bool snap = falling && fabs(s.vy - 0.005f) >= 0.003f && fabs(s.vy - effFall / 16.0f) < 0.003f;
            s.vy = snap ? -0.003f : (s.vy - effFall / 16.0f);
        }
        SimBox pBox = makePlayerBoxM(s.x, s.y, s.z, poseHeightM(curPose));
        SimBox hopBox = boxOffset(pBox, preMoveVx, s.vy + 0.6f - s.y + startY, preMoveVz);
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u &&
            isSpaceEmptyM(hopBox, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) &&
            !containsAnyLiquidM(hopBox, uni, sectionHandles, slabTable, archetypes)) {
            s.vy = 0.3f;
        }
    } else if (inLava) {
        float startY = s.y;
        updateVelPlayerM(s, inSideways, inForward, 0.02f);
        float preMoveVx = s.vx;
        float preMoveVz = s.vz;
        doMovePlayerM(s, s.vx, s.vy, s.vz, keySneak, ledgeClamp, boots, uni, sectionHandles, slabTable, archetypes, sc);
        float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
        if (lavaDepth <= 0.4f) {
            s.vx *= 0.5f;
            s.vy *= 0.800000011920929f;
            s.vz *= 0.5f;
            if (!sprinting) {
                bool snap = falling && fabs(s.vy - 0.005f) >= 0.003f && fabs(s.vy - effFall / 16.0f) < 0.003f;
                s.vy = snap ? -0.003f : (s.vy - effFall / 16.0f);
            }
        } else {
            s.vx *= 0.5f; s.vy *= 0.5f; s.vz *= 0.5f;
        }
        s.vy -= effFall / 4.0f;
        SimBox pBox = makePlayerBoxM(s.x, s.y, s.z, poseHeightM(curPose));
        SimBox hopBox = boxOffset(pBox, preMoveVx, s.vy + 0.6f - s.y + startY, preMoveVz);
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u &&
            isSpaceEmptyM(hopBox, boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) &&
            !containsAnyLiquidM(hopBox, uni, sectionHandles, slabTable, archetypes)) {
            s.vy = 0.3f;
        }
    } else {
        float slip = 0.6f;
        bool wasG = (s.flags & PSF_ON_GROUND) != 0u;
        if (wasG) {
            VoxelPhysicsProps sp = findSupportingBlockM(s.x, s.y, s.z, boots, 0.5000001f, uni, sectionHandles, slabTable, archetypes);
            slip = sp.slipperiness > 0.0f ? sp.slipperiness : 0.6f;
        }
        float xzDrag = wasG ? (slip * 0.91f) : 0.91f;
        float accel = wasG ? (movementSpeed * (0.21600002f / (slip * slip * slip)))
                           : (sprinting ? 0.025999999f : 0.02f);
        updateVelPlayerM(s, inSideways, inForward, accel);
        VoxelPhysicsProps climbPre = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                    uni, sectionHandles, slabTable, archetypes);
        if ((climbPre.flags & VF_CLIMBABLE) != 0u) {
            s.flags |= PSF_CLIMBING;
            s.fallDistance = 0.0f;
            s.vx = clamp(s.vx, -0.15000001f, 0.15000001f);
            s.vy = max(s.vy, -0.15000001f);
            s.vz = clamp(s.vz, -0.15000001f, 0.15000001f);
            if (s.vy < 0.0f && keySneak && (climbPre.flags & VF_SCAFFOLDING) == 0u) s.vy = 0.0f;
        }
        doMovePlayerM(s, s.vx, s.vy, s.vz, keySneak, ledgeClamp, boots, uni, sectionHandles, slabTable, archetypes, sc);
        if ((s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
            s.flags &= ~PSF_FALL_DAMAGED;
            s.fallDistance = 0.0f;
        }
        float ajuY = s.vy;
        VoxelPhysicsProps feetPost = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                    uni, sectionHandles, slabTable, archetypes);
        bool onClimbPost = (feetPost.flags & VF_CLIMBABLE) != 0u;
        bool onPowderClimb = boots && ((feetPost.flags & VF_POWDER_SNOW) != 0u);
        if ((((s.flags & PSF_HORIZ_COLLISION) != 0u) || keyJump) && (onClimbPost || onPowderClimb)) {
            if (onClimbPost) s.flags |= PSF_CLIMBING;
            ajuY = 0.2f;
        }
        if ((s.flags & PSF_HAS_LEVITATION) != 0u) {
            float amp = float(int(s.levitationAmp) + 1);
            ajuY += (0.05f * amp - ajuY) * 0.2f;
        } else {
            float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
            ajuY -= effFall;
        }
        s.vx *= xzDrag;
        s.vy = ajuY * 0.98f;
        s.vz *= xzDrag;
    }

    uchar desired = swimming ? 2u : (keySneak ? 1u : 0u);
    if (!isSpaceEmptyM(makePlayerBoxM(s.x, s.y, s.z, poseHeightM(desired)), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId)) {
        if (isSpaceEmptyM(makePlayerBoxM(s.x, s.y, s.z, 1.5f), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId)) desired = 1u;
        else desired = 2u;
    }
    s.pose = desired;

    if (uni.hasScene != 0u && uni.scenePushEntityCount > 0u) {
        SimBox pushBox = makePlayerBoxM(s.x, s.y, s.z, poseHeightM(desired));
        for (uint i = 0; i < uni.scenePushEntityCount; ++i) {
            GpuScenePushEntity pe = sc.pushEntities[i];
            if (pe.entityId != 0 && pe.entityId == uni.ignoreEntityId) continue;
            SimBox pb = {pe.minX, pe.minY, pe.minZ, pe.maxX, pe.maxY, pe.maxZ};
            if (!boxIntersects(pushBox, pb)) continue;
            float cx = 0.5f * (pe.minX + pe.maxX);
            float cz = 0.5f * (pe.minZ + pe.maxZ);
            float dx = s.x - cx;
            float dz = s.z - cz;
            float maxDiff = max(fabs(dx), fabs(dz));
            if (maxDiff >= 0.01f) {
                maxDiff = sqrt(maxDiff);
                dx /= maxDiff;
                dz /= maxDiff;
                float scl = min(1.0f, 1.0f / maxDiff);
                s.vx += dx * scl * 0.05f;
                s.vz += dz * scl * 0.05f;
            }
        }
    }
}

inline void stepPlayerM(
    thread PlayerSimState& s, ControlInput u,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    bool wasClimbing = (s.flags & PSF_CLIMBING) != 0u;
    s.hazardBits = 0u;
    stepPlayerMCore(s, u, uni, sectionHandles, slabTable, archetypes, sc);
    if (!wasClimbing && (s.flags & PSF_CLIMBING) != 0u) s.hazardBits |= HZ_CLIMB_ENTER;
    s.eyeHeight = poseEyeM(s.pose);
    SimBox under = {s.x - 0.3f, s.y - 0.05f, s.z - 0.3f, s.x + 0.3f, s.y, s.z + 0.3f};
    if (!isSpaceEmptyM(under, s.hasLeatherBoots != 0u, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId)) {
        s.flags |= PSF_SUPPORTED;
    } else {
        s.flags &= ~PSF_SUPPORTED;
    }
}

struct BoatHullContactM {
    bool inWater;
    bool underwater;
    bool underFlowingWater;
    bool onGround;
    bool hitHazard;
    bool hasBubbleUp;
    bool hasBubbleDown;
    float waterLevel;
    float groundSlip;
    uchar surface;
    uchar status;
};

inline BoatHullContactM inspectBoatHullM(
    float x, float y, float z,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    BoatHullContactM c = {false, false, false, false, false, false, false, -1.0e9f, 0.60f, 3u, BOAT_STATUS_IN_AIR};
    int bx0 = fastFloorM(x - 0.6875f + 0.001f), bx1 = fastFloorM(x + 0.6875f - 0.001f);
    int bz0 = fastFloorM(z - 0.6875f + 0.001f), bz1 = fastFloorM(z + 0.6875f - 0.001f);
    int byBot = fastFloorM(y + 0.001f), byTop = fastFloorM(y + 0.5625f - 0.001f);
    int byFloorMin = fastFloorM(y - 0.001f) - 1;
    int byFloorMax = fastFloorM(y + 0.0001f);
    SimBox hullProbe = {x - 0.6875f - 0.001f, y - 0.001f, z - 0.6875f - 0.001f,
                        x + 0.6875f + 0.001f, y + 0.5625f + 0.001f, z + 0.6875f + 0.001f};
    SimBox groundProbe = {x - 0.6875f, y - 0.001f, z - 0.6875f, x + 0.6875f, y + 0.0001f, z + 0.6875f};
    float slipSum = 0.0f;
    int solidCount = 0;
    SimBox vb[2];

    for (int iz = bz0; iz <= bz1; ++iz) {
        for (int ix = bx0; ix <= bx1; ++ix) {
            for (int iy = byBot; iy <= byTop + 1; ++iy) {
                VoxelPhysicsProps p = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                if (iy <= byTop && (p.flags & (VF_LAVA | VF_HAZARD_LETHAL)) != 0u) {
                    if ((p.flags & VF_LAVA) != 0u) {
                        float lavaSurf = float(iy) + fluidSurfaceHeightM(ix, iy, iz, p, VF_LAVA, uni, sectionHandles, slabTable, archetypes);
                        if (lavaSurf > y) c.hitHazard = true;
                    } else {
                        int hn = getVoxelBoxesM(p, ix, iy, iz, false, y, vb);
                        if (hn == 0) {
                            c.hitHazard = true;
                        } else {
                            for (int i = 0; i < hn; ++i) {
                                if (boxIntersects(hullProbe, vb[i])) { c.hitHazard = true; break; }
                            }
                        }
                    }
                }
                if (iy <= byTop && (p.flags & (VF_BUBBLE_UP | VF_BUBBLE_DOWN)) != 0u) {
                    VoxelPhysicsProps aboveB = getPropsWorldM(ix, iy + 1, iz, uni, sectionHandles, slabTable, archetypes);
                    bool airAbove = (aboveB.shapeType == 0u) &&
                                    ((aboveB.flags & (VF_WATER | VF_BUBBLE_UP | VF_BUBBLE_DOWN)) == 0u);
                    if (!airAbove) {
                        if ((p.flags & VF_BUBBLE_UP) != 0u)   c.hasBubbleUp = true;
                        if ((p.flags & VF_BUBBLE_DOWN) != 0u) c.hasBubbleDown = true;
                    }
                }
                if ((p.flags & VF_WATER) != 0u) {
                    float surfY = float(iy) + fluidSurfaceHeightM(ix, iy, iz, p, VF_WATER, uni, sectionHandles, slabTable, archetypes);
                    if (surfY > y + 0.5625f + 0.001f) {
                        char rawFX = p.flowX;
                        char rawFZ = p.flowZ;
                        if (uni.hasScene != 0u) {
                            for (uint fi = 0; fi < uni.sceneFluidCellCount; ++fi) {
                                GpuSceneFluidFlowCell fc = sc.fluidCells[fi];
                                if (fc.x == ix && fc.y == iy && fc.z == iz) {
                                    rawFX = fc.flowX;
                                    rawFZ = fc.flowZ;
                                    break;
                                }
                            }
                        }
                        bool isFlowing = (p.fluidLevel > 0u && p.fluidLevel < 8u) || rawFX != 0 || rawFZ != 0;
                        if (isFlowing) c.underFlowingWater = true;
                        else c.underwater = true;
                    }
                    if (surfY > y) {
                        c.inWater = true;
                        if (surfY > c.waterLevel) c.waterLevel = surfY;
                    }
                }
            }
            // 0.001f land friction probe ignoring VF_LILY_PAD (also checks FENCE_WALL_1_5 == 5u via byFloorMin)
            for (int fy = byFloorMin; fy <= byFloorMax; ++fy) {
                VoxelPhysicsProps fp = getPropsWorldM(ix, fy, iz, uni, sectionHandles, slabTable, archetypes);
                if ((fp.flags & VF_LILY_PAD) != 0u) continue;
                int n = getVoxelBoxesM(fp, ix, fy, iz, false, y, vb);
                bool touchesGround = false;
                for (int i = 0; i < n; ++i) {
                    if (boxIntersects(groundProbe, vb[i])) { touchesGround = true; break; }
                }
                if (touchesGround) {
                    slipSum += (fp.slipperiness > 0.0f ? fp.slipperiness : 0.60f);
                    ++solidCount;
                    if ((fp.flags & (VF_LAVA | VF_HAZARD_LETHAL)) != 0u) c.hitHazard = true;
                } else if ((fp.flags & VF_LAVA) != 0u) {
                    float lavaSurf = float(fy) + fluidSurfaceHeightM(ix, fy, iz, fp, VF_LAVA, uni, sectionHandles, slabTable, archetypes);
                    if (lavaSurf > y - 0.001f) c.hitHazard = true;
                }
            }
        }
    }
    if (solidCount > 0) {
        c.onGround = true;
        c.groundSlip = slipSum / float(solidCount);
    }
    if (c.underFlowingWater) {
        c.status = BOAT_STATUS_UNDER_FLOWING_WATER;
        c.surface = 0u;
    } else if (c.underwater) {
        c.status = BOAT_STATUS_UNDER_WATER;
        c.surface = 0u;
    } else if (c.inWater) {
        c.status = BOAT_STATUS_IN_WATER;
        c.surface = 0u;
    } else if (c.onGround) {
        c.status = BOAT_STATUS_ON_LAND;
        if (c.groundSlip >= 0.985f) c.surface = 2u;
        else if (c.groundSlip >= 0.95f) c.surface = 1u;
        else c.surface = 3u;
    } else {
        c.status = BOAT_STATUS_IN_AIR;
        c.surface = 3u;
    }
    return c;
}

inline float getBoatWaterLevelAboveM(
    float x, float y, float z, float vy, float fallback,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes
) {
    int bx0 = fastFloorM(x - 0.6875f + 0.001f), bx1 = fastFloorM(x + 0.6875f - 0.001f);
    int bz0 = fastFloorM(z - 0.6875f + 0.001f), bz1 = fastFloorM(z + 0.6875f - 0.001f);
    int k0 = fastFloorM(y + 0.5625f);
    int k1 = max(k0 + 1, fastFloorM(y + 0.5625f + max(0.0f, -vy)) + 1);
    for (int ky = k0; ky <= k1; ++ky) {
        float maxLvl = 0.0f;
        for (int iz = bz0; iz <= bz1; ++iz) {
            for (int ix = bx0; ix <= bx1; ++ix) {
                VoxelPhysicsProps wp = getPropsWorldM(ix, ky, iz, uni, sectionHandles, slabTable, archetypes);
                if ((wp.flags & VF_WATER) != 0u) {
                    float lvl = fluidSurfaceHeightM(ix, ky, iz, wp, VF_WATER, uni, sectionHandles, slabTable, archetypes);
                    if (lvl > maxLvl) maxLvl = lvl;
                }
            }
        }
        if (maxLvl < 1.0f) return max(float(ky) + maxLvl, fallback);
    }
    return max(float(k1 + 1), fallback);
}

inline void stepBoatM(
    thread BoatSimState& s, ControlInput u,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    BoatHullContactM pre = inspectBoatHullM(s.x, s.y, s.z, uni, sectionHandles, slabTable, archetypes, sc);
    uchar curStatus = pre.status;
    uchar prevStatus = (s.boatStatus != BOAT_STATUS_AUTO) ? s.boatStatus : curStatus;

    float momentum = 0.90f;
    float dampedVy = s.vy - 0.04f;
    bool snappedToWater = false;

    if (prevStatus == BOAT_STATUS_IN_AIR &&
        curStatus != BOAT_STATUS_IN_AIR &&
        curStatus != BOAT_STATUS_ON_LAND) {
        float waterAbove = getBoatWaterLevelAboveM(s.x, s.y, s.z, s.vy, pre.waterLevel, uni, sectionHandles, slabTable, archetypes);
        s.y = waterAbove - 0.5625f + 0.101f;
        dampedVy = 0.0f;
        curStatus = BOAT_STATUS_IN_WATER;
        momentum = 1.0f;
        snappedToWater = true;
    } else if (curStatus == BOAT_STATUS_UNDER_FLOWING_WATER) {
        momentum = 0.90f;
        dampedVy = s.vy - 7.0e-4f;
    } else if (curStatus == BOAT_STATUS_UNDER_WATER) {
        momentum = 0.45f;
        dampedVy = (dampedVy + 0.01f * 0.06153846016296973f) * 0.75f;
    } else if (curStatus == BOAT_STATUS_IN_WATER) {
        momentum = 0.90f;
        float buoyancy = (pre.waterLevel - s.y) / 0.5625f;
        if (buoyancy > 0.0f) {
            dampedVy = (dampedVy + buoyancy * 0.06153846016296973f) * 0.75f;
        }
    } else if (curStatus == BOAT_STATUS_ON_LAND) {
        momentum = pre.groundSlip;
    } else {
        momentum = 0.90f;
    }

    bool up    = u.forward > 0;
    bool down  = u.forward < 0;
    bool left  = (u.flags & CI_PADDLE_L) != 0u || u.strafe < 0;
    bool right = (u.flags & CI_PADDLE_R) != 0u || u.strafe > 0;

    float rotMom = snappedToWater ? 0.05f : momentum;
    float nextDrot = s.deltaRot * rotMom;
    if (left)  nextDrot -= 1.0f;
    if (right) nextDrot += 1.0f;
    float nextYaw = wrapDegM(s.yaw + nextDrot);

    float accel = 0.0f;
    if (left != right && !up && !down) accel += 0.005f;
    if (up)   accel += 0.04f;
    if (down) accel += -0.005f;

    float rad = nextYaw * DEG_TO_RAD_F;
    float dampedVx = s.vx * momentum + (-sin(rad)) * accel;
    float dampedVz = s.vz * momentum + cos(rad) * accel;

    SimBox hull = {s.x - 0.6875f, s.y, s.z - 0.6875f, s.x + 0.6875f, s.y + 0.5625f, s.z + 0.6875f};
    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    sweepAABBM(hull, dampedVx, dampedVy, dampedVz, false, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId, ajuX, ajuY, ajuZ);

    bool xBlk = fabs(dampedVx - ajuX) > 1e-5f;
    bool zBlk = fabs(dampedVz - ajuZ) > 1e-5f;
    if (xBlk) dampedVx = 0.0f;
    if (zBlk) dampedVz = 0.0f;
    if (fabs(dampedVy - ajuY) > 1e-5f) dampedVy = 0.0f;

    s.x += ajuX; s.y += ajuY; s.z += ajuZ;
    s.vx = dampedVx; s.vy = dampedVy; s.vz = dampedVz;
    s.yaw = nextYaw; s.deltaRot = nextDrot;
    s.collided = (xBlk || zBlk) ? 1u : 0u;

    BoatHullContactM post = inspectBoatHullM(s.x, s.y, s.z, uni, sectionHandles, slabTable, archetypes, sc);
    if (post.hasBubbleDown) {
        s.vy = max(-0.3f, s.vy - 0.03f);
    } else if (post.hasBubbleUp) {
        s.vy = min(0.7f, s.vy + 0.06f);
    }
    if (pre.hitHazard || post.hitHazard) s.hitHazard = 1u;
    s.surface = post.surface;
    s.oldBoatStatus = prevStatus;
    s.boatStatus = curStatus;
}

inline void stepElytraM(
    thread ElytraSimState& s, ControlInput u, float minSafeY,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc,
    uchar carriedStuckFlags
) {
    float y0 = s.yaw * DEG_TO_RAD_F, p0 = s.pitch * DEG_TO_RAD_F;
    float cp0 = cos(p0);
    float prevLx = -sin(y0) * cp0, prevLy = -sin(p0), prevLz = cos(y0) * cp0;

    if ((u.flags & CI_BOOST) != 0u && s.boostTicks == 0u) {
        s.boostTicks = 20u;
        if (s.rocketsUsed < 255u) ++s.rocketsUsed;
    }

    float mx = s.vx, my = s.vy, mz = s.vz;
    if (s.boostTicks > 0u) {
        mx += prevLx * 0.1f + (prevLx * 1.5f - mx) * 0.5f;
        my += prevLy * 0.1f + (prevLy * 1.5f - my) * 0.5f;
        mz += prevLz * 0.1f + (prevLz * 1.5f - mz) * 0.5f;
        --s.boostTicks;
    }

    s.yaw = wrapDegM(s.yaw + u.yawDelta);
    s.pitch = clamp(s.pitch + u.pitchDelta, -90.0f, 90.0f);

    float y1 = s.yaw * DEG_TO_RAD_F, p1 = s.pitch * DEG_TO_RAD_F;
    float cp1 = cos(p1);
    float lx = -sin(y1) * cp1, lz = cos(y1) * cp1;

    float hLook = sqrt(lx * lx + lz * lz);
    float flat = sqrt(mx * mx + mz * mz);

    // MC 1.21.2+ (GrimAC PredictionEngineElytra.java:32-36): obsolete lookLen / 0.4f clamp removed
    float lift = cp1 * cp1;
    my += -0.08f + lift * 0.06f;

    if (my < 0.0f && hLook > 0.0f) {
        float speedUp = my * -0.1f * lift;
        my += speedUp;
        mx += lx * speedUp / hLook;
        mz += lz * speedUp / hLook;
    }
    if (p1 < 0.0f && hLook > 0.0f) {
        float climb = flat * (-sin(p1)) * 0.04f;
        my += climb * 3.2f;
        mx -= lx * climb / hLook;
        mz -= lz * climb / hLook;
    }
    if (hLook > 0.0f) {
        mx += (lx / hLook * flat - mx) * 0.1f;
        mz += (lz / hLook * flat - mz) * 0.1f;
    }

    mx *= 0.99f; my *= 0.98f; mz *= 0.99f;

    float prevX = s.x, prevY = s.y, prevZ = s.z;
    SimBox box = {s.x - 0.3f, s.y, s.z - 0.3f, s.x + 0.3f, s.y + 0.6f, s.z + 0.3f};

    // Stuck-block slowdowns in glide (GrimAC PredictionEngineElytra.java:111-118)
    uchar stuckMask = carriedStuckFlags & (PEF_STUCK_WEB | PEF_STUCK_BERRY | PEF_STUCK_POWDER);
    if (stuckMask == 0u) {
        const float CONTRACT = 1e-5f;
        int sx0 = fastFloorM(box.minX + CONTRACT), sx1 = fastFloorM(box.maxX - CONTRACT);
        int sy0 = fastFloorM(box.minY + CONTRACT), sy1 = fastFloorM(box.maxY - CONTRACT);
        int sz0 = fastFloorM(box.minZ + CONTRACT), sz1 = fastFloorM(box.maxZ - CONTRACT);
        for (int iy = sy0; iy <= sy1; ++iy) {
            for (int iz = sz0; iz <= sz1; ++iz) {
                for (int ix = sx0; ix <= sx1; ++ix) {
                    VoxelPhysicsProps sp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                    if ((sp.flags & VF_COBWEB) != 0u)     stuckMask |= PEF_STUCK_WEB;
                    if ((sp.flags & VF_BERRY_BUSH) != 0u) stuckMask |= PEF_STUCK_BERRY;
                }
            }
        }
        VoxelPhysicsProps feetP = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                                 uni, sectionHandles, slabTable, archetypes);
        if ((feetP.flags & VF_POWDER_SNOW) != 0u) stuckMask |= PEF_STUCK_POWDER;
    }
    bool wasStuck = false;
    if (stuckMask != 0u) {
        wasStuck = true;
        float stuckXZ = 1.0f, stuckY = 1.0f;
        stuckMultipliersOfM(stuckMask, stuckXZ, stuckY);
        mx *= stuckXZ; my *= stuckY; mz *= stuckXZ;
    }

    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    sweepAABBM(box, mx, my, mz, false, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId, ajuX, ajuY, ajuZ);

    if (fabs(mx - ajuX) > 1e-5f || fabs(my - ajuY) > 1e-5f || fabs(mz - ajuZ) > 1e-5f) s.collided = 1u;
    s.x += ajuX; s.y += ajuY; s.z += ajuZ;
    if (wasStuck) {
        s.vx = 0.0f; s.vy = 0.0f; s.vz = 0.0f;
    } else {
        s.vx = fabs(mx - ajuX) > 1e-5f ? 0.0f : mx;
        s.vy = fabs(my - ajuY) > 1e-5f ? 0.0f : my;
        s.vz = fabs(mz - ajuZ) > 1e-5f ? 0.0f : mz;
    }

    if (s.y < minSafeY) s.belowMinY = 1u;
    const uint elytraHazardFlags = VF_WATER | VF_LAVA | VF_HAZARD_LETHAL;
    if (s.collided == 0u) {
        float stepDist = sqrt(ajuX * ajuX + ajuY * ajuY + ajuZ * ajuZ);
        int subSteps = clamp(int(ceil(stepDist / 0.75f)), 1, 4);
        for (int i = 1; i <= subSteps && s.collided == 0u; ++i) {
            float t = float(i) / float(subSteps);
            bool isIntermediate = (i < subSteps);
            float cx = prevX + ajuX * t;
            float cy = prevY + ajuY * t;
            float cz = prevZ + ajuZ * t;
            int x0 = fastFloorM(cx - 0.3f + 0.001f), x1 = fastFloorM(cx + 0.3f - 0.001f);
            int y0 = fastFloorM(cy + 0.001f),        y1 = fastFloorM(cy + 0.6f - 0.001f);
            int z0 = fastFloorM(cz - 0.3f + 0.001f), z1 = fastFloorM(cz + 0.3f - 0.001f);
            for (int iy = y0; iy <= y1 && s.collided == 0u; ++iy) {
                for (int iz = z0; iz <= z1 && s.collided == 0u; ++iz) {
                    for (int ix = x0; ix <= x1; ++ix) {
                        VoxelPhysicsProps vp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                        if ((vp.flags & elytraHazardFlags) != 0u || (isIntermediate && vp.shapeType == 1u)) {
                            s.collided = 1u;
                            break;
                        }
                    }
                }
            }
        }
    }
}

inline float scanCapsulesM(float px, float py, float pz, device const GpuDangerCapsule* caps, uint cnt) {
    float best = 1.0f;
    for (uint i = 0; i < cnt; ++i) {
        GpuDangerCapsule c = caps[i];
        if (c.cost <= best) continue;
        float rx = px - c.x, ry = py - c.y, rz = pz - c.z;
        float lSq = c.dx * c.dx + c.dy * c.dy + c.dz * c.dz;
        float dSq = 0.0f;
        if (lSq <= 1e-8f) dSq = rx * rx + ry * ry + rz * rz;
        else {
            float t = clamp((rx * c.dx + ry * c.dy + rz * c.dz) / lSq, 0.0f, 1.0f);
            float cx = rx - t * c.dx, cy = ry - t * c.dy, cz = rz - t * c.dz;
            dSq = cx * cx + cy * cy + cz * cz;
        }
        if (dSq <= c.radiusSq) best = c.cost;
    }
    return best;
}

inline float evalDangerBlockM(
    int x, int y, int z,
    constant GpuWorldUniforms& uni,
    device const GpuDangerZone* zones,
    device const GpuDangerCapsule* pCaps,
    device const GpuDangerCapsule* mCaps,
    device const GpuDangerKeepAway* keep
) {
    float factor = 1.0f;
    for (uint i = 0; i < uni.zoneCount; ++i) {
        GpuDangerZone zn = zones[i];
        bool inside = false;
        if (zn.isSphere != 0u) {
            float dx = float(x - zn.minX), dy = float(y - zn.minY), dz = float(z - zn.minZ);
            float r = float(zn.maxX);
            inside = (dx * dx + dy * dy + dz * dz <= r * r);
        } else {
            inside = (x >= zn.minX && x <= zn.maxX && y >= zn.minY && y <= zn.maxY && z >= zn.minZ && z <= zn.maxZ);
        }
        if (inside && zn.factor > factor) factor = zn.factor;
    }
    if (factor >= 1000000.0f) return 1000000.0f;

    float px = float(x) + 0.5f, py = float(y), pz = float(z) + 0.5f;
    if (uni.playerCapCount > 0) factor *= scanCapsulesM(px, py, pz, pCaps, uni.playerCapCount);
    if (uni.mobCapCount > 0)    factor *= scanCapsulesM(px, py, pz, mCaps, uni.mobCapCount);
    if (uni.keepAwayCount > 0) {
        float bestK = 1.0f;
        for (uint i = 0; i < uni.keepAwayCount; ++i) {
            GpuDangerKeepAway kp = keep[i];
            if (kp.cost <= bestK) continue;
            int dx = abs(x - kp.x), dy = abs(y - kp.y), dz = abs(z - kp.z);
            if (max(dx, max(dy, dz)) <= kp.radius) bestK = kp.cost;
        }
        factor *= bestK;
    }
    return min(factor, 1000.0f);
}

inline float evalArrowM(
    float bx, float by, float bz, int tick,
    constant GpuWorldUniforms& uni,
    device const GpuDangerProjectile* projs
) {
    if (uni.projectileCount == 0u || tick < 0) return 0.0f;
    float halfW = 0.65f;
    float minY = by - 0.15f, maxY = by + 2.05f;
    float penalty = 0.0f;
    for (uint i = 0; i < uni.projectileCount; ++i) {
        GpuDangerProjectile p = projs[i];
        float ax = p.x, ay = p.y, az = p.z;
        float vx = p.vx, vy = p.vy, vz = p.vz;
        float pax = ax, pay = ay, paz = az;
        for (int t = 0; t < tick; ++t) {
            pax = ax; pay = ay; paz = az;
            ax += vx; ay += vy; az += vz;
            vx *= 0.99f; vy = vy * 0.99f - p.gravity; vz *= 0.99f;
        }
        float sx = ax - pax, sy = ay - pay, sz = az - paz;
        float lSq = sx * sx + sy * sy + sz * sz;
        float u = (lSq > 1e-6f) ? clamp(((bx - pax) * sx + ((by + 0.9f) - pay) * sy + (bz - paz) * sz) / lSq, 0.0f, 1.0f) : 0.0f;
        float cx = pax + u * sx, cy = pay + u * sy, cz = paz + u * sz;
        if (cy < minY - 0.6f || cy > maxY + 0.6f) continue;
        float hDist = sqrt((bx - cx) * (bx - cx) + (bz - cz) * (bz - cz));
        if (hDist <= halfW && cy >= minY && cy <= maxY) penalty += 500.0f;
        else if (hDist < 1.25f) { float m = 1.25f - hDist; penalty += m * m * 40.0f; }
    }
    return penalty;
}

inline bool segmentHitsBoxM(
    float ax, float ay, float az, float dx, float dy, float dz,
    float minX, float minY, float minZ, float maxX, float maxY, float maxZ
) {
    float t0 = 0.0f, t1 = 1.0f;
    float o[3]  = {ax, ay, az};
    float d[3]  = {dx, dy, dz};
    float mn[3] = {minX, minY, minZ};
    float mx[3] = {maxX, maxY, maxZ};
    for (int i = 0; i < 3; ++i) {
        if (fabs(d[i]) < 1e-8f) {
            if (o[i] < mn[i] || o[i] > mx[i]) return false;
            continue;
        }
        float ta = (mn[i] - o[i]) / d[i];
        float tb = (mx[i] - o[i]) / d[i];
        if (ta > tb) { float tmp = ta; ta = tb; tb = tmp; }
        t0 = max(t0, ta);
        t1 = min(t1, tb);
        if (t0 > t1) return false;
    }
    return true;
}

inline void applyExplosiveKnockbackM(
    thread PlayerSimState& s,
    int tick,
    constant GpuWorldUniforms& uni,
    device const GpuSceneExplosive* explosives
) {
    if (uni.hasScene == 0u || uni.sceneExplosiveCount == 0u) return;
    float eyeH = poseEyeM(s.pose);
    for (uint i = 0; i < uni.sceneExplosiveCount; ++i) {
        GpuSceneExplosive ex = explosives[i];
        if (ex.fuseTicks != tick || !(ex.power > 0.0f)) continue;
        float doublePower = ex.power * 2.0f;
        float fdx = s.x - ex.x;
        float fdy = s.y - ex.y;
        float fdz = s.z - ex.z;
        float dist = sqrt(fdx * fdx + fdy * fdy + fdz * fdz);
        float distRatio = dist / doublePower;
        if (distRatio > 1.0f) continue;
        float rx = s.x - ex.x;
        float ry = (s.y + eyeH) - ex.y;
        float rz = s.z - ex.z;
        float rLen = sqrt(rx * rx + ry * ry + rz * rz);
        if (rLen > 1e-6f) {
            float impact = (1.0f - distRatio) / rLen;
            s.vx += rx * impact;
            s.vy += ry * impact;
            s.vz += rz * impact;
        }
    }
}

inline float evalSceneProjM(
    float bx, float by, float bz, int tick,
    constant GpuWorldUniforms& uni,
    device const GpuSceneProjectilePath* projs
) {
    if (uni.sceneProjectileCount == 0u || tick <= 0 || tick > 80) return 0.0f;
    float halfW = 0.3f;
    float minY = by, maxY = by + 1.8f;
    float bestClearance = 1.0e6f;
    for (uint i = 0; i < uni.sceneProjectileCount; ++i) {
        device const GpuSceneProjectilePath& p = projs[i];
        if (tick > p.stopTick) continue;
        int t0 = tick - 1;
        int t1 = tick;
        float ax = p.posXYZ[t0 * 3 + 0], ay = p.posXYZ[t0 * 3 + 1], az = p.posXYZ[t0 * 3 + 2];
        float ex = p.posXYZ[t1 * 3 + 0], ey = p.posXYZ[t1 * 3 + 1], ez = p.posXYZ[t1 * 3 + 2];
        float sx = ex - ax, sy = ey - ay, sz = ez - az;
        if (segmentHitsBoxM(ax, ay, az, sx, sy, sz,
                            bx - halfW - p.radius, minY - p.radius, bz - halfW - p.radius,
                            bx + halfW + p.radius, maxY + p.radius, bz + halfW + p.radius)) {
            return 500.0f;
        }
        float lSq = sx * sx + sy * sy + sz * sz;
        float midY = by + 0.9f;
        float u = (lSq > 1e-8f) ? clamp(((bx - ax) * sx + (midY - ay) * sy + (bz - az) * sz) / lSq, 0.0f, 1.0f) : 0.0f;
        float cx = ax + u * sx, cy = ay + u * sy, cz = az + u * sz;
        float dx = max(0.0f, fabs(bx - cx) - (halfW + p.radius));
        float dz = max(0.0f, fabs(bz - cz) - (halfW + p.radius));
        float dy = 0.0f;
        if (cy < minY - p.radius) dy = (minY - p.radius) - cy;
        else if (cy > maxY + p.radius) dy = cy - (maxY + p.radius);
        float dist = sqrt(dx * dx + dy * dy + dz * dz);
        if (dist < bestClearance) bestClearance = dist;
    }
    if (bestClearance >= 1.25f) return 0.0f;
    if (bestClearance <= 0.05f) return 500.0f;
    float m = 1.25f - bestClearance;
    return m * m * 45.0f;
}

inline float computeRibbonTrackSqM(
    constant GpuWorldUniforms& uni, float x, float y, float z, thread float& outArc
) {
    if (uni.refCount < 2u) {
        float dx = uni.goalX - x, dy = uni.goalY - y, dz = uni.goalZ - z;
        outArc = -sqrt(dx * dx + dy * dy + dz * dz);
        return 0.0f;
    }
    float bestSq = 1.0e12f, bestArc = 0.0f;
    uint n = min(uni.refCount, 64u);
    for (uint i = 0; i + 1u < n; ++i) {
        float ax = uni.refXYZ[i][0], ay = uni.refXYZ[i][1], az = uni.refXYZ[i][2];
        float bx = uni.refXYZ[i + 1][0], by = uni.refXYZ[i + 1][1], bz = uni.refXYZ[i + 1][2];
        float abx = bx - ax, aby = by - ay, abz = bz - az;
        float lSq = abx * abx + aby * aby + abz * abz;
        float t = (lSq > 1e-6f) ? clamp(((x - ax) * abx + (y - ay) * aby + (z - az) * abz) / lSq, 0.0f, 1.0f) : 0.0f;
        float px = ax + abx * t, py = ay + aby * t, pz = az + abz * t;
        float dSq = (x - px) * (x - px) + 0.5f * (y - py) * (y - py) + (z - pz) * (z - pz);
        if (dSq < bestSq) {
            bestSq = dSq;
            bestArc = uni.refXYZ[i][3] + t * (uni.refXYZ[i + 1][3] - uni.refXYZ[i][3]);
        }
    }
    outArc = bestArc;
    return bestSq;
}

kernel void tungstenEvaluateRollouts(
    constant GpuWorldUniforms& uni                      [[buffer(0)]],
    device const uint* sectionHandles                   [[buffer(1)]],
    constant SlabAddressTable& slabTable                [[buffer(2)]],
    device const VoxelPhysicsProps* archetypes          [[buffer(3)]],
    device const uchar* initialStatesRaw                [[buffer(4)]],
    device const ControlInput* controlSequences         [[buffer(5)]],
    device float* outCosts                              [[buffer(6)]],
    device uchar* outTerminalStatesRaw                  [[buffer(7)]],
    device float* outSampledPathsXYZ                    [[buffer(8)]],
    device const GpuDangerZone* zones                   [[buffer(9)]],
    device const GpuDangerCapsule* pCaps                [[buffer(10)]],
    device const GpuDangerCapsule* mCaps                [[buffer(11)]],
    device const GpuDangerKeepAway* keep                [[buffer(12)]],
    device const GpuDangerProjectile* projs             [[buffer(13)]],
    device const GpuSceneColliderBox* sceneColliders    [[buffer(14)]],
    device const GpuSceneFluidFlowCell* sceneFluidCells [[buffer(15)]],
    device const GpuScenePushEntity* scenePushEntities  [[buffer(16)]],
    device const GpuSceneProjectilePath* sceneProjs     [[buffer(17)]],
    device const GpuSceneExplosive* sceneExplosives     [[buffer(18)]],
    uint k                                              [[thread_position_in_grid]]
) {
    if (k >= uni.numRollouts) return;
    SceneCtxM sc = {sceneColliders, sceneFluidCells, scenePushEntities, sceneProjs, sceneExplosives};
    const uint H = uni.horizonTicks;
    device const ControlInput* uSeq = controlSequences + ulong(k) * ulong(H);
    bool writePath = (k < uni.maxExportedPaths);
    device float* pathOut = writePath ? (outSampledPathsXYZ + ulong(k) * ulong(H) * 3ul) : nullptr;

    float totalCost = 0.0f;
    bool lethal = false;

    if (uni.mode == 0u) {
        device const PlayerSimState* inArr = reinterpret_cast<device const PlayerSimState*>(initialStatesRaw);
        PlayerSimState s = (uni.singleInitialState != 0u) ? inArr[0] : inArr[k];
        float prevArc = 0.0f;
        computeRibbonTrackSqM(uni, s.x, s.y, s.z, prevArc);
        float prevYawDelta = 0.0f;

        for (uint t = 0; t < H; ++t) {
            ControlInput u = uSeq[t];
            applyExplosiveKnockbackM(s, int(t), uni, sceneExplosives);
            stepPlayerM(s, u, uni, sectionHandles, slabTable, archetypes, sc);
            if (writePath) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if ((s.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u ||
                s.y < uni.minSafeY || !isInWindowM(fastFloorM(s.x), fastFloorM(s.z), uni)) {
                lethal = true;
                break;
            }
            float dFac = evalDangerBlockM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z), uni, zones, pCaps, mCaps, keep);
            if (dFac >= 1000000.0f) { lethal = true; break; }
            float curArc = 0.0f;
            float trackSq = computeRibbonTrackSqM(uni, s.x, s.y, s.z, curArc);
            float dProg = curArc - prevArc;
            prevArc = curArc;
            float arrowC = (uni.hasScene != 0u && uni.sceneProjectileCount > 0u)
                ? evalSceneProjM(s.x, s.y, s.z, int(t + 1u), uni, sceneProjs)
                : evalArrowM(s.x, s.y, s.z, int(t + 1u), uni, projs);
            float jerkYaw = u.yawDelta - prevYawDelta;
            prevYawDelta = u.yawDelta;
            float ctrlC = u.yawDelta * u.yawDelta + u.pitchDelta * u.pitchDelta + 0.15f * jerkYaw * jerkYaw;
            float backwardC = uni.wBackward * (((u.forward < 0) ? 1.0f : 0.0f) + ((u.strafe != 0) ? 0.5f : 0.0f));
            totalCost += uni.wTrack * trackSq - uni.wProgress * dProg + uni.wDanger * (dFac - 1.0f) + uni.wArrow * arrowC + uni.wControl * ctrlC + backwardC;
        }

        if (!lethal && uni.settleTicks > 0u) {
            PlayerSimState coast = s;
            ControlInput zeroU = {0, 0, 0, 0, 0.0f, 0.0f};
            for (uint st = 0; st < uni.settleTicks; ++st) {
                applyExplosiveKnockbackM(coast, int(H + st), uni, sceneExplosives);
                stepPlayerM(coast, zeroU, uni, sectionHandles, slabTable, archetypes, sc);
                if ((coast.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u ||
                    coast.y < uni.minSafeY ||
                    !isInWindowM(fastFloorM(coast.x), fastFloorM(coast.z), uni)) {
                    lethal = true;
                    break;
                }
            }
            if (!lethal && (coast.flags & (PSF_ON_GROUND | PSF_TOUCHING_WATER | PSF_CLIMBING)) == 0u && coast.fallDistance > 3.2f) {
                lethal = true;
            }
        }

        if (!lethal) {
            float dx = s.x - uni.goalX, dy = s.y - uni.goalY, dz = s.z - uni.goalZ;
            totalCost += uni.wTerminal * (dx * dx + dy * dy + dz * dz);
        } else {
            totalCost = LETHAL_COST;
        }
        if (uni.writeTerminalStates != 0u) {
            reinterpret_cast<device PlayerSimState*>(outTerminalStatesRaw)[k] = s;
        }
    } else if (uni.mode == 1u) {
        device const BoatSimState* inArr = reinterpret_cast<device const BoatSimState*>(initialStatesRaw);
        BoatSimState s = (uni.singleInitialState != 0u) ? inArr[0] : inArr[k];
        float prevArc = 0.0f;
        computeRibbonTrackSqM(uni, s.x, s.y, s.z, prevArc);

        for (uint t = 0; t < H; ++t) {
            ControlInput u = uSeq[t];
            stepBoatM(s, u, uni, sectionHandles, slabTable, archetypes, sc);
            if (writePath) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if (s.hitHazard != 0u || s.y < uni.minSafeY || !isInWindowM(fastFloorM(s.x), fastFloorM(s.z), uni)) { lethal = true; break; }
            float dFac = evalDangerBlockM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z), uni, zones, pCaps, mCaps, keep);
            if (dFac >= 1000000.0f) { lethal = true; break; }
            float curArc = 0.0f;
            float trackSq = computeRibbonTrackSqM(uni, s.x, s.y, s.z, curArc);
            float dProg = curArc - prevArc;
            prevArc = curArc;
            totalCost += uni.wTrack * trackSq - uni.wProgress * dProg + uni.wDanger * (dFac - 1.0f) + ((s.collided != 0u) ? 25.0f : 0.0f);
        }
        if (!lethal) {
            float dx = s.x - uni.goalX, dz = s.z - uni.goalZ;
            totalCost += uni.wTerminal * (dx * dx + dz * dz);
        } else totalCost = LETHAL_COST;
        if (uni.writeTerminalStates != 0u) {
            reinterpret_cast<device BoatSimState*>(outTerminalStatesRaw)[k] = s;
        }
    } else {
        device const ElytraSimState* inArr = reinterpret_cast<device const ElytraSimState*>(initialStatesRaw);
        ElytraSimState s = (uni.singleInitialState != 0u) ? inArr[0] : inArr[k];
        float prevArc = 0.0f;
        computeRibbonTrackSqM(uni, s.x, s.y, s.z, prevArc);

        for (uint t = 0; t < H; ++t) {
            ControlInput u = uSeq[t];
            stepElytraM(s, u, uni.minSafeY, uni, sectionHandles, slabTable, archetypes, sc);
            if (writePath) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if (s.collided != 0u || s.belowMinY != 0u || !isInWindowM(fastFloorM(s.x), fastFloorM(s.z), uni)) { lethal = true; break; }
            float dFac = evalDangerBlockM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z), uni, zones, pCaps, mCaps, keep);
            if (dFac >= 1000000.0f) { lethal = true; break; }
            float curArc = 0.0f;
            float trackSq = computeRibbonTrackSqM(uni, s.x, s.y, s.z, curArc);
            float dProg = curArc - prevArc;
            prevArc = curArc;
            float ctrlC = u.yawDelta * u.yawDelta + u.pitchDelta * u.pitchDelta + (((u.flags & CI_BOOST) != 0u) ? 65.0f : 0.0f);
            totalCost += uni.wTrack * trackSq - uni.wProgress * dProg + uni.wDanger * (dFac - 1.0f) + uni.wControl * ctrlC;
        }
        if (!lethal) {
            float dx = s.x - uni.goalX, dy = s.y - uni.goalY, dz = s.z - uni.goalZ;
            totalCost += uni.wTerminal * (dx * dx + dy * dy + dz * dz);
        } else totalCost = LETHAL_COST;
        if (uni.writeTerminalStates != 0u) {
            reinterpret_cast<device ElytraSimState*>(outTerminalStatesRaw)[k] = s;
        }
    }

    outCosts[k] = totalCost;
}
)MSL"
