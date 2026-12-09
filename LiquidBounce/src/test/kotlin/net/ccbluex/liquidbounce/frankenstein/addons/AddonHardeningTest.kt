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
package net.ccbluex.liquidbounce.frankenstein.addons

import com.google.gson.JsonParser
import meteordevelopment.meteorclient.MeteorClient
import meteordevelopment.meteorclient.addons.AddonManager as MeteorAddonManager
import meteordevelopment.meteorclient.addons.MeteorAddon
import meteordevelopment.meteorclient.settings.BoolSetting
import meteordevelopment.meteorclient.settings.ColorSetting
import meteordevelopment.meteorclient.settings.DoubleSetting
import meteordevelopment.meteorclient.settings.EnumSetting
import meteordevelopment.meteorclient.settings.Setting
import meteordevelopment.meteorclient.settings.Settings
import meteordevelopment.meteorclient.systems.modules.Categories
import meteordevelopment.meteorclient.systems.modules.Category
import meteordevelopment.meteorclient.systems.modules.Module
import meteordevelopment.meteorclient.utils.render.color.SettingColor
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.frankenstein.AddonInventory
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.fabricmc.loader.api.ModContainer
import net.fabricmc.loader.api.Version
import net.fabricmc.loader.api.entrypoint.EntrypointContainer
import net.fabricmc.loader.api.metadata.ModMetadata
import net.fabricmc.loader.api.metadata.Person
import net.minecraft.core.BlockPos
import net.wurstclient.addons.AddonManager as WurstAddonManager
import net.wurstclient.addons.WurstAddon
import net.wurstclient.addons.WurstAddonFolderLoader
import net.wurstclient.hack.Hack
import net.wurstclient.settings.SliderSetting
import net.wurstclient.util.text.WText
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.InputStreamReader
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

internal object TestKotlinMeteorAddon : MeteorAddon() {
    var initialized = false

    override fun onInitialize() {
        initialized = true
    }

    override fun getPackage(): String = "net.ccbluex.liquidbounce.frankenstein.addons"
}

internal class TestClassMeteorAddon : MeteorAddon() {
    var initialized = false

    override fun onInitialize() {
        initialized = true
    }

    override fun getPackage(): String = "net.ccbluex.liquidbounce.frankenstein.addons"
}

internal class NullPackageMeteorAddon : MeteorAddon() {
    override fun onInitialize() = Unit

    override fun getPackage(): String? = null
}

internal class ThrowingInitMeteorAddon : MeteorAddon() {
    override fun onInitialize(): Unit = throw IllegalStateException("meteor init boom")

    override fun getPackage(): String = "net.ccbluex.liquidbounce.frankenstein.addons"
}

internal class AttributedAddonHack : Hack("AddonProbeHack", "Custom addon probe hack", false)

internal class UnattributedCevLikeHack : Hack("CevProbeHack", "Cev-style probe hack", false)

internal class FlightHack : Hack("Flight", "Vanilla flight test", false)

internal class PreloadedFabricWurstAddon : WurstAddon() {
    override fun onInitialize() = Unit
}

internal object TestKotlinWurstAddon : WurstAddon() {
    var hackSink: MutableList<Hack>? = null

    override fun onInitialize() {
        hackSink?.add(AttributedAddonHack())
    }
}

internal class TestClassWurstAddon : WurstAddon() {
    var initialized = false

    override fun onInitialize() {
        initialized = true
    }
}

internal class ThrowingWurstAddon : WurstAddon() {
    override fun onInitialize(): Unit = throw IllegalStateException("wurst init boom")
}

internal class NotAnAddon

internal object ToxicClinitProbe {
    @Volatile
    var meteorClinitRan = false

    @Volatile
    var wurstClinitRan = false
}

@Suppress("UtilityClassWithPublicConstructor")
internal class ToxicNonMeteorAddon {
    companion object {
        init {
            ToxicClinitProbe.meteorClinitRan = true
        }
    }
}

@Suppress("UtilityClassWithPublicConstructor")
internal class ToxicNonWurstAddon {
    companion object {
        init {
            ToxicClinitProbe.wurstClinitRan = true
        }
    }
}

internal enum class ConstantBodyMode {
    FAST {
        override fun label(): String = "fast"
    },
    SAFE {
        override fun label(): String = "safe"
    };

    abstract fun label(): String
}

