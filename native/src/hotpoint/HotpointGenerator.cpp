#include "../../include/hotpoint/HotpointGenerator.hpp"
#include <cmath>

namespace frankenstein::hotpoint {

std::vector<Hotpoint> HotpointGenerator::generate(
    const AABB& rawBox,
    const Vec3& eyesPos,
    double eyeHeight,
    const Vec3& velocity,
    double predictionTicks,
    GeneratorMode mode
) const {
    std::vector<Hotpoint> hotpoints;
    hotpoints.reserve(mode == GeneratorMode::AGGRESSIVE ? 32 : 14);

    // Apply linear velocity extrapolation
    AABB box = (predictionTicks > 0.0) ? rawBox.offset(velocity * predictionTicks) : rawBox;

    double minX = box.minX;
    double minY = box.minY;
    double minZ = box.minZ;
    double sizeX = box.getWidth();
    double sizeY = box.getHeight();
    double sizeZ = box.getDepth();

    auto makePoint = [&](double rx, double ry, double rz, HotpointType type, float customWeight = 0.0f) {
        Vec3 pos{minX + sizeX * rx, minY + sizeY * ry, minZ + sizeZ * rz};
        float w = (customWeight > 0.0f) ? customWeight : getDefaultHotpointWeight(type);
        hotpoints.emplace_back(pos, type, Vec3{rx, ry, rz}, w);
    };

    // 1. Essential Anatomical Core Points
    makePoint(0.50, 0.92, 0.50, HotpointType::HEAD);

    double eyeRatio = (sizeY > 0.01) ? std::clamp(eyeHeight / sizeY, 0.1, 0.98) : 0.85;
    makePoint(0.50, eyeRatio, 0.50, HotpointType::EYES);

    makePoint(0.50, 0.62, 0.50, HotpointType::CHEST);
    makePoint(0.50, 0.42, 0.50, HotpointType::PELVIS);

    // 2. Dynamic Closest Surface Point (Projected onto Box)
    Vec3 nearestOnBox = box.getNearestPoint(eyesPos);
    Vec3 relNearest{
        sizeX > 1e-6 ? (nearestOnBox.x - minX) / sizeX : 0.5,
        sizeY > 1e-6 ? (nearestOnBox.y - minY) / sizeY : 0.5,
        sizeZ > 1e-6 ? (nearestOnBox.z - minZ) / sizeZ : 0.5
    };
    hotpoints.emplace_back(nearestOnBox, HotpointType::CLOSEST_SURFACE, relNearest, getDefaultHotpointWeight(HotpointType::CLOSEST_SURFACE));

    if (mode == GeneratorMode::MINIMAL) {
        return hotpoints;
    }

    // 3. Extended Anatomical Skeletal Nodes (Standard & Aggressive)
    makePoint(0.50, 0.78, 0.50, HotpointType::NECK);
    makePoint(0.18, 0.74, 0.50, HotpointType::LEFT_SHOULDER);
    makePoint(0.82, 0.74, 0.50, HotpointType::RIGHT_SHOULDER);
    makePoint(0.12, 0.40, 0.50, HotpointType::LEFT_HAND);
    makePoint(0.88, 0.40, 0.50, HotpointType::RIGHT_HAND);
    makePoint(0.32, 0.22, 0.50, HotpointType::LEFT_KNEE);
    makePoint(0.68, 0.22, 0.50, HotpointType::RIGHT_KNEE);
    makePoint(0.50, 0.05, 0.50, HotpointType::FEET);

    if (mode == GeneratorMode::AGGRESSIVE) {
        // 4. Face Perimeters & Surface Grid Samples
        constexpr std::array<double, 3> gridP = {0.15, 0.50, 0.85};
        for (double gx : gridP) {
            for (double gz : gridP) {
                // Chest plane grid
                makePoint(gx, 0.62, gz, HotpointType::GRID_SAMPLE, 0.75f);
                // Lower torso plane grid
                makePoint(gx, 0.35, gz, HotpointType::GRID_SAMPLE, 0.70f);
            }
        }
    }

    return hotpoints;
}

std::vector<Vec3> HotpointGenerator::sampleVolumeGrid(const AABB& box, int subdivisions) const {
    std::vector<Vec3> points;
    if (subdivisions < 2) subdivisions = 2;
    points.reserve(subdivisions * subdivisions * subdivisions);

    double stepX = box.getWidth() / (subdivisions + 1);
    double stepY = box.getHeight() / (subdivisions + 1);
    double stepZ = box.getDepth() / (subdivisions + 1);

    for (int x = 1; x <= subdivisions; ++x) {
        for (int y = 1; y <= subdivisions; ++y) {
            for (int z = 1; z <= subdivisions; ++z) {
                points.emplace_back(
                    box.minX + x * stepX,
                    box.minY + y * stepY,
                    box.minZ + z * stepZ
                );
            }
        }
    }
    return points;
}

std::vector<Vec3> HotpointGenerator::sampleVisibleFaces(const AABB& box, const Vec3& eyesPos, int samplesPerFace) const {
    std::vector<Vec3> points;
    points.reserve(samplesPerFace * 3);

    // Determine facing directions towards eyes
    Vec3 center = box.getCenter();
    Vec3 toEyes = eyesPos - center;

    if (toEyes.y > 0) points.push_back(box.getFaceCenter(math::Direction::UP));
    if (toEyes.y < 0) points.push_back(box.getFaceCenter(math::Direction::DOWN));
    if (toEyes.z < 0) points.push_back(box.getFaceCenter(math::Direction::NORTH));
    if (toEyes.z > 0) points.push_back(box.getFaceCenter(math::Direction::SOUTH));
    if (toEyes.x < 0) points.push_back(box.getFaceCenter(math::Direction::WEST));
    if (toEyes.x > 0) points.push_back(box.getFaceCenter(math::Direction::EAST));

    return points;
}

} // namespace frankenstein::hotpoint
