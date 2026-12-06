#!/usr/bin/env python3
"""
generate_functions_poster.py — Reusable In-Game Function & Origin Poster Generator
==================================================================================

Captures a complete visual catalog of all MeteorBounce / Frankenstein functions
(714+ client modules across 18 categories, 24 autonomous pilot & native C++20 SIMD
subsystems, 18 command suites, and 98 cross-engine Multi-Deploy interconnect families)
with their engine origins directly from the Minecraft OpenGL framebuffer.

How it works:
  1. Temporarily injects `FrankensteinPosterScreen.kt` and a `POST /api/v1/client/game/poster`
     endpoint into `ScreenshotFunctions.kt`.
  2. Compiles the client (`./gradlew compileKotlin`) and launches Minecraft (`./launch_test.sh --skip-build --bridge`),
     waiting until all 456 Meteor and Wurst sandbox adapters are registered.
  3. Steps through the poster's virtual GUI height in exact `guiScaledHeight` increments,
     capturing native Retina OpenGL framebuffer slices (`Screenshot.takeScreenshot`).
  4. Seamlessly stitches the slices into:
       - `meteorbounce_functions_poster_widescreen.png` (2-column 4K README poster,
         split cleanly at a category boundary so no section is cut in half)
       - `meteorbounce_functions_poster_full.png` (continuous vertical poster)
  5. Always reverts the temporary Kotlin files and cleans up temporary slice PNGs in a
     `finally` block (including on Ctrl+C / SIGINT), leaving `git status` clean.

Usage examples:
  # Full automated run (patch -> compile -> launch client -> capture -> stitch -> revert):
  python3 scripts/generate_functions_poster.py

  # Generate and also write a README-optimized image (e.g. resized to 2400px wide):
  python3 scripts/generate_functions_poster.py --readme-output docs/functions_poster.png --max-width 2400

  # Re-stitch existing slices from disk without launching Minecraft:
  python3 scripts/generate_functions_poster.py --restitch-from /path/to/slices --out-dir .

  # Capture from an already-running patched client without launching or patching:
  python3 scripts/generate_functions_poster.py --connect-only
"""

from __future__ import annotations

import argparse
from contextlib import contextmanager
import json
import math
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import time
from typing import Any, Iterator

from PIL import Image

REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = REPO_ROOT / "scripts"
LIQUIDBOUNCE_DIR = REPO_ROOT / "LiquidBounce"
POSTER_SCREEN_PATH = (
    LIQUIDBOUNCE_DIR
    / "src/main/kotlin/net/ccbluex/liquidbounce/frankenstein/screens/FrankensteinPosterScreen.kt"
)
SCREENSHOT_FUNCS_PATH = (
    LIQUIDBOUNCE_DIR
    / "src/main/kotlin/net/ccbluex/liquidbounce/integration/interop/protocol/rest/v1/game/ScreenshotFunctions.kt"
)
RUN_SCREENSHOTS_DIR = LIQUIDBOUNCE_DIR / "run/screenshots"
LATEST_LOG_PATH = LIQUIDBOUNCE_DIR / "run/logs/latest.log"

sys.path.insert(0, str(SCRIPTS_DIR))
from mc_bridge import MCBridgeClient  # noqa: E402

HEADER_GUI_HEIGHT = 104
BG_COLOR_RGBA = (7, 10, 18, 255)


# ---------------------------------------------------------------------------
# Embedded Temporary Kotlin Source (Injected during capture, reverted after)
# ---------------------------------------------------------------------------

