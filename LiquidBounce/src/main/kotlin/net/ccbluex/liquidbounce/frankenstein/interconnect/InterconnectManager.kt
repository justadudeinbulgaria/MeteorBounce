/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.frankenstein.interconnect

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.config.types.RangedValue
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.ValueChangedEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptClientModule
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.config.autoconfig.AutoConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * InterconnectManager coordinates equivalent and counterpart modules
 * across LiquidBounce, Meteor, and Wurst.
 *
 * Provides:
 * 1. Unified Family discovery (e.g. KillAura in LB, Wurst, and Meteor).
 * 2. Multi-Deploy (Overwrite Combination) to run multiple engines simultaneously.
 * 3. Bidirectional customization option synchronization (Range, FOV, Speed, etc.).
 */
object InterconnectManager : EventListener {

    data class InterconnectFamily(
        val id: String,
        val displayName: String,
        val memberNames: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        @Volatile var multiDeploy: Boolean = false,
        @Volatile var syncOptions: Boolean = true
    ) {
        fun toJsonObject(): JsonObject {
            val obj = JsonObject()
            obj.addProperty("id", id)
            obj.addProperty("displayName", displayName)
            obj.addProperty("multiDeploy", multiDeploy)
            obj.addProperty("syncOptions", syncOptions)

            val membersArray = JsonArray()
            val activeMembersArray = JsonArray()

            for (mName in memberNames) {
                val mod = ModuleManager[mName]
                val item = JsonObject()
                item.addProperty("name", mName)
                val engine = classifyEngine(
                    moduleName = mName,
                    isMeteor = mod is MeteorModuleAdapter,
                    isWurst = mod is WurstHackAdapter,
                    isCev = mod is WurstHackAdapter && mod.isCev,
                    isThunder = mod?.isThunder == true,
                    isAnubis = mod?.isAnubis == true,
                    isScript = mod is ScriptClientModule,
                )
                item.addProperty("engine", engine)
                val isEnabled = mod?.enabled == true
                item.addProperty("enabled", isEnabled)
                membersArray.add(item)
                if (isEnabled) {
                    activeMembersArray.add(mName)
                }
            }

            obj.add("members", membersArray)
            obj.add("activeMembers", activeMembersArray)
            obj.addProperty("activeCount", activeMembersArray.size())
            obj.addProperty("totalMembers", memberNames.size)
            return obj
        }
    }

    private val families = ConcurrentHashMap<String, InterconnectFamily>()
    private val moduleToFamily = ConcurrentHashMap<String, String>()

    @Volatile
    private var isDeploying = false

    @Volatile
    private var isSyncingValues = false

    @Volatile
    private var initialized = false

    init {
        registerBuiltInFamilies()
    }

    fun register() {
        if (initialized) return
        initialized = true

        handler<ModuleToggleEvent> { event ->
            onModuleToggled(event.moduleName, event.enabled)
        }

        handler<ValueChangedEvent> { event ->
            handleValueChanged(event.value)
        }

        handler<DisconnectEvent> {
            isDeploying = false
            isSyncingValues = false
        }

        handler<WorldChangeEvent> {
            isDeploying = false
            isSyncingValues = false
        }

        logger.info("[Frankenstein] InterconnectManager registered.")
    }

    @Suppress("LongParameterList")
    internal fun classifyEngine(
        moduleName: String,
        isMeteor: Boolean = false,
        isWurst: Boolean = false,
        isCev: Boolean = false,
        isThunder: Boolean = false,
        isAnubis: Boolean = false,
        isScript: Boolean = false,
    ): String = when {
        isScript || moduleName.endsWith(" - Script") -> "SCRIPT"
        isCev -> "CEV"
        isMeteor || moduleName.endsWith(" - Meteor") -> "METEOR"
        isWurst || moduleName.endsWith(" - Wurst") -> "WURST"
        isThunder -> "THUNDER"
        isAnubis -> "ANUBIS"
        else -> "LIQUIDBOUNCE"
    }

