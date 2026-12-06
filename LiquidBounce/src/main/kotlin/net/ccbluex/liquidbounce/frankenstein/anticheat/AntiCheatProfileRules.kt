/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */

package net.ccbluex.liquidbounce.frankenstein.anticheat

/**
 * Declarative sub-mode adaptation rule targeting a [net.ccbluex.liquidbounce.config.types.group.ModeValueGroup].
 */
data class ModeRule(
    val moduleName: String,
    val groupPath: String,
    val targetMode: String,
    val strictnessStepDownMode: String? = null,
    val reason: String = ""
)

/**
 * Declarative upper-bound cap on a floating-point module value.
 */
data class NumericCapRule(
    val moduleName: String,
    val valuePath: String,
    val maxFloat: Float,
    val stepDownFloat: Float? = null,
    val reason: String = ""
)

/**
 * Declarative boolean override targeting a boolean setting or toggleable sub-group.
 */
data class BoolRule(
    val moduleName: String,
    val valuePath: String,
    val targetValue: Boolean,
    val reason: String = ""
)

/**
 * Rotation and Approach C packet hygiene recommendations for a profile x strictness pair.
 */
data class ProfileHygienePolicy(
    val humanRotations: Boolean,
    val rotationJitter: Float,
    val applyRotationOverrides: Boolean = true,
    val recommendedHygiene: Set<HygieneRule> = emptySet(),
    val strictGcdRotations: Boolean = false,
    val legacySwingOrder: Boolean = false,
    val timerCeiling: Float = AntiCheatProfileRules.UNCAPPED_TIMER
)

/**
 * Complete declarative adaptation plan mapping `(AntiCheatProfile, AdaptStrictness)` to
 * module mode rules, value caps, boolean guards, conservative disables, and hygiene policy.
 */
data class ProfileAdaptationPlan(
    val profile: AntiCheatProfile,
    val strictness: AdaptStrictness,
    val modeOverrides: List<ModeRule> = emptyList(),
    val valueCaps: List<NumericCapRule> = emptyList(),
    val boolOverrides: List<BoolRule> = emptyList(),
    val disableOnConservative: Set<String> = emptySet(),
    val hygiene: ProfileHygienePolicy = ProfileHygienePolicy(
        humanRotations = false,
        rotationJitter = 0.05f,
        applyRotationOverrides = false
    )
) {
    val humanRotations: Boolean
        get() = hygiene.humanRotations

    val rotationJitter: Float
        get() = hygiene.rotationJitter

    val recommendedHygiene: Set<HygieneRule>
        get() = hygiene.recommendedHygiene

    val strictGcdRotations: Boolean
        get() = hygiene.strictGcdRotations

    val legacySwingOrder: Boolean
        get() = hygiene.legacySwingOrder

    val timerCeiling: Float
        get() = hygiene.timerCeiling
}

/**
 * Pure Kotlin declarative adaptation rule table verified against LiquidBounce's real
 * module names, nested group/value paths, and mode tags.
 */
object AntiCheatProfileRules {

    const val UNCAPPED_TIMER: Float = 20.0f

    internal val allHygieneRules: Set<HygieneRule> = setOf(
        HygieneRule.DEDUP_SLOT,
        HygieneRule.ROTATION_SANITIZER,
        HygieneRule.ACTION_ORDER_GUARD,
        HygieneRule.SETBACK_SETTLE,
        HygieneRule.TIMER_BUDGET_GUARD
    )

    internal val strictConservativeDisables: Set<String> = setOf("Fly", "Timer", "LiquidWalk", "LongJump")
    internal val standardConservativeDisables: Set<String> = setOf("Fly", "Timer", "LongJump")

    /**
     * Returns the declarative [ProfileAdaptationPlan] for the given [profile] and [strictness].
     */
    fun planFor(profile: AntiCheatProfile, strictness: AdaptStrictness): ProfileAdaptationPlan = when (profile) {
        AntiCheatProfile.GRIM_AC -> grimPlan(strictness)
        AntiCheatProfile.NCP -> ncpPlan(strictness)
        AntiCheatProfile.ANARCHY_STRICT -> anarchyStrictPlan(strictness)
        AntiCheatProfile.VULCAN -> vulcanPlan(strictness)
        AntiCheatProfile.POLAR, AntiCheatProfile.INTAVE -> polarOrIntavePlan(profile, strictness)
        AntiCheatProfile.MATRIX -> ExtendedProfilePlans.matrixPlan(strictness)
        AntiCheatProfile.KARHU -> ExtendedProfilePlans.karhuPlan(strictness)
        AntiCheatProfile.SPARTAN -> ExtendedProfilePlans.spartanPlan(strictness)
        AntiCheatProfile.VERUS -> ExtendedProfilePlans.verusPlan(strictness)
        AntiCheatProfile.HYPIXEL -> ExtendedProfilePlans.hypixelPlan(strictness)
        AntiCheatProfile.VANILLA, AntiCheatProfile.UNKNOWN, AntiCheatProfile.AUTO -> passivePlan(profile, strictness)
    }