POSTER_SCREEN_KT = """\
/*
 * Temporary in-game Poster Renderer for capturing all MeteorBounce / Frankenstein
 * functions, modules, autonomous pilots, native SIMD subsystems, interconnect families,
 * and commands with their exact engine origin directly from the Minecraft framebuffer.
 */
package net.ccbluex.liquidbounce.frankenstein.screens

import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

@Suppress("MagicNumber", "LongMethod", "CognitiveComplexMethod", "NestedBlockDepth")
class FrankensteinPosterScreen : Screen(Component.literal("MeteorBounce Function & Origin Poster")) {

    @Volatile
    var scrollGuiY: Int = 0

    @Volatile
    var totalPosterHeight: Int = 2400

    @Volatile
    var splitGuiY: Int = 1850

    enum class Origin(
        val tag: String,
        val fullName: String,
        val desc: String,
        val color: Int,
        val badgeBg: Int
    ) {
        LIQUIDBOUNCE("LB", "LiquidBounce", "CCBlueX Nextgen Core Engine", 0xFF00E5FF.toInt(), 0xFF062C36.toInt()),
        METEOR("MET", "Meteor Client", "Headless Orbit Sandbox & Adapted Modules", 0xFFBB66FF.toInt(), 0xFF241238.toInt()),
        WURST("WUR", "Wurst7 Client", "Headless Sandbox & Adapted Hacks", 0xFFFFAA00.toInt(), 0xFF332105.toInt()),
        WURST_NATIVE("WNAT", "Wurst -> Native", "Zero-Overhead Kotlin Native Rewrites", 0xFFFFD166.toInt(), 0xFF362A0A.toInt()),
        CEV_API("CEV", "CevAPI Suite", "WorldMap, OppStats, Shulker, XpGui, AltGui", 0xFFFF66B2.toInt(), 0xFF361226.toInt()),
        THUNDER("THU", "ThunderHack", "GrimAC & Crystal PvP Ported Modules", 0xFF55FF55.toInt(), 0xFF0E2E12.toInt()),
        BARITONE("BAR", "Baritone + Pilots", "A* Pathing, ElytraPilot, BoatPilot & Rules", 0xFFFF5555.toInt(), 0xFF361212.toInt()),
        FRANKENSTEIN("FRK", "Frankenstein / SIMD", "Smart AI, Multi-Deploy & Native C++20 NEON", 0xFF00FFA3.toInt(), 0xFF083322.toInt())
    }

    data class PosterItem(
        val name: String,
        val origin: Origin,
        val category: String,
        val multiDeploy: Boolean = false,
        val note: String = ""
    )

    companion object {
        private val WURST_NATIVE_NAMES = setOf(
            "AntiSpam", "AutoReconnect", "AutoSign", "AutoTotem", "Jesus", "VeinMiner"
        )
        private val CEV_NAMES = setOf(
            "QuickShulker", "ChestSearch", "OppStats", "Mapa", "WorldMap",
            "UiUtils", "UI-Utils", "ServerIntel", "XpGui", "AltGui", "KeyboardBinds"
        )
        private val FRANKENSTEIN_SMART_NAMES = setOf(
            "SmartUtility", "SmartVisuals", "SmartProfiles"
        )

        private val SUBSYSTEM_ITEMS = listOf(
            PosterItem("ModuleBaritone (.b)", Origin.BARITONE, "Pilots & Pathing", false, "Primary A* pathing & goal renderer"),
            PosterItem("ElytraPilot (.b elytra)", Origin.BARITONE, "Pilots & Pathing", false, "3D A* airway + exact 0.99/0.98 glide physics"),
            PosterItem("FlightController & FlightModel", Origin.BARITONE, "Pilots & Pathing", false, "0.891/0.099 slip-compensated yaw & pitch solver"),
            PosterItem("LandingApproach & Search", Origin.BARITONE, "Pilots & Pathing", false, "Reverse-look aerodynamic braking & safe touchdown"),
            PosterItem("BoatPilot (.b boat)", Origin.BARITONE, "Pilots & Pathing", false, ">=150m water / >=75m ice, 25% detour, steal <=50m"),
            PosterItem("BoatDriftController", Origin.BARITONE, "Pilots & Pathing", false, "Closed-loop Tokyo Drift + rotational braking"),
            PosterItem("BoatVelocitySimulator (.b boat sim)", Origin.BARITONE, "Pilots & Pathing", false, "Multi-tick velocity, terminal speed & brake sim"),
            PosterItem("TrackScanner & BoatSpanScanner", Origin.BARITONE, "Pilots & Pathing", false, "Corridor raycaster & elevation/current scanner"),
            PosterItem("Baritone RulesEngine (.b rules)", Origin.FRANKENSTEIN, "Pilots & Pathing", false, "Event-driven threat, hazard & health automation"),
            PosterItem("AwarenessService & DangerField", Origin.FRANKENSTEIN, "Pilots & Pathing", false, "3D hazard index, death predictor & pause arbiter"),
            PosterItem("MarkedZones & ZoneRenderer", Origin.FRANKENSTEIN, "Pilots & Pathing", false, "Spatial keep-out, safe & priority pathing zones"),
            PosterItem("NativeSectionScanner & Packer", Origin.FRANKENSTEIN, "Pilots & Pathing", false, "C++20 ARM64 NEON vectorized chunk palette scanner"),

            PosterItem("InterconnectManager (Multi-Deploy)", Origin.FRANKENSTEIN, "Core & Native SIMD", true, "Simultaneous LB + Meteor + Wurst module execution"),
            PosterItem("OptionSyncMath", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "Bidirectional range/FOV/speed option sync"),
            PosterItem("UniversalRotationBridge", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "Priority-arbitrated cross-engine rotation broker"),
            PosterItem("EventTransmuter (LB <-> Meteor)", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "Zero-allocation event bus translator for Orbit"),
            PosterItem("WurstEventTransmuter (LB <-> Wurst)", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "Real-time event & mixin hook bridge for Wurst7"),
            PosterItem("GhostKillAura & GhostFlight", Origin.METEOR, "Core & Native SIMD", true, "Headless Meteor proxy delegating to LB native"),
            PosterItem("NativeHotpointEngine (FFM)", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "C++20 839ns 3D bounding-box aimpoint solver"),
            PosterItem("NativeGraphicsOptimizer (SIMD)", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "42.7M entities/s 4x4 NEON matrix projection"),
            PosterItem("NativeFastMath & Telemetry", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "240-frame zero-GC circular 1% low telemetry"),
            PosterItem("PresetManager (.preset)", Origin.FRANKENSTEIN, "Core & Native SIMD", false, "Grim, Vulcan, 2b2t, Legit & SIMD server profiles"),
            PosterItem("WorldMap & OppStats Screens", Origin.CEV_API, "Core & Native SIMD", false, "Fullscreen chunk map & opponent gear inspector"),
            PosterItem("XpGui, AltGui & KeyboardBinds", Origin.CEV_API, "Core & Native SIMD", false, "Windows XP GUI, Meteor AltGUI & visual keymap")
        )

        private val COMMAND_ITEMS = listOf(
            PosterItem(".b / .baritone", Origin.BARITONE, "Commands", false, "goto, mine, elytra, boat, rules, zones"),
            PosterItem(".b boat <on|off|racecar|preset|sim>", Origin.BARITONE, "Commands", false, "BoatPilot & multi-tick physics simulator"),
            PosterItem(".b elytra <on|off|status>", Origin.BARITONE, "Commands", false, "ElytraPilot autonomous airway control"),
            PosterItem(".b rules / .b zones", Origin.FRANKENSTEIN, "Commands", false, "RuleEngine & spatial keep-out zones"),
            PosterItem(".mb / .meteorbounce", Origin.FRANKENSTEIN, "Commands", false, "Sandbox diagnostics & addon inventory"),
            PosterItem(".preset <load|save|list>", Origin.FRANKENSTEIN, "Commands", false, "Cross-engine anti-cheat preset manager"),
            PosterItem(".help / .help gui", Origin.FRANKENSTEIN, "Commands", false, "5-tab interactive Frankenstein guide"),
            PosterItem(".keyboard", Origin.CEV_API, "Commands", false, "Visual keyboard keybind assignment UI"),
            PosterItem(".xpgui / .altgui / .custui", Origin.CEV_API, "Commands", false, "Windows XP & AltGUI ClickGUI themes"),
            PosterItem(".worldmap / .oppstats", Origin.CEV_API, "Commands", false, "Dynamic chunk map & opponent inspector"),
            PosterItem(".uiutils / .serverintel / .cev", Origin.CEV_API, "Commands", false, "Container UI scanner & server intel"),
            PosterItem(".thunder", Origin.THUNDER, "Commands", false, "ThunderHack combat & crystal configuration"),
            PosterItem(".bind / .binds / .toggle / .value", Origin.LIQUIDBOUNCE, "Commands", false, "Module keybinding & value control"),
            PosterItem(".config / .localconfig / .client", Origin.LIQUIDBOUNCE, "Commands", false, "Cloud & local configuration management"),
            PosterItem(".friend / .targets / .panic / .hide", Origin.LIQUIDBOUNCE, "Commands", false, "Friends, target filters & emergency panic"),
            PosterItem(".tp / .vclip / .playerteleport", Origin.LIQUIDBOUNCE, "Commands", false, "Movement & teleport utilities"),
            PosterItem(".invsee / .xray / .fakeplayer", Origin.LIQUIDBOUNCE, "Commands", false, "Inventory viewer, XRay & test dummy"),
            PosterItem(".ping / .tps / .serverinfo / .coords", Origin.LIQUIDBOUNCE, "Commands", false, "Network, server TPS & coordinate tools")
        )

        fun classifyModule(mod: ClientModule): Origin {
            val cleanName = mod.name.removeSuffix(" - Meteor").removeSuffix(" - Wurst").trim()
            return when {
                mod is ModuleBaritone -> Origin.BARITONE
                mod is MeteorModuleAdapter -> Origin.METEOR
                mod is WurstHackAdapter && CEV_NAMES.any { cleanName.contains(it, ignoreCase = true) } -> Origin.CEV_API
                mod is WurstHackAdapter -> Origin.WURST
                cleanName in FRANKENSTEIN_SMART_NAMES -> Origin.FRANKENSTEIN
                mod.isThunder -> Origin.THUNDER
                cleanName in WURST_NATIVE_NAMES -> Origin.WURST_NATIVE
                mod.javaClass.packageName.startsWith("net.ccbluex.liquidbounce.frankenstein") -> Origin.FRANKENSTEIN
                else -> Origin.LIQUIDBOUNCE
            }
        }
    }

    override fun isPauseScreen(): Boolean = false

    override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        // 1. Solid deep cyber-slate background + subtle grid lines
        context.fill(0, 0, width, height, 0xFF070A12.toInt())
        var gx = 0
        while (gx < width) {
            context.fill(gx, 0, gx + 1, height, 0x101E2D4A)
            gx += 32
        }
        val gridOffset = -(scrollGuiY % 32)
        var gy = gridOffset
        while (gy < height) {
            if (gy >= 0) context.fill(0, gy, width, gy + 1, 0x101E2D4A)
            gy += 32
        }

        InterconnectManager.discoverFamilies()
        val allModules = ModuleManager.toList().sortedWith(
            compareBy<ClientModule> { it.category.tag }.thenBy { it.name.lowercase() }
        )
        val moduleItems = allModules.map { mod ->
            val origin = classifyModule(mod)
            val fam = InterconnectManager.getFamilyByModule(mod.name)
            PosterItem(
                name = mod.name,
                origin = origin,
                category = mod.category.tag,
                multiDeploy = fam != null,
                note = fam?.displayName ?: ""
            )
        }

        val allCounted = moduleItems + SUBSYSTEM_ITEMS + COMMAND_ITEMS
        val originCounts = Origin.entries.associateWith { orig ->
            allCounted.count { it.origin == orig }
        }

        val margin = 10
        val contentW = width - margin * 2
        var curY = 8

        fun vis(y: Int, h: Int): Boolean = (y + h >= scrollGuiY) && (y <= scrollGuiY + height)
        fun dy(y: Int): Int = y - scrollGuiY

        // =====================================================================
        // SECTION 1: POSTER HEADER BANNER & ORIGIN SUMMARY CARDS
        // =====================================================================
        val headerH = 34
        if (vis(curY, headerH)) {
            val y = dy(curY)
            context.fill(margin, y, margin + contentW, y + headerH, 0xFF0E1525.toInt())
            context.fill(margin, y, margin + contentW, y + 2, 0xFF00E5FF.toInt())
            context.fill(margin, y + headerH - 1, margin + contentW, y + headerH, 0xFF283A5E.toInt())
            context.centeredText(
                font,
                Component.literal("§b⚡ §f§lMETEORBOUNCE / FRANKENSTEIN v0.40.1 §8— §6§lCOMPLETE FUNCTION & ORIGIN POSTER"),
                width / 2,
                y + 6,
                0xFFFFFFFF.toInt()
            )
            val totalFuncs = allCounted.size
            val totalMods = moduleItems.size
            val totalFams = InterconnectManager.getAllFamilies().size
            context.centeredText(
                font,
                Component.literal(
                    "§7Total Functions Cataloged: §e$totalFuncs §8(§b$totalMods §7Client Modules §8+ §a${SUBSYSTEM_ITEMS.size} §7Engine/SIMD Subsystems §8+ §6${COMMAND_ITEMS.size} §7Commands §8| §d$totalFams §7Multi-Deploy Families§8)"
                ),
                width / 2,
                y + 19,
                0xFFCCCCCC.toInt()
            )
        }
        curY += headerH + 6

        // 8 Origin Summary Cards in a 4x2 grid
        val originCols = 4
        val originGap = 4
        val originCardW = (contentW - originGap * (originCols - 1)) / originCols
        val originCardH = 26
        Origin.entries.chunked(originCols).forEach { rowOrigins ->
            if (vis(curY, originCardH)) {
                val y = dy(curY)
                rowOrigins.forEachIndexed { idx, orig ->
                    val cx = margin + idx * (originCardW + originGap)
                    context.fill(cx, y, cx + originCardW, y + originCardH, 0xFF101828.toInt())
                    context.fill(cx, y, cx + 3, y + originCardH, orig.color)
                    context.fill(cx, y, cx + originCardW, y + 1, 0x40FFFFFF)
                    val count = originCounts[orig] ?: 0
                    context.text(
                        font,
                        Component.literal("[${orig.tag}] ${orig.fullName}"),
                        cx + 7,
                        y + 4,
                        orig.color
                    )
                    val countStr = "$count fn"
                    context.text(
                        font,
                        Component.literal("§f§l$countStr"),
                        cx + originCardW - font.width(countStr) - 6,
                        y + 4,
                        0xFFFFFFFF.toInt()
                    )
                    val trimmedDesc = font.substrByWidth(Component.literal(orig.desc), originCardW - 12).string
                    context.text(
                        font,
                        Component.literal("§7$trimmedDesc"),
                        cx + 7,
                        y + 15,
                        0xFFAAAAAA.toInt()
                    )
                }
            }
            curY += originCardH + 4
        }
        curY += 2

        // =====================================================================
        // HELPER: RENDER A SECTION BANNER + MULTI-COLUMN GRID OF POSTER ITEMS
        // =====================================================================
        fun renderSection(
            title: String,
            subtitle: String,
            accentColor: Int,
            items: List<PosterItem>,
            cols: Int,
            showNote: Boolean
        ) {
            val secHeaderH = 16
            if (vis(curY, secHeaderH)) {
                val y = dy(curY)
                context.fill(margin, y, margin + contentW, y + secHeaderH, 0xFF131D31.toInt())
                context.fill(margin, y, margin + 4, y + secHeaderH, accentColor)
                context.fill(margin, y + secHeaderH - 1, margin + contentW, y + secHeaderH, accentColor)
                context.text(font, Component.literal(title), margin + 8, y + 4, 0xFFFFFFFF.toInt())
                context.text(
                    font,
                    Component.literal(subtitle),
                    margin + contentW - font.width(subtitle) - 6,
                    y + 4,
                    0xFFCCCCCC.toInt()
                )
            }
            curY += secHeaderH + 2

            val gap = 3
            val colW = (contentW - gap * (cols - 1)) / cols
            val rowH = 12
            val rows = ceil(items.size / cols.toDouble()).toInt()
            for (r in 0 until rows) {
                if (vis(curY, rowH)) {
                    val y = dy(curY)
                    for (c in 0 until cols) {
                        val idx = r + c * rows
                        if (idx >= items.size) continue
                        val item = items[idx]
                        val cx = margin + c * (colW + gap)
                        val rowBg = if ((r + c) % 2 == 0) 0xFF0D1320.toInt() else 0xFF11192A.toInt()
                        context.fill(cx, y, cx + colW, y + rowH - 1, rowBg)
                        context.fill(cx, y, cx + 2, y + rowH - 1, item.origin.color)

                        val badgeText = item.origin.tag
                        val badgeW = font.width(badgeText) + 4
                        context.fill(cx + 4, y + 1, cx + 4 + badgeW, y + rowH - 2, item.origin.badgeBg)
                        context.text(font, Component.literal(badgeText), cx + 6, y + 2, item.origin.color)

                        val nameX = cx + 6 + badgeW
                        val multiSuffix = if (item.multiDeploy) " §6⚔" else ""
                        if (showNote && item.note.isNotEmpty()) {
                            val nameStr = "${item.name}$multiSuffix"
                            context.text(font, Component.literal(nameStr), nameX, y + 2, 0xFFFFFFFF.toInt())
                            val nameW = font.width(nameStr)
                            val availNoteW = colW - (nameX - cx) - nameW - 6
                            if (availNoteW > 30) {
                                val shortNote = font.substrByWidth(Component.literal(item.note), availNoteW).string
                                context.text(
                                    font,
                                    Component.literal("§8· §7$shortNote"),
                                    nameX + nameW + 3,
                                    y + 2,
                                    0xFF99AABB.toInt()
                                )
                            }
                        } else {
                            val maxNameW = colW - (nameX - cx) - 4
                            val rawDisplay = item.name.removeSuffix(" - Meteor").removeSuffix(" - Wurst")
                            val trimmed = font.substrByWidth(Component.literal(rawDisplay), maxNameW - (if (item.multiDeploy) 10 else 0)).string
                            context.text(
                                font,
                                Component.literal("$trimmed$multiSuffix"),
                                nameX,
                                y + 2,
                                0xFFFFFFFF.toInt()
                            )
                        }
                    }
                }
                curY += rowH
            }
            curY += 5
        }

        // =====================================================================
        // SECTION 2: BARITONE PILOTS, FRANKENSTEIN CORE & NATIVE C++20 SIMD
        // =====================================================================
        renderSection(
            "§6§lAUTONOMOUS PILOTS, CROSS-ENGINE BRIDGES & NATIVE C++20 SIMD",
            "§e${SUBSYSTEM_ITEMS.size} Subsystems §8| §c[BAR] Pilots §8· §a[FRK] SIMD §8· §d[CEV] CevAPI",
            0xFFFFAA00.toInt(),
            SUBSYSTEM_ITEMS,
            cols = 2,
            showNote = true
        )

        // =====================================================================
        // SECTION 3: ALL MODULES BY CATEGORY WITH ENGINE ORIGIN BADGES
        // =====================================================================
        val groupedByCategory = moduleItems.groupBy { it.category }
        val categoryOrder = listOf("Combat", "Movement", "Render", "Player", "World", "Exploit", "Misc", "Client", "Fun")
        val sortedCategories = groupedByCategory.keys.sortedWith(
            compareBy { cat ->
                val idx = categoryOrder.indexOfFirst { it.equals(cat, ignoreCase = true) }
                if (idx >= 0) idx else 99
            }
        )

        val moduleCols = max(4, contentW / 195)
        val sectionStartYs = mutableListOf<Int>()
        for (cat in sortedCategories) {
            val catItems = groupedByCategory[cat] ?: continue
            sectionStartYs.add(curY)
            val breakdown = Origin.entries
                .mapNotNull { orig ->
                    val c = catItems.count { it.origin == orig }
                    if (c > 0) "${orig.tag}:$c" else null
                }
                .joinToString(" · ")
            renderSection(
                "§b§lCATEGORY: ${cat.uppercase()} §7(${catItems.size} Functions)",
                "§7Origins: §f$breakdown §8| §6⚔ = Multi-Deploy Family",
                0xFF00E5FF.toInt(),
                catItems,
                cols = moduleCols,
                showNote = false
            )
        }

        // =====================================================================
        // SECTION 4: MULTI-DEPLOY INTERCONNECT FAMILIES
        // =====================================================================
        val families = InterconnectManager.getAllFamilies().sortedBy { it.displayName }
        val familyPosterItems = families.map { fam ->
            val engines = fam.memberNames.map { mName ->
                when {
                    mName.endsWith(" - Meteor") -> "MET"
                    mName.endsWith(" - Wurst") -> "WUR"
                    else -> "LB"
                }
            }.distinct().sorted().joinToString("+")
            PosterItem(
                name = fam.displayName,
                origin = Origin.FRANKENSTEIN,
                category = "Multi-Deploy",
                multiDeploy = true,
                note = "[$engines] ${fam.memberNames.joinToString(", ") { it.removeSuffix(" - Meteor").removeSuffix(" - Wurst") }}"
            )
        }
        sectionStartYs.add(curY)
        renderSection(
            "§d§lCROSS-ENGINE MULTI-DEPLOY FAMILIES (${familyPosterItems.size} Families)",
            "§7Simultaneous Execution + Rotation Arbitration + Option Sync",
            0xFFBB66FF.toInt(),
            familyPosterItems,
            cols = 2,
            showNote = true
        )

        // =====================================================================
        // SECTION 5: CLIENT & ENGINE COMMANDS
        // =====================================================================
        sectionStartYs.add(curY)
        renderSection(
            "§a§lCLIENT, BARITONE & ENGINE COMMANDS (${COMMAND_ITEMS.size} Command Suites)",
            "§7Prefix: §e. §8| §c[BAR] .b §8· §a[FRK] .mb/.preset §8· §d[CEV] .worldmap/.xpgui §8· §b[LB] Core",
            0xFF55FF55.toInt(),
            COMMAND_ITEMS,
            cols = 2,
            showNote = true
        )

        totalPosterHeight = curY + 6
        val targetMidY = 104 + (totalPosterHeight - 104) / 2
        splitGuiY = sectionStartYs.minByOrNull { abs(it - targetMidY) } ?: targetMidY
    }
}
"""