    private fun registerBuiltInFamilies() {
        registerFamily(
            "killaura",
            "KillAura",
            setOf("KillAura", "Killaura - Wurst", "KillAura - Meteor", "GhostKillAura")
        )
        registerFamily(
            "fly",
            "Flight",
            setOf("Fly", "Flight - Wurst", "Flight - Meteor", "GhostFlight")
        )
        registerFamily(
            "autototem",
            "AutoTotem",
            setOf("AutoTotem", "AutoTotem - Wurst", "Offhand - Meteor", "Auto Totem - Meteor", "AutoInvTotem")
        )
        registerFamily(
            "jesus",
            "Jesus (WaterWalk)",
            setOf("Jesus", "Jesus - Wurst", "Jesus - Meteor")
        )
        registerFamily(
            "nofall",
            "NoFall",
            setOf("NoFall", "NoFall - Wurst", "No Fall - Meteor")
        )
        registerFamily(
            "sprint",
            "Sprint",
            setOf("Sprint", "Sprint - Wurst", "AutoSprint - Wurst", "Sprint - Meteor")
        )
        registerFamily(
            "fastplace",
            "FastPlace",
            setOf("FastPlace", "FastPlace - Wurst", "Fast Use - Meteor")
        )
        registerFamily(
            "fullbright",
            "FullBright",
            setOf("FullBright", "Fullbright - Wurst", "Fullbright - Meteor")
        )
        registerFamily(
            "criticals",
            "Criticals",
            setOf("Criticals", "Criticals - Wurst", "Criticals - Meteor")
        )
        registerFamily(
            "speed",
            "Speed",
            setOf("Speed", "Speed - Wurst", "Speed - Meteor")
        )
        registerFamily(
            "step",
            "Step",
            setOf("Step", "Step - Wurst", "Step - Meteor")
        )
        registerFamily(
            "fastbreak",
            "FastBreak",
            setOf("FastBreak", "FastBreak - Wurst", "Fast Break - Meteor")
        )
        registerFamily(
            "tracers",
            "Tracers",
            setOf("Tracers", "Tracers - Wurst", "Tracers - Meteor")
        )
        registerFamily(
            "esp",
            "ESP",
            setOf("ESP", "MobESP - Wurst", "PlayerESP - Wurst", "ESP - Meteor", "PlayerDetection", "TargetEsp")
        )
        registerFamily(
            "antibot",
            "AntiBot",
            setOf("AntiBot", "AntiBot - Wurst", "Anti Bot - Meteor")
        )
        registerFamily(
            "autoarmor",
            "AutoArmor",
            setOf("AutoArmor", "AutoArmor - Wurst", "Auto Armor - Meteor")
        )
        registerFamily(
            "storageesp",
            "StorageESP",
            setOf("StorageESP", "ChestESP - Wurst", "ItemESP - Wurst", "Storage ESP - Meteor")
        )
        registerFamily(
            "mace",
            "Mace",
            setOf("MaceKill", "MaceSwap", "AutoMace - Wurst", "MaceDMG - Wurst")
        )
        registerFamily(
            "spear",
            "Spear",
            setOf("SpearKill", "SpearSwap", "SpearAssist - Wurst")
        )
        registerFamily(
            "chunkfinder",
            "ChunkFinder",
            setOf("NewChunks", "PrimeChunkFinder", "NewChunks - Wurst", "NewerNewChunks - Wurst")
        )
        registerFamily(
            "crystalaura",
            "CrystalAura",
            setOf("CrystalAura", "CrystalAura - Wurst", "Crystal Aura - Meteor", "ThunderCrystal", "CrystalOptimizer")
        )
        registerFamily(
            "shieldbreaker",
            "ShieldBreaker",
            setOf("ShieldBreaker", "AutoAxe - Wurst", "ShieldBreaker - Wurst")
        )
        registerFamily(
            "antitrap",
            "AntiTrap / Blocker",
            setOf("AntiTrap", "Blocker", "Surround", "Surround - Meteor")
        )
        registerFamily(
            "debrisfinder",
            "Ancient Debris Finder",
            setOf("NetheriteFinder", "AncientDebrisESP - Wurst", "Search - Meteor")
        )
        registerFamily(
            "spawneresp",
            "Spawner Finder",
            setOf("SpawnerNametags", "MobSpawnerESP - Wurst", "Storage ESP - Meteor")
        )
        registerFamily(
            "holesnap",
            "Hole Safety",
            setOf("HoleSnap", "HoleFiller", "HoleFiller - Meteor")
        )
    }

    private fun registerFamily(id: String, displayName: String, members: Set<String>) {
        val family = families.computeIfAbsent(id) {
            InterconnectFamily(id, displayName)
        }
        for (m in members) {
            family.memberNames.add(m)
            moduleToFamily[m.lowercase(Locale.ENGLISH)] = id
        }
    }