    internal fun timerCaps(maxFloat: Float, stepDownFloat: Float?, reason: String): List<NumericCapRule> = listOf(
        NumericCapRule(
            moduleName = "Timer",
            valuePath = "Mode.Classic.Speed",
            maxFloat = maxFloat,
            stepDownFloat = stepDownFloat,
            reason = reason
        ),
        NumericCapRule(
            moduleName = "Timer",
            valuePath = "Mode.Pulse.BoostSpeed",
            maxFloat = maxFloat,
            stepDownFloat = stepDownFloat,
            reason = reason
        ),
        NumericCapRule(
            moduleName = "Timer",
            valuePath = "Mode.Boost.BoostSpeed",
            maxFloat = maxFloat,
            stepDownFloat = stepDownFloat,
            reason = reason
        ),
        NumericCapRule(
            moduleName = "Scaffold",
            valuePath = "Timer",
            maxFloat = maxFloat,
            stepDownFloat = stepDownFloat,
            reason = reason
        )
    )

    private fun passivePlan(profile: AntiCheatProfile, strictness: AdaptStrictness): ProfileAdaptationPlan =
        ProfileAdaptationPlan(
            profile = profile,
            strictness = strictness,
            hygiene = ProfileHygienePolicy(
                humanRotations = false,
                rotationJitter = 0.05f,
                applyRotationOverrides = false,
                recommendedHygiene = setOf(HygieneRule.DEDUP_SLOT, HygieneRule.SETBACK_SETTLE),
                strictGcdRotations = false,
                legacySwingOrder = false,
                timerCeiling = UNCAPPED_TIMER
            )
        )

