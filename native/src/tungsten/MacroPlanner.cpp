#include "../../include/tungsten/MacroPlanner.hpp"
#include <chrono>
#include <cmath>
#include <algorithm>

namespace frankenstein::tungsten {

namespace {

// Baritone AStarPathFinder.java COEFFICIENTS + unionclef FastPlanner.java:63-91 (G44 PartialTracker)
constexpr double PARTIAL_COEFS[7] = {1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 10.0};
constexpr double MIN_DIST_PATH_SQ = 25.0; // MIN_DIST_PATH = 5 blocks
constexpr double SQRT2_D = 1.4142135623730951;
constexpr double TOWER_SUPPORT_TOL = 0.2; // FastPlanner.java:1770 (G82)
// Jump limits from Baritone MovementParkour.cost: sprinting maxJump = 4 (3 air blocks), +1Y ascend i <= 3 (2 air blocks),
// soul-sand takeoff maxJump = 2 (1 air block). The longest jump of each kind also needs a straight run-up.
constexpr int32_t MAX_JUMP_GAP = 3;
constexpr int32_t MAX_ASCEND_JUMP_GAP = 2;
constexpr int32_t MAX_SOUL_SAND_JUMP_GAP = 1;
constexpr int32_t MAX_SLIME_DROP = 12;    // FastPlanner.java:118
constexpr int32_t MAX_WATER_BUCKET_DROP = 20; // Baritone maxFallHeightBucket default

constexpr int32_t CARDINALS[4][2] = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
constexpr int32_t DIAGONALS[4][2] = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

struct PlanNode {
    uint64_t packedPos{0};
    int32_t x{0}, y{0}, z{0};
    int32_t parentIdx{-1};
    int32_t heapPos{-1};
    double g{ActionCosts::COST_INF};
    double hUnits{0.0};
    double f{ActionCosts::COST_INF};
    MacroMoveKind moveKind{MacroMoveKind::TRAVERSE};
    uint8_t needsPhysics{0};
    uint8_t toBreakCount{0};
    uint8_t toPlaceCount{0};
    uint8_t closed{0};
    uint8_t branchHasEdits{0}; // 1 if this node or any ancestor broke or placed a block
    uint8_t crawling{0};       // 1 if standing in a 1-block-tall swim/crawl posture
    int32_t placed{0}; // throwaway blocks placed along the parent chain up to and including this node
    int32_t breakPos[3][3]{};
    int32_t placePos[3]{};
};

// State key for MacroPlanner closed/open map: 26 bits X, 26 bits Z, 11 bits biased Y (-512..1535), 1 bit crawling posture.
inline uint64_t packPlanStateKey(int32_t x, int32_t y, int32_t z, bool crawling) noexcept {
    const uint64_t yBiased = static_cast<uint64_t>(y + 512) & 0x7FFULL;
    return ((static_cast<uint64_t>(x) & 0x3FFFFFFULL) << 38) |
           ((static_cast<uint64_t>(z) & 0x3FFFFFFULL) << 12) |
           (yBiased << 1) |
           (crawling ? 1ULL : 0ULL);
}

// Open-addressing power-of-two hash table mapping packed 64-bit BlockPos -> node pool index (1-based; 0 = empty)
class FlatNodeMap {
public:
    explicit FlatNodeMap(size_t initialCapPow2 = 8192) {
        keys_.assign(initialCapPow2, 0);
        vals_.assign(initialCapPow2, 0);
        mask_ = initialCapPow2 - 1;
    }

    int32_t find(uint64_t key) const noexcept {
        size_t slot = mix(key) & mask_;
        while (true) {
            const uint32_t v = vals_[slot];
            if (v == 0) return -1;
            if (keys_[slot] == key) return static_cast<int32_t>(v - 1u);
            slot = (slot + 1) & mask_;
        }
    }

    void insert(uint64_t key, int32_t nodeIdx) {
        if ((count_ + 1) * 10 >= keys_.size() * 7) {
            rehash(keys_.size() * 2);
        }
        size_t slot = mix(key) & mask_;
        while (vals_[slot] != 0) {
            if (keys_[slot] == key) {
                vals_[slot] = static_cast<uint32_t>(nodeIdx + 1);
                return;
            }
            slot = (slot + 1) & mask_;
        }
        keys_[slot] = key;
        vals_[slot] = static_cast<uint32_t>(nodeIdx + 1);
        ++count_;
    }

private:
    static size_t mix(uint64_t k) noexcept {
        k ^= k >> 33;
        k *= 0xff51afd7ed558ccdULL;
        k ^= k >> 33;
        k *= 0xc4ceb9fe1a85ec53ULL;
        k ^= k >> 33;
        return static_cast<size_t>(k);
    }

    void rehash(size_t newCap) {
        std::vector<uint64_t> oldK = std::move(keys_);
        std::vector<uint32_t> oldV = std::move(vals_);
        keys_.assign(newCap, 0);
        vals_.assign(newCap, 0);
        mask_ = newCap - 1;
        count_ = 0;
        for (size_t i = 0; i < oldV.size(); ++i) {
            if (oldV[i] != 0) {
                insert(oldK[i], static_cast<int32_t>(oldV[i] - 1u));
            }
        }
    }

    std::vector<uint64_t> keys_;
    std::vector<uint32_t> vals_;
    size_t mask_{0};
    size_t count_{0};
};

// Array binary min-heap over PlanNode indices with O(log N) decrease-key
class NodeMinHeap {
public:
    void reserve(size_t cap) { heap_.reserve(cap); }
    bool empty() const noexcept { return heap_.empty(); }

    void pushOrDecrease(int32_t idx, std::vector<PlanNode>& pool) {
        if (pool[idx].heapPos >= 0) {
            siftUp(pool[idx].heapPos, pool);
            return;
        }
        const int32_t pos = static_cast<int32_t>(heap_.size());
        heap_.push_back(idx);
        pool[idx].heapPos = pos;
        siftUp(pos, pool);
    }

    int32_t popMin(std::vector<PlanNode>& pool) noexcept {
        const int32_t top = heap_[0];
        pool[top].heapPos = -1;
        const int32_t last = heap_.back();
        heap_.pop_back();
        if (!heap_.empty()) {
            heap_[0] = last;
            pool[last].heapPos = 0;
            siftDown(0, pool);
        }
        return top;
    }

private:
    void siftUp(int32_t pos, std::vector<PlanNode>& pool) noexcept {
        const int32_t nodeIdx = heap_[pos];
        const double nodeF = pool[nodeIdx].f;
        while (pos > 0) {
            const int32_t parent = (pos - 1) >> 1;
            const int32_t pIdx = heap_[parent];
            if (nodeF >= pool[pIdx].f) break;
            heap_[pos] = pIdx;
            pool[pIdx].heapPos = pos;
            pos = parent;
        }
        heap_[pos] = nodeIdx;
        pool[nodeIdx].heapPos = pos;
    }

    void siftDown(int32_t pos, std::vector<PlanNode>& pool) noexcept {
        const int32_t n = static_cast<int32_t>(heap_.size());
        const int32_t nodeIdx = heap_[pos];
        const double nodeF = pool[nodeIdx].f;
        while (true) {
            int32_t left = (pos << 1) + 1;
            if (left >= n) break;
            int32_t smallest = left;
            int32_t right = left + 1;
            if (right < n && pool[heap_[right]].f < pool[heap_[left]].f) {
                smallest = right;
            }
            const int32_t sIdx = heap_[smallest];
            if (nodeF <= pool[sIdx].f) break;
            heap_[pos] = sIdx;
            pool[sIdx].heapPos = pos;
            pos = smallest;
        }
        heap_[pos] = nodeIdx;
        pool[nodeIdx].heapPos = pos;
    }