    @Volatile
    private var familiesDiscovered = false
    @Volatile
    private var lastDiscoveredModuleCount = -1

    /**
     * Dynamically discovers and links modules that match across engines.
     * Optimized O(N) single-pass algorithm with cached result.
     */
    fun discoverFamilies() {
        // Unit tests inspect built-in families before Minecraft/ConfigSystem initializes ModuleManager.
        if (NullableBypass.mc() == null) return
        // Check before copying: this runs on every toggle and value change
        if (familiesDiscovered && ModuleManager.size == lastDiscoveredModuleCount) return
        val currentModules = ModuleManager.toList()
        val count = currentModules.size

        synchronized(this) {
            if (familiesDiscovered && count == lastDiscoveredModuleCount) return
            lastDiscoveredModuleCount = count

            val grouped = currentModules.groupBy { normalizeModuleName(it.name) }
            for ((baseKey, matched) in grouped) {
                if (baseKey.length < 3 || matched.size <= 1) continue

                val familyId = baseKey
                // Prefer the unsuffixed (LiquidBounce) name; otherwise drop the engine suffix
                val displayName = matched.firstOrNull { !it.name.contains(" - ") }?.name
                    ?: matched.first().name.removeSuffix(" - Meteor").removeSuffix(" - Wurst")
                val family = families.computeIfAbsent(familyId) {
                    InterconnectFamily(familyId, displayName)
                }
                for (m in matched) {
                    family.memberNames.add(m.name)
                    moduleToFamily.putIfAbsent(m.name.lowercase(Locale.ENGLISH), familyId)
                }
            }
            familiesDiscovered = true
        }
    }

    fun getFamily(familyId: String): InterconnectFamily? {
        discoverFamilies()
        val lower = familyId.lowercase(Locale.ENGLISH)
        return families[lower] ?: moduleToFamily[lower]?.let { families[it] }
    }

    fun getFamilyByModule(moduleName: String): InterconnectFamily? {
        discoverFamilies()
        val lower = moduleName.lowercase(Locale.ENGLISH)
        val fid = moduleToFamily[lower] ?: families[lower]?.id ?: return null
        return families[fid]
    }

    fun getAllFamilies(): List<InterconnectFamily> {
        discoverFamilies()
        return families.values.filter { it.memberNames.size > 1 }.sortedBy { it.displayName }
    }

    fun setMultiDeploy(familyId: String, enabled: Boolean): Boolean {
        val fam = getFamily(familyId) ?: return false
        fam.multiDeploy = enabled
        logger.info("[Frankenstein] Interconnect family '{}' multiDeploy set to {}", familyId, enabled)
        return true
    }

    fun setSyncOptions(familyId: String, enabled: Boolean): Boolean {
        val fam = getFamily(familyId) ?: return false
        fam.syncOptions = enabled
        logger.info("[Frankenstein] Interconnect family '{}' syncOptions set to {}", familyId, enabled)
        return true
    }

    /**
     * Deploys all modules in this family together (Multi-Deploy override).
     */
    fun deployTogether(familyId: String): List<String> {
        val fam = getFamily(familyId) ?: return emptyList()
        fam.multiDeploy = true // Automatically enable multiDeploy override

        isDeploying = true
        val enabled = mutableListOf<String>()
        try {
            for (mName in fam.memberNames) {
                val mod = ModuleManager[mName] ?: continue
                if (!mod.enabled) {
                    mod.enabled = true
                }
                enabled.add(mName)
            }
            // Synchronize options if enabled
            if (fam.syncOptions) {
                val primary = fam.memberNames.firstOrNull { !it.contains("-") && ModuleManager[it] != null }
                    ?: fam.memberNames.firstOrNull { ModuleManager[it] != null }
                if (primary != null) {
                    syncFamilySettings(familyId, primary)
                }
            }
        } finally {
            isDeploying = false
        }

        logger.info("[Frankenstein] Deployed family '{}' together: {}", familyId, enabled)
        return enabled
    }

    /**
     * Disarms/disables all modules in this family.
     */
    fun disarmFamily(familyId: String): List<String> {
        val fam = getFamily(familyId) ?: return emptyList()
        isDeploying = true
        val disabled = mutableListOf<String>()
        try {
            for (mName in fam.memberNames) {
                val mod = ModuleManager[mName] ?: continue
                if (mod.enabled) {
                    mod.enabled = false
                }
                disabled.add(mName)
            }
        } finally {
            isDeploying = false
        }

        logger.info("[Frankenstein] Disarmed family '{}': {}", familyId, disabled)
        return disabled
    }

