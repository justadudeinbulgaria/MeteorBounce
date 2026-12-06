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
    uchar reservedPad[8];
};

struct BoatSimState {
    float x, y, z;
    float vx, vy, vz;
    float yaw;
    float deltaRot;
    uchar surface;
    uchar collided;
    uchar hitHazard;
    uchar pad0;
    uchar reservedPad[28];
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
    float borderMinX;
    float borderMaxX;
    float borderMinZ;
    float borderMaxZ;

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

struct SceneCtxM {
    device const GpuSceneColliderBox* colliders;
    device const GpuSceneFluidFlowCell* fluidCells;
    device const GpuScenePushEntity* pushEntities;
    device const GpuSceneProjectilePath* projectiles;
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
    SimBox broad = boxExpand(startBox, dx, dy, dz);
    int minBX = fastFloorM(broad.minX - 1e-4f);
    int maxBX = fastFloorM(broad.maxX + 1e-4f);
    int minBY = fastFloorM(broad.minY - 1e-4f) - 1;
    int maxBY = fastFloorM(broad.maxY + 1e-4f);
    int minBZ = fastFloorM(broad.minZ - 1e-4f);
    int maxBZ = fastFloorM(broad.maxZ + 1e-4f);

    SimBox obstacles[96];
    int obsCount = 0;
    SimBox tmp[2];
    for (int by = minBY; by <= maxBY && obsCount < 62; ++by) {
        for (int bz = minBZ; bz <= maxBZ && obsCount < 62; ++bz) {
            for (int bx = minBX; bx <= maxBX && obsCount < 62; ++bx) {
                VoxelPhysicsProps p = getPropsWorldM(bx, by, bz, uni, sectionHandles, slabTable, archetypes);
                int n = getVoxelBoxesM(p, bx, by, bz, boots, startBox.minY, tmp);
                for (int i = 0; i < n && obsCount < 64; ++i) {
                    obstacles[obsCount++] = tmp[i];
                }
            }
        }
    }
    if (uni.hasScene != 0u) {
        for (uint i = 0; i < uni.sceneColliderCount && obsCount < 96; ++i) {
            GpuSceneColliderBox c = sc.colliders[i];
            if (c.entityId != 0 && c.entityId == ignoreEnt) continue;
            SimBox cb = {c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
            if (boxIntersects(broad, cb)) {
                obstacles[obsCount++] = cb;
            }
        }
    }

    float rdx = dx, rdy = dy, rdz = dz;
    if (obsCount > 0) {
        SimBox cur = startBox;
        bool zFirst = fabs(rdx) < fabs(rdz);

        if (rdy != 0.0f) {
            for (int i = 0; i < obsCount; ++i) rdy = clipYM(cur, obstacles[i], rdy);
            if (rdy != 0.0f) cur = boxOffset(cur, 0.0f, rdy, 0.0f);
        }
        if (zFirst && rdz != 0.0f) {
            for (int i = 0; i < obsCount; ++i) rdz = clipZM(cur, obstacles[i], rdz);
            if (rdz != 0.0f) cur = boxOffset(cur, 0.0f, 0.0f, rdz);
        }
        if (rdx != 0.0f) {
            for (int i = 0; i < obsCount; ++i) rdx = clipXM(cur, obstacles[i], rdx);
            if (!zFirst && rdx != 0.0f) cur = boxOffset(cur, rdx, 0.0f, 0.0f);
        }
        if (!zFirst && rdz != 0.0f) {
            for (int i = 0; i < obsCount; ++i) rdz = clipZM(cur, obstacles[i], rdz);
        }
    }

    if (uni.hasScene != 0u) {
        if (rdx > 0.0f && startBox.maxX <= uni.borderMaxX + 1e-5f) {
            rdx = min(rdx, uni.borderMaxX - startBox.maxX);
        } else if (rdx < 0.0f && startBox.minX >= uni.borderMinX - 1e-5f) {
            rdx = max(rdx, uni.borderMinX - startBox.minX);
        }
        if (rdz > 0.0f && startBox.maxZ <= uni.borderMaxZ + 1e-5f) {
            rdz = min(rdz, uni.borderMaxZ - startBox.maxZ);
        } else if (rdz < 0.0f && startBox.minZ >= uni.borderMinZ - 1e-5f) {
            rdz = max(rdz, uni.borderMinZ - startBox.minZ);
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
        float upX = 0.0f, upY = 0.0f, upZ = 0.0f;
        sweepAABBM(groundedBox, 0.0f, stepHeight, 0.0f, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt, upX, upY, upZ);
        if (upY > 1e-5f) {
            SimBox raised = boxOffset(groundedBox, 0.0f, upY, 0.0f);
            float stepX = 0.0f, stepY = 0.0f, stepZ = 0.0f;
            sweepAABBM(raised, movX, 0.0f, movZ, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt, stepX, stepY, stepZ);
            if ((stepX * stepX + stepZ * stepZ) > (outX * outX + outZ * outZ) + 1e-7f) {
                SimBox movedRaised = boxOffset(raised, stepX, 0.0f, stepZ);
                float downX = 0.0f, downY = 0.0f, downZ = 0.0f;
                sweepAABBM(movedRaised, 0.0f, -upY, 0.0f, boots, uni, sectionHandles, slabTable, archetypes, sc, ignoreEnt, downX, downY, downZ);
                float baseDeltaY = groundedBox.minY - box.minY;
                outX = stepX;
                outY = baseDeltaY + upY + downY;
                outZ = stepZ;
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
        float sy = sin(rad), cy = cos(rad);
        s.vx += sx * cy - fz * sy;
        s.vz += fz * cy + sx * sy;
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
    SimBox box = makePlayerBoxM(s.x, s.y, s.z, poseHeightM(s.pose));
    VoxelPhysicsProps fp = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                          uni, sectionHandles, slabTable, archetypes);
    if ((fp.flags & (VF_COBWEB | VF_POWDER_SNOW)) != 0u) {
        s.fallDistance = 0.0f;
        float mxz = fp.velMulXZ > 0.0f ? fp.velMulXZ : 0.25f;
        float my  = fp.velMulY  > 0.0f ? fp.velMulY  : 0.05f;
        movX *= mxz; movY *= my; movZ *= mxz;
        s.vx = 0.0f; s.vy = 0.0f; s.vz = 0.0f;
    }

    bool wasGround = (s.flags & PSF_ON_GROUND) != 0u;
    // Same as CPU adjustMovementForSneaking: never while moving up; without clamping only report the ledge
    bool ledgeProbe = movY <= 0.0f &&
        (ledgeClamp || isSpaceEmptyM(boxOffset(box, movX, -0.6f, movZ), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId));
    if (ledgeProbe && (wasGround || (s.fallDistance < 0.6f &&
        !isSpaceEmptyM(boxOffset(box, 0.0f, s.fallDistance - 0.6f, 0.0f), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId)))) {
        float origX = movX, origZ = movZ;
        float d = movX, e = movZ;
        int g = 0;
        while (d != 0.0f && isSpaceEmptyM(boxOffset(box, d, -0.6f, 0.0f), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) && ++g < 64) {
            if (d < 0.05f && d >= -0.05f) d = 0.0f;
            else if (d > 0.0f) d -= 0.05f;
            else d += 0.05f;
        }
        g = 0;
        while (e != 0.0f && isSpaceEmptyM(boxOffset(box, 0.0f, -0.6f, e), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) && ++g < 64) {
            if (e < 0.05f && e >= -0.05f) e = 0.0f;
            else if (e > 0.0f) e -= 0.05f;
            else e += 0.05f;
        }
        g = 0;
        while (d != 0.0f && e != 0.0f && isSpaceEmptyM(boxOffset(box, d, -0.6f, e), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId) && ++g < 64) {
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

    int lx = fastFloorM(s.x);
    int ly = fastFloorM(s.y - 0.2f);
    int lz = fastFloorM(s.z);
    VoxelPhysicsProps landed = getPropsWorldM(lx, ly, lz, uni, sectionHandles, slabTable, archetypes);
    if (landed.shapeType == 0u) {
        VoxelPhysicsProps below = getPropsWorldM(lx, ly - 1, lz, uni, sectionHandles, slabTable, archetypes);
        if (below.shapeType == 5u) { landed = below; }
    }

    if (onG) {
        if (s.fallDistance > 0.0f) {
            float dmgMul = ((landed.flags & VF_SLIME) != 0u && !keySneak) ? 0.0f : 1.0f;
            float jb = s.jumpBoostAmp >= 0 ? float(int(s.jumpBoostAmp) + 1) : 0.0f;
            int dmg = int(ceil((s.fallDistance - 3.0f - jb) * dmgMul));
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

    SimBox fBox = makePlayerBoxM(s.x, s.y, s.z, poseHeightM(s.pose));
    int bx0 = fastFloorM(fBox.minX + 0.001f), bx1 = fastFloorM(fBox.maxX - 0.001f);
    int by0 = fastFloorM(fBox.minY + 0.001f), by1 = fastFloorM(fBox.maxY - 0.001f);
    int bz0 = fastFloorM(fBox.minZ + 0.001f), bz1 = fastFloorM(fBox.maxZ - 0.001f);
    for (int iy = by0; iy <= by1; ++iy) {
        for (int iz = bz0; iz <= bz1; ++iz) {
            for (int ix = bx0; ix <= bx1; ++ix) {
                VoxelPhysicsProps bp = getPropsWorldM(ix, iy, iz, uni, sectionHandles, slabTable, archetypes);
                if ((bp.flags & (VF_HAZARD_LETHAL | VF_LAVA)) != 0u) {
                    s.flags |= PSF_HIT_LETHAL_HAZARD;
                    if ((bp.flags & VF_LAVA) != 0u) s.flags |= PSF_TOUCHED_LAVA;
                    s.hurtTicks = 10;
                }
            }
        }
    }

    VoxelPhysicsProps curFeet = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z),
                                               uni, sectionHandles, slabTable, archetypes);
    float velMul = curFeet.velMulXZ > 0.0f ? curFeet.velMulXZ : 1.0f;
    if (fabs(velMul - 1.0f) < 1e-4f && landed.velMulXZ > 0.0f) velMul = landed.velMulXZ;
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
    SceneCtxM sc
);

inline void stepPlayerM(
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
        ElytraSimState es = {s.x, s.y, s.z, s.vx, s.vy, s.vz, s.yaw, s.pitch, s.boostTicks, 0u, 0u, 0u, {0}};
        stepElytraM(es, u, float(uni.minY - 64), uni, sectionHandles, slabTable, archetypes, sc);
        s.boostTicks = es.boostTicks;
        float prevY = s.y;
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
    if (inLava) { s.flags |= (PSF_TOUCHED_LAVA | PSF_HIT_LETHAL_HAZARD); s.fallDistance *= 0.5f; }

    float eyeY = s.y + poseEyeM(curPose);
    VoxelPhysicsProps eyeP = getPropsWorldM(fastFloorM(s.x), fastFloorM(eyeY), fastFloorM(s.z), uni, sectionHandles, slabTable, archetypes);
    if ((eyeP.flags & VF_WATER) != 0u) {
        int eyeBlockY = fastFloorM(eyeY);
        if (float(eyeBlockY) + fluidSurfaceHeightM(fastFloorM(s.x), eyeBlockY, fastFloorM(s.z), eyeP, VF_WATER,
                                                   uni, sectionHandles, slabTable, archetypes) >= eyeY) {
            s.flags |= PSF_SUBMERGED_WATER;
        }
    }
    bool submergedWater = (s.flags & PSF_SUBMERGED_WATER) != 0u;

    float inSideways = float(-int(u.strafe));
    float inForward  = float(int(u.forward));
    float rawLen = sqrt(inSideways * inSideways + inForward * inForward);
    if (rawLen > 1.0f) { inSideways /= rawLen; inForward /= rawLen; }
    inSideways *= 0.98f;
    inForward  *= 0.98f;
    if (keySneak) {
        inSideways *= 0.3f;
        inForward  *= 0.3f;
        s.flags |= PSF_SNEAKING;
    } else {
        s.flags &= ~PSF_SNEAKING;
    }
    squareMovementInputM(inSideways, inForward);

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
    if (sprinting) s.flags |= PSF_SPRINTING; else s.flags &= ~PSF_SPRINTING;

    bool swimming = (s.flags & PSF_SWIMMING) != 0u;
    swimming = swimming ? (sprinting && touchingWater) : (sprinting && submergedWater);
    if (swimming) s.flags |= PSF_SWIMMING; else s.flags &= ~PSF_SWIMMING;

    if (touchingWater && keySneak) s.vy -= 0.04f;

    float movementSpeed = 0.1f;
    if (sprinting) movementSpeed *= 1.3f;
    if (s.speedAmp >= 0) movementSpeed *= (1.0f + 0.2f * float(int(s.speedAmp) + 1));

    if (s.vx * s.vx + s.vz * s.vz < 9.0e-6f) { s.vx = 0.0f; s.vz = 0.0f; }
    if (fabs(s.vy) < 0.003f) s.vy = 0.0f;

    if (keyJump) {
        float fluidH = inLava ? lavaDepth : (touchingWater ? waterDepth : 0.0f);
        float swimThresh = poseEyeM(curPose) < 0.4f ? 0.0f : 0.4f;
        if (touchingWater && fluidH > 0.0f && ((s.flags & PSF_ON_GROUND) == 0u || fluidH > swimThresh)) {
            s.vy += 0.04f;
        } else if (inLava && ((s.flags & PSF_ON_GROUND) == 0u || fluidH > swimThresh)) {
            s.vy += 0.04f;
        } else if (((s.flags & PSF_ON_GROUND) != 0u || (touchingWater && fluidH > 0.0f)) &&
                   s.jumpCooldown == 0 && s.hurtTicks <= 8) {
            float jumpVel = 0.42f;
            VoxelPhysicsProps belowJ = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y - 0.500001f), fastFloorM(s.z),
                                                      uni, sectionHandles, slabTable, archetypes);
            if ((belowJ.flags & VF_HONEY) != 0u) jumpVel *= 0.5f;
            if (s.jumpBoostAmp >= 0) jumpVel += 0.1f * float(int(s.jumpBoostAmp) + 1);
            s.vy = jumpVel;
            if (sprinting) {
                float g = s.yaw * DEG_TO_RAD_F;
                s.vx += -sin(g) * 0.2f;
                s.vz +=  cos(g) * 0.2f;
            }
            s.jumpCooldown = 10;
        }
    } else {
        s.jumpCooldown = 0;
    }

    if (swimming) {
        float g = -sin(s.pitch * DEG_TO_RAD_F);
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
        updateVelPlayerM(s, inSideways, inForward, accel);
        doMovePlayerM(s, s.vx, s.vy, s.vz, keySneak, ledgeClamp, boots, uni, sectionHandles, slabTable, archetypes, sc);
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u && isClimbPlayerM(s, uni, sectionHandles, slabTable, archetypes)) {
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
        if ((s.flags & PSF_HORIZ_COLLISION) != 0u &&
            isSpaceEmptyM(boxOffset(pBox, s.vx, s.vy + 0.6f - s.y + startY, s.vz), boots, uni, sectionHandles, slabTable, archetypes, sc, uni.ignoreEntityId)) {
            s.vy = 0.3f;
        }
    } else if (inLava) {
        updateVelPlayerM(s, inSideways, inForward, 0.02f);
        doMovePlayerM(s, s.vx, s.vy, s.vz, keySneak, ledgeClamp, boots, uni, sectionHandles, slabTable, archetypes, sc);
        s.vx *= 0.5f; s.vy *= 0.5f; s.vz *= 0.5f;
        float effFall = (falling && (s.flags & PSF_SLOW_FALLING) != 0u) ? 0.01f : FALL_SPEED;
        s.vy -= effFall / 4.0f;
    } else {
        float slip = 0.6f;
        bool wasG = (s.flags & PSF_ON_GROUND) != 0u;
        if (wasG) {
            VoxelPhysicsProps sp = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y - 0.5000001f), fastFloorM(s.z),
                                                  uni, sectionHandles, slabTable, archetypes);
            slip = sp.slipperiness > 0.0f ? sp.slipperiness : 0.6f;
        }
        float xzDrag = wasG ? (slip * 0.91f) : 0.91f;
        float accel = wasG ? (movementSpeed * (0.21600002f / (slip * slip * slip)))
                           : (sprinting ? 0.025999999f : 0.02f);
        updateVelPlayerM(s, inSideways, inForward, accel);
        if (isClimbPlayerM(s, uni, sectionHandles, slabTable, archetypes)) {
            s.flags |= PSF_CLIMBING;
            s.fallDistance = 0.0f;
            s.vx = clamp(s.vx, -0.15000001f, 0.15000001f);
            s.vy = max(s.vy, -0.15000001f);
            s.vz = clamp(s.vz, -0.15000001f, 0.15000001f);
            if (s.vy < 0.0f && keySneak) s.vy = 0.0f;
        }
        doMovePlayerM(s, s.vx, s.vy, s.vz, keySneak, ledgeClamp, boots, uni, sectionHandles, slabTable, archetypes, sc);
        if ((s.flags & (PSF_SLOW_FALLING | PSF_HAS_LEVITATION)) != 0u) {
            s.flags &= ~PSF_FALL_DAMAGED;
            s.fallDistance = 0.0f;
        }
        float ajuY = s.vy;
        if ((((s.flags & PSF_HORIZ_COLLISION) != 0u) || keyJump) && isClimbPlayerM(s, uni, sectionHandles, slabTable, archetypes)) {
            s.flags |= PSF_CLIMBING;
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

inline void stepBoatM(
    thread BoatSimState& s, ControlInput u,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
) {
    float momentum = (s.surface == 2u) ? 0.989f : ((s.surface == 1u) ? 0.98f : ((s.surface == 0u) ? 0.90f : 0.60f));
    bool up    = u.forward > 0;
    bool down  = u.forward < 0;
    bool left  = (u.flags & CI_PADDLE_L) != 0u || u.strafe < 0;
    bool right = (u.flags & CI_PADDLE_R) != 0u || u.strafe > 0;

    float nextDrot = s.deltaRot * momentum;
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
    float dampedVy = (s.surface == 0u) ? 0.0f : (s.vy - 0.04f);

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

    VoxelPhysicsProps cp = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z), uni, sectionHandles, slabTable, archetypes);
    if ((cp.flags & (VF_LAVA | VF_HAZARD_LETHAL)) != 0u) s.hitHazard = 1u;

    int bx = fastFloorM(s.x), bz = fastFloorM(s.z);
    if ((cp.flags & VF_WATER) != 0u) s.surface = 0u;
    else {
        VoxelPhysicsProps bl = getPropsWorldM(bx, fastFloorM(s.y - 0.2f), bz, uni, sectionHandles, slabTable, archetypes);
        if ((bl.flags & VF_WATER) != 0u) s.surface = 0u;
        else if (bl.slipperiness >= 0.985f) s.surface = 2u;
        else if (bl.slipperiness >= 0.95f)  s.surface = 1u;
        else s.surface = 3u;
    }
}

inline void stepElytraM(
    thread ElytraSimState& s, ControlInput u, float minSafeY,
    constant GpuWorldUniforms& uni,
    device const uint* sectionHandles,
    constant SlabAddressTable& slabTable,
    device const VoxelPhysicsProps* archetypes,
    SceneCtxM sc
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
    float lx = -sin(y1) * cp1, ly = -sin(p1), lz = cos(y1) * cp1;

    float hLook = sqrt(lx * lx + lz * lz);
    float flat = sqrt(mx * mx + mz * mz);
    float lookLen = sqrt(lx * lx + ly * ly + lz * lz);

    float lift = cp1 * cp1 * min(1.0f, lookLen / 0.4f);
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
    float ajuX = 0.0f, ajuY = 0.0f, ajuZ = 0.0f;
    sweepAABBM(box, mx, my, mz, false, uni, sectionHandles, slabTable, archetypes, sc, 0, ajuX, ajuY, ajuZ);

    if (fabs(mx - ajuX) > 1e-5f || fabs(my - ajuY) > 1e-5f || fabs(mz - ajuZ) > 1e-5f) s.collided = 1u;
    s.x += ajuX; s.y += ajuY; s.z += ajuZ;
    s.vx = fabs(mx - ajuX) > 1e-5f ? 0.0f : mx;
    s.vy = fabs(my - ajuY) > 1e-5f ? 0.0f : my;
    s.vz = fabs(mz - ajuZ) > 1e-5f ? 0.0f : mz;

    if (s.y < minSafeY) s.belowMinY = 1u;
    const uint elytraHazardFlags = VF_WATER | VF_LAVA | VF_HAZARD_LETHAL;
    VoxelPhysicsProps cp = getPropsWorldM(fastFloorM(s.x), fastFloorM(s.y), fastFloorM(s.z), uni, sectionHandles, slabTable, archetypes);
    if ((cp.flags & elytraHazardFlags) != 0u) s.collided = 1u;
    if (s.collided == 0u && (ajuX * ajuX + ajuY * ajuY + ajuZ * ajuZ) > (0.75f * 0.75f)) {
        float midX = 0.5f * (prevX + s.x);
        float midY = 0.5f * (prevY + s.y);
        float midZ = 0.5f * (prevZ + s.z);
        VoxelPhysicsProps mp = getPropsWorldM(fastFloorM(midX), fastFloorM(midY), fastFloorM(midZ), uni, sectionHandles, slabTable, archetypes);
        if ((mp.flags & elytraHazardFlags) != 0u || mp.shapeType == 1u) s.collided = 1u;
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
    uint k                                              [[thread_position_in_grid]]
) {
    if (k >= uni.numRollouts) return;
    SceneCtxM sc = {sceneColliders, sceneFluidCells, scenePushEntities, sceneProjs};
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
            stepPlayerM(s, u, uni, sectionHandles, slabTable, archetypes, sc);
            if (writePath) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if ((s.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u || s.y < uni.minSafeY) {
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
                stepPlayerM(coast, zeroU, uni, sectionHandles, slabTable, archetypes, sc);
                if ((coast.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u || coast.y < uni.minSafeY) {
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
            if (s.hitHazard != 0u || s.y < uni.minSafeY) { lethal = true; break; }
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
            if (s.collided != 0u || s.belowMinY != 0u) { lethal = true; break; }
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
