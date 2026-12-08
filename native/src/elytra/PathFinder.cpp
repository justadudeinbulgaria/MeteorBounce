#include "PathFinder.hpp"
#include "../../include/elytra/ElytraPathfinder.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <deque>
#include <queue>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace frankenstein::elytra {
namespace {

constexpr int MAX_LOG = 4;                 // largest cube edge 16
constexpr size_t MAX_NODES = 1'000'000;    // node cap (~150-200 MB), treated like the timeout
constexpr int CHECK_INTERVAL = 1024;       // expansions between clock and cancel checks
constexpr int BFS_LIMIT = 50'000;          // cells a fallback walk may visit
constexpr int ESCAPE_REACH = 8;            // blocks a start without clearance may climb out through single cells
// Slightly inflated heuristic: plain A* floods large equal-cost regions between obstacles (about a
// million expansions for 2,000 blocks of pillars, 3 s); 1.1 needs a few thousand (5 ms) and still
// steers around unloaded chunks costed at Baritone's fakeChunkCost of 8. Larger values stop doing so.
constexpr double HEURISTIC_WEIGHT = 1.1;
constexpr int GOAL_COLUMN_SEARCH = 64;     // blocks up and down for a free cell when the goal is not one
constexpr int GOAL_BOX_SEARCH = 8;         // then this radius around it
constexpr size_t GOAL_FLOOD_LIMIT = 4096;  // cells a goal candidate's flood visits before its region counts as open

struct Cell {
    int x, y, z;
    bool operator==(const Cell& o) const { return x == o.x && y == o.y && z == o.z; }
};

int floorDiv(int a, int b) { return (a >= 0 ? a : a - b + 1) / b; }

struct Node {
    int x, y, z;      // cube corner
    int log;          // edge = 1 << log
    double g;
    int parent;
    bool closed;
};

class Search {
public:
    Search(Context& context, const PathRequest& request)
        : context_(context), r_(request), lock_(context.readLock()),
          topCell_(context.maxHeight() - (request.atLeastX4 ? 2 : 1)),
          deadline_(std::chrono::steady_clock::now() + std::chrono::milliseconds(std::max(request.timeoutMs, 1))),
          goal_{request.x2, request.y2, request.z2} {
        int minX, minZ, maxX, maxZ;
        context.loadedBoundsLocked(minX, minZ, maxX, maxZ);
        hasLoaded_ = minX <= maxX;
        loadedMinX_ = minX * 16.0;
        loadedMinZ_ = minZ * 16.0;
        loadedMaxX_ = maxX * 16.0 + 16.0;
        loadedMaxZ_ = maxZ * 16.0 + 16.0;
    }

    int32_t run(int64_t* out, int32_t capacity, int32_t* finished);

private:
    Context& context_;
    const PathRequest& r_;
    // Held for the whole search: chunk pointers cached below stay valid (Baritone's own lock excludes writers too)
    std::shared_lock<std::shared_mutex> lock_;
    const int topCell_;
    const std::chrono::steady_clock::time_point deadline_;
    /** The goal, moved to the nearest free cell when the requested one is not free */
    Cell goal_;
    /** Block-coordinate box around every loaded chunk; outside it everything is unloaded */
    bool hasLoaded_ = false;
    double loadedMinX_ = 0, loadedMinZ_ = 0, loadedMaxX_ = 0, loadedMaxZ_ = 0;
    std::unordered_map<int64_t, const uint8_t*> chunks_;
    std::unordered_map<uint64_t, bool> cubes_;
    std::vector<Node> nodes_;
    std::unordered_map<uint64_t, int> index_;

    const uint8_t* chunk(int cx, int cz) {
        const int64_t key = chunkKey(cx, cz);
        auto it = chunks_.find(key);
        if (it != chunks_.end()) return it->second;
        const uint8_t* c = context_.findLocked(cx, cz);
        chunks_.emplace(key, c);
        return c;
    }

    bool loaded(int x, int z) { return chunk(x >> 4, z >> 4) != nullptr; }

    bool blockSolid(int x, int y, int z) {
        if (y < 0 || y >= WORLD_HEIGHT) return false;
        const uint8_t* c = chunk(x >> 4, z >> 4);
        if (!c) return !r_.useAirIfNotLoaded;
        return chunkGet(c, x & 15, y, z & 15);
    }

    const double* zone(int i) const { return r_.zones + i * ZONE_FIELDS; }