PATCHED_SCREENSHOT_FUNCS_KT = """\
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

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game

import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.screens.FrankensteinPosterScreen
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.Screenshot

private data class ScreenshotRequest(val name: String = "bridge")

private data class PosterRequest(
    val name: String = "poster_slice",
    val scrollY: Int = 0,
    val close: Boolean = false
)

private val SCREENSHOT_NAME = Regex("[A-Za-z0-9_-]{1,64}")

private fun Route.postScreenshot() = post("/screenshot") {
    val name = call.receive<ScreenshotRequest>().name
    if (!SCREENSHOT_NAME.matches(name)) call.badRequest("name must be 1-64 letters, digits, '_' or '-'")

    val file = mc.gameDirectory.resolve(Screenshot.SCREENSHOT_DIR).resolve("$name.png")
    val written = CompletableDeferred<String?>()
    withContext(Dispatchers.Minecraft) {
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget()) { image ->
            val error = image.use { runCatching { file.parentFile.mkdirs(); it.writeToFile(file) }.exceptionOrNull() }
            written.complete(error?.let { it.message ?: it.javaClass.simpleName })
        }
    }
    val error = written.await()
    call.respond(JsonObject().apply {
        addProperty("success", error == null)
        addProperty("path", file.absolutePath)
        error?.let { addProperty("error", it) }
    })
}

private fun Route.postPoster() = post("/poster") {
    val req = call.receive<PosterRequest>()
    if (req.close) {
        withContext(Dispatchers.Minecraft) {
            mc.gui.setScreen(null)
            ModuleHud.enabled = true
        }
        call.respond(JsonObject().apply { addProperty("closed", true) })
        return@post
    }
    if (!SCREENSHOT_NAME.matches(req.name)) call.badRequest("name must be 1-64 letters, digits, '_' or '-'")

    var posterScreen: FrankensteinPosterScreen? = null
    withContext(Dispatchers.Minecraft) {
        if (ModuleHud.enabled) {
            ModuleHud.enabled = false
        }
        val current = mc.gui.screen()
        val screen = if (current is FrankensteinPosterScreen) {
            current
        } else {
            FrankensteinPosterScreen().also { mc.gui.setScreen(it) }
        }
        screen.scrollGuiY = req.scrollY
        posterScreen = screen
    }

    delay(150)

    val file = mc.gameDirectory.resolve(Screenshot.SCREENSHOT_DIR).resolve("${req.name}.png")
    val written = CompletableDeferred<Triple<String?, Int, Int>>()
    var guiW = 0
    var guiH = 0
    var totalGuiH = 0
    var splitGuiY = 0
    withContext(Dispatchers.Minecraft) {
        val screen = posterScreen ?: (mc.gui.screen() as? FrankensteinPosterScreen)
        guiW = screen?.width ?: mc.window.guiScaledWidth
        guiH = screen?.height ?: mc.window.guiScaledHeight
        totalGuiH = screen?.totalPosterHeight ?: 2400
        splitGuiY = screen?.splitGuiY ?: (totalGuiH / 2)
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget()) { image ->
            val fbW = image.width
            val fbH = image.height
            val error = image.use { runCatching { file.parentFile.mkdirs(); it.writeToFile(file) }.exceptionOrNull() }
            written.complete(Triple(error?.let { it.message ?: it.javaClass.simpleName }, fbW, fbH))
        }
    }
    val (error, fbW, fbH) = written.await()
    call.respond(JsonObject().apply {
        addProperty("success", error == null)
        addProperty("path", file.absolutePath)
        addProperty("guiWidth", guiW)
        addProperty("guiHeight", guiH)
        addProperty("totalGuiHeight", totalGuiH)
        addProperty("splitGuiY", splitGuiY)
        addProperty("fbWidth", fbW)
        addProperty("fbHeight", fbH)
        error?.let { addProperty("error", it) }
    })
}

internal fun Route.screenshotRoutes() = route("/game") {
    postScreenshot()
    postPoster()
}
"""


