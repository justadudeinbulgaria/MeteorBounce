/*
 * This file is part of MeteorBounce / Frankenstein.
 * Controls optional CevAPI features:
 * 1. Quick Shulker Screen & Chest Mouse Preview
 * 2. Opponent Inspector Screen (OppStatsScreen)
 * 3. Fullscreen Dynamic World Map (WorldMapScreen)
 * 4. Windows XP Theme & AltGUI Screen Layouts
 * + Container UI-Utils Suite (UiUtils / UiUtilsCommandScannerScreen / ServerIntel)
 */
package net.ccbluex.liquidbounce.frankenstein

import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.screens.Screen
import net.wurstclient.WurstClient
import net.wurstclient.altgui.AltGuiScreen
import net.wurstclient.hacks.oppstats.OppStatsScreen
import net.wurstclient.uiutils.UiUtilsCommandScannerScreen
import net.wurstclient.xpgui.XpGuiScreen

object CevFeatures {

    enum class AltGuiMode {
        DEFAULT_LIQUID,
        WINDOWS_XP,
        ALT_GUI
    }

    var preferredAltGui: AltGuiMode = AltGuiMode.DEFAULT_LIQUID

    private fun isWurstReady(): Boolean {
        return WurstBridge.sandboxState == WurstBridge.SandboxState.ONLINE
    }

    /**
     * These functions are also called from the web UI's server threads. Toggling a hack registers
     * listeners in Wurst's non-thread-safe EventManager and touches the player, so it must happen
     * on the game thread.
     */
    private fun <T> onGameThread(block: () -> T): T =
        if (mc.isSameThread) block() else java.util.concurrent.CompletableFuture.supplyAsync({ block() }, mc).join()

    /**
     * 1. Quick Shulker: Opens/triggers shulker inventory without placing it.
     */
    fun openQuickShulker(): Result<String> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        val hack = WurstClient.INSTANCE.hax.quickShulkerHack
        mc.execute {
            if (!hack.isEnabled) {
                hack.isEnabled = true
            }
            hack.triggerFromGui()
        }
        "QuickShulker triggered"
    }

    /**
     * 1. Chest Search & Mouse Preview: Toggles or configures chest search.
     */
    fun toggleChestSearch(): Result<Boolean> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        val hack = WurstClient.INSTANCE.hax.chestSearchHack
        onGameThread {
            hack.isEnabled = !hack.isEnabled
            hack.isEnabled
        }
    }

    /**
     * 2. Opponent Inspector Screen (OppStatsScreen).
     */
    fun openOpponentInspector(parent: Screen? = mc.gui.screen()): Result<Unit> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        val hack = WurstClient.INSTANCE.hax.oppStatsHack
        mc.execute {
            if (!hack.isEnabled) {
                hack.isEnabled = true
            }
            try {
                hack.openScreen()
            } catch (t: Throwable) {
                logger.warn("[CevFeatures] Fallback to direct OppStatsScreen instantiation", t)
                mc.gui.setScreen(OppStatsScreen(parent, hack))
            }
        }
    }

    /**
     * 3. Fullscreen Dynamic World Map (WorldMapScreen).
     */
    fun openWorldMap(): Result<Unit> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        val hack = WurstClient.INSTANCE.hax.mapaHack
        mc.execute {
            if (!hack.isEnabled) {
                hack.isEnabled = true
            }
            hack.openWorldMap()
        }
    }

    /**
     * 4. Windows XP ClickGUI Screen.
     */
    fun openXpGui(): Result<Unit> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        mc.execute {
            mc.gui.setScreen(XpGuiScreen())
        }
    }

    /**
     * 4. AltGUI Screen (Meteor-style tabbed layout).
     */
    fun openAltGui(parent: Screen? = mc.gui.screen()): Result<Unit> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        mc.execute {
            mc.gui.setScreen(AltGuiScreen(parent))
        }
    }

    /**
     * Optional AltGUI toggle: cycles or sets GUI mode.
     */
    fun cycleAltGuiMode(): AltGuiMode {
        preferredAltGui = when (preferredAltGui) {
            AltGuiMode.DEFAULT_LIQUID -> AltGuiMode.WINDOWS_XP
            AltGuiMode.WINDOWS_XP -> AltGuiMode.ALT_GUI
            AltGuiMode.ALT_GUI -> AltGuiMode.DEFAULT_LIQUID
        }
        return preferredAltGui
    }

    /**
     * 4 (Not Suggested): Container UI-Utils Scanner Screen.
     */
    fun openUiUtilsScanner(parent: Screen? = mc.gui.screen()): Result<Unit> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        mc.execute {
            mc.gui.setScreen(UiUtilsCommandScannerScreen(parent))
        }
    }

    /**
     * 4 (Not Suggested): Toggle UI-Utils Hack.
     */
    fun toggleUiUtils(): Result<Boolean> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        val hack = WurstClient.INSTANCE.hax.uiUtilsHack
        onGameThread {
            hack.isEnabled = !hack.isEnabled
            hack.isEnabled
        }
    }

    /**
     * 4 (Not Suggested): Toggle Server Intel Hack.
     */
    fun toggleServerIntel(): Result<Boolean> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        val hack = WurstClient.INSTANCE.hax.serverIntelHack
        onGameThread {
            hack.isEnabled = !hack.isEnabled
            hack.isEnabled
        }
    }

    /**
     * Visual Keyboard Layout Assignment UI (KeyboardBindsScreen).
     */
    fun openKeyboardBinds(parent: Screen? = mc.gui.screen()): Result<Unit> = runCatching {
        if (!isWurstReady()) return Result.failure(IllegalStateException("Wurst sandbox is offline"))
        mc.execute {
            mc.gui.setScreen(net.wurstclient.keymap.KeyboardBindsScreen(parent))
        }
    }

    @JvmStatic
    fun openKeyboardBindsScreen(parent: Screen?) {
        openKeyboardBinds(parent)
    }

    /**
     * Cev UI, XP Style & Graphics Settings Screen.
     */
    fun openCevUiSettings(parent: Screen? = mc.gui.screen()): Result<Unit> = runCatching {
        mc.execute {
            mc.gui.setScreen(net.ccbluex.liquidbounce.frankenstein.screens.CevUiSettingsScreen(parent))
        }
    }

    @JvmStatic
    fun openCevUiSettingsScreen(parent: Screen?) {
        openCevUiSettings(parent)
    }
}
