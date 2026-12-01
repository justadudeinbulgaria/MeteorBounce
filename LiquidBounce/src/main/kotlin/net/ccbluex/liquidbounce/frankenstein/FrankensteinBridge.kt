/*
 * Frankenstein Bridge controller.
 *
 * Waits for LiquidBounce to finish initializing, then bootstraps the headless
 * Meteor sandbox and wires event/module adapters.
 */
package net.ccbluex.liquidbounce.frankenstein

import meteordevelopment.meteorclient.MeteorClient
import meteordevelopment.meteorclient.addons.AddonManager
import meteordevelopment.meteorclient.systems.modules.Module
import meteordevelopment.meteorclient.systems.modules.Modules
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.EventTransmuter
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.AdapterStateSync
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleProxy
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneEngineLinks
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoalRenderer
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneRenderer
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneNotifier
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.config.autoconfig.AutoConfig
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomationPublisher

object FrankensteinBridge : EventListener {

    enum class SandboxState { OFFLINE, ONLINE, FAILED }

    @Volatile
    var sandboxState = SandboxState.OFFLINE
        private set

    @Volatile
    var sandboxFailure: String? = null
        private set

    @Volatile
    private var initialized = false

    @Volatile
    private var welcomed = false

    @Volatile
    private var moduleConfigReloaded = false

    /**
     * Both sandboxes finished starting and their adapters are registered with their saved state.
     * The interop API comes up earlier, so tools should wait for this before listing modules.
     */
    val isReady: Boolean
        get() = moduleConfigReloaded

    fun register() {
        // Initialize the shared smart services so their event handlers are registered
        SmartContext
        ConflictMonitor
        SmartAutomationPublisher
        BaritoneService
        BaritonePauseArbiter
        BaritoneEngineLinks
        BaritoneNotifier
        ModuleBaritone.Sync
        BaritoneGoalRenderer
        ZoneRenderer

        handler<GameTickEvent> {
            // Stagger heavy sandbox bootstrap across separate ticks so the Render Thread
            // pumps smooth animation frames between Meteor init and module config reload.
            if (!initialized) {
                maybeInitialize()
                return@handler
            }
            if (!moduleConfigReloaded) {
                maybeReloadModuleConfig()
                return@handler
            }
            maybeWelcome()
        }
        logger.info("[Frankenstein] Bridge registered; waiting for LiquidBounce initialization.")
    }

    private fun maybeInitialize() {
        if (initialized || !LiquidBounce.isInitialized) return

        initialized = true
        logger.info("[Frankenstein] LiquidBounce initialized; bootstrapping headless Meteor sandbox.")

        try {
            MeteorClient.init()
            ModuleProxy.registerGhostModules()
            registerRealModules()
            EventTransmuter.register()
            InterconnectManager.register()
            sandboxState = SandboxState.ONLINE

            val loaded = runCatching { Modules.get().getAll().size }.getOrDefault(0)
            val adapted = ModuleManager.filter { it is MeteorModuleAdapter }.size
            val addons = runCatching {
                AddonManager.ADDONS.filter { it !== MeteorClient.ADDON }.map { it.name }
            }.getOrDefault(emptyList())

            val addonNames = if (addons.isEmpty()) "None" else addons.joinToString()
            logger.info("=================================================================")
            logger.info("MeteorBounce / Frankenstein Bridge Online")
            logger.info(" * Meteor Core: {} modules ({} adapted)", loaded, adapted)
            logger.info(" * Meteor Addons: {} loaded -> {}", addons.size, addonNames)
            logger.info("=================================================================")
        } catch (t: Throwable) {
            sandboxState = SandboxState.FAILED
            sandboxFailure = t.message ?: t.javaClass.simpleName
            logger.error("[Frankenstein] Failed to initialize headless Meteor sandbox.", t)
        }
    }

    /**
     * LiquidBounce loads the modules config before [LiquidBounce.isInitialized], but the Meteor and
     * Wurst adapters are only registered after it, so their saved state is never applied, and the
     * next config store overwrites it with defaults. Load the modules config again once both
     * sandboxes have registered their adapters.
     *
     * This must wait for both: [ConfigSystem.load] stores right after loading, which would drop
     * the saved entries of any adapter not registered yet.
     */
    private fun maybeReloadModuleConfig() {
        if (moduleConfigReloaded) return
        if (sandboxState == SandboxState.OFFLINE || WurstBridge.sandboxState == WurstBridge.SandboxState.OFFLINE) {
            return
        }

        moduleConfigReloaded = true
        // Loading flag keeps the interconnect option sync from firing for every deserialized value
        AutoConfig.withLoading {
            ConfigSystem.load(ModuleManager.modulesConfig)
        }
        logger.info("[Frankenstein] Reloaded modules config with Meteor/Wurst adapters registered.")

        AdapterStateSync.register()
    }

    /**
     * Greets the user once per session, deferred until a world is actually
     * joined so the message lands in chat instead of the log.
     */
    private fun maybeWelcome() {
        if (welcomed || sandboxState != SandboxState.ONLINE) return
        if (mc.player == null || mc.connection == null) return

        welcomed = true
        logger.info("[Frankenstein] Delivered startup diagnostic message to chat.")

        val loaded = runCatching { Modules.get().getAll().size }.getOrDefault(0)
        val adapted = ModuleManager.filter { it is MeteorModuleAdapter }.size
        val wurstAdapted = ModuleManager.filter { it is WurstHackAdapter }.size
        val totalModules = ModuleManager.size
        val addons = runCatching {
            AddonManager.ADDONS.filter { it !== MeteorClient.ADDON }.map { it.name }
        }.getOrDefault(emptyList())

        val bannerMeta = MessageMetadata(prefix = false)
        runCatching {
            chat(regular("§5═══════════════════════════════════════════"), bannerMeta)
            chat(regular("§d✦ §lMeteor§fBounce §8│ §7Unified Engine Status"), bannerMeta)
            chat(regular("§5 ├─ §fMeteor Engine: §d$loaded modules §7($adapted adapted)"), bannerMeta)
            chat(regular("§5 ├─ §fWurst Engine:  §d$wurstAdapted hacks §7adapted"), bannerMeta)
            chat(regular("§5 ├─ §fTotal Modules: §f$totalModules §7active across engines"), bannerMeta)
            if (addons.isEmpty()) {
                chat(regular("§5 ├─ §fMeteor Addons: §c0 loaded §7(Folder: §drun/meteor-addons/§7)"), bannerMeta)
            } else {
                chat(regular("§5 ├─ §fMeteor Addons: §d${addons.size} loaded §7(${addons.joinToString(", ")})"), bannerMeta)
            }
            chat(regular("§5 └─ §fQuick Commands: §d.mb §7(status) §8· §d.custui §7(UI) §8· §d.help"), bannerMeta)
            chat(regular("§5═══════════════════════════════════════════"), bannerMeta)
        }.onFailure {
            logger.warn("[Frankenstein] Welcome message failed: {}", it.message)
        }
    }

    private fun registerRealModules() {
        val ghostNames = setOf("kill-aura", "flight")
        for (module: Module in Modules.get().getAll()) {
            // Skip ghost proxies and any module whose logic is already handled by LB natives.
            if (module.name in ghostNames) continue
            try {
                MeteorModuleAdapter.wrap(module)
            } catch (t: Throwable) {
                logger.warn("[Frankenstein] Failed to adapt Meteor module {}: {}", module.name, t.message)
            }
        }
        logger.info("[Frankenstein] Real Meteor modules exposed in LiquidBounce UI.")
    }
}