# ---------------------------------------------------------------------------
# Patch & Client Process Context Managers
# ---------------------------------------------------------------------------

def run_gradle_compile() -> None:
    """Runs `./gradlew compileKotlin --console=plain` inside LiquidBounce."""
    subprocess.run(
        ["./gradlew", "compileKotlin", "--console=plain"],
        cwd=str(LIQUIDBOUNCE_DIR),
        check=True,
    )


@contextmanager
def temporary_poster_mod(apply_patch: bool = True) -> Iterator[None]:
    """
    Temporarily writes `FrankensteinPosterScreen.kt` and patches `ScreenshotFunctions.kt`,
    compiles the Kotlin classes, and unconditionally reverts everything on exit.
    """
    if not apply_patch:
        yield
        return

    original_screenshot_kt = SCREENSHOT_FUNCS_PATH.read_text(encoding="utf-8")
    try:
        print("[POSTER] Injecting temporary FrankensteinPosterScreen.kt & /game/poster endpoint...", flush=True)
        POSTER_SCREEN_PATH.parent.mkdir(parents=True, exist_ok=True)
        POSTER_SCREEN_PATH.write_text(POSTER_SCREEN_KT, encoding="utf-8")
        SCREENSHOT_FUNCS_PATH.write_text(PATCHED_SCREENSHOT_FUNCS_KT, encoding="utf-8")
        print("[POSTER] Compiling temporary poster renderer (`./gradlew compileKotlin`)...", flush=True)
        run_gradle_compile()
        yield
    finally:
        print("[POSTER] Reverting temporary Kotlin modifications...", flush=True)
        if POSTER_SCREEN_PATH.exists():
            POSTER_SCREEN_PATH.unlink()
        try:
            POSTER_SCREEN_PATH.parent.rmdir()
        except OSError:
            pass
        SCREENSHOT_FUNCS_PATH.write_text(original_screenshot_kt, encoding="utf-8")
        for temp_png in RUN_SCREENSHOTS_DIR.glob("poster_slice_*.png"):
            temp_png.unlink(missing_ok=True)
        try:
            run_gradle_compile()
        except Exception as exc:
            print(f"[POSTER] Warning: post-cleanup compileKotlin returned: {exc}", flush=True)


