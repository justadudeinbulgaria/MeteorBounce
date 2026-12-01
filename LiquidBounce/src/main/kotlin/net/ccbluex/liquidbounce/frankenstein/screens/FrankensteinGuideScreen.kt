/*
 * This file is part of MeteorBounce / Frankenstein.
 * Comprehensive in-game guide and documentation screen.
 * Covers master keybinds, cross-engine module encyclopedia, multi-deploy, and server presets.
 * Optimized for zero-garbage collection, virtualized list rendering, and pre-compiled text components.
 */
package net.ccbluex.liquidbounce.frankenstein.screens

import net.ccbluex.liquidbounce.frankenstein.util.keyName
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.CevFeatures
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer
import net.ccbluex.liquidbounce.frankenstein.preset.PresetManager
import net.ccbluex.liquidbounce.render.withPush
import net.ccbluex.liquidbounce.utils.text.toText
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW
import kotlin.math.max
import kotlin.math.min

class FrankensteinGuideScreen @JvmOverloads constructor(
    private val prevScreen: Screen?,
    initialTab: GuideTab = GuideTab.KEYBINDS
) : Screen(Component.literal("MeteorBounce Guide")) {

    enum class GuideTab(val title: String, val shortTitle: String, val shortcutNum: Int) {
        KEYBINDS("⚡ Keybinds", "⚡ Keys", 1),
        MODULE_GUIDE("📚 Module Guide", "📚 Modules", 2),
        MULTI_DEPLOY("⚔ Multi-Deploy", "⚔ Multi", 3),
        PRESETS("⚙ Presets", "⚙ Presets", 4),
        NATIVE_DIAGNOSTICS("🔬 Native & SIMD", "🔬 Native", 5)
    }

    private var currentTab = initialTab
    private var searchQuery = ""
    private var searchBox: EditBox? = null
    private var selectedCategory: String = "ALL"

    // Module Guide state
    private var moduleScrollOffset = 0
    private var selectedModuleIndex = -1
    private val cardHeight = 38
    private var filteredEntries: List<GuideModuleCache.Entry> = emptyList()

    // Presets state
    private var presetScrollOffset = 0
    private var selectedPresetIndex = -1
    private var filteredPresets: List<PresetItem> = emptyList()

    // Multi-Deploy state
    private var multiDeployScrollOffset = 0
    private var selectedFamilyIndex = -1

    // Keybinds state
    private var keybindScrollOffset = 0
    private var filteredKeybinds: List<KeybindItem> = emptyList()

    // Scrollbar drag tracking
    private var isDraggingScrollbar = false
    private var dragStartMouseY = 0
    private var dragStartScrollOffset = 0

    companion object {
        private val TITLE_MAIN = Component.literal("§d☄ MeteorBounce Unified Client §7- §fGuide & Help")

        // Badges
        private val BADGE_ENABLED = Component.literal("§a[ENABLED]")
        private val BADGE_DISABLED = Component.literal("§7[DISABLED]")
        private val BADGE_MULTI_ACTIVE = Component.literal("§6[Multi: ACTIVE]")
        private val BADGE_MULTI_READY = Component.literal("§e[Multi: Ready]")

        // Multi-Deploy Tab Components
        private val MD_TITLE = Component.literal("§6Cross-Engine Multi-Deploy Architecture")
        private val MD_SUB1 = Component.literal("§7Normally, enabling Meteor KillAura disables LiquidBounce KillAura.")
        private val MD_SUB2 = Component.literal("§7With §6Multi-Deploy§7, modules from several engines run at the same time.")
        private val MD_CAPABILITIES = Component.literal("§eKey Capabilities:")
        private val MD_POINT1 = Component.literal("§b1. Rotation Arbitration §7- Highest priority angle smoothly controls aim.")
        private val MD_POINT2 = Component.literal("§b2. Hotpoint Targeting  §7- Native C++ SIMD Head/Chest targeting on all engines.")
        private val MD_POINT3 = Component.literal("§b3. Option Sync        §7- Changing range or FOV syncs across LB & Meteor.")
        private val MD_POINT4 = Component.literal("§b4. Conflict warnings §7- The ClickGUI warns when modules fight over aim or keys.")

        // Native Tab Components
        private val NAT_HEADER = Component.literal("§cHigh-Performance Native C++ Subsystems")
        private val NAT_SUB = Component.literal("§7Powered by §6libfrankenstein_native.dylib §7& Java 25 Foreign Function Memory.")
        private val NAT_CAP_HEADER = Component.literal("§eNative Engine Capabilities:")
        private val NAT_POINT1 = Component.literal("§b• Zero-GC Circular Telemetry §7: 240-frame buffer tracking 1% lows & jitter")
        private val NAT_POINT2 = Component.literal("§b• SIMD Vectorized 4x4 Math   §7: 42.7M entities/s world-to-screen projection")
        private val NAT_POINT3 = Component.literal("§b• 3D Hotpoint Targeting      §7: Minimal (839ns), Standard (1.2µs), Aggressive")

        private val PRESET_SUBTITLE = Component.literal("§7Direct Quick Action: Click Apply or press Enter to load server presets.")

        data class PresetItem(
            val id: String,
            val nameComp: Component,
            val activeComp: Component,
            val descComp: Component,
            val searchIndex: String
        )

        data class KeybindItem(
            val section: String,
            val key: String,
            val name: String,
            val desc: String,
            val isCustomModule: Boolean = false,
            val moduleName: String = "",
            val isEnabled: Boolean = false,
            val searchIndex: String = "$key $name $desc $section".lowercase()
        )

        /** Built-in presets, described by [PresetManager] so the guide, `.help` and the presets agree. */
        private val BUILTIN_PRESETS: List<PresetItem>
            get() = PresetManager.builtIns.map { preset ->
                PresetItem(
                    preset.name,
                    Component.literal("§e${preset.name}"),
                    Component.literal("§a✔ ${preset.name}"),
                    Component.literal(preset.description),
                    "${preset.name} ${preset.description}".lowercase()
                )
            }

        private val MASTER_KEYBINDS = listOf(
            KeybindItem("Default keys", "Right Shift", "ClickGUI", "All modules from every engine, plus the HUD editor and Interconnect Hub tabs"),
            KeybindItem("Default keys", "Period (.)", "Commands", "Start a chat message with . to run .help, .bind, .preset and more"),
            KeybindItem("Other screens", ".keyboard", "Visual keybinds", "Assign module binds on an on-screen keyboard"),
            KeybindItem("Other screens", ".xpgui / .altgui", "Alternate ClickGUIs", "Windows XP and Meteor-style module screens from CevAPI"),
            KeybindItem("Other screens", ".worldmap", "World map", "Fullscreen map of explored chunks"),
            KeybindItem("Other screens", ".help gui", "This guide", "Reopen this screen on any tab"),
            KeybindItem("Binding", ".bind <module> <key>", "Bind a module", "Modules have no keys by default; e.g. .bind killaura r"),
            KeybindItem("Binding", ".binds", "List binds", "Shows every bound module across all engines")
        )
    }

    override fun init() {
        clearWidgets()

        val centerX = width / 2
        val tabWidth = min(96, (width - 40) / GuideTab.entries.size)
        val totalTabsWidth = tabWidth * GuideTab.entries.size
        val tabStartX = centerX - totalTabsWidth / 2

        // Tab selection buttons with shortcut numbers
        GuideTab.entries.forEachIndexed { index, tab ->
            val isSelected = tab == currentTab
            val name = if (tabWidth < 80) tab.shortTitle else tab.title
            val label = if (isSelected) "§6[${tab.shortcutNum} $name]" else "§7${tab.shortcutNum} $name"
            addRenderableWidget(
                Button.builder(Component.literal(label)) {
                    switchTab(tab)
                }.bounds(tabStartX + index * tabWidth, 22, tabWidth - 2, 18).build()
            )
        }

        when (currentTab) {
            GuideTab.KEYBINDS -> initKeybindsTab()
            GuideTab.MODULE_GUIDE -> initModuleGuideTab()
            GuideTab.MULTI_DEPLOY -> initMultiDeployTab()
            GuideTab.PRESETS -> initPresetsTab()
            GuideTab.NATIVE_DIAGNOSTICS -> initNativeTab()
        }

        // Footer Done button
        addRenderableWidget(
            Button.builder(Component.literal("Done")) {
                onClose()
            }.bounds(centerX - 80, height - 24, 160, 20).build()
        )
    }

    private fun switchTab(tab: GuideTab) {
        if (currentTab != tab) {
            currentTab = tab
            moduleScrollOffset = 0
            selectedModuleIndex = -1
            presetScrollOffset = 0
            selectedPresetIndex = -1
            multiDeployScrollOffset = 0
            selectedFamilyIndex = -1
            keybindScrollOffset = 0
            init()
        }
    }

    private fun createSearchBox(hintText: String): EditBox {
        val centerX = width / 2
        val boxWidth = min(280, width - 60)
        val box = EditBox(font, centerX - boxWidth / 2, 43, boxWidth, 16, Component.literal("Search"))
        box.setHint(Component.literal(hintText))
        box.setValue(searchQuery)
        box.setResponder { query ->
            searchQuery = query
            onSearchQueryUpdated()
        }
        return box
    }

    private fun onSearchQueryUpdated() {
        when (currentTab) {
            GuideTab.MODULE_GUIDE -> {
                moduleScrollOffset = 0
                selectedModuleIndex = -1
                updateFilteredModules()
            }
            GuideTab.PRESETS -> {
                presetScrollOffset = 0
                selectedPresetIndex = -1
                updateFilteredPresets()
            }
            GuideTab.KEYBINDS -> {
                keybindScrollOffset = 0
                updateFilteredKeybinds()
            }
            else -> {}
        }
    }

    private fun updateFilteredModules() {
        val all = GuideModuleCache.getEntries()
        val query = searchQuery.trim().lowercase()

        filteredEntries = all.filter { entry ->
            val matchesCategory = when (selectedCategory) {
                "ALL" -> true
                "COMBAT" -> entry.category == ModuleCategories.COMBAT
                "MOVEMENT" -> entry.category == ModuleCategories.MOVEMENT
                "RENDER" -> entry.category == ModuleCategories.RENDER
                "PLAYER" -> entry.category == ModuleCategories.PLAYER
                "EXPLOIT" -> entry.category == ModuleCategories.EXPLOIT || entry.category == ModuleCategories.MISC
                else -> true
            }
            val matchesQuery = query.isEmpty() || entry.searchIndex.contains(query)
            matchesCategory && matchesQuery
        }

        val viewportHeight = height - 116
        val maxScroll = max(0, filteredEntries.size * cardHeight - viewportHeight)
        moduleScrollOffset = moduleScrollOffset.coerceIn(0, maxScroll)
    }

    private fun updateFilteredPresets() {
        val query = searchQuery.trim().lowercase()
        val list = mutableListOf<PresetItem>()

        for (item in BUILTIN_PRESETS) {
            if (query.isEmpty() || item.searchIndex.contains(query)) {
                list.add(item)
            }
        }

        // Add custom presets from disk
        val customPresets = PresetManager.getAvailablePresets()
        for (name in customPresets) {
            if (BUILTIN_PRESETS.none { it.id.equals(name, ignoreCase = true) }) {
                val searchIdx = "$name custom server preset".lowercase()
                if (query.isEmpty() || searchIdx.contains(query)) {
                    list.add(
                        PresetItem(
                            name,
                            Component.literal("§e$name"),
                            Component.literal("§a✔ $name"),
                            Component.literal("Custom Server Configuration Preset"),
                            searchIdx
                        )
                    )
                }
            }
        }

        filteredPresets = list
        val viewportHeight = height - 116
        val maxScroll = max(0, filteredPresets.size * 38 - viewportHeight)
        presetScrollOffset = presetScrollOffset.coerceIn(0, maxScroll)
    }

    private fun updateFilteredKeybinds() {
        val query = searchQuery.trim().lowercase()
        val list = mutableListOf<KeybindItem>()

        // 1. Master GUIs and Default shortcuts
        for (item in MASTER_KEYBINDS) {
            if (query.isEmpty() || item.searchIndex.contains(query)) {
                list.add(item)
            }
        }

        // 2. Active custom module binds from ModuleManager
        val boundModules = net.ccbluex.liquidbounce.features.module.ModuleManager.filter { !it.bind.isUnbound }
        for (mod in boundModules) {
            val keyStr = "[${mod.bind.keyName}]"
            val item = KeybindItem(
                section = "Custom Module Binds",
                key = keyStr,
                name = mod.name,
                desc = "Bound module in ${mod.category.tag} (Status: ${if (mod.enabled) "Active" else "Idle"})",
                isCustomModule = true,
                moduleName = mod.name,
                isEnabled = mod.enabled,
                searchIndex = "$keyStr ${mod.name} ${mod.category.tag} ${mod.bind.keyName}".lowercase()
            )
            if (query.isEmpty() || item.searchIndex.contains(query)) {
                list.add(item)
            }
        }

        filteredKeybinds = list
        val viewportHeight = height - 116
        val maxScroll = max(0, filteredKeybinds.size * 26 - viewportHeight)
        keybindScrollOffset = keybindScrollOffset.coerceIn(0, maxScroll)
    }

    private fun initKeybindsTab() {
        searchBox = addRenderableWidget(createSearchBox("Search keybinds (e.g. R, Shift, KillAura, GUI)..."))
        updateFilteredKeybinds()

        addRenderableWidget(
            Button.builder(Component.literal("Open Visual Keymap UI...")) {
                CevFeatures.openKeyboardBinds(this)
            }.bounds(width / 2 - 100, height - 48, 200, 20).build()
        )
    }

    private fun initModuleGuideTab() {
        val centerX = width / 2
        searchBox = addRenderableWidget(createSearchBox("Search modules across LB, Meteor, Wurst, Thunder..."))

        // Category filter buttons
        val cats = listOf("ALL", "COMBAT", "MOVEMENT", "RENDER", "PLAYER", "EXPLOIT")
        val catBtnW = min(56, (width - 40) / cats.size)
        val catStartX = centerX - (catBtnW * cats.size) / 2

        cats.forEachIndexed { i, cat ->
            val isSelected = cat == selectedCategory
            val title = if (isSelected) "§e$cat" else "§7$cat"
            addRenderableWidget(
                Button.builder(Component.literal(title)) {
                    selectedCategory = cat
                    moduleScrollOffset = 0
                    selectedModuleIndex = -1
                    updateFilteredModules()
                    init()
                }.bounds(catStartX + i * catBtnW, 63, catBtnW - 2, 15).build()
            )
        }

        updateFilteredModules()
    }

    private fun initMultiDeployTab() {
        val families = InterconnectManager.getAllFamilies().toList()
        if (selectedFamilyIndex !in families.indices) {
            selectedFamilyIndex = 0
        }
    }

    private fun initPresetsTab() {
        searchBox = addRenderableWidget(createSearchBox("Search presets (e.g. Grim, 2b2t, Vulcan, Legit, SIMD)..."))
        updateFilteredPresets()
    }

    private fun initNativeTab() {
        val centerX = width / 2
        var yPos = min(135, height - 120)

        addRenderableWidget(
            Button.builder(Component.literal("Native SIMD Math: " + if (NativeGraphicsOptimizer.enabled) "§aON" else "§cOFF")) { btn ->
                NativeGraphicsOptimizer.enabled = !NativeGraphicsOptimizer.enabled
                btn.message = Component.literal("Native SIMD Math: " + if (NativeGraphicsOptimizer.enabled) "§aON" else "§cOFF")
            }.bounds(centerX - 120, yPos, 240, 18).build()
        )

        yPos += 22
        addRenderableWidget(
            Button.builder(Component.literal("BBox Matrix Cache: " + if (NativeGraphicsOptimizer.cacheBoundingBoxes) "§aON" else "§cOFF")) { btn ->
                NativeGraphicsOptimizer.cacheBoundingBoxes = !NativeGraphicsOptimizer.cacheBoundingBoxes
                btn.message = Component.literal("BBox Matrix Cache: " + if (NativeGraphicsOptimizer.cacheBoundingBoxes) "§aON" else "§cOFF")
            }.bounds(centerX - 120, yPos, 240, 18).build()
        )

        yPos += 22
        addRenderableWidget(
            Button.builder(Component.literal("Particle Culling: " + if (NativeGraphicsOptimizer.particleCulling) "§aON" else "§cOFF")) { btn ->
                NativeGraphicsOptimizer.particleCulling = !NativeGraphicsOptimizer.particleCulling
                btn.message = Component.literal("Particle Culling: " + if (NativeGraphicsOptimizer.particleCulling) "§aON" else "§cOFF")
            }.bounds(centerX - 120, yPos, 240, 18).build()
        )
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        when (currentTab) {
            GuideTab.MODULE_GUIDE -> {
                val viewportHeight = height - 116
                val maxScroll = max(0, filteredEntries.size * cardHeight - viewportHeight)
                moduleScrollOffset = (moduleScrollOffset - verticalAmount * 34).toInt().coerceIn(0, maxScroll)
                return true
            }
            GuideTab.PRESETS -> {
                val viewportHeight = height - 116
                val maxScroll = max(0, filteredPresets.size * 38 - viewportHeight)
                presetScrollOffset = (presetScrollOffset - verticalAmount * 34).toInt().coerceIn(0, maxScroll)
                return true
            }
            GuideTab.KEYBINDS -> {
                val viewportHeight = height - 116
                val maxScroll = max(0, filteredKeybinds.size * 26 - viewportHeight)
                keybindScrollOffset = (keybindScrollOffset - verticalAmount * 26).toInt().coerceIn(0, maxScroll)
                return true
            }
            GuideTab.MULTI_DEPLOY -> {
                val families = InterconnectManager.getAllFamilies()
                val viewportHeight = height - 165
                val maxScroll = max(0, families.size * 22 - viewportHeight)
                multiDeployScrollOffset = (multiDeployScrollOffset - verticalAmount * 22).toInt().coerceIn(0, maxScroll)
                return true
            }
            else -> {}
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val mouseX = event.x().toInt()
        val mouseY = event.y().toInt()

        when (currentTab) {
            GuideTab.MODULE_GUIDE -> {
                val startY = 88
                val viewportHeight = height - 116
                val endY = startY + viewportHeight
                val totalHeight = filteredEntries.size * cardHeight

                // Check scrollbar drag
                if (totalHeight > viewportHeight && mouseX in (width - 20)..(width - 10) && mouseY in startY..endY) {
                    isDraggingScrollbar = true
                    dragStartMouseY = mouseY
                    dragStartScrollOffset = moduleScrollOffset
                    val scrollRatio = (mouseY - startY).toFloat() / viewportHeight.toFloat()
                    val maxScroll = totalHeight - viewportHeight
                    moduleScrollOffset = (scrollRatio * maxScroll).toInt().coerceIn(0, maxScroll)
                    return true
                }

                // Check module card click
                if (mouseY in startY..endY && mouseX in 22..(width - 22)) {
                    val relativeY = mouseY - startY + moduleScrollOffset
                    val clickedIndex = relativeY / cardHeight
                    if (clickedIndex in filteredEntries.indices) {
                        val entry = filteredEntries[clickedIndex]
                        entry.module.enabled = !entry.module.enabled
                        selectedModuleIndex = clickedIndex
                        lastTooltipEntry = null
                        return true
                    }
                }
            }
            GuideTab.PRESETS -> {
                val startY = 70
                val viewportHeight = height - 116
                val endY = startY + viewportHeight
                val centerX = width / 2
                val cardWidth = min(400, width - 40)
                val cardX = centerX - cardWidth / 2

                if (mouseY in startY..endY && mouseX in cardX..(cardX + cardWidth)) {
                    val relativeY = mouseY - startY + presetScrollOffset
                    val clickedIndex = relativeY / 38
                    if (clickedIndex in filteredPresets.indices) {
                        val preset = filteredPresets[clickedIndex]
                        selectedPresetIndex = clickedIndex
                        PresetManager.applyPreset(preset.id)
                        init()
                        return true
                    }
                }
            }
            GuideTab.MULTI_DEPLOY -> {
                val startY = 70
                val viewportHeight = height - 165
                val endY = startY + viewportHeight
                val centerX = width / 2
                val families = InterconnectManager.getAllFamilies()

                if (mouseY in startY..endY && mouseX in (centerX - 130)..(centerX + 130)) {
                    val relativeY = mouseY - startY + multiDeployScrollOffset
                    val clickedIndex = relativeY / 22
                    if (clickedIndex in families.indices) {
                        val fam = families[clickedIndex]
                        fam.multiDeploy = !fam.multiDeploy
                        selectedFamilyIndex = clickedIndex
                        return true
                    }
                }
            }
            GuideTab.KEYBINDS -> {
                val startY = 66
                val viewportHeight = height - 120
                val endY = startY + viewportHeight
                val centerX = width / 2
                val cardWidth = min(420, width - 40)
                val cardX = centerX - cardWidth / 2

                if (mouseY in startY..endY && mouseX in cardX..(cardX + cardWidth)) {
                    val relativeY = mouseY - startY + keybindScrollOffset
                    val clickedIndex = relativeY / 26
                    if (clickedIndex in filteredKeybinds.indices) {
                        val item = filteredKeybinds[clickedIndex]
                        if (item.isCustomModule) {
                            val mod = net.ccbluex.liquidbounce.features.module.ModuleManager[item.moduleName]
                            if (mod != null) {
                                mod.enabled = !mod.enabled
                                updateFilteredKeybinds()
                                return true
                            }
                        }
                    }
                }
            }
            else -> {}
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        isDraggingScrollbar = false
        return super.mouseReleased(event)
    }

    override fun mouseDragged(event: MouseButtonEvent, deltaX: Double, deltaY: Double): Boolean {
        if (isDraggingScrollbar && currentTab == GuideTab.MODULE_GUIDE) {
            val startY = 88
            val viewportHeight = height - 116
            val totalHeight = filteredEntries.size * cardHeight
            val maxScroll = max(0, totalHeight - viewportHeight)
            if (maxScroll > 0) {
                val delta = (event.y().toInt() - dragStartMouseY).toFloat() / viewportHeight.toFloat()
                moduleScrollOffset = (dragStartScrollOffset + delta * maxScroll).toInt().coerceIn(0, maxScroll)
            }
            return true
        }
        return super.mouseDragged(event, deltaX, deltaY)
    }

    override fun isPauseScreen(): Boolean = false

    override fun onClose() {
        if (prevScreen != null) {
            minecraft.gui.setScreen(prevScreen)
        } else if (minecraft.level == null) {
            net.ccbluex.liquidbounce.integration.screen.CustomScreenType.TITLE.open()
        } else {
            minecraft.gui.setScreen(null)
        }
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        // 1. ESC handling: If search has text, clear query; if empty, unfocus; if unfocused, close screen
        if (input.key == GLFW.GLFW_KEY_ESCAPE) {
            if (searchBox?.isFocused == true) {
                if (searchBox?.value?.isNotEmpty() == true) {
                    searchBox?.value = ""
                    searchQuery = ""
                    onSearchQueryUpdated()
                    return true
                }
                searchBox?.isFocused = false
                return true
            }
            onClose()
            return true
        }

        // 2. Tab switching via Number keys 1-5 when search box is not actively focused
        if (searchBox?.isFocused != true) {
            when (input.key) {
                GLFW.GLFW_KEY_1, GLFW.GLFW_KEY_KP_1 -> { switchTab(GuideTab.KEYBINDS); return true }
                GLFW.GLFW_KEY_2, GLFW.GLFW_KEY_KP_2 -> { switchTab(GuideTab.MODULE_GUIDE); return true }
                GLFW.GLFW_KEY_3, GLFW.GLFW_KEY_KP_3 -> { switchTab(GuideTab.MULTI_DEPLOY); return true }
                GLFW.GLFW_KEY_4, GLFW.GLFW_KEY_KP_4 -> { switchTab(GuideTab.PRESETS); return true }
                GLFW.GLFW_KEY_5, GLFW.GLFW_KEY_KP_5 -> { switchTab(GuideTab.NATIVE_DIAGNOSTICS); return true }
            }

            // Arrow Tab switching
            if (input.key == GLFW.GLFW_KEY_LEFT) {
                val prevOrdinal = (currentTab.ordinal - 1 + GuideTab.entries.size) % GuideTab.entries.size
                switchTab(GuideTab.entries[prevOrdinal])
                return true
            }
            if (input.key == GLFW.GLFW_KEY_RIGHT) {
                val nextOrdinal = (currentTab.ordinal + 1) % GuideTab.entries.size
                switchTab(GuideTab.entries[nextOrdinal])
                return true
            }
            if (input.key == GLFW.GLFW_KEY_TAB) {
                val delta = if (input.hasShiftDown()) -1 else 1
                val nextOrdinal = (currentTab.ordinal + delta + GuideTab.entries.size) % GuideTab.entries.size
                switchTab(GuideTab.entries[nextOrdinal])
                return true
            }
        }

        // 3. Navigation and Enter / Space Actions inside Tabs
        when (currentTab) {
            GuideTab.MODULE_GUIDE -> {
                val viewportHeight = height - 116
                val maxScroll = max(0, filteredEntries.size * cardHeight - viewportHeight)

                when (input.key) {
                    GLFW.GLFW_KEY_UP -> {
                        selectedModuleIndex = max(0, selectedModuleIndex - 1)
                        if (selectedModuleIndex * cardHeight < moduleScrollOffset) {
                            moduleScrollOffset = selectedModuleIndex * cardHeight
                        }
                        return true
                    }
                    GLFW.GLFW_KEY_DOWN -> {
                        selectedModuleIndex = min(filteredEntries.size - 1, selectedModuleIndex + 1)
                        if ((selectedModuleIndex + 1) * cardHeight > moduleScrollOffset + viewportHeight) {
                            moduleScrollOffset = (selectedModuleIndex + 1) * cardHeight - viewportHeight
                        }
                        return true
                    }
                    GLFW.GLFW_KEY_PAGE_UP -> {
                        moduleScrollOffset = (moduleScrollOffset - viewportHeight).coerceIn(0, maxScroll)
                        return true
                    }
                    GLFW.GLFW_KEY_PAGE_DOWN -> {
                        moduleScrollOffset = (moduleScrollOffset + viewportHeight).coerceIn(0, maxScroll)
                        return true
                    }
                    GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_SPACE -> {
                        if (selectedModuleIndex in filteredEntries.indices && searchBox?.isFocused != true) {
                            val entry = filteredEntries[selectedModuleIndex]
                            entry.module.enabled = !entry.module.enabled
                            lastTooltipEntry = null
                            return true
                        }
                    }
                }
            }
            GuideTab.PRESETS -> {
                val viewportHeight = height - 116
                when (input.key) {
                    GLFW.GLFW_KEY_UP -> {
                        selectedPresetIndex = max(0, selectedPresetIndex - 1)
                        if (selectedPresetIndex * 38 < presetScrollOffset) {
                            presetScrollOffset = selectedPresetIndex * 38
                        }
                        return true
                    }
                    GLFW.GLFW_KEY_DOWN -> {
                        selectedPresetIndex = min(filteredPresets.size - 1, selectedPresetIndex + 1)
                        if ((selectedPresetIndex + 1) * 38 > presetScrollOffset + viewportHeight) {
                            presetScrollOffset = (selectedPresetIndex + 1) * 38 - viewportHeight
                        }
                        return true
                    }
                    GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_SPACE -> {
                        if (selectedPresetIndex in filteredPresets.indices && searchBox?.isFocused != true) {
                            val preset = filteredPresets[selectedPresetIndex]
                            PresetManager.applyPreset(preset.id)
                            init()
                            return true
                        }
                    }
                }
            }
            GuideTab.MULTI_DEPLOY -> {
                val families = InterconnectManager.getAllFamilies()
                when (input.key) {
                    GLFW.GLFW_KEY_UP -> {
                        selectedFamilyIndex = max(0, selectedFamilyIndex - 1)
                        return true
                    }
                    GLFW.GLFW_KEY_DOWN -> {
                        selectedFamilyIndex = min(families.size - 1, selectedFamilyIndex + 1)
                        return true
                    }
                    GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_SPACE -> {
                        if (selectedFamilyIndex in families.indices) {
                            val fam = families[selectedFamilyIndex]
                            fam.multiDeploy = !fam.multiDeploy
                            return true
                        }
                    }
                }
            }
            GuideTab.KEYBINDS -> {
                val viewportHeight = height - 116
                val maxScroll = max(0, filteredKeybinds.size * 26 - viewportHeight)
                when (input.key) {
                    GLFW.GLFW_KEY_UP -> {
                        keybindScrollOffset = (keybindScrollOffset - 26).coerceIn(0, maxScroll)
                        return true
                    }
                    GLFW.GLFW_KEY_DOWN -> {
                        keybindScrollOffset = (keybindScrollOffset + 26).coerceIn(0, maxScroll)
                        return true
                    }
                }
            }
            else -> {}
        }

        return super.keyPressed(input)
    }

    override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        // Dimmed backdrop
        context.fill(0, 0, width, height, 0xD00A0E18.toInt())

        super.extractRenderState(context, mouseX, mouseY, delta)

        // Header Title
        context.centeredText(font, TITLE_MAIN, width / 2, 7, 0xFFFFFFFF.toInt())

        when (currentTab) {
            GuideTab.KEYBINDS -> renderKeybinds(context, mouseX, mouseY)
            GuideTab.MODULE_GUIDE -> renderModuleGuide(context, mouseX, mouseY)
            GuideTab.MULTI_DEPLOY -> renderMultiDeploy(context, mouseX, mouseY)
            GuideTab.PRESETS -> renderPresets(context, mouseX, mouseY)
            GuideTab.NATIVE_DIAGNOSTICS -> renderNativeDiagnostics(context)
        }
    }

    private fun renderKeybinds(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val startY = 66
        val viewportHeight = height - 120
        val endY = startY + viewportHeight
        val centerX = width / 2
        val cardWidth = min(420, width - 40)
        val cardX = centerX - cardWidth / 2

        val countText = "Showing ${filteredKeybinds.size} bindings | Type to search | Click module binds to toggle"
        context.centeredText(font, Component.literal(countText), width / 2, startY - 2, 0xFFAAAAAA.toInt())

        val itemH = 26
        val startIndex = max(0, keybindScrollOffset / itemH)
        val endIndex = min(filteredKeybinds.size - 1, (keybindScrollOffset + viewportHeight) / itemH + 1)

        val scissorRect = ScreenRectangle(cardX - 4, startY + 8, cardWidth + 8, viewportHeight - 8)
        context.scissorStack.withPush(scissorRect) {
            for (index in startIndex..endIndex) {
                val item = filteredKeybinds[index]
                val itemY = startY + 10 + (index * itemH) - keybindScrollOffset

                if (itemY + itemH >= startY && itemY <= endY) {
                    val isHovered = mouseX in cardX..(cardX + cardWidth) && mouseY in itemY..(itemY + itemH - 2)
                    val bg = if (isHovered) 0xA0223048.toInt() else 0x75141924.toInt()

                    context.fill(cardX, itemY, cardX + cardWidth, itemY + itemH - 2, bg)

                    // Key badge
                    context.text(font, Component.literal("§d${item.key}"), cardX + 6, itemY + 4, 0xFFC084FC.toInt())

                    // Name
                    val nameColor = if (item.isEnabled) 0xFF55FF55.toInt() else 0xFFFFFFFF.toInt()
                    context.text(font, Component.literal(item.name), cardX + 85, itemY + 4, nameColor)

                    // Section badge or status
                    val secText = if (item.isCustomModule) {
                        if (item.isEnabled) "§a[ON]" else "§7[OFF]"
                    } else {
                        "§e${item.section}"
                    }
                    context.text(font, Component.literal(secText), cardX + cardWidth - 80, itemY + 4, 0xFFFFFFFF.toInt())

                    // Truncated description
                    val descDisplay = font.substrByWidth(Component.literal("§7${item.desc}"), cardWidth - 95).string
                    context.text(font, Component.literal(descDisplay), cardX + 85, itemY + 14, 0xFFCCCCCC.toInt())
                }
            }
        }

        // Scrollbar
        val totalHeight = filteredKeybinds.size * itemH
        if (totalHeight > viewportHeight) {
            val scrollRatio = viewportHeight.toFloat() / totalHeight.toFloat()
            val barH = max(16, (viewportHeight * scrollRatio).toInt())
            val maxScroll = totalHeight - viewportHeight
            val barY = startY + 8 + ((keybindScrollOffset.toFloat() / maxScroll) * (viewportHeight - barH)).toInt()
            context.fill(cardX + cardWidth + 3, startY + 8, cardX + cardWidth + 7, endY, 0x40000000)
            context.fill(cardX + cardWidth + 3, barY, cardX + cardWidth + 7, barY + barH, 0xFFA855F7.toInt())
        }
    }

    private fun renderModuleGuide(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val startY = 92
        val viewportHeight = height - 120
        val endY = startY + viewportHeight

        val countText = "Showing ${filteredEntries.size} modules | Click/Enter to toggle | Keys 1-5 or Arrows to switch tabs"
        context.centeredText(font, Component.literal(countText), width / 2, startY - 10, 0xFFAAAAAA.toInt())

        val startIndex = max(0, moduleScrollOffset / cardHeight)
        val endIndex = min(filteredEntries.size - 1, (moduleScrollOffset + viewportHeight) / cardHeight + 1)

        var hoveredEntry: GuideModuleCache.Entry? = null

        val scissorRect = ScreenRectangle(20, startY, width - 40, viewportHeight)
        context.scissorStack.withPush(scissorRect) {
            for (index in startIndex..endIndex) {
                val entry = filteredEntries[index]
                val cardY = startY + (index * cardHeight) - moduleScrollOffset

                if (cardY + cardHeight >= startY && cardY <= endY) {
                    val isHovered = mouseX in 22..(width - 22) && mouseY in cardY..(cardY + cardHeight - 2)
                    val isSelected = index == selectedModuleIndex
                    val bg = when {
                        isSelected -> 0xB0344A68.toInt()
                        isHovered -> 0xA0223048.toInt()
                        else -> 0x75141924.toInt()
                    }

                    if (isHovered) {
                        hoveredEntry = entry
                    }

                    // Card background
                    context.fill(22, cardY, width - 22, cardY + cardHeight - 2, bg)

                    // Selection border outline if keyboard-selected
                    if (isSelected) {
                        context.fill(22, cardY, width - 22, cardY + 1, 0xFFFFAA00.toInt())
                        context.fill(22, cardY + cardHeight - 3, width - 22, cardY + cardHeight - 2, 0xFFFFAA00.toInt())
                        context.fill(22, cardY, 23, cardY + cardHeight - 2, 0xFFFFAA00.toInt())
                        context.fill(width - 23, cardY, width - 22, cardY + cardHeight - 2, 0xFFFFAA00.toInt())
                    }

                    // Engine badge
                    context.text(font, entry.engineBadgeComponent, 28, cardY + 4, entry.engineColor)

                    // Module name
                    val nameCol = if (entry.module.enabled) 0xFF55FF55.toInt() else 0xFFFFFFFF.toInt()
                    context.text(font, entry.nameComponent, 112, cardY + 4, nameCol)

                    // Keybind badge if bound
                    if (entry.keyComponent != null) {
                        val nameW = font.width(entry.nameComponent)
                        context.text(font, entry.keyComponent, 116 + nameW, cardY + 4, 0xFFFFFF55.toInt())
                    }

                    // State badge
                    val stateComp = if (entry.module.enabled) BADGE_ENABLED else BADGE_DISABLED
                    context.text(font, stateComp, width - 80, cardY + 4, 0xFFFFFFFF.toInt())

                    // Multi-deploy badge if applicable
                    if (entry.familyName != null) {
                        val fam = InterconnectManager.getFamilyByModule(entry.name)
                        val mDeployComp = if (fam?.multiDeploy == true) BADGE_MULTI_ACTIVE else BADGE_MULTI_READY
                        context.text(font, mDeployComp, width - 210, cardY + 4, 0xFFFFFF55.toInt())
                    }

                    // Clean truncated description that never bleeds into badges
                    val maxDescWidth = width - 110
                    val cleanDesc = font.substrByWidth(entry.cardDescriptionComponent, maxDescWidth).string
                    context.text(font, Component.literal(cleanDesc), 28, cardY + 18, 0xFFCCCCCC.toInt())
                }
            }
        }

        // Scrollbar
        val totalHeight = filteredEntries.size * cardHeight
        if (totalHeight > viewportHeight) {
            val scrollRatio = viewportHeight.toFloat() / totalHeight.toFloat()
            val barH = max(16, (viewportHeight * scrollRatio).toInt())
            val maxScroll = totalHeight - viewportHeight
            val barY = startY + ((moduleScrollOffset.toFloat() / maxScroll) * (viewportHeight - barH)).toInt()
            context.fill(width - 18, startY, width - 14, endY, 0x40000000)
            context.fill(width - 18, barY, width - 14, barY + barH, 0xFFA855F7.toInt())
        }

        if (hoveredEntry != null) {
            renderModuleTooltip(context, hoveredEntry, mouseX, mouseY)
        }
    }

    private var lastTooltipEntry: GuideModuleCache.Entry? = null
    private var tooltipLines: List<Component> = emptyList()

    private fun renderModuleTooltip(context: GuiGraphicsExtractor, entry: GuideModuleCache.Entry, mouseX: Int, mouseY: Int) {
        if (lastTooltipEntry != entry) {
            val lines = ArrayList<Component>(8)
            val keyStr = if (entry.keyName.isNotEmpty() && entry.keyName != "None") " §e[Key: ${entry.keyName}]" else ""
            lines.add(Component.literal("§6[${entry.engineName}] §f${entry.name}$keyStr §7(${entry.categoryTag})"))
            lines.add(if (entry.module.enabled) Component.literal("§aStatus: Enabled") else Component.literal("§7Status: Disabled"))

            if (entry.familyName != null) {
                val fam = InterconnectManager.getFamilyByModule(entry.name)
                val mDeployStr = if (fam?.multiDeploy == true) "§6Multi-Deploy: ACTIVE" else "§eMulti-Deploy: Ready"
                lines.add(Component.literal(mDeployStr))
            }

            val splitDesc = font.split(Component.literal("§7${entry.fullDescription}"), 260)
            for (line in splitDesc) {
                lines.add(line.toText())
            }
            lines.add(Component.literal("§8(Click card or press Enter to toggle)"))

            tooltipLines = lines
            lastTooltipEntry = entry
        }

        drawTooltipBox(context, tooltipLines, mouseX, mouseY)
    }

    private fun drawTooltipBox(context: GuiGraphicsExtractor, lines: List<Component>, mouseX: Int, mouseY: Int) {
        val tooltipW = 270
        val tooltipH = lines.size * 11 + 8
        val tipX = (mouseX + 12).coerceAtMost(width - tooltipW - 8)
        val tipY = (mouseY - 10).coerceIn(10, height - tooltipH - 10)

        context.fill(tipX - 3, tipY - 3, tipX + tooltipW + 3, tipY + tooltipH + 3, 0xF2080C14.toInt())
        context.fill(tipX - 4, tipY - 4, tipX + tooltipW + 4, tipY - 3, 0xFF6B2FA0.toInt())
        context.fill(tipX - 4, tipY + tooltipH + 3, tipX + tooltipW + 4, tipY + tooltipH + 4, 0xFF6B2FA0.toInt())
        context.fill(tipX - 4, tipY - 3, tipX - 3, tipY + tooltipH + 3, 0xFF6B2FA0.toInt())
        context.fill(tipX + tooltipW + 3, tipY - 3, tipX + tooltipW + 4, tipY + tooltipH + 3, 0xFF6B2FA0.toInt())

        var curY = tipY + 2
        for (line in lines) {
            context.text(font, line, tipX + 2, curY, 0xFFFFFFFF.toInt())
            curY += 11
        }
    }

    private fun renderMultiDeploy(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val centerX = width / 2
        val families = InterconnectManager.getAllFamilies()

        context.text(font, MD_TITLE, centerX - 160, 44, 0xFFFFFFFF.toInt())
        context.text(font, MD_SUB1, centerX - 160, 55, 0xFFCCCCCC.toInt())

        // Dedicated scrollable family buttons viewport (stops safely above Capabilities box)
        val listStartY = 68
        val listEndY = height - 105
        val viewportH = listEndY - listStartY

        val scissorRect = ScreenRectangle(centerX - 135, listStartY, 270, viewportH)
        context.scissorStack.withPush(scissorRect) {
            families.forEachIndexed { i, fam ->
                val btnY = listStartY + (i * 22) - multiDeployScrollOffset
                if (btnY + 20 >= listStartY && btnY <= listEndY) {
                    val isHovered = mouseX in (centerX - 130)..(centerX + 130) && mouseY in btnY..(btnY + 18)
                    val isSelected = i == selectedFamilyIndex
                    val bg = when {
                        fam.multiDeploy -> 0x90284020.toInt()
                        isSelected -> 0x90344A68.toInt()
                        isHovered -> 0x80223048.toInt()
                        else -> 0x60141924.toInt()
                    }

                    context.fill(centerX - 130, btnY, centerX + 130, btnY + 18, bg)
                    if (isSelected) {
                        context.fill(centerX - 130, btnY, centerX + 130, btnY + 1, 0xFFFFAA00.toInt())
                        context.fill(centerX - 130, btnY + 17, centerX + 130, btnY + 18, 0xFFFFAA00.toInt())
                    }

                    val stateText = if (fam.multiDeploy) "§a[MULTI-DEPLOY: ON]" else "§c[MULTI-DEPLOY: OFF]"
                    context.text(font, Component.literal("${fam.displayName} $stateText"), centerX - 124, btnY + 5, 0xFFFFFFFF.toInt())
                }
            }
        }

        // Capabilities Info Box positioned safely at bottom without any button collisions
        val boxY = height - 95
        context.fill(centerX - 165, boxY, centerX + 165, boxY + 68, 0x90101622.toInt())
        context.text(font, MD_CAPABILITIES, centerX - 158, boxY + 6, 0xFFFFFFFF.toInt())
        context.text(font, MD_POINT1, centerX - 158, boxY + 18, 0xFFDDDDDD.toInt())
        context.text(font, MD_POINT2, centerX - 158, boxY + 30, 0xFFDDDDDD.toInt())
        context.text(font, MD_POINT3, centerX - 158, boxY + 42, 0xFFDDDDDD.toInt())
        context.text(font, MD_POINT4, centerX - 158, boxY + 54, 0xFFDDDDDD.toInt())
    }

    /** Full description of the hovered preset card when the card had to cut it off. */
    private var hoveredPresetDescription: String? = null

    private fun renderPresets(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        hoveredPresetDescription = null
        val centerX = width / 2
        val active = PresetManager.activePresetName ?: "Custom / Default"

        val activeComp = Component.literal("Active: §6$active")
        context.centeredText(font, activeComp, centerX, 61, 0xFF55FF55.toInt())

        val startY = 74
        val viewportHeight = height - 104
        val endY = startY + viewportHeight

        val cardW = min(390, width - 40)
        val cardX = centerX - cardW / 2
        val itemH = 38

        val startIndex = max(0, presetScrollOffset / itemH)
        val endIndex = min(filteredPresets.size - 1, (presetScrollOffset + viewportHeight) / itemH + 1)

        val scissorRect = ScreenRectangle(cardX - 4, startY, cardW + 8, viewportHeight)
        context.scissorStack.withPush(scissorRect) {
            for (index in startIndex..endIndex) {
                val preset = filteredPresets[index]
                val cardY = startY + (index * itemH) - presetScrollOffset

                if (cardY + itemH >= startY && cardY <= endY) {
                    val isActive = active.equals(preset.id, ignoreCase = true)
                    val isSelected = index == selectedPresetIndex
                    val isHovered = mouseX in cardX..(cardX + cardW) && mouseY in cardY..(cardY + itemH - 4)

                    val bg = when {
                        isActive -> 0x90284520.toInt()
                        isSelected -> 0x90344A68.toInt()
                        isHovered -> 0x80223048.toInt()
                        else -> 0x75141924.toInt()
                    }

                    // Card backdrop
                    context.fill(cardX, cardY, cardX + cardW, cardY + itemH - 4, bg)

                    // Keyboard selection highlight
                    if (isSelected) {
                        context.fill(cardX, cardY, cardX + cardW, cardY + 1, 0xFFFFAA00.toInt())
                        context.fill(cardX, cardY + itemH - 5, cardX + cardW, cardY + itemH - 4, 0xFFFFAA00.toInt())
                    }

                    // Preset Title (Top line)
                    val titleComp = if (isActive) preset.activeComp else preset.nameComp
                    context.text(font, titleComp, cardX + 8, cardY + 5, 0xFFFFFFFF.toInt())

                    // Truncated Description (Bottom line, bounded strictly before the Quick Action button)
                    val maxDescW = cardW - 105
                    val fullDesc = preset.descComp.string
                    val cleanDesc = font.substrByWidth(preset.descComp, maxDescW).string
                    val truncated = cleanDesc.length < fullDesc.length
                    context.text(
                        font,
                        Component.literal(if (truncated) cleanDesc.dropLast(1) + "…" else cleanDesc),
                        cardX + 8, cardY + 18, 0xFFCCCCCC.toInt()
                    )
                    if (truncated && isHovered) {
                        hoveredPresetDescription = fullDesc
                    }

                    // Quick Action Apply Button
                    val btnX = cardX + cardW - 90
                    val btnY = cardY + 6
                    val btnW = 82
                    val btnH = 20
                    val isBtnHovered = mouseX in btnX..(btnX + btnW) && mouseY in btnY..(btnY + btnH)

                    val btnBg = when {
                        isActive -> 0x90306020.toInt()
                        isBtnHovered -> 0xB0456590.toInt()
                        else -> 0x90203045.toInt()
                    }
                    context.fill(btnX, btnY, btnX + btnW, btnY + btnH, btnBg)
                    val btnText = if (isActive) "§a✔ Active" else "§6Apply"
                    context.centeredText(font, Component.literal(btnText), btnX + btnW / 2, btnY + 6, 0xFFFFFFFF.toInt())
                }
            }
        }

        // Scrollbar
        val totalHeight = filteredPresets.size * itemH
        if (totalHeight > viewportHeight) {
            val scrollRatio = viewportHeight.toFloat() / totalHeight.toFloat()
            val barH = max(16, (viewportHeight * scrollRatio).toInt())
            val maxScroll = totalHeight - viewportHeight
            val barY = startY + ((presetScrollOffset.toFloat() / maxScroll) * (viewportHeight - barH)).toInt()
            context.fill(cardX + cardW + 3, startY, cardX + cardW + 7, endY, 0x40000000)
            context.fill(cardX + cardW + 3, barY, cardX + cardW + 7, barY + barH, 0xFFA855F7.toInt())
        }

        hoveredPresetDescription?.let { description ->
            val lines = font.split(Component.literal("§7$description"), 260).map { it.toText() }
            drawTooltipBox(context, lines, mouseX, mouseY)
        }
    }

    private fun renderNativeDiagnostics(context: GuiGraphicsExtractor) {
        val centerX = width / 2
        val leftX = centerX - 160

        context.text(font, NAT_HEADER, leftX, 44, 0xFFFFFFFF.toInt())
        context.text(font, NAT_SUB, leftX, 56, 0xFFAAAAAA.toInt())

        context.fill(leftX - 6, 70, leftX + 326, 126, 0x90101622.toInt())
        context.text(font, NAT_CAP_HEADER, leftX, 74, 0xFFFFFFFF.toInt())
        context.text(font, NAT_POINT1, leftX, 86, 0xFFDDDDDD.toInt())
        context.text(font, NAT_POINT2, leftX, 98, 0xFFDDDDDD.toInt())
        context.text(font, NAT_POINT3, leftX, 110, 0xFFDDDDDD.toInt())

        val stats = "Saved Matrix Ops: ${NativeGraphicsOptimizer.savedMatrixOpsCount.get()} | Culled: ${NativeGraphicsOptimizer.culledEntitiesCount.get()}"
        context.centeredText(font, Component.literal("§a$stats"), centerX, height - 48, 0xFF55FF55.toInt())
    }
}