    /** Some block of the box (inclusive bounds) lies in a forbidden zone */
    bool forbidden(int x0, int y0, int z0, int x1, int y1, int z1) const {
        for (int i = 0; i < r_.zoneCount; ++i) {
            const double* zn = zone(i);
            if (zn[8] < FORBIDDEN_FACTOR) continue;
            if (x1 < zn[1] || x0 > zn[4] || y1 < zn[2] || y0 > zn[5] || z1 < zn[3] || z0 > zn[6]) continue;
            if (zn[0] == 0) return true;
            // Sphere: the box block nearest the centre block is within the radius
            const double cx = std::floor((zn[1] + zn[4]) / 2), cy = std::floor((zn[2] + zn[5]) / 2),
                         cz = std::floor((zn[3] + zn[6]) / 2);
            const double dx = std::clamp(cx, double(x0), double(x1)) - cx, dy = std::clamp(cy, double(y0), double(y1)) - cy,
                         dz = std::clamp(cz, double(z0), double(z1)) - cz;
            if (dx * dx + dy * dy + dz * dz <= zn[7] * zn[7]) return true;
        }
        return false;
    }

    /** How much entering the block at (x, y, z) costs: the largest avoided zone, and low flight */
    double factorAt(int x, int y, int z) const {
        double factor = 1.0;
        for (int i = 0; i < r_.zoneCount; ++i) {
            const double* zn = zone(i);
            if (zn[8] >= FORBIDDEN_FACTOR || x < zn[1] || x > zn[4] || y < zn[2] || y > zn[5] || z < zn[3] || z > zn[6]) continue;
            if (zn[0] != 0) {
                const double dx = x - std::floor((zn[1] + zn[4]) / 2), dy = y - std::floor((zn[2] + zn[5]) / 2),
                             dz = z - std::floor((zn[3] + zn[6]) / 2);
                if (dx * dx + dy * dy + dz * dz > zn[7] * zn[7]) continue;
            }
            factor = std::max(factor, std::min(zn[8], MAX_ZONE_FACTOR));
        }
        if (y < r_.lowY) factor *= r_.lowFactor;
        return factor;
    }

    /** One cost throughout the cube: it crosses no avoided zone's edge and not the low-flight line */
    bool uniformCost(int x, int y, int z, int edge) const {
        if (y < r_.lowY && y + edge > r_.lowY && r_.lowFactor != 1.0) return false;
        for (int i = 0; i < r_.zoneCount; ++i) {
            const double* zn = zone(i);
            if (zn[8] >= FORBIDDEN_FACTOR) continue;
            const bool overlaps = x <= zn[4] && x + edge - 1 >= zn[1] && y <= zn[5] && y + edge - 1 >= zn[2] &&
                                  z <= zn[6] && z + edge - 1 >= zn[3];
            if (!overlaps) continue;
            const bool inside = zn[0] == 0 && x >= zn[1] && x + edge - 1 <= zn[4] && y >= zn[2] && y + edge - 1 <= zn[5] &&
                                z >= zn[3] && z + edge - 1 <= zn[6];
            if (!inside) return false;
        }
        return true;
    }

    /** Every block in the box (inclusive bounds) is air and outside forbidden zones */
    bool airBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (r_.zoneCount > 0 && forbidden(x0, y0, z0, x1, y1, z1)) return false;
        if (y1 < 0 || y0 >= WORLD_HEIGHT) return true;
        y0 = std::max(y0, 0);
        y1 = std::min(y1, WORLD_HEIGHT - 1);
        for (int cx = x0 >> 4; cx <= x1 >> 4; ++cx)
            for (int cz = z0 >> 4; cz <= z1 >> 4; ++cz) {
                const uint8_t* c = chunk(cx, cz);
                if (!c) {
                    if (!r_.useAirIfNotLoaded) return false;
                    continue;
                }
                const int lx0 = std::max(x0, cx * 16) - cx * 16, lx1 = std::min(x1, cx * 16 + 15) - cx * 16;
                const int lz0 = std::max(z0, cz * 16) - cz * 16, lz1 = std::min(z1, cz * 16 + 15) - cz * 16;
                const auto mask = static_cast<uint16_t>(((1u << (lx1 - lx0 + 1)) - 1) << lx0);
                for (int y = y0; y <= y1; ++y) {
                    const int section = y >> 4;
                    if (sectionMarked(c, section)) return false;
                    const uint8_t* bitmap = c + HEADER_BYTES + section * SECTION_BYTES;
                    for (int z = lz0; z <= lz1; ++z) {
                        const int byte = ((y & 15) << 5) | (z << 1);
                        const auto row = static_cast<uint16_t>(bitmap[byte] | bitmap[byte + 1] << 8);
                        if (row & mask) return false;
                    }
                }
            }
        return true;
    }