    private fun grimPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val reason = "GrimAC simulation compliance"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.GRIM_AC,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule("Velocity", "Mode", "Grim2371", strictnessStepDownMode = "JumpReset", reason = reason),
                ModeRule("NoSlow", "Blocking.Choice", "Grim2371", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoSlow", "Consume.Mode", "Grim2371", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoSlow", "Bow.Choice", "Grim2371", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoFall", "Mode", "Grim2371-1.9+", strictnessStepDownMode = "MLG", reason = reason),
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "GrimCollide",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("Fly", "Mode", "Grim2859-V", reason = reason),
                ModeRule("Scaffold", "Tower", "None", reason = reason)
            ),
            valueCaps = timerCaps(maxFloat = 1.0f, stepDownFloat = null, reason = "GrimAC timer check"),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep modern swing order on GrimAC"),
                BoolRule("NoSlow", "Sneaking", false, reason = "Avoid GrimAC sneak simulation flags")
            ),
            disableOnConservative = strictConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = if (isConservative) 0.08f else 0.06f,
                applyRotationOverrides = true,
                recommendedHygiene = allHygieneRules,
                strictGcdRotations = true,
                legacySwingOrder = false,
                timerCeiling = 1.0f
            )
        )
    }

    private fun ncpPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val isLoose = strictness == AdaptStrictness.ANARCHY_LOOSE
        val timerCeiling = when (strictness) {
            AdaptStrictness.CONSERVATIVE -> 1.0f
            AdaptStrictness.BALANCED -> 1.08f
            AdaptStrictness.ANARCHY_LOOSE -> 1.15f
        }
        val reason = "NoCheatPlus compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.NCP,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isLoose) "NCP" else "LegitHop",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("LiquidWalk", "Mode", "NoCheatPlus", reason = reason),
                ModeRule("Fly", "Mode", "NcpClip", reason = reason),
                ModeRule(
                    moduleName = "NoFall",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "MLG" else "Packet",
                    strictnessStepDownMode = "MLG",
                    reason = reason
                ),
                ModeRule(
                    moduleName = "Velocity",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "JumpReset" else "Reduce",
                    strictnessStepDownMode = "JumpReset",
                    reason = reason
                )
            ),
            valueCaps = timerCaps(
                maxFloat = timerCeiling,
                stepDownFloat = if (timerCeiling > 1.0f) 1.0f else null,
                reason = "NCP timer budget"
            ),
            boolOverrides = listOf(BoolRule("Scaffold", "AutoSpeed", false, reason = reason)),
            disableOnConservative = standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = strictness != AdaptStrictness.ANARCHY_LOOSE,
                rotationJitter = 0.04f,
                applyRotationOverrides = true,
                recommendedHygiene = setOf(
                    HygieneRule.DEDUP_SLOT,
                    HygieneRule.ACTION_ORDER_GUARD,
                    HygieneRule.SETBACK_SETTLE,
                    HygieneRule.TIMER_BUDGET_GUARD
                ),
                strictGcdRotations = false,
                legacySwingOrder = true,
                timerCeiling = timerCeiling
            )
        )
    }

    private fun anarchyStrictPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val timerCeiling = when (strictness) {
            AdaptStrictness.CONSERVATIVE -> 1.0f
            AdaptStrictness.BALANCED -> 1.02f
            AdaptStrictness.ANARCHY_LOOSE -> 1.08f
        }
        val reason = "Anarchy Strict (Grim + NCP hybrid)"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.ANARCHY_STRICT,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule("Velocity", "Mode", "Grim2371", strictnessStepDownMode = "JumpReset", reason = reason),
                ModeRule("NoSlow", "Blocking.Choice", "Grim2371", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoSlow", "Consume.Mode", "Grim2371", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoSlow", "Bow.Choice", "Grim2371", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoFall", "Mode", "Grim2371-1.9+", strictnessStepDownMode = "MLG", reason = reason),
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "GrimCollide",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("LiquidWalk", "Mode", "NoCheatPlus", reason = reason),
                ModeRule("Fly", "Mode", "Grim2859-V", reason = reason)
            ),
            valueCaps = timerCaps(
                maxFloat = timerCeiling,
                stepDownFloat = if (timerCeiling > 1.0f) 1.0f else null,
                reason = "Anarchy Strict timer cap"
            ),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep modern swing order on Anarchy Strict"),
                BoolRule("NoSlow", "Sneaking", false, reason = "Avoid GrimAC sneak simulation flags")
            ),
            disableOnConservative = standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.05f,
                applyRotationOverrides = true,
                recommendedHygiene = allHygieneRules,
                strictGcdRotations = true,
                legacySwingOrder = false,
                timerCeiling = timerCeiling
            )
        )
    }

    private fun vulcanPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val timerCeiling = when (strictness) {
            AdaptStrictness.CONSERVATIVE -> 1.0f
            AdaptStrictness.BALANCED -> 1.02f
            AdaptStrictness.ANARCHY_LOOSE -> 1.05f
        }
        val reason = "Vulcan compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.VULCAN,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "Vulcan288",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("Fly", "Mode", "Vulcan286-113", strictnessStepDownMode = "Vulcan277", reason = reason),
                ModeRule("LiquidWalk", "Mode", "Vulcan291", reason = reason),
                ModeRule("NoFall", "Mode", "Vulcan277", strictnessStepDownMode = "MLG", reason = reason),
                ModeRule("Scaffold", "Tower", "Vulcan", strictnessStepDownMode = "None", reason = reason),
                ModeRule(
                    moduleName = "Velocity",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "JumpReset" else "Reduce",
                    strictnessStepDownMode = "JumpReset",
                    reason = reason
                )
            ),
            valueCaps = timerCaps(
                maxFloat = timerCeiling,
                stepDownFloat = if (timerCeiling > 1.0f) 1.0f else null,
                reason = "Vulcan timer cap"
            ),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep modern swing order on Vulcan")
            ),
            disableOnConservative = standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.06f,
                applyRotationOverrides = true,
                recommendedHygiene = allHygieneRules,
                strictGcdRotations = true,
                legacySwingOrder = false,
                timerCeiling = timerCeiling
            )
        )
    }

    private fun polarOrIntavePlan(
        profile: AntiCheatProfile,
        strictness: AdaptStrictness
    ): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val isPolar = profile == AntiCheatProfile.POLAR
        val reason = "${profile.displayName} strict compliance"
        val velocityTarget = if (isPolar || isConservative) "JumpReset" else "Intave"
        return ProfileAdaptationPlan(
            profile = profile,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule("Velocity", "Mode", velocityTarget, strictnessStepDownMode = "JumpReset", reason = reason),
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "Intave14",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("NoSlow", "Blocking.Choice", "Intave14", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoSlow", "Consume.Mode", "Intave14", strictnessStepDownMode = "None", reason = reason),
                ModeRule("NoFall", "Mode", "MLG", reason = reason),
                ModeRule("Scaffold", "Tower", "None", reason = reason)
            ),
            valueCaps = timerCaps(maxFloat = 1.0f, stepDownFloat = null, reason = "${profile.displayName} timer cap"),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep modern swing order on ${profile.displayName}")
            ),
            disableOnConservative = if (isPolar) strictConservativeDisables + "Speed" else strictConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.08f,
                applyRotationOverrides = true,
                recommendedHygiene = allHygieneRules,
                strictGcdRotations = true,
                legacySwingOrder = false,
                timerCeiling = 1.0f
            )
        )
    }
}