internal class DummyHeadlessMeteorModule : Module(Categories.Misc, "dummy", "dummy")

/**
 * Constructs real Meteor [Module] + [Setting] instances without running [Setting]'s
 * constructor (which calls `Utils.nameToTitle` -> `Utils.<clinit>` -> OpenGL
 * `RenderSystem.getDevice()` in headless JUnit).
 */
internal class HardeningProbeMeteorFixture {
    val module: Module
    val modeSetting: EnumSetting<ConstantBodyMode>
    val nanDoubleSetting: DoubleSetting
    val colorSetting: ColorSetting
    val throwingBoolSetting: BoolSetting
    val reservedNameSetting: BoolSetting
    val generalRangeSetting: DoubleSetting
    val renderRangeSetting: DoubleSetting

    init {
        val settings = Settings()
        val sgGeneral = settings.defaultGroup
        val sgRender = settings.createGroup("Render")

        modeSetting = allocateSetting(
            EnumSetting::class.java,
            name = "mode",
            description = "Enum with constant-specific class bodies",
            defaultValue = ConstantBodyMode.FAST,
        )
        setField(modeSetting, "values", ConstantBodyMode.entries.toTypedArray())
        sgGeneral.add(modeSetting)

        nanDoubleSetting = allocateDoubleSetting(
            name = "nan-speed",
            description = "NaN default with inverted slider bounds",
            defaultValue = Double.NaN,
            sliderMin = 10.0,
            sliderMax = 2.0,
        )
        sgGeneral.add(nanDoubleSetting)

        colorSetting = allocateSetting(
            ColorSetting::class.java,
            name = "tint",
            description = "Color setting that must not mutate initial instance in place",
            defaultValue = SettingColor(10, 20, 30, 255),
        )
        sgGeneral.add(colorSetting)

        throwingBoolSetting = allocateSetting(
            BoolSetting::class.java,
            name = "crash-listener",
            description = "Setting whose onChanged throws",
            defaultValue = false,
            onChanged = Consumer { throw IllegalStateException("broken addon onChanged") },
        )
        sgGeneral.add(throwingBoolSetting)

        reservedNameSetting = allocateSetting(
            BoolSetting::class.java,
            name = "Enabled",
            description = "Collides with built-in ClientModule Enabled value",
            defaultValue = true,
        )
        sgGeneral.add(reservedNameSetting)

        generalRangeSetting = allocateDoubleSetting(
            name = "range",
            description = "",
            defaultValue = 4.0,
            sliderMin = 1.0,
            sliderMax = 8.0,
        )
        sgGeneral.add(generalRangeSetting)

        renderRangeSetting = allocateDoubleSetting(
            name = "range",
            description = "",
            defaultValue = 6.0,
            sliderMin = 1.0,
            sliderMax = 12.0,
        )
        sgRender.add(renderRangeSetting)

        module = allocateInstance(DummyHeadlessMeteorModule::class.java)
        setField(module, "category", Categories.Misc)
        setField(module, "name", "hardening-probe")
        setField(module, "title", "HardeningProbe")
        setField(module, "description", "Tests MeteorModuleAdapter hardening")
        setField(module, "settings", settings)
    }