@contextmanager
def managed_client_session(connect_only: bool = False, startup_timeout: float = 180.0) -> Iterator[MCBridgeClient]:
    """
    Launches the client via `./launch_test.sh --skip-build --bridge` (unless `connect_only=True`),
    waits for all Meteor & Wurst adapters to finish registering, yields an `MCBridgeClient`,
    and cleanly shuts down the spawned client process on exit.
    """
    if connect_only:
        client = MCBridgeClient.auto_detect().wait_until_ready()
        client.timeout = 60.0
        yield client
        return

    subprocess.run(["pkill", "-9", "-f", "KnotClient"], check=False)
    time.sleep(1.0)
    if LATEST_LOG_PATH.exists():
        LATEST_LOG_PATH.unlink()

    print("[POSTER] Launching Minecraft client (`./launch_test.sh --skip-build --bridge`)...", flush=True)
    proc = subprocess.Popen(
        ["./launch_test.sh", "--skip-build", "--bridge"],
        cwd=str(REPO_ROOT),
        stdout=subprocess.DEVNULL,
        stderr=subprocess.STDOUT,
        start_new_session=True,
    )
    try:
        deadline = time.time() + startup_timeout
        ready = False
        while time.time() < deadline:
            if proc.poll() is not None:
                raise RuntimeError(f"Client process exited prematurely with code {proc.returncode}")
            if LATEST_LOG_PATH.exists():
                log_text = LATEST_LOG_PATH.read_text(encoding="utf-8", errors="ignore")
                if "Adapter state sync tracking" in log_text and "lb_code=" in log_text:
                    ready = True
                    break
            time.sleep(1.0)

        if not ready:
            raise TimeoutError(f"Timed out after {startup_timeout:.0f}s waiting for client & sandbox adapters")

        time.sleep(2.0)
        client = MCBridgeClient.auto_detect().wait_until_ready()
        client.timeout = 60.0
        yield client
    finally:
        print("[POSTER] Shutting down temporary Minecraft client...", flush=True)
        try:
            os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
        except ProcessLookupError:
            pass
        subprocess.run(["pkill", "-9", "-f", "KnotClient"], check=False)