    std::vector<int32_t> heap_;
};

struct PartialTracker {
    int32_t bestIdx[7]{};
    double bestScore[7]{};

    void reset(int32_t startIdx, double startHeuristicUnits) noexcept {
        for (int i = 0; i < 7; ++i) {
            bestIdx[i] = startIdx;
            bestScore[i] = startHeuristicUnits * ActionCosts::HEURISTIC_WEIGHT;
        }
    }

    void offer(int32_t idx, double hUnits, double gCost) noexcept {
        const double h = hUnits * ActionCosts::HEURISTIC_WEIGHT;
        for (int i = 0; i < 7; ++i) {
            const double s = h + gCost / PARTIAL_COEFS[i];
            if (s < bestScore[i]) {
                bestScore[i] = s;
                bestIdx[i] = idx;
            }
        }
    }

    int32_t pick(const std::vector<PlanNode>& pool, int32_t startIdx) const noexcept {
        const PlanNode& st = pool[startIdx];
        for (int i = 0; i < 7; ++i) {
            const int32_t cand = bestIdx[i];
            if (cand < 0 || cand == startIdx) continue;
            const PlanNode& n = pool[cand];
            const double dx = static_cast<double>(n.x - st.x);
            const double dy = static_cast<double>(n.y - st.y);
            const double dz = static_cast<double>(n.z - st.z);
            if (dx * dx + dy * dy + dz * dz >= MIN_DIST_PATH_SQ) {
                return cand;
            }
        }
        return -1;
    }
};

struct EdgeAction {
    MacroMoveKind kind{MacroMoveKind::TRAVERSE};
    uint8_t needsPhysics{0};
    uint8_t toBreakCount{0};
    uint8_t toPlaceCount{0};
    int32_t breakPos[3][3]{};
    int32_t placePos[3]{};

    void addBreak(int32_t bx, int32_t by, int32_t bz) noexcept {
        if (toBreakCount < 3) {
            breakPos[toBreakCount][0] = bx;
            breakPos[toBreakCount][1] = by;
            breakPos[toBreakCount][2] = bz;
            ++toBreakCount;
        }
    }