    companion object {
        private val unsafe: sun.misc.Unsafe by lazy {
            val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            field.isAccessible = true
            field.get(null) as sun.misc.Unsafe
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T> allocateInstance(type: Class<T>): T = unsafe.allocateInstance(type) as T

        private fun setField(target: Any, name: String, value: Any?) {
            var current: Class<*>? = target.javaClass
            while (current != null) {
                try {
                    val field = current.getDeclaredField(name)
                    field.isAccessible = true
                    field.set(target, value)
                    return
                } catch (_: NoSuchFieldException) {
                    current = current.superclass
                }
            }
            error("Field '$name' not found on ${target.javaClass.name}")
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T, S : Setting<T>> allocateSetting(
            type: Class<out Setting<*>>,
            name: String,
            description: String,
            defaultValue: T,
            onChanged: Consumer<T>? = null,
        ): S {
            val instance = allocateInstance(type) as S
            setField(instance, "name", name)
            setField(instance, "title", name)
            setField(instance, "description", description)
            setField(instance, "defaultValue", defaultValue)
            setField(instance, "value", defaultValue)
            setField(instance, "onChanged", onChanged)
            return instance
        }

        private fun allocateDoubleSetting(
            name: String,
            description: String,
            defaultValue: Double,
            sliderMin: Double,
            sliderMax: Double,
        ): DoubleSetting {
            val instance = allocateSetting<Double, DoubleSetting>(
                DoubleSetting::class.java,
                name = name,
                description = description,
                defaultValue = defaultValue,
            )
            setField(instance, "min", Double.NEGATIVE_INFINITY)
            setField(instance, "max", Double.POSITIVE_INFINITY)
            setField(instance, "sliderMin", sliderMin)
            setField(instance, "sliderMax", sliderMax)
            return instance
        }
    }
}

internal class NaNSliderWurstHack : Hack("NaNSliderProbe", "Tests Wurst slider guards", false) {
    val brokenSlider = SliderSetting(
        "BrokenSlider",
        WText.literal("Inverted range with NaN"),
        Double.NaN,
        10.0,
        2.0,
        0.5,
        SliderSetting.ValueDisplay.DECIMAL,
    )

    init {
        addSetting(brokenSlider)
    }
}

@Suppress("TooManyFunctions")
internal class AddonHardeningTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private val registeredCategories = mutableListOf<ModuleCategory>()

    @BeforeEach
    fun setUp() {
        MeteorAddonManager.resetForTests()
        WurstAddonManager.resetForTests()
        WurstAddonFolderLoader.resetForTests()
        TestKotlinMeteorAddon.initialized = false
        TestKotlinWurstAddon.hackSink = null
    }

    @AfterEach
    fun tearDown() {
        for (category in registeredCategories) {
            ModuleCategories.unregister(category)
        }
        registeredCategories.clear()
        TestKotlinWurstAddon.hackSink = null
        MeteorAddonManager.resetForTests()
        WurstAddonManager.resetForTests()
        WurstAddonFolderLoader.resetForTests()
    }

    @Test
    fun `Meteor and Wurst instantiate both Kotlin object INSTANCE and no-arg classes`() {
        val meteorSingleton = MeteorAddonManager.instantiateAddon(TestKotlinMeteorAddon::class.java)
        assertSame(TestKotlinMeteorAddon, meteorSingleton)

        val meteorClassA = MeteorAddonManager.instantiateAddon(TestClassMeteorAddon::class.java)
        val meteorClassB = MeteorAddonManager.instantiateAddon(TestClassMeteorAddon::class.java)
        assertTrue(meteorClassA is TestClassMeteorAddon)
        assertNotSame(meteorClassA, meteorClassB)

        assertThrows(IllegalArgumentException::class.java) {
            MeteorAddonManager.instantiateAddon(NotAnAddon::class.java)
        }

        val wurstSingleton = WurstAddonFolderLoader.instantiateAddon(TestKotlinWurstAddon::class.java)
        assertSame(TestKotlinWurstAddon, wurstSingleton)

        val wurstClassA = WurstAddonFolderLoader.instantiateAddon(TestClassWurstAddon::class.java)
        val wurstClassB = WurstAddonFolderLoader.instantiateAddon(TestClassWurstAddon::class.java)
        assertTrue(wurstClassA is TestClassWurstAddon)
        assertNotSame(wurstClassA, wurstClassB)

        assertThrows(IllegalArgumentException::class.java) {
            WurstAddonFolderLoader.instantiateAddon(NotAnAddon::class.java)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `Meteor folder loader isolates malformed jars and deduplicates by id and entrypoint`(
        @TempDir tempDir: Path,
    ) {
        val fabricAddon = TestClassMeteorAddon().apply {
            name = "Already Fabric Meteor"
            authors = arrayOf("FabricAuthor")
        }
        MeteorAddonManager.registerLoadedAddon("dup-meteor-id", fabricAddon, "fabric")

        writeJar(tempDir.resolve("01-malformed.jar"), "fabric.mod.json" to "{ invalid json")
        writeJar(tempDir.resolve("02-no-manifest.jar"), "README.txt" to "hello")
        writeJar(
            tempDir.resolve("03-duplicate-id.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "dup-meteor-id",
                  "name": "Duplicate Fabric Addon",
                  "entrypoints": { "meteor": "${TestClassMeteorAddon::class.java.name}" }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("04-kotlin-object.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "kotlin-meteor-addon",
                  "name": "Kotlin Meteor Addon",
                  "authors": [],
                  "entrypoints": {
                    "meteor": [{ "adapter": "kotlin", "value": "${TestKotlinMeteorAddon::class.java.name}" }]
                  }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("05-duplicate-entrypoint.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "distinct-id-same-class",
                  "name": "Duplicate Entrypoint",
                  "entrypoints": { "meteor": "${TestKotlinMeteorAddon::class.java.name}" }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("06-missing-class.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "missing-class-addon",
                  "name": "Missing Class Addon",
                  "entrypoints": { "meteor": "com.example.NonExistentMeteorAddon" }
                }
            """.trimIndent(),
        )

        MeteorAddonManager.loadFolderAddons(tempDir, javaClass.classLoader)

        assertEquals(2, MeteorAddonManager.ADDONS.size)
        assertSame(fabricAddon, MeteorAddonManager.ADDONS[0])
        assertSame(TestKotlinMeteorAddon, MeteorAddonManager.ADDONS[1])
        assertEquals(listOf("Unknown"), TestKotlinMeteorAddon.authors.toList())

        val failedStagesById = MeteorAddonManager.FAILED_ADDONS.associate { it.id() to it.stage() }
        assertEquals("manifest", failedStagesById["01-malformed.jar"])
        assertEquals("manifest", failedStagesById["02-no-manifest.jar"])
        assertEquals("entrypoint", failedStagesById["missing-class-addon"])
        assertEquals(3, MeteorAddonManager.FAILED_ADDONS.size)
    }

    @Test
    fun `Meteor per-addon isolation quarantines null-package and throwing addons while keeping siblings alive`() {
        val nullPkgAddon = NullPackageMeteorAddon().apply { name = "Broken Package" }
        val throwingInitAddon = ThrowingInitMeteorAddon().apply { name = "Crashing Init" }
        val healthyAddon = TestClassMeteorAddon().apply { name = "Healthy Sibling" }

        MeteorAddonManager.registerLoadedAddon("null-pkg", nullPkgAddon, "meteor-addons/null-pkg.jar")
        MeteorAddonManager.registerLoadedAddon("crash-init", throwingInitAddon, "meteor-addons/crash-init.jar")
        MeteorAddonManager.registerLoadedAddon("healthy", healthyAddon, "meteor-addons/healthy.jar")

        MeteorClient.registerAddonLambdaFactories()
        assertFalse(nullPkgAddon in MeteorAddonManager.ADDONS)
        assertTrue(throwingInitAddon in MeteorAddonManager.ADDONS)
        assertTrue(healthyAddon in MeteorAddonManager.ADDONS)

        MeteorClient.initializeAddonsSafely()
        assertTrue(healthyAddon.initialized)
        assertEquals(listOf(healthyAddon), MeteorAddonManager.ADDONS)

        assertEquals(2, MeteorAddonManager.FAILED_ADDONS.size)
        assertTrue(MeteorAddonManager.FAILED_ADDONS.any { it.id() == "null-pkg" && it.stage() == "event-bus" })
        assertTrue(
            MeteorAddonManager.FAILED_ADDONS.any {
                it.id() == "crash-init" && it.stage() == "initialize" && "meteor init boom" in it.error()
            }
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `WurstAddonFolderLoader loads folder jars, isolates failures, deduplicates, and attributes hacks`(
        @TempDir tempDir: Path,
    ) {
        val preloadedFabric = PreloadedFabricWurstAddon().apply {
            id = "fabric-wurst-dup"
            name = "Fabric Wurst Dup"
            version = "0.1.0"
            authors = arrayOf("FabricDev")
        }
        val fakeHacks = mutableListOf<Hack>()
        TestKotlinWurstAddon.hackSink = fakeHacks

        writeJar(tempDir.resolve("01-malformed.jar"), "fabric.mod.json" to "{ bad json")
        writeJar(
            tempDir.resolve("02-dup-fabric.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "fabric-wurst-dup",
                  "name": "Duplicate Wurst",
                  "version": "1.0.0",
                  "entrypoints": { "wurst": "${TestClassWurstAddon::class.java.name}" }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("03-throwing.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "broken-wurst",
                  "name": "Broken Wurst",
                  "version": "0.5.0",
                  "entrypoints": { "wurst": "${ThrowingWurstAddon::class.java.name}" }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("04-kotlin-object.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "kotlin-wurst-pack",
                  "name": "Kotlin Wurst Pack",
                  "version": "2.1.0",
                  "authors": [{ "name": "Alice" }],
                  "entrypoints": {
                    "wurst": [{ "adapter": "kotlin", "value": "${TestKotlinWurstAddon::class.java.name}" }]
                  }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("05-plain-class.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "plain-wurst-pack",
                  "name": "Plain Wurst Pack",
                  "version": "1.0.0",
                  "entrypoints": { "wurst": "${TestClassWurstAddon::class.java.name}" }
                }
            """.trimIndent(),
        )
        writeJar(
            tempDir.resolve("06-dup-entrypoint.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "another-wurst-id",
                  "name": "Duplicate Entrypoint",
                  "entrypoints": { "wurst": "${TestKotlinWurstAddon::class.java.name}" }
                }
            """.trimIndent(),
        )

        WurstAddonFolderLoader.loadFolderAddons(
            tempDir,
            javaClass.classLoader,
            listOf(preloadedFabric),
        ) { fakeHacks }

        val loaded = WurstAddonFolderLoader.getLoadedAddons()
        assertEquals(2, loaded.size)
        assertSame(TestKotlinWurstAddon, loaded[0])
        assertEquals("Kotlin Wurst Pack", loaded[0].name)
        assertEquals("2.1.0", loaded[0].version)
        assertEquals(listOf("Alice"), loaded[0].authors.toList())

        val second = loaded[1] as TestClassWurstAddon
        assertTrue(second.initialized)
        assertEquals("plain-wurst-pack", second.id)
        assertEquals(listOf("Unknown"), second.authors.toList())

        assertEquals(1, fakeHacks.size)
        assertEquals("Kotlin Wurst Pack", WurstAddonFolderLoader.getAddonNameForHack(fakeHacks.single()))
        assertEquals(
            "Kotlin Wurst Pack",
            WurstAddonFolderLoader.getAddonNameForHackClass(AttributedAddonHack::class.java),
        )

        val failures = WurstAddonFolderLoader.getFailedAddons()
        assertEquals(2, failures.size)
        assertTrue(failures.any { it.id() == "01-malformed.jar" && it.stage() == "manifest" })
        assertTrue(
            failures.any {
                it.id() == "broken-wurst" && it.stage() == "initialize" && "wurst init boom" in it.error()
            }
        )
    }

    @Test
    fun `WurstHackAdapter attributes external Wurst addons separately from CevAPI and vanilla hacks`() {
        WurstAddonFolderLoader.registerHackAttribution(AttributedAddonHack::class.java, "Kotlin Wurst Pack")

        val addonAdapter = WurstHackAdapter(AttributedAddonHack())
        assertEquals("Kotlin Wurst Pack", addonAdapter.addonName)
        assertFalse(addonAdapter.isCev)
        val addonDesc = addonAdapter.description.get()
        assertNotNull(addonDesc)
        assertTrue(addonDesc!!.endsWith("[Wurst Add-on: Kotlin Wurst Pack]"))
        assertFalse("CevAPI" in addonDesc)

        val cevAdapter = WurstHackAdapter(UnattributedCevLikeHack())
        assertNull(cevAdapter.addonName)
        assertTrue(cevAdapter.isCev)
        assertTrue(cevAdapter.description.get()!!.endsWith("[Wurst7-CevAPI by cev]"))

        val vanillaAdapter = WurstHackAdapter(FlightHack())
        assertNull(vanillaAdapter.addonName)
        assertFalse(vanillaAdapter.isCev)
        assertEquals("Vanilla flight test", vanillaAdapter.description.get())
    }

    @Test
    fun `MeteorModuleAdapter parses BlockPos values and dynamically registers custom categories`() {
        assertEquals("10,64,-20", MeteorModuleAdapter.formatBlockPos(BlockPos(10, 64, -20)))
        assertEquals("0,0,0", MeteorModuleAdapter.formatBlockPos(null))
        assertEquals(BlockPos(10, 64, -20), MeteorModuleAdapter.parseBlockPos("10, 64, -20"))
        assertEquals(BlockPos(1, 2, 3), MeteorModuleAdapter.parseBlockPos("1 2 3"))
        assertNull(MeteorModuleAdapter.parseBlockPos("not-a-pos"))
        assertNull(MeteorModuleAdapter.parseBlockPos("1,2"))
        assertNull(MeteorModuleAdapter.parseBlockPos(""))

        assertSame(ModuleCategories.METEOR_COMBAT, MeteorModuleAdapter.mapCategory(Categories.Combat))
        assertSame(ModuleCategories.METEOR_MISC, MeteorModuleAdapter.mapCategory(null))
        assertSame(ModuleCategories.METEOR_MISC, MeteorModuleAdapter.mapCategory(Category("   ")))

        val customCategory = Category("TrouserStreakTest")
        val mapped = MeteorModuleAdapter.mapCategory(customCategory)
        registeredCategories.add(mapped)
        assertEquals("Meteor: TrouserStreakTest", mapped.tag)
        assertSame(mapped, ModuleCategories.byName("Meteor: TrouserStreakTest"))
        assertSame(mapped, MeteorModuleAdapter.mapCategory(Category("TrouserStreakTest")))
    }

    @Test
    fun `AddonInventory aggregates Meteor, Wurst, and isolated failures into a serializable snapshot`() {
        val meteorAddon = TestClassMeteorAddon().apply {
            name = "Meteor Helper"
            authors = arrayOf("Bob")
        }
        MeteorAddonManager.registerLoadedAddon("meteor-helper", meteorAddon, "meteor-addons/helper.jar")
        MeteorAddonManager.recordFailure(
            "broken-meteor",
            "Broken Meteor",
            "meteor-addons/broken.jar",
            "initialize",
            "IllegalStateException: crash",
        )

        val wurstAddon = TestClassWurstAddon().apply {
            id = "wurst-helper"
            name = "Wurst Helper"
            version = "1.2.3"
            authors = arrayOf("Alice", "Carol")
        }
        WurstAddonFolderLoader.LOADED_FOLDER_ADDONS.add(wurstAddon)
        WurstAddonFolderLoader.recordFailure(
            "broken-wurst",
            "Broken Wurst",
            "wurst-addons/broken.jar",
            "manifest",
            "Missing fabric.mod.json",
        )

        val snapshot = AddonInventory.snapshot()

        assertEquals(1, snapshot.meteor.size)
        assertEquals("Meteor Helper", snapshot.meteor.single().name)
        assertEquals("Bob", snapshot.meteor.single().detail)
        assertEquals("LOADED", snapshot.meteor.single().state)

        assertEquals(1, snapshot.wurst.size)
        assertEquals("wurst-helper", snapshot.wurst.single().id)
        assertEquals("Wurst Helper", snapshot.wurst.single().name)
        assertEquals("1.2.3 (Alice, Carol)", snapshot.wurst.single().detail)
        assertEquals("LOADED", snapshot.wurst.single().state)

        assertEquals(2, snapshot.failed.size)
        val meteorFailure = snapshot.failed.first { it.ecosystem == "meteor" }
        assertEquals("broken-meteor", meteorFailure.id)
        assertEquals("initialize", meteorFailure.stage)
        assertEquals("meteor-addons/broken.jar", meteorFailure.source)

        val wurstFailure = snapshot.failed.first { it.ecosystem == "wurst" }
        assertEquals("broken-wurst", wurstFailure.id)
        assertEquals("manifest", wurstFailure.stage)
        assertEquals("wurst-addons/broken.jar", wurstFailure.source)

        val json = JsonParser.parseString(interopGson.toJson(snapshot)).asJsonObject
        assertTrue(json.has("liquidbounce"))
        assertTrue(json.has("meteor"))
        assertTrue(json.has("wurst"))
        assertTrue(json.has("failed"))
        assertEquals(2, json.getAsJsonArray("failed").size())
    }

    @Test
    fun `fabric mod manifest declares provides for meteor-client and wurst`() {
        val urls = javaClass.classLoader.getResources("fabric.mod.json").toList()
        val lbManifest = urls.firstNotNullOfOrNull { url ->
            runCatching {
                url.openStream().use { stream ->
                    InputStreamReader(stream, StandardCharsets.UTF_8).use { reader ->
                        JsonParser.parseReader(reader).asJsonObject
                    }
                }
            }.getOrNull()?.takeIf { it.get("id")?.asString == "liquidbounce" }
        }
        assertNotNull(lbManifest, "Expected liquidbounce fabric.mod.json on test classpath")
        val provides = lbManifest!!.getAsJsonArray("provides").map { it.asString }
        assertTrue("meteor-client" in provides)
        assertTrue("wurst" in provides)
    }

    @Test
    @Suppress("LongMethod", "UNCHECKED_CAST")
    fun `MeteorModuleAdapter handles constant-body enums, NaN floats, fresh colors, duplicate names, and throwing listeners`() {
        assertNull(
            ConstantBodyMode.FAST.javaClass.enumConstants,
            "Sanity check: anonymous enum constant subclass has null direct enumConstants",
        )
        val resolved = MeteorModuleAdapter.resolveEnumConstants(ConstantBodyMode.FAST)
        assertNotNull(resolved)
        assertEquals(listOf("FAST", "SAFE"), resolved!!.map { it.name })

        val fixture = HardeningProbeMeteorFixture()
        val originalColorRef = fixture.colorSetting.get()
        val adapter = MeteorModuleAdapter(fixture.module)

        // Constant-body enum mirrored and updates target setting
        val modeValue = adapter.inner.firstOrNull { it.name == "mode" } as? Value<Tagged>
        assertNotNull(modeValue, "Constant-body EnumSetting must be mirrored")
        assertEquals("FAST", modeValue!!.get().tag)
        modeValue.setByString("SAFE")
        assertSame(ConstantBodyMode.SAFE, fixture.modeSetting.get())

        // NaN default + inverted slider bounds [10.0, 2.0] normalized safely to finite float
        val nanValue = adapter.inner.firstOrNull { it.name == "nan-speed" } as? Value<Float>
        assertNotNull(nanValue, "DoubleSetting with NaN/inverted bounds must still mirror safely")
        assertTrue(nanValue!!.get().isFinite(), "Mirrored float must be finite")
        assertEquals(2.0f, nanValue.get())

        // Color change constructs fresh SettingColor instead of mutating original captured instance
        val colorValue = adapter.inner.firstOrNull { it.name == "tint" } as? Value<Color4b>
        assertNotNull(colorValue)
        colorValue!!.set(Color4b(99, 88, 77, 200))
        assertEquals(10, originalColorRef.r, "Original SettingColor instance must NOT be mutated in place")
        assertEquals(99, fixture.colorSetting.get().r)
        assertEquals(88, fixture.colorSetting.get().g)
        assertEquals(77, fixture.colorSetting.get().b)
        assertEquals(200, fixture.colorSetting.get().a)

        // Throwing addon onChanged listener is isolated by safeSyncSetting (never aborts config load)
        val crashBoolValue = adapter.inner.firstOrNull { it.name == "crash-listener" } as? Value<Boolean>
        assertNotNull(crashBoolValue)
        crashBoolValue!!.set(true)

        // Duplicate setting names across SettingGroups + built-in ClientModule names are disambiguated
        val innerNames = adapter.inner.map { it.name }
        assertEquals(
            innerNames.size,
            innerNames.map { it.lowercase() }.toSet().size,
            "All mirrored setting names must be unique (got: $innerNames)",
        )
        assertTrue(innerNames.contains("range"))
        assertTrue(innerNames.contains("Render: range"))
        assertTrue(innerNames.any { it.endsWith(": Enabled") })
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `WurstHackAdapter guards NaN and inverted SliderSetting ranges safely`() {
        val hack = NaNSliderWurstHack()
        val adapter = WurstHackAdapter(hack)
        val sliderValue = adapter.inner.firstOrNull { it.name == "BrokenSlider" } as? Value<Float>
        assertNotNull(sliderValue, "SliderSetting with NaN/inverted bounds must mirror safely")
        assertTrue(sliderValue!!.get().isFinite())
        assertEquals(2.0f, sliderValue.get())
    }

    @Test
    fun `folder loaders check assignability with Class forName initialize=false before running clinit`(
        @TempDir tempDir: Path,
    ) {
        val meteorDir = tempDir.resolve("meteor")
        val wurstDir = tempDir.resolve("wurst")
        writeJar(
            meteorDir.resolve("toxic-meteor.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "toxic-meteor",
                  "name": "Toxic Meteor",
                  "entrypoints": { "meteor": "${ToxicNonMeteorAddon::class.java.name}" }
                }
            """.trimIndent(),
        )
        writeJar(
            wurstDir.resolve("toxic-wurst.jar"),
            "fabric.mod.json" to """
                {
                  "schemaVersion": 1,
                  "id": "toxic-wurst",
                  "name": "Toxic Wurst",
                  "entrypoints": { "wurst": "${ToxicNonWurstAddon::class.java.name}" }
                }
            """.trimIndent(),
        )

        MeteorAddonManager.loadFolderAddons(meteorDir, javaClass.classLoader)
        assertFalse(
            ToxicClinitProbe.meteorClinitRan,
            "Meteor folder loader must NOT execute <clinit> on non-MeteorAddon classes",
        )
        assertTrue(MeteorAddonManager.FAILED_ADDONS.any { it.id() == "toxic-meteor" && it.stage() == "entrypoint" })

        WurstAddonFolderLoader.loadFolderAddons(wurstDir, javaClass.classLoader, emptyList()) { emptyList() }
        assertFalse(
            ToxicClinitProbe.wurstClinitRan,
            "Wurst folder loader must NOT execute <clinit> on non-WurstAddon classes",
        )
        assertTrue(WurstAddonFolderLoader.getFailedAddons().any { it.id() == "toxic-wurst" && it.stage() == "entrypoint" })
    }

    @Test
    fun `patched Wurst Fabric AddonManager isolates failing addons, removes them from getAddons, and attributes hacks`() {
        val fakeHacks = mutableListOf<Hack>()
        TestKotlinWurstAddon.hackSink = fakeHacks

        val containers = listOf(
            fakeWurstEntrypointContainer("ctor-boom", "Ctor Crash Addon", "1.0.0") {
                throw IllegalStateException("fabric ctor boom")
            },
            fakeWurstEntrypointContainer("init-boom", "Init Crash Addon", "1.0.0") {
                ThrowingWurstAddon()
            },
            fakeWurstEntrypointContainer("healthy-fabric", "Healthy Fabric Pack", "3.0.0") {
                TestKotlinWurstAddon
            },
        )

        WurstAddonManager.initFromContainers(containers) { fakeHacks }

        val loaded = WurstAddonManager.getAddons()
        assertEquals(1, loaded.size, "Crashed Fabric addons must be removed from Wurst AddonManager.getAddons()")
        assertSame(TestKotlinWurstAddon, loaded.single())
        assertEquals("Healthy Fabric Pack", WurstAddonFolderLoader.getAddonNameForHackClass(AttributedAddonHack::class.java))

        val failures = WurstAddonFolderLoader.getFailedAddons()
        assertTrue(failures.any { it.id() == "ctor-boom" && it.stage() == "entrypoint" })
        assertTrue(failures.any { it.id() == "init-boom" && it.stage() == "initialize" })

        val inv = AddonInventory.wurstAddons()
        assertEquals(1, inv.size)
        assertEquals("healthy-fabric", inv.single().id)
    }

    @Suppress("UNCHECKED_CAST")
    private fun fakeWurstEntrypointContainer(
        id: String,
        name: String,
        versionStr: String,
        entrypointSupplier: () -> WurstAddon,
    ): EntrypointContainer<WurstAddon> {
        val loader = javaClass.classLoader
        val versionProxy = Proxy.newProxyInstance(loader, arrayOf(Version::class.java)) { _, method, _ ->
            if (method.name == "getFriendlyString") versionStr else null
        } as Version
        val personProxy = Proxy.newProxyInstance(loader, arrayOf(Person::class.java)) { _, method, _ ->
            if (method.name == "getName") "TestAuthor" else null
        } as Person
        val metaProxy = Proxy.newProxyInstance(loader, arrayOf(ModMetadata::class.java)) { _, method, _ ->
            when (method.name) {
                "getId" -> id
                "getName" -> name
                "getVersion" -> versionProxy
                "getAuthors" -> listOf(personProxy)
                else -> null
            }
        } as ModMetadata
        val modProxy = Proxy.newProxyInstance(loader, arrayOf(ModContainer::class.java)) { _, method, _ ->
            if (method.name == "getMetadata") metaProxy else null
        } as ModContainer
        return Proxy.newProxyInstance(loader, arrayOf(EntrypointContainer::class.java)) { _, method, _ ->
            when (method.name) {
                "getProvider" -> modProxy
                "getEntrypoint" -> entrypointSupplier()
                else -> null
            }
        } as EntrypointContainer<WurstAddon>
    }

    private fun writeJar(target: Path, vararg entries: Pair<String, String>) {
        Files.createDirectories(target.parent)
        JarOutputStream(Files.newOutputStream(target)).use { jar ->
            for ((name, content) in entries) {
                jar.putNextEntry(JarEntry(name))
                jar.write(content.toByteArray(StandardCharsets.UTF_8))
                jar.closeEntry()
            }
        }
    }
}
