#include "../../include/tungsten/WorldMirror.hpp"
#include <cstdlib>
#include <cstring>
#include <algorithm>
#include <atomic>
#include <functional>
#include <mutex>

#if defined(_WIN32)
#include <malloc.h>
#endif

namespace frankenstein::tungsten {

namespace {
std::atomic<uint64_t> gNextMirrorEpoch{1};

uint16_t* allocAlignedSlab() {
#if defined(_WIN32)
    void* ptr = _aligned_malloc(TUNGSTEN_SLAB_BYTES, TUNGSTEN_PAGE_ALIGNMENT);
    if (!ptr) return nullptr;
#else
    void* ptr = nullptr;
    if (posix_memalign(&ptr, TUNGSTEN_PAGE_ALIGNMENT, TUNGSTEN_SLAB_BYTES) != 0 || !ptr) {
        return nullptr;
    }
#endif
    std::memset(ptr, 0, TUNGSTEN_SLAB_BYTES);
    return static_cast<uint16_t*>(ptr);
}

void freeAlignedSlab(uint16_t* ptr) {
    if (!ptr) return;
#if defined(_WIN32)
    _aligned_free(ptr);
#else
    std::free(ptr);
#endif
}
} // namespace

WorldMirror::WorldMirror(int32_t minY, int32_t height)
    : minY_(minY),
      height_(std::clamp(height, 16, TUNGSTEN_MAX_SECTIONS_PER_CHUNK * 16)),
      sectionsPerChunk_(height_ / 16),
      mirrorEpoch_(gNextMirrorEpoch.fetch_add(1, std::memory_order_relaxed)) {
    archetypes_[0] = VoxelPhysicsProps{};
    archetypes_[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    archetypes_[0].slipperiness = 0.6f;
    archetypes_[0].velMulXZ = 1.0f;
    archetypes_[0].velMulY = 1.0f;
    archetypes_[0].breakTicks = 0.0f;
    archetypeCount_ = 1;
}

WorldMirror::~WorldMirror() {
    for (uint16_t* slab : slabs_) {
        freeAlignedSlab(slab);
    }
}

void WorldMirror::setArchetypeTable(const VoxelPhysicsProps* table, uint32_t count) {
    if (!table || count == 0) return;
    std::unique_lock<std::shared_mutex> lock(mutex_);
    const uint32_t clamped = std::min<uint32_t>(count, TUNGSTEN_MAX_ARCHETYPES);
    std::memcpy(archetypes_.data(), table, static_cast<size_t>(clamped) * sizeof(VoxelPhysicsProps));
    archetypeCount_ = clamped;
}

uint32_t WorldMirror::archetypeCount() const noexcept {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    return archetypeCount_;
}

uint32_t WorldMirror::allocateSlotLocked() {
    if (!freeHandles_.empty()) {
        std::pop_heap(freeHandles_.begin(), freeHandles_.end(), std::greater<uint32_t>{});
        const uint32_t handle = freeHandles_.back();
        freeHandles_.pop_back();
        const uint32_t slabIdx = (handle - 1u) >> 6;
        ++slabLiveCounts_[slabIdx];
        uint16_t* dst = slotPtrLocked(handle);
        std::memset(dst, 0, TUNGSTEN_SECTION_BYTES);
        return handle;
    }
    if (slabs_.empty() || nextSlotInBackSlab_ >= TUNGSTEN_SECTIONS_PER_SLAB) {
        uint16_t* slab = allocAlignedSlab();
        if (!slab) return 0;
        slabs_.push_back(slab);
        slabLiveCounts_.push_back(0u);
        nextSlotInBackSlab_ = 0;
    }
    const uint32_t slabIdx = static_cast<uint32_t>(slabs_.size() - 1);
    const uint32_t slot = nextSlotInBackSlab_++;
    ++slabLiveCounts_[slabIdx];
    const uint32_t globalSlot = (slabIdx << 6) | slot;
    return globalSlot + 1u;
}

void WorldMirror::freeSlotLocked(uint32_t handle) {
    if (handle == 0) return;
    const uint32_t slabIdx = (handle - 1u) >> 6;
    if (slabIdx < slabLiveCounts_.size() && slabLiveCounts_[slabIdx] > 0u) {
        --slabLiveCounts_[slabIdx];
    }
    freeHandles_.push_back(handle);
    std::push_heap(freeHandles_.begin(), freeHandles_.end(), std::greater<uint32_t>{});
}

void WorldMirror::trimTrailingEmptySlabsLocked() {
    bool freedAny = false;
    while (!slabs_.empty() && slabLiveCounts_.back() == 0u) {
        freeAlignedSlab(slabs_.back());
        slabs_.pop_back();
        slabLiveCounts_.pop_back();
        freedAny = true;
    }
    if (!freedAny) return;
    const uint32_t remainingSlabs = static_cast<uint32_t>(slabs_.size());
    nextSlotInBackSlab_ = (remainingSlabs == 0u) ? 0u : static_cast<uint32_t>(TUNGSTEN_SECTIONS_PER_SLAB);
    freeHandles_.erase(
        std::remove_if(freeHandles_.begin(), freeHandles_.end(),
                       [remainingSlabs](uint32_t h) { return ((h - 1u) >> 6) >= remainingSlabs; }),
        freeHandles_.end());
    std::make_heap(freeHandles_.begin(), freeHandles_.end(), std::greater<uint32_t>{});
    mirrorEpoch_ = gNextMirrorEpoch.fetch_add(1, std::memory_order_relaxed);
}

void WorldMirror::compactHighSlabsLocked(uint32_t maxSlabs) {
    trimTrailingEmptySlabsLocked();
    if (slabs_.size() <= maxSlabs) return;
    if (freeHandles_.empty() || ((freeHandles_.front() - 1u) >> 6) >= maxSlabs) return;

    for (auto& kv : chunks_) {
        for (int32_t s = 0; s < sectionsPerChunk_; ++s) {
            uint32_t& h = kv.second.sectionHandles[static_cast<size_t>(s)];
            if (h == 0u) continue;
            if (((h - 1u) >> 6) < maxSlabs) continue;
            if (freeHandles_.empty() || ((freeHandles_.front() - 1u) >> 6) >= maxSlabs) {
                trimTrailingEmptySlabsLocked();
                return;
            }
            std::pop_heap(freeHandles_.begin(), freeHandles_.end(), std::greater<uint32_t>{});
            const uint32_t dstH = freeHandles_.back();
            freeHandles_.pop_back();
            ++slabLiveCounts_[(dstH - 1u) >> 6];
            std::memcpy(slotPtrLocked(dstH), slotPtrLocked(h), TUNGSTEN_SECTION_BYTES);
            const uint32_t oldH = h;
            h = dstH;
            freeSlotLocked(oldH);
        }
    }
    trimTrailingEmptySlabsLocked();
}

uint16_t* WorldMirror::slotPtrLocked(uint32_t handle) noexcept {
    if (handle == 0) return nullptr;
    const uint32_t globalSlot = handle - 1u;
    const uint32_t slabIdx = globalSlot >> 6;
    const uint32_t slot = globalSlot & 63u;
    return slabs_[slabIdx] + static_cast<size_t>(slot) * TUNGSTEN_SECTION_VOXELS;
}

const uint16_t* WorldMirror::slotPtrLocked(uint32_t handle) const noexcept {
    if (handle == 0) return nullptr;
    const uint32_t globalSlot = handle - 1u;
    const uint32_t slabIdx = globalSlot >> 6;
    const uint32_t slot = globalSlot & 63u;
    return slabs_[slabIdx] + static_cast<size_t>(slot) * TUNGSTEN_SECTION_VOXELS;
}

void WorldMirror::putSection(int32_t chunkX, int32_t chunkZ, int32_t sectionIndex, const uint16_t* ids4096) {
    if (!ids4096 || sectionIndex < 0 || sectionIndex >= sectionsPerChunk_) return;

    bool allZero = true;
    for (size_t i = 0; i < TUNGSTEN_SECTION_VOXELS; ++i) {
        if (ids4096[i] != 0) {
            allZero = false;
            break;
        }
    }

    std::unique_lock<std::shared_mutex> lock(mutex_);
    recordEditLocked(chunkX * 16, minY_ + sectionIndex * 16, chunkZ * 16, chunkX * 16 + 15, minY_ + sectionIndex * 16 + 15, chunkZ * 16 + 15);
    auto& entry = chunks_[chunkKey(chunkX, chunkZ)];
    uint32_t& handle = entry.sectionHandles[static_cast<size_t>(sectionIndex)];

    if (allZero) {
        if (handle != 0) {
            freeSlotLocked(handle);
            handle = 0;
            compactHighSlabsLocked();
        }
        return;
    }

    if (handle == 0) {
        handle = allocateSlotLocked();
        if (handle == 0) return;
    }
    std::memcpy(slotPtrLocked(handle), ids4096, TUNGSTEN_SECTION_BYTES);
}

void WorldMirror::setBlock(int32_t x, int32_t y, int32_t z, uint16_t id) {
    if (y < minY_ || y >= minY_ + height_) return;
    const int32_t cx = x >> 4;
    const int32_t cz = z >> 4;
    const int32_t sec = (y - minY_) >> 4;
    const size_t voxel = static_cast<size_t>((((y - minY_) & 15) << 8) | ((z & 15) << 4) | (x & 15));

    std::unique_lock<std::shared_mutex> lock(mutex_);
    recordEditLocked(x, y, z, x, y, z);
    auto& entry = chunks_[chunkKey(cx, cz)];
    uint32_t& handle = entry.sectionHandles[static_cast<size_t>(sec)];
    if (handle == 0) {
        if (id == 0) return;
        handle = allocateSlotLocked();
        if (handle == 0) return;
    }
    slotPtrLocked(handle)[voxel] = id;
}

void WorldMirror::unloadChunk(int32_t chunkX, int32_t chunkZ) {
    std::unique_lock<std::shared_mutex> lock(mutex_);
    recordEditLocked(chunkX * 16, minY_, chunkZ * 16, chunkX * 16 + 15, minY_ + height_ - 1, chunkZ * 16 + 15);
    auto it = chunks_.find(chunkKey(chunkX, chunkZ));
    if (it == chunks_.end()) return;
    for (int32_t s = 0; s < sectionsPerChunk_; ++s) {
        const uint32_t h = it->second.sectionHandles[static_cast<size_t>(s)];
        if (h != 0) freeSlotLocked(h);
    }
    chunks_.erase(it);
    compactHighSlabsLocked();
}

void WorldMirror::clear() {
    std::unique_lock<std::shared_mutex> lock(mutex_);
    editCount_ += EDIT_RING_SIZE + 1; // everything changed
    chunks_.clear();
    freeHandles_.clear();
    for (uint16_t* slab : slabs_) {
        freeAlignedSlab(slab);
    }
    slabs_.clear();
    slabLiveCounts_.clear();
    nextSlotInBackSlab_ = 0;
    mirrorEpoch_ = gNextMirrorEpoch.fetch_add(1, std::memory_order_relaxed);
}

uint16_t WorldMirror::getArchetype(int32_t x, int32_t y, int32_t z) const {
    if (y < minY_ || y >= minY_ + height_) return 0;
    const int32_t cx = x >> 4;
    const int32_t cz = z >> 4;
    const int32_t sec = (y - minY_) >> 4;
    const size_t voxel = static_cast<size_t>((((y - minY_) & 15) << 8) | ((z & 15) << 4) | (x & 15));

    std::shared_lock<std::shared_mutex> lock(mutex_);
    auto it = chunks_.find(chunkKey(cx, cz));
    if (it == chunks_.end()) return 0;
    const uint32_t handle = it->second.sectionHandles[static_cast<size_t>(sec)];
    if (handle == 0) return 0;
    return slotPtrLocked(handle)[voxel];
}

VoxelPhysicsProps WorldMirror::getProps(int32_t x, int32_t y, int32_t z) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    if (y < minY_ || y >= minY_ + height_) return archetypes_[0];
    const int32_t cx = x >> 4;
    const int32_t cz = z >> 4;
    const int32_t sec = (y - minY_) >> 4;
    const size_t voxel = static_cast<size_t>((((y - minY_) & 15) << 8) | ((z & 15) << 4) | (x & 15));

    uint16_t id = 0;
    auto it = chunks_.find(chunkKey(cx, cz));
    if (it != chunks_.end()) {
        const uint32_t handle = it->second.sectionHandles[static_cast<size_t>(sec)];
        if (handle != 0) {
            id = slotPtrLocked(handle)[voxel];
        }
    }
    if (id >= archetypeCount_) id = 0;
    return archetypes_[id];
}

bool WorldMirror::isChunkLoaded(int32_t chunkX, int32_t chunkZ) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    return chunks_.find(chunkKey(chunkX, chunkZ)) != chunks_.end();
}