private object ExtendedProfilePlans {

    private val matrixHygiene: Set<HygieneRule> = setOf(
        HygieneRule.DEDUP_SLOT,
        HygieneRule.ROTATION_SANITIZER,
        HygieneRule.SETBACK_SETTLE,
        HygieneRule.TIMER_BUDGET_GUARD
    )

    private val basicHygiene: Set<HygieneRule> = setOf(
        HygieneRule.DEDUP_SLOT,
        HygieneRule.SETBACK_SETTLE,
        HygieneRule.TIMER_BUDGET_GUARD
    )

    fun matrixPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val ceiling = timerByStrictness(strictness, balanced = 1.02f, loose = 1.05f)
        val reason = "Matrix compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.MATRIX,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "Matrix7",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule(
                    moduleName = "Velocity",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "JumpReset" else "Reduce",
                    strictnessStepDownMode = "JumpReset",
                    reason = reason
                ),
                ModeRule("NoFall", "Mode", "MLG", reason = reason),
                ModeRule("Scaffold", "Tower", "None", reason = reason)
            ),
            valueCaps = AntiCheatProfileRules.timerCaps(
                maxFloat = ceiling,
                stepDownFloat = if (ceiling > 1.0f) 1.0f else null,
                reason = "Matrix timer cap"
            ),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep modern swing order on Matrix")
            ),
            disableOnConservative = AntiCheatProfileRules.standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.06f,
                applyRotationOverrides = true,
                recommendedHygiene = matrixHygiene,
                strictGcdRotations = true,
                legacySwingOrder = false,
                timerCeiling = ceiling
            )
        )
    }

    fun karhuPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val ceiling = timerByStrictness(strictness, balanced = 1.02f, loose = 1.05f)
        val reason = "Karhu compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.KARHU,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule("Scaffold", "Tower", "Karhu", strictnessStepDownMode = "None", reason = reason),
                ModeRule("Velocity", "Mode", "JumpReset", reason = reason),
                ModeRule("Speed", "Mode", "LegitHop", reason = reason),
                ModeRule("NoFall", "Mode", "MLG", reason = reason)
            ),
            valueCaps = AntiCheatProfileRules.timerCaps(
                maxFloat = ceiling,
                stepDownFloat = if (ceiling > 1.0f) 1.0f else null,
                reason = "Karhu timer cap"
            ),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep modern swing order on Karhu")
            ),
            disableOnConservative = AntiCheatProfileRules.standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.06f,
                applyRotationOverrides = true,
                recommendedHygiene = AntiCheatProfileRules.allHygieneRules,
                strictGcdRotations = true,
                legacySwingOrder = false,
                timerCeiling = ceiling
            )
        )
    }

    fun spartanPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val isLoose = strictness == AdaptStrictness.ANARCHY_LOOSE
        val ceiling = timerByStrictness(strictness, balanced = 1.05f, loose = 1.10f)
        val reason = "Spartan compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.SPARTAN,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "Spartan-4.0.4.3",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("Fly", "Mode", "Spartan524", reason = reason),
                ModeRule(
                    moduleName = "NoFall",
                    groupPath = "Mode",
                    targetMode = if (isLoose) "Spartan524Flag" else "MLG",
                    strictnessStepDownMode = "MLG",
                    reason = reason
                ),
                ModeRule("Velocity", "Mode", "Reduce", strictnessStepDownMode = "JumpReset", reason = reason)
            ),
            valueCaps = AntiCheatProfileRules.timerCaps(
                maxFloat = ceiling,
                stepDownFloat = if (ceiling > 1.0f) 1.0f else null,
                reason = "Spartan timer cap"
            ),
            boolOverrides = listOf(BoolRule("Scaffold", "AutoSpeed", false, reason = reason)),
            disableOnConservative = AntiCheatProfileRules.standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.05f,
                applyRotationOverrides = true,
                recommendedHygiene = basicHygiene,
                strictGcdRotations = false,
                legacySwingOrder = false,
                timerCeiling = ceiling
            )
        )
    }

    fun verusPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val ceiling = timerByStrictness(strictness, balanced = 1.08f, loose = 1.15f)
        val reason = "Verus compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.VERUS,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "VerusB3882",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("Fly", "Mode", "VerusB3896Flat", strictnessStepDownMode = "VerusB3896Damage", reason = reason),
                ModeRule("LiquidWalk", "Mode", "VerusB3901", reason = reason),
                ModeRule("NoFall", "Mode", "Verus", strictnessStepDownMode = "MLG", reason = reason),
                ModeRule("Velocity", "Mode", "Reduce", strictnessStepDownMode = "JumpReset", reason = reason)
            ),
            valueCaps = AntiCheatProfileRules.timerCaps(
                maxFloat = ceiling,
                stepDownFloat = if (ceiling > 1.0f) 1.0f else null,
                reason = "Verus timer cap"
            ),
            boolOverrides = listOf(BoolRule("Scaffold", "AutoSpeed", false, reason = reason)),
            disableOnConservative = AntiCheatProfileRules.standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.04f,
                applyRotationOverrides = true,
                recommendedHygiene = basicHygiene,
                strictGcdRotations = false,
                legacySwingOrder = false,
                timerCeiling = ceiling
            )
        )
    }

    fun hypixelPlan(strictness: AdaptStrictness): ProfileAdaptationPlan {
        val isConservative = strictness == AdaptStrictness.CONSERVATIVE
        val ceiling = timerByStrictness(strictness, balanced = 1.0f, loose = 1.02f)
        val reason = "Watchdog compatibility"
        return ProfileAdaptationPlan(
            profile = AntiCheatProfile.HYPIXEL,
            strictness = strictness,
            modeOverrides = listOf(
                ModeRule(
                    moduleName = "Speed",
                    groupPath = "Mode",
                    targetMode = if (isConservative) "LegitHop" else "HypixelLowHop",
                    strictnessStepDownMode = "LegitHop",
                    reason = reason
                ),
                ModeRule("Velocity", "Mode", "Hypixel", strictnessStepDownMode = "JumpReset", reason = reason),
                ModeRule("NoFall", "Mode", "Hypixel", strictnessStepDownMode = "MLG", reason = reason),
                ModeRule("Fly", "Mode", "Hypixel", reason = reason),
                ModeRule("Scaffold", "Tower", "Hypixel", strictnessStepDownMode = "None", reason = reason)
            ),
            valueCaps = AntiCheatProfileRules.timerCaps(
                maxFloat = ceiling,
                stepDownFloat = if (ceiling > 1.0f) 1.0f else null,
                reason = "Watchdog timer cap"
            ),
            boolOverrides = listOf(
                BoolRule("Scaffold", "AutoSpeed", false, reason = reason),
                BoolRule("Disabler", "SwingOrder", false, reason = "Keep standard swing order on Hypixel")
            ),
            disableOnConservative = AntiCheatProfileRules.standardConservativeDisables,
            hygiene = ProfileHygienePolicy(
                humanRotations = true,
                rotationJitter = 0.06f,
                applyRotationOverrides = true,
                recommendedHygiene = matrixHygiene,
                strictGcdRotations = false,
                legacySwingOrder = false,
                timerCeiling = ceiling
            )
        )
    }

    private fun timerByStrictness(strictness: AdaptStrictness, balanced: Float, loose: Float): Float =
        when (strictness) {
            AdaptStrictness.CONSERVATIVE -> 1.0f
            AdaptStrictness.BALANCED -> balanced
            AdaptStrictness.ANARCHY_LOOSE -> loose
        }
}