# ---------------------------------------------------------------------------
# Capture & Stitching Pipeline
# ---------------------------------------------------------------------------

def capture_slices_from_client(
    client: MCBridgeClient,
    slices_dir: Path | None = None,
) -> tuple[list[Path], dict[str, int]]:
    """
    Captures all vertical framebuffer slices from `FrankensteinPosterScreen`
    and returns `(slice_paths, metadata_dict)`.
    """
    # Warm-up render pass so FrankensteinPosterScreen computes totalPosterHeight and splitGuiY
    client.request("POST", "/game/poster", {"name": "poster_slice_00", "scrollY": 0})
    time.sleep(0.35)

    res0 = client.request("POST", "/game/poster", {"name": "poster_slice_00", "scrollY": 0})
    gui_w = int(res0["guiWidth"])
    gui_h = int(res0["guiHeight"])
    total_gui_h = int(res0["totalGuiHeight"])
    split_gui_y = int(res0.get("splitGuiY", total_gui_h // 2))
    fb_w = int(res0["fbWidth"])
    fb_h = int(res0["fbHeight"])
    scale_y = fb_h / float(gui_h)
    num_slices = math.ceil(total_gui_h / float(gui_h))

    meta = {
        "guiWidth": gui_w,
        "guiHeight": gui_h,
        "totalGuiHeight": total_gui_h,
        "splitGuiY": split_gui_y,
        "fbWidth": fb_w,
        "fbHeight": fb_h,
        "numSlices": num_slices,
    }
    print(
        f"[POSTER] Viewport gui={gui_w}x{gui_h} totalGuiH={total_gui_h} "
        f"splitGuiY={split_gui_y} fb={fb_w}x{fb_h} (scale={scale_y:.2f}x, slices={num_slices})",
        flush=True,
    )

    if slices_dir is not None:
        slices_dir.mkdir(parents=True, exist_ok=True)
        (slices_dir / "poster_meta.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")

    captured_paths: list[Path] = []
    for idx in range(num_slices):
        scroll_y = idx * gui_h
        snap_name = f"poster_slice_{idx:02d}"
        res = client.request("POST", "/game/poster", {"name": snap_name, "scrollY": scroll_y})
        src = Path(res["path"])
        for _ in range(40):
            if src.exists() and src.stat().st_size > 0:
                break
            time.sleep(0.025)

        if slices_dir is not None:
            dst = slices_dir / f"{snap_name}.png"
            shutil.copy2(src, dst)
            captured_paths.append(dst)
        else:
            captured_paths.append(src)
        print(f"  -> Captured slice {idx + 1}/{num_slices} (scrollY={scroll_y})", flush=True)

    client.request("POST", "/game/poster", {"close": True})
    return captured_paths, meta


def stitch_posters(
    slice_paths: list[Path],
    meta: dict[str, Any],
    out_dir: Path,
    readme_output: Path | None = None,
    max_width: int | None = None,
) -> dict[str, Path]:
    """
    Stitches raw framebuffer slices into:
      1. `meteorbounce_functions_poster_full.png` (single-column continuous vertical poster)
      2. `meteorbounce_functions_poster_widescreen.png` (2-column 4K poster split at category boundary)
      3. Optional `readme_output` (resized to `max_width` if specified)
    """
    out_dir.mkdir(parents=True, exist_ok=True)
    gui_h = int(meta["guiHeight"])
    total_gui_h = int(meta["totalGuiHeight"])
    split_gui_y = int(meta.get("splitGuiY", total_gui_h // 2))
    fb_w = int(meta["fbWidth"])
    fb_h = int(meta["fbHeight"])
    scale_y = fb_h / float(gui_h)

    # 1. Full continuous vertical poster
    total_phys_h = int(round(total_gui_h * scale_y))
    full_img = Image.new("RGBA", (fb_w, total_phys_h), BG_COLOR_RGBA)
    for idx, sp in enumerate(slice_paths):
        with Image.open(sp) as im:
            y_dest = idx * fb_h
            if y_dest + im.height > total_phys_h:
                keep_h = max(0, total_phys_h - y_dest)
                if keep_h > 0:
                    full_img.paste(im.crop((0, 0, fb_w, keep_h)), (0, y_dest))
            else:
                full_img.paste(im, (0, y_dest))

    full_path = out_dir / "meteorbounce_functions_poster_full.png"
    full_img.save(full_path, optimize=True)
    print(f"[POSTER] Saved continuous vertical poster ({full_img.width}x{full_img.height}) -> {full_path}", flush=True)

    # 2. Widescreen 2-column poster split cleanly at `split_gui_y`
    header_phys_h = int(round(HEADER_GUI_HEIGHT * scale_y))
    split_phys_y = int(round(split_gui_y * scale_y))
    left_body_h = split_phys_y - header_phys_h
    right_body_h = total_phys_h - split_phys_y
    max_col_h = max(left_body_h, right_body_h)

    wide_w = fb_w * 2
    wide_h = header_phys_h + max_col_h + 16
    wide_img = Image.new("RGBA", (wide_w, wide_h), BG_COLOR_RGBA)

    header_crop = full_img.crop((0, 0, fb_w, header_phys_h))
    wide_img.paste(header_crop, (fb_w // 2, 0))

    body_left = full_img.crop((0, header_phys_h, fb_w, split_phys_y))
    wide_img.paste(body_left, (0, header_phys_h + 8))

    if split_phys_y < total_phys_h:
        body_right = full_img.crop((0, split_phys_y, fb_w, total_phys_h))
        wide_img.paste(body_right, (fb_w, header_phys_h + 8))

    wide_path = out_dir / "meteorbounce_functions_poster_widescreen.png"
    wide_img.save(wide_path, optimize=True)
    print(f"[POSTER] Saved 2-column widescreen poster ({wide_img.width}x{wide_img.height}) -> {wide_path}", flush=True)

    outputs = {"full": full_path, "widescreen": wide_path}

    # 3. Optional README output (with optional Lanczos downscaling)
    if readme_output is not None:
        readme_output.parent.mkdir(parents=True, exist_ok=True)
        readme_img = wide_img
        if max_width is not None and max_width > 0 and wide_img.width > max_width:
            ratio = max_width / float(wide_img.width)
            target_h = int(round(wide_img.height * ratio))
            readme_img = wide_img.resize((max_width, target_h), Image.Resampling.LANCZOS)
        readme_img.save(readme_output, optimize=True)
        outputs["readme"] = readme_output
        print(
            f"[POSTER] Saved README poster ({readme_img.width}x{readme_img.height}) -> {readme_output}",
            flush=True,
        )

    return outputs


def load_existing_slices(slices_dir: Path) -> tuple[list[Path], dict[str, Any]]:
    """Loads previously captured `poster_slice_*.png` files and `poster_meta.json` (or infers defaults)."""
    slice_paths = sorted(slices_dir.glob("poster_slice_*.png"))
    if not slice_paths:
        raise FileNotFoundError(f"No poster_slice_*.png files found in {slices_dir}")

    meta_file = slices_dir / "poster_meta.json"
    if meta_file.exists():
        meta = json.loads(meta_file.read_text(encoding="utf-8"))
    else:
        with Image.open(slice_paths[0]) as first_im:
            fb_w, fb_h = first_im.size
        gui_h = 480
        scale_y = fb_h / float(gui_h)
        total_gui_h = int(round((len(slice_paths) * fb_h - 102) / scale_y))
        meta = {
            "guiWidth": int(round(fb_w / scale_y)),
            "guiHeight": gui_h,
            "totalGuiHeight": 3798 if len(slice_paths) == 8 else total_gui_h,
            "splitGuiY": 1977 if len(slice_paths) == 8 else total_gui_h // 2,
            "fbWidth": fb_w,
            "fbHeight": fb_h,
            "numSlices": len(slice_paths),
        }
    return slice_paths, meta


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Capture and stitch the MeteorBounce / Frankenstein Master Functions & Origin Poster."
    )
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=REPO_ROOT,
        help="Output directory for stitched posters (default: repository root).",
    )
    parser.add_argument(
        "--readme-output",
        type=Path,
        default=None,
        help="Optional file path to write a README-ready copy of the widescreen poster.",
    )
    parser.add_argument(
        "--max-width",
        type=int,
        default=None,
        help="Optional maximum pixel width for `--readme-output` (downscales with Lanczos).",
    )
    parser.add_argument(
        "--keep-slices",
        action="store_true",
        help="Keep individual `poster_slice_XX.png` framebuffer captures in `--slices-dir`.",
    )
    parser.add_argument(
        "--slices-dir",
        type=Path,
        default=REPO_ROOT / "scripts/artifacts/poster_slices",
        help="Directory to store/read individual slices when `--keep-slices` fits.",
    )
    parser.add_argument(
        "--restitch-from",
        type=Path,
        default=None,
        help="Skip launching Minecraft and re-stitch existing `poster_slice_*.png` files from this directory.",
    )
    parser.add_argument(
        "--connect-only",
        action="store_true",
        help="Connect to an already-running patched client instead of patching/compiling/launching.",
    )
    parser.add_argument(
        "--startup-timeout",
        type=float,
        default=180.0,
        help="Seconds to wait for client startup and sandbox adapter initialization (default: 180).",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)

    if args.restitch_from is not None:
        slice_paths, meta = load_existing_slices(args.restitch_from)
        stitch_posters(
            slice_paths=slice_paths,
            meta=meta,
            out_dir=args.out_dir,
            readme_output=args.readme_output,
            max_width=args.max_width,
        )
        return 0

    def _sig_handler(signum: int, _frame: Any) -> None:
        raise KeyboardInterrupt(f"Received signal {signum}, cleaning up temporary poster files...")

    signal.signal(signal.SIGINT, _sig_handler)
    signal.signal(signal.SIGTERM, _sig_handler)

    target_slices_dir = args.slices_dir if args.keep_slices else None
    with temporary_poster_mod(apply_patch=not args.connect_only):
        with managed_client_session(
            connect_only=args.connect_only,
            startup_timeout=args.startup_timeout,
        ) as client:
            slice_paths, meta = capture_slices_from_client(client, slices_dir=target_slices_dir)
            stitch_posters(
                slice_paths=slice_paths,
                meta=meta,
                out_dir=args.out_dir,
                readme_output=args.readme_output,
                max_width=args.max_width,
            )

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