size_t WorldMirror::slabCount() const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    return slabs_.size();
}

const uint16_t* WorldMirror::slabData(size_t slabIndex) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    if (slabIndex >= slabs_.size()) return nullptr;
    return slabs_[slabIndex];
}

uint64_t WorldMirror::mirrorEpoch() const noexcept {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    return mirrorEpoch_;
}

WorldViewPod WorldMirror::buildWindowPod(
    int32_t originX,
    int32_t originY,
    int32_t originZ,
    int32_t radiusChunks,
    std::vector<uint32_t>& outSectionHandles,
    std::vector<const uint16_t*>& outSlabPtrs
) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    const int32_t centerCx = originX >> 4;
    const int32_t centerCz = originZ >> 4;
    const int32_t r = std::max<int32_t>(1, radiusChunks);
    const int32_t minCx = centerCx - r;
    const int32_t minCz = centerCz - r;
    const int32_t side = 2 * r + 1;

    outSectionHandles.assign(static_cast<size_t>(side) * static_cast<size_t>(side) * static_cast<size_t>(sectionsPerChunk_), 0u);
    for (int32_t gz = 0; gz < side; ++gz) {
        for (int32_t gx = 0; gx < side; ++gx) {
            auto it = chunks_.find(chunkKey(minCx + gx, minCz + gz));
            if (it == chunks_.end()) continue;
            const size_t base = (static_cast<size_t>(gz) * static_cast<size_t>(side) + static_cast<size_t>(gx))
                              * static_cast<size_t>(sectionsPerChunk_);
            for (int32_t s = 0; s < sectionsPerChunk_; ++s) {
                outSectionHandles[base + static_cast<size_t>(s)] = it->second.sectionHandles[static_cast<size_t>(s)];
            }
        }
    }

    outSlabPtrs.resize(slabs_.size());
    for (size_t i = 0; i < slabs_.size(); ++i) {
        outSlabPtrs[i] = slabs_[i];
    }

    WorldViewPod pod{};
    pod.originX = originX;
    pod.originY = originY;
    pod.originZ = originZ;
    pod.minY = minY_;
    pod.height = height_;
    pod.minChunkX = minCx;
    pod.minChunkZ = minCz;
    pod.gridChunksX = side;
    pod.gridChunksZ = side;
    pod.sectionsPerChunk = sectionsPerChunk_;
    pod.archetypeCount = archetypeCount_;
    pod.windowSectionHandles = outSectionHandles.data();
    pod.slabPointers = outSlabPtrs.data();
    pod.slabCount = static_cast<uint32_t>(outSlabPtrs.size());
    pod.archetypes = archetypes_.data();
    pod.mirrorEpoch = mirrorEpoch_;
    return pod;
}