    bool cellFree(int x, int y, int z) {
        if (y < 0 || y > topCell_) return false;
        const int m = r_.atLeastX4 ? 1 : 0;
        const int g = r_.margin;
        return airBox(x - g, y - g, z - g, x + m + g, y + m + g, z + m + g);
    }

    static uint64_t cubeKey(int x, int y, int z, int log) {
        return (static_cast<uint64_t>(x) & 0x3FFFFFF) << 38 | (static_cast<uint64_t>(z) & 0x3FFFFFF) << 12 |
               (static_cast<uint64_t>(y) & 0x1FF) << 3 | static_cast<uint64_t>(log);
    }

    /** All cells of the aligned cube with corner (x, y, z) and edge 1 << log are free */
    bool cubeFree(int x, int y, int z, int log) {
        if (log == 0) return cellFree(x, y, z);
        const int edge = 1 << log;
        if (y < 0 || y + edge - 1 > topCell_) return false;
        const uint64_t key = cubeKey(x, y, z, log);
        auto it = cubes_.find(key);
        if (it != cubes_.end()) return it->second;
        const int m = r_.atLeastX4 ? 1 : 0;
        const int g = r_.margin;
        const bool free = uniformCost(x, y, z, edge) &&
                          airBox(x - g, y - g, z - g, x + edge - 1 + m + g, y + edge - 1 + m + g, z + edge - 1 + m + g);
        cubes_.emplace(key, free);
        return free;
    }

    /** Largest free aligned cube (edge at most 16) containing the cell, or log -1 */
    Node resolve(int x, int y, int z) {
        for (int log = MAX_LOG; log >= 0; --log) {
            const int edge = 1 << log;
            const int cx = floorDiv(x, edge) * edge, cy = floorDiv(y, edge) * edge, cz = floorDiv(z, edge) * edge;
            if (cubeFree(cx, cy, cz, log)) return {cx, cy, cz, log, 0, -1, false};
        }
        return {0, 0, 0, -1, 0, -1, false};
    }

    static double centre(int corner, int log) { return corner + (1 << log) / 2.0; }

    /** Share of the straight segment between two xz points that lies inside the loaded box (Liang-Barsky) */
    double insideLoadedShare(double ax, double az, double bx, double bz) const {
        if (!hasLoaded_) return 0.0;
        double t0 = 0.0, t1 = 1.0;
        const double d[2] = {bx - ax, bz - az}, p[2] = {ax, az};
        const double lo[2] = {loadedMinX_, loadedMinZ_}, hi[2] = {loadedMaxX_, loadedMaxZ_};
        for (int i = 0; i < 2; ++i) {
            if (std::fabs(d[i]) < 1e-12) {
                if (p[i] < lo[i] || p[i] > hi[i]) return 0.0;
                continue;
            }
            double ta = (lo[i] - p[i]) / d[i], tb = (hi[i] - p[i]) / d[i];
            if (ta > tb) std::swap(ta, tb);
            t0 = std::max(t0, ta);
            t1 = std::min(t1, tb);
            if (t0 >= t1) return 0.0;
        }
        return t1 - t0;
    }

    /**
     * Distance to the goal, with the part of the straight line that is certainly unloaded priced at
     * fakeChunkCost: otherwise every block flown through unloaded chunks costs eight times what the
     * estimate expects and the search floods everything it can reach.
     */
    double heuristic(const Node& n) const {
        const double cx = centre(n.x, n.log), cy = centre(n.y, n.log), cz = centre(n.z, n.log);
        const double gx = goal_.x + 0.5, gy = goal_.y + 0.5, gz = goal_.z + 0.5;
        const double dx = cx - gx, dy = cy - gy, dz = cz - gz;
        double distance = std::sqrt(dx * dx + dy * dy + dz * dz);
        if (r_.useAirIfNotLoaded && r_.fakeChunkCost > 1.0) {
            const double inside = insideLoadedShare(cx, cz, gx, gz);
            distance *= inside + (1.0 - inside) * r_.fakeChunkCost;
        }
        return HEURISTIC_WEIGHT * distance;
    }