    /**
     * Handles module toggling according to family multiDeploy state.
     */
    fun onModuleToggled(moduleName: String, enabled: Boolean) {
        if (isDeploying) return
        val fam = getFamilyByModule(moduleName) ?: return

        // If Multi-Deploy is DISABLED and this module was enabled, disable sister modules
        if (!fam.multiDeploy && enabled) {
            isDeploying = true
            try {
                for (sibling in fam.memberNames) {
                    if (sibling.equals(moduleName, ignoreCase = true)) continue
                    val sMod = ModuleManager[sibling] ?: continue
                    if (sMod.enabled) {
                        sMod.enabled = false
                        logger.info(
                            "[Frankenstein] Coordinated sync: disabled sibling '{}' while '{}' is active (Multi-Deploy OFF)",
                            sibling, moduleName
                        )
                    }
                }
            } finally {
                isDeploying = false
            }
        }
    }

    /**
     * Handles value changes and synchronizes matching options to sister modules.
     */
    private fun handleValueChanged(value: Value<*>) {
        if (isSyncingValues) return
        // Values fire change events while a config is deserialized; syncing then would let
        // whichever sibling loads last overwrite the others' saved options
        if (AutoConfig.loadingNow) return
        if (value.name.equals("Enabled", ignoreCase = true) ||
            value.name.equals("Bind", ignoreCase = true) ||
            value.name.equals("Hidden", ignoreCase = true)) return
        val parent = findParentModule(value) ?: return
        val fam = getFamilyByModule(parent.name) ?: return
        if (!fam.syncOptions) return

        isSyncingValues = true
        try {
            val normSrc = normalizeOptionName(value.name)
            // e.g. LB KillAura has its attack "Range" and FightBot's pathing "Range"; don't guess
            if (uniqueLeafValue(parent, normSrc) !== value) return

            for (siblingName in fam.memberNames) {
                if (siblingName.equals(parent.name, ignoreCase = true)) continue
                val sMod = ModuleManager[siblingName] ?: continue
                val targetVal = uniqueLeafValue(sMod, normSrc) ?: continue
                syncSingleValue(value, targetVal)
            }
        } finally {
            isSyncingValues = false
        }
    }

    /**
     * Manually synchronizes all matching settings from sourceModule to sister modules in the family.
     */
    fun syncFamilySettings(familyId: String, sourceModuleName: String?): Int {
        val fam = getFamily(familyId) ?: return 0
        val srcName = sourceModuleName ?: fam.memberNames.firstOrNull { ModuleManager[it] != null } ?: return 0
        val srcMod = ModuleManager[srcName] ?: return 0

        isSyncingValues = true
        var syncedCount = 0
        try {
            val srcValues = getLeafValues(srcMod)
            for (siblingName in fam.memberNames) {
                if (siblingName.equals(srcName, ignoreCase = true)) continue
                val sMod = ModuleManager[siblingName] ?: continue

                for (srcVal in srcValues) {
                    val normSrc = normalizeOptionName(srcVal.name)
                    if (uniqueLeafValue(srcMod, normSrc) !== srcVal) continue
                    val targetVal = uniqueLeafValue(sMod, normSrc) ?: continue
                    // syncSingleValue skips Enabled/Bind/Hidden itself
                    if (syncSingleValue(srcVal, targetVal)) {
                        syncedCount++
                    }
                }
            }
        } finally {
            isSyncingValues = false
        }

        logger.info(
            "[Frankenstein] Synchronized {} options across family '{}' from source '{}'",
            syncedCount, familyId, srcName
        )
        return syncedCount
    }

    /**
     * Converts option values whose meaning differs between engines. FOV is a half-angle in
     * LiquidBounce and Meteor (max 180 = everything) but the full cone in Wurst (max 360):
     * copying 180 raw restricted Wurst Killaura to targets in front of the player.
     */
    private fun convertBetweenEngines(source: Value<*>, target: RangedValue<*>, value: Double): Double {
        if (normalizeOptionName(source.name) != "fov") return value
        val sourceMax = ((source as? RangedValue<*>)?.range?.endInclusive as? Number)?.toDouble() ?: return value
        val targetMax = (target.range.endInclusive as Number).toDouble()
        return OptionSyncMath.convertFov(value, sourceMax, targetMax)
    }