uint64_t WorldMirror::editVersion() const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    return editCount_;
}

void WorldMirror::recordEditLocked(int32_t minX, int32_t minY, int32_t minZ, int32_t maxX, int32_t maxY, int32_t maxZ) {
    ++editCount_;
    EditRecord& r = edits_[editCount_ % EDIT_RING_SIZE];
    r.seq = editCount_;
    r.minX = minX; r.minY = minY; r.minZ = minZ;
    r.maxX = maxX; r.maxY = maxY; r.maxZ = maxZ;
}

bool WorldMirror::changedSince(uint64_t version, int32_t minX, int32_t minY, int32_t minZ,
                               int32_t maxX, int32_t maxY, int32_t maxZ) const {
    std::shared_lock<std::shared_mutex> lock(mutex_);
    if (editCount_ <= version) return false;
    if (editCount_ - version > EDIT_RING_SIZE) return true;
    for (uint64_t seq = version + 1; seq <= editCount_; ++seq) {
        const EditRecord& r = edits_[seq % EDIT_RING_SIZE];
        if (r.seq != seq) return true;
        if (r.maxX >= minX && r.minX <= maxX && r.maxY >= minY && r.minY <= maxY && r.maxZ >= minZ && r.minZ <= maxZ) {
            return true;
        }
    }
    return false;
}

} // namespace frankenstein::tungsten