    bool containsGoal(const Node& n) const {
        const int edge = 1 << n.log;
        return goal_.x >= n.x && goal_.x < n.x + edge && goal_.y >= n.y && goal_.y < n.y + edge && goal_.z >= n.z &&
               goal_.z < n.z + edge;
    }

    /**
     * Baritone flies to x/z goals at y 64, often inside terrain: move the goal to a free cell that
     * can be reached. False when the goal's column is loaded and no such cell exists, so the search
     * would only flood to its cap.
     */
    bool retargetGoal(const Cell& start) {
        if (cellFree(goal_.x, goal_.y, goal_.z)) return true;
        const bool known = loaded(goal_.x, goal_.z);
        if (known && !context_.hasCeiling() && skyGoal()) return true;
        if (reachableCandidate(start)) return true;
        // Nothing is known about an unloaded goal: keep heading toward it
        return !known;
    }

    /** No ceiling: the first free cell above the highest blocked cell of the goal column (sky access) */
    bool skyGoal() {
        if (!cellFree(goal_.x, topCell_, goal_.z)) return false;
        int y = topCell_;
        while (y > 0 && cellFree(goal_.x, y - 1, goal_.z)) --y;
        goal_.y = y;
        return true;
    }

    /** The nearest free cell in the goal column, then in a box around it, whose region is not sealed */
    bool reachableCandidate(const Cell& start) {
        std::vector<std::pair<int, Cell>> box;
        for (int dx = -GOAL_BOX_SEARCH; dx <= GOAL_BOX_SEARCH; ++dx)
            for (int dy = -GOAL_BOX_SEARCH; dy <= GOAL_BOX_SEARCH; ++dy)
                for (int dz = -GOAL_BOX_SEARCH; dz <= GOAL_BOX_SEARCH; ++dz)
                    box.push_back({dx * dx + dy * dy + dz * dz, {goal_.x + dx, goal_.y + dy, goal_.z + dz}});
        std::stable_sort(box.begin(), box.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
        std::vector<Cell> candidates;
        for (int dy = 1; dy <= GOAL_COLUMN_SEARCH; ++dy)
            for (int sign : {1, -1}) candidates.push_back({goal_.x, goal_.y + sign * dy, goal_.z});
        for (const auto& [d, c] : box) candidates.push_back(c);
        std::unordered_set<uint64_t> open, sealed;
        for (const Cell& c : candidates) {
            if (!cellFree(c.x, c.y, c.z)) continue;
            const uint64_t key = cubeKey(c.x, c.y, c.z, 0);
            if (sealed.count(key)) continue;
            if (open.count(key) || floodOpen(c, start, open, sealed)) {
                goal_ = c;
                return true;
            }
        }
        return false;
    }

    /**
     * Bounded face-connected flood through free cells from the candidate: open when it reaches the
     * start, an unloaded chunk or a known open cell, or visits GOAL_FLOOD_LIMIT cells. Its cells join
     * open or sealed.
     */
    bool floodOpen(const Cell& from, const Cell& start, std::unordered_set<uint64_t>& open,
                   std::unordered_set<uint64_t>& sealed) {
        static constexpr int FACES[6][3] = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        std::vector<Cell> visited{from};
        std::unordered_set<uint64_t> seen{cubeKey(from.x, from.y, from.z, 0)};
        bool reached = false;
        for (size_t i = 0; i < visited.size() && !reached; ++i) {
            const Cell c = visited[i];
            if (c == start || !loaded(c.x, c.z) || open.count(cubeKey(c.x, c.y, c.z, 0)) ||
                visited.size() >= GOAL_FLOOD_LIMIT) {
                reached = true;
                break;
            }
            for (const auto& f : FACES) {
                const Cell next{c.x + f[0], c.y + f[1], c.z + f[2]};
                const uint64_t key = cubeKey(next.x, next.y, next.z, 0);
                if (seen.count(key) || !cellFree(next.x, next.y, next.z)) continue;
                seen.insert(key);
                visited.push_back(next);
            }
        }
        auto& into = reached ? open : sealed;
        for (const Cell& c : visited) into.insert(cubeKey(c.x, c.y, c.z, 0));
        return reached;
    }

    bool stepAllowed(const Cell& from, const Cell& to) {
        if (!cellFree(to.x, to.y, to.z)) return false;
        const int dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        const int moving = (dx != 0) + (dy != 0) + (dz != 0);
        if (moving < 2) return true;
        for (int mask = 1; mask < 7; ++mask) {
            const int sx = (mask & 1) ? dx : 0, sy = (mask & 2) ? dy : 0, sz = (mask & 4) ? dz : 0;
            const int count = (sx != 0) + (sy != 0) + (sz != 0);
            if (count == 0 || count == moving) continue;
            if (!cellFree(from.x + sx, from.y + sy, from.z + sz)) return false;
        }
        return true;
    }

    using Entry = std::pair<double, int>;
    using OpenSet = std::priority_queue<Entry, std::vector<Entry>, std::greater<>>;

    /** Neighbour cubes found while expanding the current node */
    std::vector<Node> found_;

    /** The neighbour found this expansion that contains the cell, or nullptr */
    const Node* coveredByFound(int x, int y, int z) const {
        for (const Node& n : found_) {
            const int e = 1 << n.log;
            if (x >= n.x && x < n.x + e && y >= n.y && y < n.y + e && z >= n.z && z < n.z + e) return &n;
        }
        return nullptr;
    }

    void relax(int current, const Node& cur, Node next, OpenSet& open) {
        const double ddx = centre(next.x, next.log) - centre(cur.x, cur.log);
        const double ddy = centre(next.y, next.log) - centre(cur.y, cur.log);
        const double ddz = centre(next.z, next.log) - centre(cur.z, cur.log);
        const double dist = std::sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
        const double horiz = std::hypot(ddx, ddz);
        double cost = dist;
        // Asymmetric climb-vs-glide slope cost: climbing costs firework/airspeed energy (extra penalty on steep climbs),
        // while gentle downward glides incur zero surcharge and only near-vertical dives add a small safety margin.
        if (ddy > 0.0) {
            cost += ddy * 0.65;
            if (ddy > 0.75 * horiz) {
                cost += (ddy - 0.75 * horiz) * 0.55;
            }
        } else if (ddy < 0.0 && -ddy > 1.5 * horiz) {
            cost += (-ddy - 1.5 * horiz) * 0.15;
        }
        if (r_.zoneCount > 0 || r_.lowFactor != 1.0) {
            cost *= factorAt(static_cast<int>(std::floor(centre(next.x, next.log))),
                             static_cast<int>(std::floor(centre(next.y, next.log))),
                             static_cast<int>(std::floor(centre(next.z, next.log))));
        }
        if (!loaded(static_cast<int>(std::floor(centre(next.x, next.log))),
                    static_cast<int>(std::floor(centre(next.z, next.log))))) {
            cost *= r_.fakeChunkCost;
        }
        // Turn-radius penalty applied AFTER zone/fake-chunk multipliers so sharp turns are never
        // inflated 1000x/8x; modestly scaled by step distance and capped <= 1.5 to preserve optimality.
        if (cur.parent >= 0 && dist > 1e-6) {
            const Node& prev = nodes_[cur.parent];
            const double pdx = centre(cur.x, cur.log) - centre(prev.x, prev.log);
            const double pdy = centre(cur.y, cur.log) - centre(prev.y, prev.log);
            const double pdz = centre(cur.z, cur.log) - centre(prev.z, prev.log);
            const double pLen = std::sqrt(pdx * pdx + pdy * pdy + pdz * pdz);
            if (pLen > 1e-6) {
                const double cosTheta = std::clamp((pdx * ddx + pdy * ddy + pdz * ddz) / (pLen * dist), -1.0, 1.0);
                if (cosTheta < 0.98) {
                    cost += std::min(1.5, 0.25 * dist * (1.0 - cosTheta));
                }
            }
        }
        const double g = cur.g + cost;
        const uint64_t key = cubeKey(next.x, next.y, next.z, next.log);
        auto it = index_.find(key);
        if (it == index_.end()) {
            next.g = g;
            next.parent = current;
            nodes_.push_back(next);
            const int id = static_cast<int>(nodes_.size()) - 1;
            index_.emplace(key, id);
            open.emplace(g + heuristic(next), id);
        } else if (!nodes_[it->second].closed && g < nodes_[it->second].g) {
            Node& existing = nodes_[it->second];
            existing.g = g;
            existing.parent = current;
            open.emplace(g + heuristic(existing), it->second);
        }
    }

    bool walk(Cell& cur, const Cell& target, std::vector<Cell>& path, size_t capacity);
    bool bfsWalk(Cell& cur, const Cell& target, std::vector<Cell>& path, size_t capacity);
    bool escapeStart(Cell& start, std::vector<Cell>& route);
    bool nearestFreeStart(Cell& start);
};

bool Search::escapeStart(Cell& start, std::vector<Cell>& route) {
    // A crash landing can wedge the player between pillars, several blocks from any cell with
    // clearance: climb out through single free cells, face to face, so the path stays passable
    struct Visit { Cell cell; int parent; };
    std::vector<Visit> visits{{start, -1}};
    std::unordered_map<uint64_t, bool> seen{{cubeKey(start.x, start.y, start.z, 0), true}};
    std::deque<int> queue{0};
    static constexpr int FACES[6][3] = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    while (!queue.empty()) {
        const int i = queue.front();
        queue.pop_front();
        const Cell from = visits[i].cell;
        if (i > 0 && cellFree(from.x, from.y, from.z)) {
            // The feet themselves only when they are air (not roots or a snow layer packed as solid)
            for (int j = visits[i].parent; j > 0; j = visits[j].parent) route.push_back(visits[j].cell);
            if (airBox(start.x, start.y, start.z, start.x, start.y, start.z)) route.push_back(start);
            std::reverse(route.begin(), route.end());
            start = from;
            return true;
        }
        for (const auto& f : FACES) {
            const Cell next{from.x + f[0], from.y + f[1], from.z + f[2]};
            if (std::abs(next.x - start.x) > ESCAPE_REACH || std::abs(next.y - start.y) > ESCAPE_REACH ||
                std::abs(next.z - start.z) > ESCAPE_REACH || next.y < 0 || next.y > topCell_)
                continue;
            const uint64_t key = cubeKey(next.x, next.y, next.z, 0);
            if (seen.count(key) || !airBox(next.x, next.y, next.z, next.x, next.y, next.z)) continue;
            seen.emplace(key, true);
            visits.push_back({next, i});
            queue.push_back(static_cast<int>(visits.size()) - 1);
        }
    }
    return false;
}

bool Search::nearestFreeStart(Cell& start) {
    // Baritone passes the player's feet; with 2x2x2 clearance the cell itself may touch a wall
    double best = 1e9;
    Cell found{};
    for (int dx = -2; dx <= 2; ++dx)
        for (int dy = -2; dy <= 2; ++dy)
            for (int dz = -2; dz <= 2; ++dz) {
                const Cell c{start.x + dx, start.y + dy, start.z + dz};
                const double d = dx * dx + dy * dy + dz * dz;
                if (d < best && cellFree(c.x, c.y, c.z)) {
                    best = d;
                    found = c;
                }
            }
    if (best > 1e8) return false;
    start = found;
    return true;
}

bool Search::walk(Cell& cur, const Cell& target, std::vector<Cell>& path, size_t capacity) {
    while (!(cur == target)) {
        if (path.size() >= capacity) return false;
        const int sx = (target.x > cur.x) - (target.x < cur.x);
        const int sy = (target.y > cur.y) - (target.y < cur.y);
        const int sz = (target.z > cur.z) - (target.z < cur.z);
        bool moved = false;
        // Try the full diagonal first, then steps that move fewer axes
        static const int ORDER[7] = {7, 3, 5, 6, 1, 2, 4};
        for (int mask : ORDER) {
            const Cell next{cur.x + ((mask & 1) ? sx : 0), cur.y + ((mask & 2) ? sy : 0), cur.z + ((mask & 4) ? sz : 0)};
            if (next == cur) continue;
            if (stepAllowed(cur, next)) {
                cur = next;
                path.push_back(cur);
                moved = true;
                break;
            }
        }
        if (!moved) return bfsWalk(cur, target, path, capacity);
    }
    return true;
}

bool Search::bfsWalk(Cell& cur, const Cell& target, std::vector<Cell>& path, size_t capacity) {
    struct Visit { Cell cell; int parent; };
    std::vector<Visit> visits{{cur, -1}};
    std::unordered_map<uint64_t, bool> seen{{cubeKey(cur.x, cur.y, cur.z, 0), true}};
    std::deque<int> queue{0};
    int reached = -1;
    while (!queue.empty() && static_cast<int>(visits.size()) < BFS_LIMIT) {
        const int i = queue.front();
        queue.pop_front();
        if (visits[i].cell == target) {
            reached = i;
            break;
        }
        for (int dx = -1; dx <= 1; ++dx)
            for (int dy = -1; dy <= 1; ++dy)
                for (int dz = -1; dz <= 1; ++dz) {
                    if (!dx && !dy && !dz) continue;
                    const Cell from = visits[i].cell;
                    const Cell next{from.x + dx, from.y + dy, from.z + dz};
                    const uint64_t key = cubeKey(next.x, next.y, next.z, 0);
                    if (seen.count(key) || !stepAllowed(from, next)) continue;
                    seen.emplace(key, true);
                    visits.push_back({next, i});
                    queue.push_back(static_cast<int>(visits.size()) - 1);
                }
    }
    if (reached < 0) return false;
    std::vector<Cell> steps;
    for (int i = reached; visits[i].parent >= 0; i = visits[i].parent) steps.push_back(visits[i].cell);
    for (auto it = steps.rbegin(); it != steps.rend(); ++it) {
        if (path.size() >= capacity) return false;
        path.push_back(*it);
    }
    cur = target;
    return true;
}

int32_t Search::run(int64_t* out, int32_t capacity, int32_t* finished) {
    *finished = 0;
    if (context_.cancelRequested) return PATH_CANCELLED;
    if (capacity < 1) return PATH_NONE;

    // Baritone packs every non-air block (roots, vines, snow layers) as solid and passes the
    // player's feet, so a blocked start takes the nearest free cell, or else climbs out to one
    Cell start{r_.x1, r_.y1, r_.z1};
    std::vector<Cell> escape;
    if (!cellFree(start.x, start.y, start.z) && !nearestFreeStart(start) && !escapeStart(start, escape))
        return PATH_NONE;
    if (!retargetGoal(start)) return PATH_NONE;

    Node first = resolve(start.x, start.y, start.z);
    if (first.log < 0) return PATH_NONE;
    first.g = 0;
    nodes_.push_back(first);
    index_.emplace(cubeKey(first.x, first.y, first.z, first.log), 0);

    OpenSet open;
    open.emplace(heuristic(first), 0);

    int best = 0;
    double bestH = heuristic(first);
    int goal = -1;
    long expansions = 0;

    while (!open.empty()) {
        const int current = open.top().second;
        open.pop();
        if (nodes_[current].closed) continue;
        nodes_[current].closed = true;
        const Node cur = nodes_[current];

        const double h = heuristic(cur);
        if (h < bestH) {
            bestH = h;
            best = current;
        }
        if (containsGoal(cur)) {
            goal = current;
            break;
        }
        if (nodes_.size() >= MAX_NODES) break;
        if (++expansions % CHECK_INTERVAL == 0) {
            if (context_.cancelRequested) return PATH_CANCELLED;
            if (std::chrono::steady_clock::now() >= deadline_) break;
        }

        found_.clear();
        const int edge = 1 << cur.log;
        for (int dx = -1; dx <= 1; ++dx)
            for (int dy = -1; dy <= 1; ++dy)
                for (int dz = -1; dz <= 1; ++dz) {
                    if (!dx && !dy && !dz) continue;
                    // Every cell along this face, edge or corner, so openings anywhere on it are found
                    auto span = [&](int corner, int d, int& from, int& to) {
                        if (d < 0) { from = to = corner - 1; }
                        else if (d > 0) { from = to = corner + edge; }
                        else { from = corner; to = corner + edge - 1; }
                    };
                    int x0, x1, y0, y1, z0, z1;
                    span(cur.x, dx, x0, x1);
                    span(cur.y, dy, y0, y1);
                    span(cur.z, dz, z0, z1);
                    for (int px = x0; px <= x1; ++px)
                        for (int py = y0; py <= y1; ++py)
                            for (int pz = z0; pz <= z1; ++pz) {
                                if (const Node* covering = coveredByFound(px, py, pz)) {
                                    pz = std::max(pz, covering->z + (1 << covering->log) - 1);  // skip its span
                                    continue;
                                }
                                const Cell p{px, py, pz};
                                const Cell inside{std::clamp(px, cur.x, cur.x + edge - 1), std::clamp(py, cur.y, cur.y + edge - 1),
                                                  std::clamp(pz, cur.z, cur.z + edge - 1)};
                                if (!stepAllowed(inside, p)) continue;
                                Node next = resolve(px, py, pz);
                                if (next.log < 0) continue;
                                found_.push_back(next);
                                relax(current, cur, next, open);
                            }
                }
    }

    const int last = goal >= 0 ? goal : best;
    // No node closer to the goal than the start: Baritone treats null as "nothing more to fly"
    if (goal < 0 && last == 0) return PATH_NONE;

    std::vector<int> chain;
    for (int i = last; i >= 0; i = nodes_[i].parent) chain.push_back(i);
    std::reverse(chain.begin(), chain.end());

    const size_t cap = static_cast<size_t>(capacity);
    // A start without clearance begins at the nearby free cell (at most 2 blocks away) that the search
    // started from, or, wedged in deeper, with the climb out
    std::vector<Cell> path(escape);
    path.push_back(start);
    Cell cur = start;
    bool complete = true;
    for (size_t i = 1; i < chain.size() && complete; ++i) {
        const Node& n = nodes_[chain[i]];
        const int edge = 1 << n.log;
        const Cell target{std::clamp(cur.x, n.x, n.x + edge - 1), std::clamp(cur.y, n.y, n.y + edge - 1),
                          std::clamp(cur.z, n.z, n.z + edge - 1)};
        complete = walk(cur, target, path, cap);
    }
    if (complete && goal >= 0) complete = walk(cur, goal_, path, cap);

    *finished = (complete && goal >= 0) ? 1 : 0;
    // A lone start position leads nowhere; returning it made Baritone ask again forever
    if (path.size() < 2 && !*finished) return PATH_NONE;
    const size_t count = std::min(path.size(), cap);
    for (size_t i = 0; i < count; ++i) out[i] = packPosition(path[i].x, path[i].y, path[i].z);
    return static_cast<int32_t>(count);
}

}  // namespace