    private fun syncNumber(source: Value<*>, target: Value<*>, srcVal: Number): Boolean {
        if (target !is RangedValue<*>) {
            target.setByString(srcVal.toString())
            return true
        }

        val num = convertBetweenEngines(source, target, srcVal.toDouble())
        val min = (target.range.start as Number).toDouble()
        val max = (target.range.endInclusive as Number).toDouble()
        // Outside the target's range means a different unit or meaning: skip rather than clamp
        // (clamping turned a 50-block pathing range into attack range 10)
        if (num < min || num > max) return false

        target.setByString(
            when (target.range.start) {
                is Int -> num.roundToInt().toString()
                is Long -> num.roundToLong().toString()
                is Float -> num.toFloat().toString()
                else -> num.toString()
            }
        )
        return true
    }

    private fun syncSingleValue(source: Value<*>, target: Value<*>): Boolean {
        if (source.name.equals("Enabled", ignoreCase = true) || source.name.equals("Bind", ignoreCase = true) || source.name.equals("Hidden", ignoreCase = true)) return false
        if (target.name.equals("Enabled", ignoreCase = true) || target.name.equals("Bind", ignoreCase = true) || target.name.equals("Hidden", ignoreCase = true)) return false
        if (target.isImmutable) return false

        val srcVal = source.get()
        if (target.get().toString() == srcVal.toString()) return false
        return try {
            when (srcVal) {
                is Boolean -> {
                    target.setByString(srcVal.toString())
                    true
                }
                is Number -> syncNumber(source, target, srcVal)
                is String -> {
                    target.setByString(srcVal)
                    true
                }
                else -> {
                    target.setByString(srcVal.toString())
                    true
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private val moduleLeafCache = ConcurrentHashMap<String, List<Value<*>>>()

    /**
     * The module's only leaf value with this normalized name, or null when there is none or several
     * (nested groups reuse names like "Range" with unrelated meanings).
     */
    private fun uniqueLeafValue(module: ClientModule, normalizedName: String): Value<*>? =
        getLeafValues(module).singleOrNull { normalizeOptionName(it.name) == normalizedName }

    private fun getLeafValues(module: ClientModule): List<Value<*>> {
        return moduleLeafCache.computeIfAbsent(module.name) {
            collectLeafValues(module)
        }
    }

    private fun collectLeafValues(group: ValueGroup): List<Value<*>> {
        val list = mutableListOf<Value<*>>()
        for (v in group.inner) {
            if (v is ValueGroup) {
                list.addAll(collectLeafValues(v))
            } else {
                list.add(v)
            }
        }
        return list
    }

    @Volatile
    private var parentIndex: Map<Value<*>, ClientModule> = emptyMap()

    @Volatile
    private var parentIndexModuleCount = -1

    /**
     * Owning module of a value. Served from an identity index rebuilt only when modules are added;
     * scanning every module's values on each change made slider drags stutter, and values outside
     * any module (ClickGUI, theme settings) were rescanned on every single change.
     */
    private fun findParentModule(value: Value<*>): ClientModule? {
        if (ModuleManager.size != parentIndexModuleCount) rebuildParentIndex()
        return parentIndex[value]
    }

    @Synchronized
    private fun rebuildParentIndex() {
        val modules = ModuleManager.toList()
        if (modules.size == parentIndexModuleCount) return

        val index = java.util.IdentityHashMap<Value<*>, ClientModule>()
        for (module in modules) {
            for (leaf in getLeafValues(module)) index[leaf] = module
        }
        parentIndex = index
        parentIndexModuleCount = modules.size
    }

    private val NON_ALPHANUMERIC = Regex("[^a-zA-Z0-9]")

    private fun normalizeModuleName(name: String): String {
        return name
            .replace(" - Meteor", "", ignoreCase = true)
            .replace(" - Wurst", "", ignoreCase = true)
            .replace(" - Script", "", ignoreCase = true)
            .replace("Ghost", "", ignoreCase = true)
            .replace(NON_ALPHANUMERIC, "")
            .lowercase(Locale.ENGLISH)
    }

    private fun normalizeOptionName(name: String): String {
        return name
            .replace(NON_ALPHANUMERIC, "")
            .lowercase(Locale.ENGLISH)
    }
}