    void setPlace(int32_t px, int32_t py, int32_t pz) noexcept {
        toPlaceCount = 1;
        placePos[0] = px;
        placePos[1] = py;
        placePos[2] = pz;
    }
};

// Check the most recent edit to (px, py, pz) along the current search branch (O(1) fast skip when
// branchHasEdits == 0; otherwise walks up to 256 edited ancestors and halts once branchHasEdits == 0).
// Returns +1 if most recently placed, -1 if most recently broken, 0 if untouched in this branch.
inline int branchBlockState(const std::vector<PlanNode>& pool, int32_t fromIdx, int32_t px, int32_t py, int32_t pz) noexcept {
    if (fromIdx < 0 || pool[fromIdx].branchHasEdits == 0u) return 0;
    int32_t cur = fromIdx;
    for (int depth = 0; depth < 256 && cur >= 0; ++depth) {
        const PlanNode& n = pool[cur];
        if (n.branchHasEdits == 0u) break;
        // A node breaks first, then places (e.g. G82 carpet clear + pillar place), so check place before break.
        if (n.toPlaceCount > 0 && n.placePos[0] == px && n.placePos[1] == py && n.placePos[2] == pz) {
            return +1;
        }
        for (uint8_t i = 0; i < n.toBreakCount; ++i) {
            if (n.breakPos[i][0] == px && n.breakPos[i][1] == py && n.breakPos[i][2] == pz) {
                return -1;
            }
        }
        cur = n.parentIdx;
    }
    return 0;
}

inline bool branchPlacedAt(const std::vector<PlanNode>& pool, int32_t fromIdx, int32_t px, int32_t py, int32_t pz) noexcept {
    return branchBlockState(pool, fromIdx, px, py, pz) > 0;
}

inline bool pendingBreaksAt(const EdgeAction* act, int32_t px, int32_t py, int32_t pz) noexcept {
    if (act == nullptr) return false;
    for (uint8_t i = 0; i < act->toBreakCount; ++i) {
        if (act->breakPos[i][0] == px && act->breakPos[i][1] == py && act->breakPos[i][2] == pz) return true;
    }
    return false;
}

// Check if placement at (px, py, pz) is permitted by PlaceRules + BetterWorldBorder + adjacent support
// (Baritone CalculationContext.java:193 + unionclef PlaceRules.java:35-64).
inline bool canPlaceAt(
    const WorldMirror& w,
    const PlaceRefusalTable& refusals,
    const MacroPlanSettings& cfg,
    const std::vector<PlanNode>& pool,
    int32_t fromIdx,
    int32_t px, int32_t py, int32_t pz,
    bool alreadyCleared,
    int64_t nowMs,
    const EdgeAction* pendingAct = nullptr
) noexcept {
    if (!cfg.allowPlace || !cfg.hasThrowaway) return false;
    // Per-branch throwaway budget. Nodes stay position-keyed: only open nodes are re-parented and closed ones
    // are never reopened, so `placed` is exact along the reconstructed path. A costlier, fewer-blocks route to
    // an already-closed cell can be missed; like branchPlacedAt this is an accepted heuristic limit of the
    // weighted search. Baritone has no such budget (CalculationContext only knows hasThrowaway).
    if (pool[fromIdx].placed >= cfg.throwawayBudget) return false;
    if (px < cfg.worldBorderMinX || px > cfg.worldBorderMaxX ||
        pz < cfg.worldBorderMinZ || pz > cfg.worldBorderMaxZ) {
        return false;
    }
    if (py < w.minY() || py >= w.minY() + w.height()) return false;
    if (refusals.isRefused(px, py, pz, nowMs)) return false;

    if (!alreadyCleared) {
        const int targetBranch = branchBlockState(pool, fromIdx, px, py, pz);
        if (targetBranch > 0) return false; // already placed solid block here in this branch
        if (targetBranch == 0) {
            const VoxelPhysicsProps cur = w.getProps(px, py, pz);
            const bool isAir = (static_cast<VoxelShapeType>(cur.shapeType) == VoxelShapeType::EMPTY) &&
                               ((cur.flags & VF_POWDER_SNOW) == 0u);
            if (!isAir && (cur.flags & VF_REPLACEABLE) == 0u) return false;
        }
    }

    // Require at least one adjacent solid face to click against (or previously placed block in branch),
    // never clicking against a block that was already broken earlier in this search branch or pending step.
    static constexpr int32_t DIRS[6][3] = {{0,-1,0},{0,1,0},{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};
    for (const auto& d : DIRS) {
        const int32_t ax = px + d[0], ay = py + d[1], az = pz + d[2];
        if (pendingBreaksAt(pendingAct, ax, ay, az)) continue;
        const int adjState = branchBlockState(pool, fromIdx, ax, ay, az);
        if (adjState > 0) return true;
        if (adjState < 0) continue; // broken earlier in this search branch -> now air!
        const VoxelPhysicsProps ap = w.getProps(ax, ay, az);
        if ((ap.flags & VF_CAN_PLACE_AGAINST) != 0u ||
            static_cast<VoxelShapeType>(ap.shapeType) == VoxelShapeType::FULL_CUBE) {
            return true;
        }
    }
    return false;
}

// True when the cell behind the takeoff (cx, cy, cz), against the jump direction (dx, dz), is walkable ground, so a
// straight sprint run-up into the takeoff exists for the longest parkour jumps. Position only (never the node's own
// arrival), so A*, which keys nodes by position, offers the same jumps whichever way the takeoff was first reached.
// The start node has no known speed and the executor does not back up for a run-up: never from there.
inline bool hasStraightRunUp(const WorldMirror& w, const PlanNode& takeoff, int32_t dx, int32_t dz, bool canSwimLava) noexcept {
    if (takeoff.parentIdx < 0) return false;
    const int32_t rx = takeoff.x - dx;
    const int32_t ry = takeoff.y;
    const int32_t rz = takeoff.z - dz;
    return canStandOnFloor(w.getProps(rx, ry - 1, rz)) && !blocksBodyPassage(w.getProps(rx, ry, rz)) &&
           !blocksBodyPassage(w.getProps(rx, ry + 1, rz)) && !isHazardAt(w, rx, ry, rz, canSwimLava);
}

// Baritone MovementParkour.costFromJumpDistance (dist = landing distance in blocks, 2..4).
inline double parkourJumpCost(int32_t dist) noexcept {
    if (dist >= 4) return ActionCosts::SPRINT_ONE_BLOCK_COST * static_cast<double>(dist);
    return ActionCosts::WALK_ONE_BLOCK_COST * static_cast<double>(dist);
}

// Baritone MovementDiagonal.cost per-block multiplier on dry land: each soul-sand floor (source, destination)
// adds half of the soul-sand surcharge, then sprinting scales the whole step.
inline double diagonalLandCost(const VoxelPhysicsProps& srcFloor, const VoxelPhysicsProps& destFloor, bool sprint) noexcept {
    constexpr double HALF_SOUL_SAND =
        (ActionCosts::WALK_ONE_OVER_SOUL_SAND_COST - ActionCosts::WALK_ONE_BLOCK_COST) / 2.0;
    double perBlock = ActionCosts::WALK_ONE_BLOCK_COST;
    if ((destFloor.flags & VF_SOUL_SAND) != 0u) perBlock += HALF_SOUL_SAND;
    if ((srcFloor.flags & VF_SOUL_SAND) != 0u) perBlock += HALF_SOUL_SAND;
    return sprint ? perBlock * ActionCosts::SPRINT_MULTIPLIER : perBlock;
}

// Compute cost of clearing cell (bx, by, bz) so body can pass through it; returns -1.0 if impossible.
// Consults branchBlockState so blocks broken earlier in the branch are already clear and blocks placed
// earlier in the branch are never silently treated as air.
inline double passageBreakCost(
    const WorldMirror& w,
    const MacroPlanSettings& cfg,
    const std::vector<PlanNode>& pool,
    int32_t fromIdx,
    int32_t bx, int32_t by, int32_t bz,
    EdgeAction& act
) noexcept {
    const int bState = branchBlockState(pool, fromIdx, bx, by, bz);
    if (bState < 0) return 0.0;  // already broken earlier in this branch
    if (bState > 0) return -1.0; // placed earlier in this branch -> solid obstacle, do not walk through it
    const VoxelPhysicsProps p = w.getProps(bx, by, bz);
    if (isHazardAt(w, bx, by, bz, cfg.canSwimLava)) return -1.0;
    if (!blocksBodyPassage(p)) return 0.0;
    if (!canBreakBlock(w, bx, by, bz, cfg.allowBreak)) return -1.0;
    // Refuse mining if a falling block (sand/gravel) sits directly above head cell (Baritone MovementTraverse)
    const int aboveState = branchBlockState(pool, fromIdx, bx, by + 1, bz);
    double extra = 0.0;
    if (aboveState == 0) {
        const VoxelPhysicsProps above = w.getProps(bx, by + 1, bz);
        if ((above.flags & VF_LAVA) != 0u) return -1.0;
        extra = ((above.flags & VF_FALLING_BLOCK) != 0u) ? static_cast<double>(above.breakTicks) : 0.0;
        if (!std::isfinite(extra)) return -1.0;
    }
    act.addBreak(bx, by, bz);
    return (static_cast<double>(p.breakTicks) + extra) * static_cast<double>(cfg.breakCostMultiplier);
}

} // namespace

bool MacroGoal::isInGoal(int32_t cx, int32_t cy, int32_t cz) const noexcept {
    switch (type) {
        case MacroGoalType::EXACT_BLOCK:
            return cx == x && cy == y && cz == z;
        case MacroGoalType::NEAR_RADIUS: {
            const int64_t dx = cx - x, dy = cy - y, dz = cz - z;
            return dx * dx + dy * dy + dz * dz <= static_cast<int64_t>(radiusSq);
        }
        case MacroGoalType::XZ_COLUMN:
            return cx == x && cz == z;
        case MacroGoalType::Y_LEVEL:
            return cy == y;
    }
    return false;
}

double MacroGoal::heuristicUnits(int32_t cx, int32_t cy, int32_t cz) const noexcept {
    switch (type) {
        case MacroGoalType::EXACT_BLOCK:
        case MacroGoalType::NEAR_RADIUS: {
            const double dx = std::abs(static_cast<double>(cx - x));
            const double dy = std::abs(static_cast<double>(cy - y));
            const double dz = std::abs(static_cast<double>(cz - z));
            const double hMin = std::min(dx, dz);
            const double hMax = std::max(dx, dz);
            const double octileXZ = (hMax - hMin) + SQRT2_D * hMin;
            double dist = octileXZ + dy * 0.85;
            if (type == MacroGoalType::NEAR_RADIUS && radiusSq > 0) {
                dist = std::max(0.0, dist - std::sqrt(static_cast<double>(radiusSq)));
            }
            return dist;
        }
        case MacroGoalType::XZ_COLUMN: {
            const double dx = std::abs(static_cast<double>(cx - x));
            const double dz = std::abs(static_cast<double>(cz - z));
            const double hMin = std::min(dx, dz);
            const double hMax = std::max(dx, dz);
            return (hMax - hMin) + SQRT2_D * hMin;
        }
        case MacroGoalType::Y_LEVEL:
            return std::abs(static_cast<double>(cy - y));
    }
    return 0.0;
}

int64_t PlaceRefusalTable::currentEpochMs() noexcept {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

void PlaceRefusalTable::refuseForMs(int32_t x, int32_t y, int32_t z, int64_t durationMs, int64_t nowMs) {
    const int64_t now = (nowMs >= 0) ? nowMs : currentEpochMs();
    std::unique_lock lock(mutex_);
    for (auto it = refusedUntil_.begin(); it != refusedUntil_.end(); ) {
        if (it->second <= now) it = refusedUntil_.erase(it);
        else ++it;
    }
    refusedUntil_[packBlockPos(x, y, z)] = now + durationMs;
}

bool PlaceRefusalTable::isRefused(int32_t x, int32_t y, int32_t z, int64_t nowMs) const {
    const int64_t now = (nowMs >= 0) ? nowMs : currentEpochMs();
    std::shared_lock lock(mutex_);
    auto it = refusedUntil_.find(packBlockPos(x, y, z));
    if (it == refusedUntil_.end()) return false;
    return it->second > now;
}

void PlaceRefusalTable::clear() {
    std::unique_lock lock(mutex_);
    refusedUntil_.clear();
}

MacroPlanResult planMacroRoute(
    const WorldMirror& world,
    const DangerSnapshot& danger,
    const PlaceRefusalTable& refusals,
    int32_t sx, int32_t sy, int32_t sz,
    const MacroGoal& goal,
    const MacroPlanSettings& cfg,
    const std::atomic<bool>* cancelFlag,
    int64_t nowMsOverride
) {
    const auto tStart = std::chrono::steady_clock::now();
    const int64_t nowMs = (nowMsOverride >= 0)
        ? nowMsOverride
        : std::chrono::duration_cast<std::chrono::milliseconds>(tStart.time_since_epoch()).count();

    MacroPlanResult out{};

    std::vector<PlanNode> pool;
    pool.reserve(4096);
    FlatNodeMap nodeMap(8192);
    NodeMinHeap open;
    open.reserve(2048);

    PlanNode startNode{};
    startNode.crawling = blocksBodyPassage(world.getProps(sx, sy + 1, sz)) ? 1u : 0u;
    startNode.packedPos = packPlanStateKey(sx, sy, sz, startNode.crawling != 0u);
    startNode.x = sx;
    startNode.y = sy;
    startNode.z = sz;
    startNode.g = 0.0;
    startNode.hUnits = goal.heuristicUnits(sx, sy, sz);
    startNode.f = startNode.hUnits * ActionCosts::HEURISTIC_WEIGHT;
    pool.push_back(startNode);
    nodeMap.insert(startNode.packedPos, 0);
    open.pushOrDecrease(0, pool);

    PartialTracker partial;
    partial.reset(0, startNode.hUnits);

    auto relax = [&](int32_t fromIdx, int32_t nx, int32_t ny, int32_t nz, double stepTicks,
                     const EdgeAction& act, bool crawlingDest = false) {
        if (nx < cfg.worldBorderMinX || nx > cfg.worldBorderMaxX ||
            nz < cfg.worldBorderMinZ || nz > cfg.worldBorderMaxZ) return;
        if (ny < world.minY() + 1 || ny >= world.minY() + world.height() - 1) return;
        const double dangerMult = danger.costFactor(nx, ny, nz);
        if (dangerMult >= DANGER_FORBID) return;

        double penalty = stepTicks * dangerMult;
        if (lavaBeside(world, nx, ny, nz)) {
            penalty += ActionCosts::WALK_ONE_BLOCK_COST * LAVA_MARGIN_MULT;
        }
        const double candG = pool[fromIdx].g + penalty;
        if (candG >= ActionCosts::COST_INF) return;

        const uint64_t key = packPlanStateKey(nx, ny, nz, crawlingDest);
        const uint8_t hasEdits = (pool[fromIdx].branchHasEdits != 0u || act.toBreakCount > 0u || act.toPlaceCount > 0u) ? 1u : 0u;
        int32_t idx = nodeMap.find(key);
        if (idx < 0) {
            PlanNode nn{};
            nn.packedPos = key;
            nn.x = nx; nn.y = ny; nn.z = nz;
            nn.parentIdx = fromIdx;
            nn.g = candG;
            nn.hUnits = goal.heuristicUnits(nx, ny, nz);
            nn.f = candG + nn.hUnits * ActionCosts::HEURISTIC_WEIGHT;
            nn.moveKind = act.kind;
            nn.needsPhysics = act.needsPhysics;
            nn.toBreakCount = act.toBreakCount;
            nn.toPlaceCount = act.toPlaceCount;
            nn.branchHasEdits = hasEdits;
            nn.crawling = crawlingDest ? 1u : 0u;
            nn.placed = pool[fromIdx].placed + act.toPlaceCount;
            for (int b = 0; b < 3; ++b)
                for (int c = 0; c < 3; ++c)
                    nn.breakPos[b][c] = act.breakPos[b][c];
            for (int c = 0; c < 3; ++c) nn.placePos[c] = act.placePos[c];

            idx = static_cast<int32_t>(pool.size());
            pool.push_back(nn);
            nodeMap.insert(key, idx);
            partial.offer(idx, nn.hUnits, candG);
            open.pushOrDecrease(idx, pool);
        } else if (pool[idx].closed == 0 && candG + 1e-6 < pool[idx].g) {
            PlanNode& nn = pool[idx];
            nn.parentIdx = fromIdx;
            nn.g = candG;
            nn.f = candG + nn.hUnits * ActionCosts::HEURISTIC_WEIGHT;
            nn.moveKind = act.kind;
            nn.needsPhysics = act.needsPhysics;
            nn.toBreakCount = act.toBreakCount;
            nn.toPlaceCount = act.toPlaceCount;
            nn.branchHasEdits = hasEdits;
            nn.crawling = crawlingDest ? 1u : 0u;
            nn.placed = pool[fromIdx].placed + act.toPlaceCount;
            for (int b = 0; b < 3; ++b)
                for (int c = 0; c < 3; ++c)
                    nn.breakPos[b][c] = act.breakPos[b][c];
            for (int c = 0; c < 3; ++c) nn.placePos[c] = act.placePos[c];

            partial.offer(idx, nn.hUnits, candG);
            open.pushOrDecrease(idx, pool);
        }
    };

    const double baseStepCost = cfg.allowSprint ? ActionCosts::SPRINT_ONE_BLOCK_COST : ActionCosts::WALK_ONE_BLOCK_COST;
    const double jumpCost = ActionCosts::jumpOneBlockCost();
    int32_t goalNodeIdx = -1;

    while (!open.empty()) {
        if ((out.nodesExpanded & 63u) == 0u) {
            if (cancelFlag != nullptr && cancelFlag->load(std::memory_order_relaxed)) break;
            const float elapsed = std::chrono::duration<float, std::milli>(std::chrono::steady_clock::now() - tStart).count();
            if (elapsed >= cfg.failureTimeoutMs) break;
            if (elapsed >= cfg.primaryTimeoutMs && partial.pick(pool, 0) >= 0) break;
        }
        if (out.nodesExpanded >= cfg.maxNodeExpansions) break;

        const int32_t curIdx = open.popMin(pool);
        pool[curIdx].closed = 1;
        const int32_t cx = pool[curIdx].x;
        const int32_t cy = pool[curIdx].y;
        const int32_t cz = pool[curIdx].z;

        if (goal.isInGoal(cx, cy, cz)) {
            goalNodeIdx = curIdx;
            break;
        }
        ++out.nodesExpanded;

        const int32_t curCx = cx >> 4;
        const int32_t curCz = cz >> 4;
        const bool curChunkLoaded = (curIdx > 0) ? true : world.isChunkLoaded(curCx, curCz);
        auto chunkLoadedAt = [&](int32_t wx, int32_t wz) noexcept -> bool {
            const int32_t wcx = wx >> 4;
            const int32_t wcz = wz >> 4;
            if (curChunkLoaded && wcx == curCx && wcz == curCz) return true;
            return world.isChunkLoaded(wcx, wcz);
        };

        // 1. CARDINAL TRAVERSE, BRIDGE, ASCEND, DESCEND/FALL, SLIME_BOUNCE, SWIM/BOAT, PARKOUR
        for (const auto& dir : CARDINALS) {
            const int32_t dx = dir[0];
            const int32_t dz = dir[1];
            const int32_t nx = cx + dx;
            const int32_t nz = cz + dz;
            if (!chunkLoadedAt(nx, nz)) continue;

            // 1a. Same-Y Traverse / Mine-Through / Swim / Boat / Bridge / 1-block Crawl-Swim
            {
                const VoxelPhysicsProps floorP = world.getProps(nx, cy - 1, nz);
                const VoxelPhysicsProps feetP  = world.getProps(nx, cy, nz);
                const VoxelPhysicsProps headP  = world.getProps(nx, cy + 1, nz);
                const int floorBranch = branchBlockState(pool, curIdx, nx, cy - 1, nz);
                const bool floorSolid = (floorBranch > 0) || (floorBranch == 0 && canStandOnFloor(floorP));

                EdgeAction act{};
                const double cHead = passageBreakCost(world, cfg, pool, curIdx, nx, cy + 1, nz, act);
                const double cFeet = (cHead >= 0.0) ? passageBreakCost(world, cfg, pool, curIdx, nx, cy, nz, act) : -1.0;
                if (cHead >= 0.0 && cFeet >= 0.0) {
                    if ((feetP.flags & VF_WATER) != 0u || (floorP.flags & VF_WATER) != 0u) {
                        if (!lethalColumn(world, nx, cy, nz, cfg.canSwimLava)) {
                            act.kind = cfg.hasBoat ? MacroMoveKind::BOAT_CORRIDOR : MacroMoveKind::SWIM_DIVE;
                            act.needsPhysics = 1;
                            const double moveTicks = cfg.hasBoat
                                ? ActionCosts::BOAT_WATER_ONE_BLOCK_COST
                                : ActionCosts::WALK_ONE_IN_WATER_COST;
                            relax(curIdx, nx, cy, nz, moveTicks + cHead + cFeet, act);
                        }
                    } else if (floorSolid) {
                        double moveTicks = (act.toBreakCount > 0) ? ActionCosts::WALK_ONE_BLOCK_COST : baseStepCost;
                        if (floorBranch == 0 && (floorP.flags & VF_SOUL_SAND) != 0u) {
                            moveTicks = ActionCosts::WALK_ONE_OVER_SOUL_SAND_COST;
                        } else if (cfg.hasBoat && floorBranch == 0 && floorP.slipperiness >= 0.95f && act.toBreakCount == 0) {
                            act.kind = MacroMoveKind::BOAT_CORRIDOR;
                            act.needsPhysics = 1;
                            moveTicks = ActionCosts::BOAT_ICE_ONE_BLOCK_COST;
                        }
                        relax(curIdx, nx, cy, nz, moveTicks + cHead + cFeet, act);
                    } else if (act.toBreakCount == 0 &&
                               !isHazardAt(world, nx, cy, nz, cfg.canSwimLava) &&
                               !isHazardAt(world, nx, cy + 1, nz, cfg.canSwimLava) &&
                               !isHazardAt(world, nx, cy - 1, nz, cfg.canSwimLava) &&
                               canPlaceAt(world, refusals, cfg, pool, curIdx, nx, cy - 1, nz, false, nowMs, &act)) {
                        // Sneak-backplace bridge across air/lava/void gap (ActionCosts.SNEAK_ONE_BLOCK_COST = 15.385);
                        // only feet/head/target-placement cell must be hazard-free since the bridge seals lava below.
                        act.kind = MacroMoveKind::TRAVERSE;
                        act.needsPhysics = 0;
                        act.setPlace(nx, cy - 1, nz);
                        const double bridgeCost = ActionCosts::SNEAK_ONE_BLOCK_COST +
                            ActionCosts::PLACE_ONE_BLOCK_COST * static_cast<double>(cfg.placeCostMultiplier);
                        relax(curIdx, nx, cy, nz, bridgeCost, act);
                    }
                }

                // 1-block-tall swim/crawl passage (pose height 0.6m fits under a solid ceiling at cy + 1
                // when entering from water or already crawling under a 1-block ceiling).
                // Consults branchBlockState so placed blocks are never treated as air, and uses crawlingDest=true
                // so a 1-block crawl arrival never shadows a standing arrival at (nx, cy, nz).
                const int destHeadBranch = branchBlockState(pool, curIdx, nx, cy + 1, nz);
                const int destFeetBranch = branchBlockState(pool, curIdx, nx, cy, nz);
                const bool destHeadSolid = (destHeadBranch > 0) || (destHeadBranch == 0 && blocksBodyPassage(headP));
                const bool destFeetClear = (destFeetBranch < 0) || (destFeetBranch == 0 && !blocksBodyPassage(feetP));
                if (destHeadSolid && !isHazardAt(world, nx, cy, nz, cfg.canSwimLava) && destFeetClear) {
                    const VoxelPhysicsProps curFeetP = world.getProps(cx, cy, cz);
                    const VoxelPhysicsProps curHeadP = world.getProps(cx, cy + 1, cz);
                    const int curHeadBranch = branchBlockState(pool, curIdx, cx, cy + 1, cz);
                    const int curFeetBranch = branchBlockState(pool, curIdx, cx, cy, cz);
                    const bool curHeadSolid = (curHeadBranch > 0) || (curHeadBranch == 0 && blocksBodyPassage(curHeadP));
                    const bool canSwimOrCrawl =
                        (pool[curIdx].crawling != 0u) ||
                        (curFeetBranch == 0 && (curFeetP.flags & VF_WATER) != 0u) ||
                        curHeadSolid;
                    if (canSwimOrCrawl) {
                        if (destFeetBranch == 0 && (feetP.flags & VF_WATER) != 0u) {
                            if (!isHazardAt(world, nx, cy - 1, nz, cfg.canSwimLava)) {
                                EdgeAction crawlAct{};
                                crawlAct.kind = MacroMoveKind::SWIM_DIVE;
                                crawlAct.needsPhysics = 1;
                                relax(curIdx, nx, cy, nz, ActionCosts::WALK_ONE_IN_WATER_COST * 1.15, crawlAct, true);
                            }
                        } else if (floorSolid && !isHazardAt(world, nx, cy - 1, nz, cfg.canSwimLava)) {
                            EdgeAction crawlAct{};
                            crawlAct.kind = MacroMoveKind::SWIM_DIVE;
                            crawlAct.needsPhysics = 1;
                            relax(curIdx, nx, cy, nz, ActionCosts::SNEAK_ONE_BLOCK_COST, crawlAct, true);
                        }
                    }
                }
            }

            // 1b. Ascend (+1 Y step-jump onto solid block at (nx, cy, nz))
            if (pool[curIdx].crawling == 0u) {
                const VoxelPhysicsProps stepBlock = world.getProps(nx, cy, nz);
                const int stepBranch = branchBlockState(pool, curIdx, nx, cy, nz);
                if (stepBranch > 0 || (stepBranch == 0 && canAscendOntoFloor(stepBlock))) {
                    EdgeAction act{};
                    act.kind = MacroMoveKind::ASCEND;
                    const double cAboveSrc  = passageBreakCost(world, cfg, pool, curIdx, cx, cy + 2, cz, act);
                    const double cDestHead  = (cAboveSrc >= 0.0) ? passageBreakCost(world, cfg, pool, curIdx, nx, cy + 2, nz, act) : -1.0;
                    const double cDestFeet  = (cDestHead >= 0.0) ? passageBreakCost(world, cfg, pool, curIdx, nx, cy + 1, nz, act) : -1.0;
                    if (cAboveSrc >= 0.0 && cDestHead >= 0.0 && cDestFeet >= 0.0) {
                        const double cost = ActionCosts::WALK_ONE_BLOCK_COST + jumpCost + cAboveSrc + cDestHead + cDestFeet;
                        relax(curIdx, nx, cy + 1, nz, cost, act);
                    }
                }
            }

            // 1c. Descend / Break-on-Descend / Fall / Slime Bounce / MLG Water-Bucket Drop (-1 .. -maxDrop)
            {
                EdgeAction topClear{};
                const double cTopHead = passageBreakCost(world, cfg, pool, curIdx, nx, cy + 1, nz, topClear);
                const double cTopFeet = (cTopHead >= 0.0) ? passageBreakCost(world, cfg, pool, curIdx, nx, cy, nz, topClear) : -1.0;
                if (cTopHead >= 0.0 && cTopFeet >= 0.0) {
                    const double topBreakCost = cTopHead + cTopFeet;
                    const bool canWaterMlg = cfg.hasWaterBucket && cfg.allowPlace;
                    const int32_t maxDrop = std::max(
                        cfg.maxFallNoWater, canWaterMlg ? MAX_WATER_BUCKET_DROP : MAX_SLIME_DROP);
                    for (int32_t drop = 1; drop <= maxDrop; ++drop) {
                        const int32_t landFeetY = cy - drop;
                        if (landFeetY < world.minY() + 1) break;
                        if (isHazardAt(world, nx, landFeetY, nz, cfg.canSwimLava)) break;
                        const VoxelPhysicsProps shaftP = world.getProps(nx, landFeetY, nz);
                        if ((shaftP.flags & VF_POWDER_SNOW) != 0u) break;

                        const int shaftBranch = branchBlockState(pool, curIdx, nx, landFeetY, nz);
                        const bool shaftBlocked = (shaftBranch > 0) || (shaftBranch == 0 && blocksBodyPassage(shaftP));

                        if (!shaftBlocked && (shaftP.flags & VF_WATER) != 0u) {
                            EdgeAction act = topClear;
                            act.kind = MacroMoveKind::DESCEND_FALL;
                            act.needsPhysics = 1;
                            const double cost = ActionCosts::WALK_OFF_BLOCK_COST +
                                ActionCosts::distanceToTicks(static_cast<double>(drop)) +
                                ActionCosts::CENTER_AFTER_FALL_COST + topBreakCost;
                            relax(curIdx, nx, landFeetY, nz, cost, act);
                            break;
                        }

                        const VoxelPhysicsProps belowShaft = world.getProps(nx, landFeetY - 1, nz);
                        const int belowBranch = branchBlockState(pool, curIdx, nx, landFeetY - 1, nz);
                        const bool belowSolid = (belowBranch > 0) || (belowBranch == 0 && canStandOnFloor(belowShaft));
                        const bool belowUnsafe = (belowBranch == 0) &&
                            ((belowShaft.flags & (VF_LAVA | VF_HAZARD_LETHAL | VF_POWDER_SNOW)) != 0u);

                        if (shaftBlocked) {
                            // Safe 1-block staircase break-on-descend (Baritone MovementDescend)
                            if (drop == 1 && shaftBranch == 0 && !belowUnsafe && belowSolid) {
                                EdgeAction digAct = topClear;
                                const double cFoot = passageBreakCost(world, cfg, pool, curIdx, nx, landFeetY, nz, digAct);
                                if (cFoot >= 0.0) {
                                    digAct.kind = MacroMoveKind::DESCEND_FALL;
                                    digAct.needsPhysics = 0;
                                    const double cost = ActionCosts::WALK_OFF_BLOCK_COST +
                                        ActionCosts::distanceToTicks(1.0) +
                                        ActionCosts::CENTER_AFTER_FALL_COST + topBreakCost + cFoot;
                                    relax(curIdx, nx, landFeetY, nz, cost, digAct);
                                }
                            }
                            break; // hit solid before landing
                        }

                        if (belowUnsafe) break;

                        if (belowSolid) {
                            const bool isSlime = (belowBranch == 0) && ((belowShaft.flags & VF_SLIME) != 0u);
                            // MLG waterlog guard: require a full placeable cube below (slabs/stairs waterlog
                            // instead of placing water at landFeetY) and a replaceable/empty landing cell.
                            const bool canClickBelow = (belowBranch > 0) ||
                                (belowBranch == 0 &&
                                 static_cast<VoxelShapeType>(belowShaft.shapeType) == VoxelShapeType::FULL_CUBE &&
                                 (belowShaft.flags & VF_CAN_PLACE_AGAINST) != 0u);
                            const bool landingEmptyForWater =
                                (shaftBranch < 0) ||
                                (shaftBranch == 0 &&
                                 static_cast<VoxelShapeType>(shaftP.shapeType) == VoxelShapeType::EMPTY &&
                                 (shaftP.flags & (VF_LAVA | VF_HAZARD_LETHAL)) == 0u &&
                                 ((shaftP.flags & VF_REPLACEABLE) != 0u || shaftP.flags == 0u));
                            const bool validMlg = canWaterMlg && drop <= MAX_WATER_BUCKET_DROP &&
                                canClickBelow && landingEmptyForWater &&
                                !refusals.isRefused(nx, landFeetY, nz, nowMs) &&
                                nx >= cfg.worldBorderMinX && nx <= cfg.worldBorderMaxX &&
                                nz >= cfg.worldBorderMinZ && nz <= cfg.worldBorderMaxZ;
                            if (drop <= cfg.maxFallNoWater || isSlime || validMlg) {
                                EdgeAction act = topClear;
                                const bool usedMlg = (drop > cfg.maxFallNoWater && !isSlime && validMlg);
                                act.kind = (isSlime && drop > 3) ? MacroMoveKind::SLIME_BOUNCE : MacroMoveKind::DESCEND_FALL;
                                act.needsPhysics = (drop > 1 || isSlime || usedMlg) ? 1 : 0;
                                double cost = ActionCosts::WALK_OFF_BLOCK_COST +
                                    ActionCosts::distanceToTicks(static_cast<double>(drop)) +
                                    ActionCosts::CENTER_AFTER_FALL_COST + topBreakCost;
                                if (usedMlg) {
                                    cost += ActionCosts::PLACE_ONE_BLOCK_COST * static_cast<double>(cfg.placeCostMultiplier);
                                }
                                relax(curIdx, nx, landFeetY, nz, cost, act);
                            }
                            break;
                        }
                    }
                }
            }

            // 1d. Parkour 1..3 air-block jump (flat) or 1..2 (+1Y): Baritone MovementParkour's limits and distance
            // costs, but the jump surcharge is Tungsten's ActionCosts::JUMP_PENALTY (6.5), not Baritone's jumpPenalty (2)
            if (cfg.allowParkour && cfg.allowSprint && pool[curIdx].crawling == 0u) {
                const VoxelPhysicsProps srcFloor = world.getProps(cx, cy - 1, cz);
                const bool hasTakeoff = branchPlacedAt(pool, curIdx, cx, cy - 1, cz) || canStandOnFloor(srcFloor);
                const bool headJumpClear = !blocksBodyPassage(world.getProps(cx, cy + 2, cz)) &&
                                           !isHazardAt(world, cx, cy + 2, cz, cfg.canSwimLava);
                const bool runUp = hasStraightRunUp(world, pool[curIdx], dx, dz, cfg.canSwimLava);
                const bool soulSandTakeoff = (srcFloor.flags & VF_SOUL_SAND) != 0u;
                const int32_t maxFlatGap = soulSandTakeoff ? MAX_SOUL_SAND_JUMP_GAP
                                                           : (runUp ? MAX_JUMP_GAP : MAX_JUMP_GAP - 1);
                const int32_t maxAscendGap = soulSandTakeoff ? MAX_SOUL_SAND_JUMP_GAP
                                                             : (runUp ? MAX_ASCEND_JUMP_GAP : MAX_ASCEND_JUMP_GAP - 1);
                if (hasTakeoff && headJumpClear) {
                    bool corridorClear = true;
                    for (int32_t gap = 1; gap <= std::max(maxFlatGap, maxAscendGap) && corridorClear; ++gap) {
                        const int32_t gx = cx + dx * gap;
                        const int32_t gz = cz + dz * gap;
                        if (!chunkLoadedAt(gx, gz)) {
                            corridorClear = false;
                            break;
                        }
                        // Gap cell must be open air at feet, head, and jump-arc apex (cy + 2), and not over lava!
                        if (blocksBodyPassage(world.getProps(gx, cy, gz)) ||
                            blocksBodyPassage(world.getProps(gx, cy + 1, gz)) ||
                            blocksBodyPassage(world.getProps(gx, cy + 2, gz)) ||
                            (world.getProps(gx, cy, gz).flags & VF_WATER) != 0u ||
                            lethalColumn(world, gx, cy, gz, cfg.canSwimLava)) {
                            corridorClear = false;
                            break;
                        }
                        // Ensure there is actually a gap (not walkable ground on gap == 1)
                        if (gap == 1 && canStandOnFloor(world.getProps(gx, cy - 1, gz))) {
                            corridorClear = false;
                            break;
                        }

                        const int32_t lx = cx + dx * (gap + 1);
                        const int32_t lz = cz + dz * (gap + 1);
                        if (!chunkLoadedAt(lx, lz)) break;
                        // Flat landing at (lx, cy, lz)
                        if (gap <= maxFlatGap &&
                            !blocksBodyPassage(world.getProps(lx, cy, lz)) &&
                            !blocksBodyPassage(world.getProps(lx, cy + 1, lz)) &&
                            !blocksBodyPassage(world.getProps(lx, cy + 2, lz)) &&
                            !isHazardAt(world, lx, cy, lz, cfg.canSwimLava) &&
                            !isHazardAt(world, lx, cy + 1, lz, cfg.canSwimLava) &&
                            canStandOnFloor(world.getProps(lx, cy - 1, lz))) {
                            EdgeAction act{};
                            act.kind = MacroMoveKind::PARKOUR;
                            act.needsPhysics = 1;
                            const double cost = parkourJumpCost(gap + 1) + ActionCosts::JUMP_PENALTY;
                            relax(curIdx, lx, cy, lz, cost, act);
                        }
                        // +1Y ascending parkour (Baritone: i <= 3, cost i * SPRINT, plus Tungsten's JUMP_PENALTY)
                        if (gap <= maxAscendGap &&
                            canAscendOntoFloor(world.getProps(lx, cy, lz)) &&
                            !blocksBodyPassage(world.getProps(lx, cy + 1, lz)) &&
                            !blocksBodyPassage(world.getProps(lx, cy + 2, lz)) &&
                            !isHazardAt(world, lx, cy + 1, lz, cfg.canSwimLava) &&
                            !isHazardAt(world, lx, cy + 2, lz, cfg.canSwimLava)) {
                            EdgeAction act{};
                            act.kind = MacroMoveKind::PARKOUR;
                            act.needsPhysics = 1;
                            const double cost = ActionCosts::SPRINT_ONE_BLOCK_COST * static_cast<double>(gap + 1) +
                                ActionCosts::JUMP_PENALTY;
                            relax(curIdx, lx, cy + 1, lz, cost, act);
                        }
                    }
                }
            }
        }

        // 2. DIAGONAL TRAVERSE (4 corners — checks corner clip & lava/magma under both corners per Baritone MovementDiagonal:158-162)
        for (const auto& diag : DIAGONALS) {
            const int32_t dx = diag[0];
            const int32_t dz = diag[1];
            const int32_t nx = cx + dx;
            const int32_t nz = cz + dz;
            if (!chunkLoadedAt(nx, nz) ||
                !chunkLoadedAt(cx + dx, cz) ||
                !chunkLoadedAt(cx, cz + dz)) continue;

            auto cellBlockedBranch = [&](int32_t bx, int32_t by, int32_t bz) noexcept -> bool {
                const int bs = branchBlockState(pool, curIdx, bx, by, bz);
                if (bs > 0) return true;
                if (bs < 0) return false;
                return blocksBodyPassage(world.getProps(bx, by, bz));
            };
            if (cellBlockedBranch(nx, cy, nz) || cellBlockedBranch(nx, cy + 1, nz)) continue;
            const int destFloorBranch = branchBlockState(pool, curIdx, nx, cy - 1, nz);
            const VoxelPhysicsProps destFloor = world.getProps(nx, cy - 1, nz);
            if (!(destFloorBranch > 0 || (destFloorBranch == 0 && canStandOnFloor(destFloor)))) continue;
            if (lethalColumn(world, nx, cy, nz, cfg.canSwimLava)) continue;

            // Both corner columns must be open & non-lethal (RouteHazards.java:24, 185-188)
            const bool corner1Open = !cellBlockedBranch(cx + dx, cy, cz) &&
                                     !cellBlockedBranch(cx + dx, cy + 1, cz) &&
                                     !lethalColumn(world, cx + dx, cy, cz, cfg.canSwimLava);
            const bool corner2Open = !cellBlockedBranch(cx, cy, cz + dz) &&
                                     !cellBlockedBranch(cx, cy + 1, cz + dz) &&
                                     !lethalColumn(world, cx, cy, cz + dz, cfg.canSwimLava);
            if (!corner1Open || !corner2Open) continue;

            EdgeAction act{};
            act.kind = MacroMoveKind::DIAGONAL;
            const bool inWater = (world.getProps(cx, cy, cz).flags & VF_WATER) != 0u ||
                                 (world.getProps(nx, cy, nz).flags & VF_WATER) != 0u;
            act.needsPhysics = inWater ? 1 : 0;
            const double stepCost = inWater
                ? ActionCosts::WALK_ONE_IN_WATER_COST
                : diagonalLandCost(world.getProps(cx, cy - 1, cz), destFloor, cfg.allowSprint);
            relax(curIdx, nx, cy, nz, stepCost * SQRT2_D, act);
        }

        // 3. PILLAR / LADDER UP (+1Y in same column — enforces G82 thin-carpet clear & stance gate, FastPlanner.java:1678-1770)
        if (curChunkLoaded && pool[curIdx].crawling == 0u) {
            const VoxelPhysicsProps curFeetP = world.getProps(cx, cy, cz);
            const VoxelPhysicsProps above1P  = world.getProps(cx, cy + 1, cz);
            const VoxelPhysicsProps above2P  = world.getProps(cx, cy + 2, cz);
            if ((curFeetP.flags & VF_CLIMBABLE) != 0u && !blocksBodyPassage(above2P) &&
                !isHazardAt(world, cx, cy + 2, cz, cfg.canSwimLava)) {
                EdgeAction act{};
                act.kind = MacroMoveKind::ASCEND;
                act.needsPhysics = 1;
                relax(curIdx, cx, cy + 1, cz, ActionCosts::LADDER_UP_ONE_COST, act);
            } else if ((curFeetP.flags & VF_WATER) != 0u && !blocksBodyPassage(above2P) &&
                       !isHazardAt(world, cx, cy + 2, cz, cfg.canSwimLava)) {
                EdgeAction act{};
                act.kind = MacroMoveKind::SWIM_DIVE;
                act.needsPhysics = 1;
                relax(curIdx, cx, cy + 1, cz, ActionCosts::WALK_ONE_IN_WATER_COST, act);
            } else if (cfg.allowPlace && cfg.hasThrowaway) {
                // G82 rule 1: refuse pillar if standing > TOWER_SUPPORT_TOL (0.2) below cell base
                // (Baritone MovementPillar.java:156-158, unionclef FastPlanner.java:1689-1692)
                bool stanceValid = true;
                if (curIdx == 0 && cfg.startFeetY < static_cast<double>(cy) - TOWER_SUPPORT_TOL) {
                    stanceValid = false;
                } else {
                    const bool placedBelow = branchPlacedAt(pool, curIdx, cx, cy - 1, cz);
                    const VoxelPhysicsProps floorBelow = world.getProps(cx, cy - 1, cz);
                    if (!placedBelow) {
                        if (!canStandOnFloor(floorBelow)) stanceValid = false;
                        else if (voxelCollisionHeight(floorBelow) < 1.0f - static_cast<float>(TOWER_SUPPORT_TOL)) {
                            // Bottom slab (0.5) below puts feet 0.5 below cy!
                            stanceValid = false;
                        }
                    }
                }

                if (stanceValid && !isHazardAt(world, cx, cy + 2, cz, cfg.canSwimLava)) {
                    EdgeAction act{};
                    act.kind = MacroMoveKind::PILLAR;
                    act.needsPhysics = 0;
                    double clearTicks = 0.0;
                    bool feetClearOk = true;
                    bool clearedFeet = false;

                    // G82 rule 2: thin non-replaceable block in feet cell (e.g. moss carpet, snow layers)
                    // must be broken BEFORE placing into (cx, cy, cz) (Baritone MovementPillar.java:258-266).
                    const float feetH = voxelCollisionHeight(curFeetP);
                    if (feetH > 0.0f) {
                        if (feetH > 0.5f) {
                            feetClearOk = false;
                        } else if ((curFeetP.flags & VF_REPLACEABLE) == 0u) {
                            if (!canBreakBlock(world, cx, cy, cz, cfg.allowBreak)) {
                                feetClearOk = false;
                            } else {
                                act.addBreak(cx, cy, cz);
                                clearTicks += static_cast<double>(curFeetP.breakTicks) * cfg.breakCostMultiplier;
                                clearedFeet = true;
                            }
                        }
                    }

                    // Head+1 cell at (cx, cy + 2, cz) must also be clear or mined
                    if (feetClearOk && blocksBodyPassage(above2P)) {
                        const double head2Break = passageBreakCost(world, cfg, pool, curIdx, cx, cy + 2, cz, act);
                        if (head2Break < 0.0) feetClearOk = false;
                        else clearTicks += head2Break;
                    }
                    if (feetClearOk && blocksBodyPassage(above1P)) {
                        const double head1Break = passageBreakCost(world, cfg, pool, curIdx, cx, cy + 1, cz, act);
                        if (head1Break < 0.0) feetClearOk = false;
                        else clearTicks += head1Break;
                    }

                    if (feetClearOk && canPlaceAt(world, refusals, cfg, pool, curIdx, cx, cy, cz, clearedFeet, nowMs, &act)) {
                        act.setPlace(cx, cy, cz);
                        const double cost = jumpCost +
                            ActionCosts::PLACE_ONE_BLOCK_COST * static_cast<double>(cfg.placeCostMultiplier) +
                            clearTicks;
                        relax(curIdx, cx, cy + 1, cz, cost, act);
                    }
                }
            }
        }

        // 4. DOWNWARD DIG / LADDER DOWN (-1Y in same column — Baritone MovementDownward + BreakRules.holdsLavaBack)
        if (curChunkLoaded && cy - 1 >= world.minY() + 1) {
            const VoxelPhysicsProps below1 = world.getProps(cx, cy - 1, cz);
            const VoxelPhysicsProps below2 = world.getProps(cx, cy - 2, cz);
            if ((below1.flags & VF_CLIMBABLE) != 0u) {
                EdgeAction act{};
                act.kind = MacroMoveKind::DESCEND_FALL;
                act.needsPhysics = 1;
                relax(curIdx, cx, cy - 1, cz, ActionCosts::LADDER_DOWN_ONE_COST, act);
            } else if ((below1.flags & VF_WATER) != 0u && !lethalColumn(world, cx, cy - 1, cz, cfg.canSwimLava)) {
                EdgeAction act{};
                act.kind = MacroMoveKind::SWIM_DIVE;
                act.needsPhysics = 1;
                relax(curIdx, cx, cy - 1, cz, ActionCosts::WALK_ONE_IN_WATER_COST, act);
            } else if (blocksBodyPassage(below1) && canStandOnFloor(below2) &&
                       canBreakBlock(world, cx, cy - 1, cz, cfg.allowBreak)) {
                EdgeAction act{};
                act.kind = MacroMoveKind::DOWNWARD;
                act.needsPhysics = 0;
                act.addBreak(cx, cy - 1, cz);
                const double cost = static_cast<double>(below1.breakTicks) * cfg.breakCostMultiplier +
                                    ActionCosts::distanceToTicks(1.0);
                relax(curIdx, cx, cy - 1, cz, cost, act);
            }
        }
    }

    int32_t targetIdx = goalNodeIdx;
    if (targetIdx >= 0) {
        out.reachedGoal = true;
    } else {
        targetIdx = partial.pick(pool, 0);
        if (targetIdx >= 0) {
            out.usedPartial = true;
        }
    }

    if (targetIdx >= 0) {
        std::vector<MacroWaypoint> rev;
        int32_t cur = targetIdx;
        while (cur >= 0) {
            const PlanNode& n = pool[cur];
            MacroWaypoint wp{};
            wp.x = n.x; wp.y = n.y; wp.z = n.z;
            wp.kind = n.moveKind;
            wp.needsPhysics = n.needsPhysics;
            wp.toBreakCount = n.toBreakCount;
            wp.toPlaceCount = n.toPlaceCount;
            for (int b = 0; b < 3; ++b)
                for (int c = 0; c < 3; ++c)
                    wp.breakPos[b][c] = n.breakPos[b][c];
            for (int c = 0; c < 3; ++c) wp.placePos[c] = n.placePos[c];
            wp.cumulativeTicks = static_cast<float>(n.g);
            rev.push_back(wp);
            cur = n.parentIdx;
        }
        std::reverse(rev.begin(), rev.end());
        out.waypoints = std::move(rev);
    }

    out.elapsedMs = std::chrono::duration<float, std::milli>(std::chrono::steady_clock::now() - tStart).count();
    return out;
}

} // namespace frankenstein::tungsten