int32_t findPath(Context& context, const PathRequest& request, int64_t* out, int32_t capacity, int32_t* finished) {
    Search search(context, request);
    return search.run(out, capacity, finished);
}

}  // namespace frankenstein::elytra

extern "C" {

FRANKEN_EXPORT int32_t elytra_path_find(int64_t ctx, int32_t x1, int32_t y1, int32_t z1, int32_t x2, int32_t y2,
                                        int32_t z2, int32_t atLeastX4, int32_t timeoutMs,
                                        int32_t useAirIfChunkNotLoaded, double fakeChunkCost, int64_t* outPacked,
                                        int32_t capacity, int32_t* outFinished) {
    if (!ctx || !outPacked || !outFinished) return frankenstein::elytra::PATH_NONE;
    const frankenstein::elytra::PathRequest request{x1, y1, z1, x2, y2, z2, atLeastX4 != 0, timeoutMs,
                                                   useAirIfChunkNotLoaded != 0, std::max(fakeChunkCost, 1.0)};
    return frankenstein::elytra::findPath(*reinterpret_cast<frankenstein::elytra::Context*>(ctx), request, outPacked,
                                          capacity, outFinished);
}

FRANKEN_EXPORT int32_t elytra_path_find_ex(int64_t ctx, int32_t x1, int32_t y1, int32_t z1, int32_t x2, int32_t y2,
                                           int32_t z2, int32_t margin, int32_t timeoutMs,
                                           int32_t useAirIfChunkNotLoaded, double fakeChunkCost, const double* zones,
                                           int32_t zoneCount, int32_t lowY, double lowFactor, int64_t* outPacked,
                                           int32_t capacity, int32_t* outFinished) {
    if (!ctx || !outPacked || !outFinished || (zoneCount > 0 && !zones)) return frankenstein::elytra::PATH_NONE;
    frankenstein::elytra::PathRequest request{x1, y1, z1, x2, y2, z2, true, timeoutMs, useAirIfChunkNotLoaded != 0,
                                              std::max(fakeChunkCost, 1.0)};
    request.margin = std::max(margin, 0);
    request.zones = zones;
    request.zoneCount = std::max(zoneCount, 0);
    request.lowY = lowY;
    request.lowFactor = std::max(lowFactor, 1.0);
    return frankenstein::elytra::findPath(*reinterpret_cast<frankenstein::elytra::Context*>(ctx), request, outPacked,
                                          capacity, outFinished);
}

FRANKEN_EXPORT int32_t elytra_cancel(int64_t ctx) {
    if (ctx) reinterpret_cast<frankenstein::elytra::Context*>(ctx)->cancelRequested = true;
    return 1;
}

}  // extern "C"
