#pragma once

#include <string_view>

namespace frankenstein::hotpoint {

enum class HotpointType : uint8_t {
    HEAD = 0,               // Top of bounding box / skull - critical headshots
    EYES = 1,               // Eye height level - standard look-target
    NECK = 2,               // Upper torso transition
    CHEST = 3,              // Mid-torso - highest cross-sectional hit probability
    PELVIS = 4,             // Center-of-mass / pivot point
    LEFT_SHOULDER = 5,      // Lateral flank left
    RIGHT_SHOULDER = 6,     // Lateral flank right
    LEFT_HAND = 7,          // Left extremity (shield / off-hand)
    RIGHT_HAND = 8,         // Right extremity (main weapon)
    LEFT_KNEE = 9,          // Lower quadrant left
    RIGHT_KNEE = 10,        // Lower quadrant right
    FEET = 11,              // Base of bounding box / ground anchor (for crystal aura/placements)
    CLOSEST_SURFACE = 12,   // Dynamically computed nearest point on visible box face
    GRID_SAMPLE = 13        // Sub-divided face perimeter sample
};

[[nodiscard]] constexpr std::string_view getHotpointTypeName(HotpointType type) noexcept {
    switch (type) {
        case HotpointType::HEAD: return "HEAD";
        case HotpointType::EYES: return "EYES";
        case HotpointType::NECK: return "NECK";
        case HotpointType::CHEST: return "CHEST";
        case HotpointType::PELVIS: return "PELVIS";
        case HotpointType::LEFT_SHOULDER: return "LEFT_SHOULDER";
        case HotpointType::RIGHT_SHOULDER: return "RIGHT_SHOULDER";
        case HotpointType::LEFT_HAND: return "LEFT_HAND";
        case HotpointType::RIGHT_HAND: return "RIGHT_HAND";
        case HotpointType::LEFT_KNEE: return "LEFT_KNEE";
        case HotpointType::RIGHT_KNEE: return "RIGHT_KNEE";
        case HotpointType::FEET: return "FEET";
        case HotpointType::CLOSEST_SURFACE: return "CLOSEST_SURFACE";
        case HotpointType::GRID_SAMPLE: return "GRID_SAMPLE";
    }
    return "UNKNOWN";
}

/**
 * Default strategic weight for hotpoint targeting prioritization.
 */
[[nodiscard]] constexpr float getDefaultHotpointWeight(HotpointType type) noexcept {
    switch (type) {
        case HotpointType::HEAD: return 1.35f;            // Preferred for crit damage / bows
        case HotpointType::CHEST: return 1.25f;           // High reliability
        case HotpointType::EYES: return 1.20f;            // Natural aim
        case HotpointType::PELVIS: return 1.10f;          // Center of mass
        case HotpointType::CLOSEST_SURFACE: return 1.15f; // Fast acquisition
        case HotpointType::NECK: return 1.05f;
        case HotpointType::LEFT_SHOULDER:
        case HotpointType::RIGHT_SHOULDER: return 0.95f;
        case HotpointType::LEFT_KNEE:
        case HotpointType::RIGHT_KNEE: return 0.90f;
        case HotpointType::LEFT_HAND:
        case HotpointType::RIGHT_HAND: return 0.85f;
        case HotpointType::FEET: return 0.80f;
        case HotpointType::GRID_SAMPLE: return 0.75f;
    }
    return 1.0f;
}

} // namespace frankenstein::hotpoint
