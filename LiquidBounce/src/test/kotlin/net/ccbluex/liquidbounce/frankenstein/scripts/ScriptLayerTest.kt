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

package net.ccbluex.liquidbounce.frankenstein.scripts

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mozilla.javascript.Context
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

@Suppress("TooManyFunctions")
class ScriptLayerTest {

    private lateinit var tempDir: Path
    private lateinit var host: FakeScriptHost
    private lateinit var engine: ScriptRuntimeEngine

    @BeforeEach
    fun setUp() {
        tempDir = Files.createTempDirectory("mb-script-layer-test-")
        host = FakeScriptHost()
        engine = ScriptRuntimeEngine(
            scriptsDir = tempDir,
            host = host,
            sandbox = ScriptSandbox(maxInstructions = 250_000L, maxWallTimeMs = 250L),
        )
    }

    @AfterEach
    fun tearDown() {
        engine.shutdown()
        runCatching {
            Files.walk(tempDir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { path ->
                    runCatching { Files.deleteIfExists(path) }
                }
            }
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `valid JS script registers module with settings and command, fires lifecycle hooks, and round-trips settings`() {
        val scriptFile = tempDir.resolve("greeter.js")
        Files.writeString(
            scriptFile,
            """
            const mod = script.registerModule({
                name: "AutoGreeter",
                category: "Misc",
                description: "Test hot-reloadable JS module",
                settings: {
                    delayTicks: { type: "int", default: 20, min: 1, max: 200 },
                    scale: { type: "float", default: 1.5, min: 0.5, max: 4.0 },
                    prefix: { type: "text", default: "[MB]" },
                    enabledNotice: { type: "boolean", default: true },
                    mode: { type: "choice", default: "Chat", choices: ["Chat", "Silent"] }
                }
            });

            let tickCount = 0;

            mod.on("enable", () => {
                const srv = client.server();
                const p = client.player();
                client.chat(
                    mod.get("prefix") + " enabled:" + mod.get("enabledNotice") +
                    " mode=" + mod.get("mode") +
                    " delay=" + mod.get("delayTicks") +
                    " scale=" + mod.get("scale") +
                    " srv=" + srv.software +
                    " y=" + p.y
                );
            });

            mod.on("tick", () => {
                tickCount += 1;
                mod.set("delayTicks", 50);
                mod.set("mode", "Silent");
                mod.set("prefix", "[UPDATED]");
                mod.set("enabledNotice", false);
                mod.set("scale", 2.25);
                client.chat("tick#" + tickCount + ":" + mod.get("prefix") + ":" + mod.get("delayTicks") + ":" + mod.get("mode"));
            });

            mod.on("disable", () => {
                client.chat("disabled:" + mod.get("enabledNotice") + ":" + mod.get("scale"));
            });

            script.registerCommand({
                name: "hello",
                description: "Greets from JS",
                exec: (args) => {
                    const who = args.length > 0 ? args[0] : "world";
                    client.chat("Hello " + who + " (" + mod.get("prefix") + ")");
                    return "greeted:" + who;
                }
            });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val snapshot = engine.init(enableWatcher = false)
        val info = snapshot.scripts.single { it.name == "greeter" }
        assertEquals(ScriptState.LOADED, info.state)
        assertNull(info.error)
        assertEquals(listOf("AutoGreeter"), info.moduleNames)
        assertEquals(listOf("hello"), info.commandNames)

        val module = host.findModule("AutoGreeter") as? ScriptClientModule
        assertNotNull(module)
        assertEquals(ModuleCategories.MISC, module!!.category)

        // Enable -> tick -> disable lifecycle
        module.enabled = true
        assertTrue(
            host.chatMessages.any { it.contains("[MB] enabled:true mode=Chat delay=20 scale=1.5 srv=Paper y=64") },
            "Expected enable hook chat message, got: ${host.chatMessages}",
        )

        EventManager.callEvent(GameTickEvent)
        assertTrue(
            host.chatMessages.any { it.contains("tick#1:[UPDATED]:50:Silent") },
            "Expected tick hook + settings round-trip, got: ${host.chatMessages}",
        )
        assertEquals(50, module.getSetting("delayTicks"))
        assertEquals("Silent", module.getSetting("mode"))
        assertEquals("[UPDATED]", module.getSetting("prefix"))
        assertEquals(false, module.getSetting("enabledNotice"))
        assertEquals(2.25f, module.getSetting("scale"))

        // Script command invocation
        val cmdResult = engine.executeScriptCommand("hello", listOf("Alex"))
        assertTrue(cmdResult.found)
        assertTrue(cmdResult.success)
        assertEquals("greeted:Alex", cmdResult.message)
        assertTrue(host.chatMessages.any { it.contains("Hello Alex ([UPDATED])") })

        // Disable hook
        module.enabled = false
        assertTrue(
            host.chatMessages.any { it.contains("disabled:false:2.25") },
            "Expected disable hook message, got: ${host.chatMessages}",
        )
    }

    @Test
    fun `hot reload replaces script cleanly without duplicate modules or leaked EventManager listeners`() {
        val scriptFile = tempDir.resolve("hot.js")
        Files.writeString(
            scriptFile,
            """
            const m = script.registerModule({ name: "HotMod", category: "Misc" });
            m.on("tick", () => client.chat("v1-tick"));
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        engine.init(enableWatcher = false)
        assertEquals(1, host.registeredModules.size)

        val v1Module = host.findModule("HotMod")!!
        v1Module.enabled = true
        EventManager.callEvent(GameTickEvent)
        assertEquals(listOf("hot:v1-tick"), host.chatMessages)

        // Overwrite script with v2 using identical module name and hot-reload
        host.chatMessages.clear()
        Files.writeString(
            scriptFile,
            """
            const m = script.registerModule({ name: "HotMod", category: "Misc" });
            m.on("tick", () => client.chat("v2-tick"));
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val reloaded = engine.reloadScript("hot.js")
        assertEquals(ScriptState.LOADED, reloaded.scripts.single { it.name == "hot" }.state)
        assertEquals(1, host.registeredModules.size, "Reload must not duplicate registered modules")

        val v2Module = host.findModule("HotMod")!!
        assertTrue(v2Module !== v1Module, "Reload should produce a fresh ScriptClientModule instance")
        v2Module.enabled = true
        EventManager.callEvent(GameTickEvent)
        assertEquals(
            listOf("hot:v2-tick"),
            host.chatMessages,
            "Old v1 EventManager tick listener must be unregistered with zero leaks",
        )

        // Toggle disabled -> unregisters module and renames file to .js.disabled
        host.chatMessages.clear()
        val disabledSnap = engine.setScriptEnabled("hot", false)
        val disabledInfo = disabledSnap.scripts.single { it.name == "hot" }
        assertEquals(ScriptState.DISABLED, disabledInfo.state)
        assertEquals("hot.js.disabled", disabledInfo.fileName)
        assertEquals(0, host.registeredModules.size)
        EventManager.callEvent(GameTickEvent)
        assertTrue(host.chatMessages.isEmpty(), "Disabled script must have zero active tick listeners")

        // Toggle back enabled -> reloads cleanly
        val reEnabledSnap = engine.setScriptEnabled("hot", true)
        val reEnabledInfo = reEnabledSnap.scripts.single { it.name == "hot" }
        assertEquals(ScriptState.LOADED, reEnabledInfo.state)
        assertEquals("hot.js", reEnabledInfo.fileName)
        assertEquals(1, host.registeredModules.size)
    }

    @Test
    fun `empty directory creates disabled template and createStarterScript creates runnable script`() {
        val initialSnap = engine.init(enableWatcher = false)
        val template = initialSnap.scripts.singleOrNull { it.fileName == "_example.js.disabled" }
        assertNotNull(template, "Empty scripts dir should receive _example.js.disabled template")
        assertEquals(ScriptState.DISABLED, template!!.state)
        assertEquals(0, host.registeredModules.size)

        val afterStarter = engine.createStarterScript()
        val starter = afterStarter.scripts.singleOrNull { it.fileName == "hello_meteorbounce.js" }
        assertNotNull(starter)
        assertEquals(ScriptState.LOADED, starter!!.state)
        assertEquals(1, starter.moduleNames.size)
        assertEquals(1, starter.commandNames.size)
    }

    @Test
    @Suppress("LongMethod")
    fun `sandbox blocks Runtime, Packages, File, reflection, and rolls back partial registrations`() {
        // Direct ClassShutter verification: strictly limited to the 3 ScriptApiBridge facades
        assertTrue(
            ScriptClassShutter.visibleToScripts(
                "net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge\$ScriptFacade",
            ),
        )
        assertTrue(
            ScriptClassShutter.visibleToScripts(
                "net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge\$ClientFacade",
            ),
        )
        assertTrue(
            ScriptClassShutter.visibleToScripts(
                "net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge\$ModuleHandle",
            ),
        )
        assertFalse(ScriptClassShutter.visibleToScripts("net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.Object"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.String"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.Math"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.util.ArrayList"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.Runtime"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.ProcessBuilder"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.Class"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.ClassLoader"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.lang.reflect.Method"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.io.File"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.nio.file.Files"))
        assertFalse(ScriptClassShutter.visibleToScripts("java.net.Socket"))
        assertFalse(ScriptClassShutter.visibleToScripts("javax.script.ScriptEngineManager"))
        assertFalse(ScriptClassShutter.visibleToScripts("sun.misc.Unsafe"))
        assertFalse(ScriptClassShutter.visibleToScripts("jdk.internal.misc.Unsafe"))

        val attackVectors = mapOf(
            "attack_runtime.js" to """
                script.registerModule({ name: "ShouldRollback", category: "Misc" });
                java.lang.Runtime.getRuntime().exec("echo blocked");
            """.trimIndent(),
            "attack_packages.js" to """
                Packages.java.lang.System.exit(1);
            """.trimIndent(),
            "attack_file.js" to """
                new java.io.File("/").list();
            """.trimIndent(),
            "attack_reflect.js" to """
                client.getClass().forName("java.lang.Runtime");
            """.trimIndent(),
        )

        for ((fileName, source) in attackVectors) {
            Files.writeString(tempDir.resolve(fileName), source, StandardCharsets.UTF_8)
        }

        val snapshot = engine.init(enableWatcher = false)
        for (fileName in attackVectors.keys) {
            val info = snapshot.scripts.single { it.fileName == fileName }
            assertEquals(ScriptState.ERROR, info.state, "Attack script $fileName must be marked ERROR")
            assertNotNull(info.error, "Attack script $fileName must capture a diagnostic error message")
            assertTrue(info.moduleNames.isEmpty(), "Attack script $fileName must not leave modules registered")
        }
        assertNull(
            host.findModule("ShouldRollback"),
            "Partially registered module from failing attack script must be rolled back",
        )
    }

    @Test
    fun `infinite loop watchdog terminates top-level, try-catch wrapped, and tick-hook infinite loops`() {
        Files.writeString(tempDir.resolve("loop_top.js"), "while (true) {}", StandardCharsets.UTF_8)
        Files.writeString(
            tempDir.resolve("loop_catch.js"),
            "try { while (true) {} } catch (e) { client.chat('swallowed'); }",
            StandardCharsets.UTF_8,
        )
        Files.writeString(
            tempDir.resolve("loop_tick.js"),
            """
            const m = script.registerModule({ name: "BadTickMod", category: "Misc" });
            m.on("tick", () => {
                try {
                    while (true) {}
                } catch (e) {
                    client.chat("should-not-swallow");
                }
            });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val startMs = System.currentTimeMillis()
        val snapshot = engine.init(enableWatcher = false)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue(elapsedMs < 5_000L, "Watchdog should terminate infinite loops promptly (took ${elapsedMs}ms)")

        val topInfo = snapshot.scripts.single { it.fileName == "loop_top.js" }
        assertEquals(ScriptState.ERROR, topInfo.state)
        assertTrue(topInfo.error!!.contains("budget", ignoreCase = true))

        val catchInfo = snapshot.scripts.single { it.fileName == "loop_catch.js" }
        assertEquals(ScriptState.ERROR, catchInfo.state)
        assertTrue(catchInfo.error!!.contains("budget", ignoreCase = true))
        assertFalse(host.chatMessages.any { it.contains("swallowed") }, "JS try/catch must NOT swallow watchdog Error")

        // Runtime tick-hook runaway loop must auto-disable module and mark script ERROR without hanging
        val badTickMod = host.findModule("BadTickMod")!!
        badTickMod.enabled = true
        EventManager.callEvent(GameTickEvent)

        assertFalse(badTickMod.enabled, "Runaway tick module must be automatically disabled")
        val afterTickSnap = engine.snapshot()
        val tickInfo = afterTickSnap.scripts.single { it.fileName == "loop_tick.js" }
        assertEquals(ScriptState.ERROR, tickInfo.state)
        assertTrue(tickInfo.error!!.contains("budget", ignoreCase = true))
        assertFalse(host.chatMessages.any { it.contains("should-not-swallow") })
    }

    @Test
    fun `OpSec hardened lock blocks client setModuleEnabled and script module enabling`() {
        val combatDummy = object : ClientModule("KillAura", ModuleCategories.COMBAT) {}
        host.registerModule(combatDummy)
        host.hardenedLockActive = true

        Files.writeString(
            tempDir.resolve("opsec_test.js"),
            """
            const own = script.registerModule({ name: "ScriptCombat", category: "Combat" });
            script.registerCommand({
                name: "toggleka",
                description: "Attempt to toggle KillAura",
                exec: () => {
                    const locked = client.server().hardenedLockActive;
                    const kaResult = client.setModuleEnabled("KillAura", true);
                    const ownResult = own.setEnabled(true);
                    return "locked=" + locked + ",ka=" + kaResult + ",own=" + ownResult;
                }
            });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        engine.init(enableWatcher = false)
        val blockedResult = engine.executeScriptCommand("toggleka")
        assertTrue(blockedResult.found && blockedResult.success)
        assertEquals("locked=true,ka=false,own=false", blockedResult.message)
        assertFalse(combatDummy.enabled, "KillAura must remain disabled while OpSecHardenedLock is active")
        assertFalse(host.findModule("ScriptCombat")!!.enabled)

        // Once hardened lock clears, toggling succeeds normally
        host.hardenedLockActive = false
        val allowedResult = engine.executeScriptCommand("toggleka")
        assertTrue(allowedResult.found && allowedResult.success)
        assertEquals("locked=false,ka=true,own=true", allowedResult.message)
        assertTrue(combatDummy.enabled, "KillAura should toggle once OpSecHardenedLock is inactive")
        assertTrue(host.findModule("ScriptCombat")!!.enabled)
    }

    @Test
    @Suppress("LongMethod")
    fun `sparse array and huge length choice lists, reserved settings, duplicates, and NaN floats fail immediately`() {
        val scripts = mapOf(
            "sparse_choices.js" to """
                const arr = [];
                arr[2147483646] = "A";
                script.registerModule({
                    name: "SparseMod",
                    settings: { mode: { type: "choice", choices: arr } }
                });
            """.trimIndent(),
            "fake_length_choices.js" to """
                script.registerModule({
                    name: "FakeLenMod",
                    settings: { mode: { type: "choice", choices: { length: 2147483647, 0: "A" } } }
                });
            """.trimIndent(),
            "reserved_setting.js" to """
                script.registerModule({
                    name: "ReservedMod",
                    settings: { Enabled: { type: "boolean", default: true } }
                });
            """.trimIndent(),
            "duplicate_setting.js" to """
                script.registerModule({
                    name: "DupSettingMod",
                    settings: {
                        speed: { type: "int", default: 1 },
                        SPEED: { type: "int", default: 2 }
                    }
                });
            """.trimIndent(),
            "nan_float_setting.js" to """
                script.registerModule({
                    name: "NanFloatMod",
                    settings: { scale: { type: "float", default: NaN, min: 0, max: 10 } }
                });
            """.trimIndent(),
        )
        for ((fileName, source) in scripts) {
            Files.writeString(tempDir.resolve(fileName), source, StandardCharsets.UTF_8)
        }

        val startMs = System.currentTimeMillis()
        val snapshot = engine.init(enableWatcher = false)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue(elapsedMs < 3_000L, "Bounded validation must reject hostile choice lists immediately (took ${elapsedMs}ms)")
        for (fileName in scripts.keys) {
            val info = snapshot.scripts.single { it.fileName == fileName }
            assertEquals(ScriptState.ERROR, info.state, "$fileName must fail validation")
            assertNotNull(info.error, "$fileName must report an error")
            assertTrue(info.moduleNames.isEmpty())
        }
        assertEquals(0, host.registeredModules.size)
    }

    @Test
    @Suppress("LongMethod")
    fun `native resource amplifiers, TypedArrays, deep JSON parse, and StackOverflowError are isolated cleanly`() {
        assertFalse(ScriptSandbox.isFatalJvmError(StackOverflowError()))
        assertFalse(ScriptSandbox.isFatalJvmError(OutOfMemoryError()))
        assertTrue(ScriptSandbox.isFatalJvmError(InternalError()))

        val hostileScripts = mapOf(
            "amp_repeat.js" to """"a".repeat(1e9);""",
            "amp_pad.js" to """"a".padStart(1e9, "x");""",
            "amp_join.js" to """new Array(5000).join("x");""",
            "amp_arraybuffer.js" to """new ArrayBuffer(1e9);""",
            "amp_bigint.js" to """BigInt(1);""",
            "amp_deep_json.js" to """JSON.parse("[".repeat(64) + "]".repeat(64));""",
            "amp_recursion.js" to """function r() { return r(); } r();""",
        )
        for ((fileName, source) in hostileScripts) {
            Files.writeString(tempDir.resolve(fileName), source, StandardCharsets.UTF_8)
        }
        Files.writeString(
            tempDir.resolve("healthy_json.js"),
            """
            const parsed = JSON.parse('{"ok":[1,2,3]}');
            if (parsed.ok.join("-") !== "1-2-3" || "ab".repeat(2) !== "abab") {
                throw new Error("Bootstrap broke safe built-ins");
            }
            script.registerModule({ name: "HealthyJsonMod", category: "Misc" });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val snapshot = engine.init(enableWatcher = false)
        for (fileName in hostileScripts.keys) {
            val info = snapshot.scripts.single { it.fileName == fileName }
            assertEquals(ScriptState.ERROR, info.state, "$fileName must be isolated as ERROR")
            assertNotNull(info.error)
        }
        val healthy = snapshot.scripts.single { it.fileName == "healthy_json.js" }
        assertEquals(ScriptState.LOADED, healthy.state, "Healthy sibling must still load: ${healthy.error}")
        assertNotNull(host.findModule("HealthyJsonMod"))
    }

    @Test
    fun `LiveConnect explicit signature lookups are blocked by strict SandboxedJavaObject allowlist`() {
        Files.writeString(
            tempDir.resolve("liveconnect_probe.js"),
            """
            const m = script.registerModule({ name: "LiveConnectProbe", category: "Misc" });
            script.registerCommand({
                name: "lcprobe",
                description: "Probe explicit LiveConnect signatures",
                exec: () => {
                    const results = [
                        typeof client["getClass()"],
                        typeof client["wait()"],
                        typeof client["notify()"],
                        typeof client["notifyAll()"],
                        typeof client.getClass,
                        typeof client.wait,
                        typeof script["getClass()"],
                        typeof m["getClass()"],
                        typeof client.notify
                    ];
                    client.notify("ProbeTitle", "ProbeBody");
                    return results.join(",");
                }
            });
            script.registerCommand({
                name: "notifyzero",
                description: "Attempt 0-arg Object.notify()",
                exec: () => {
                    client.notify();
                    return "unexpected";
                }
            });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val snap = engine.init(enableWatcher = false)
        assertEquals(ScriptState.LOADED, snap.scripts.single { it.fileName == "liveconnect_probe.js" }.state)

        val res = engine.executeScriptCommand("lcprobe")
        assertTrue(res.found && res.success, "lcprobe failed: ${res.message}")
        assertEquals(
            "undefined,undefined,undefined,undefined,undefined,undefined,undefined,undefined,function",
            res.message,
        )
        assertTrue(host.notifications.contains("ProbeTitle" to "ProbeBody"))

        val zeroNotify = engine.executeScriptCommand("notifyzero")
        assertTrue(zeroNotify.found)
        assertFalse(zeroNotify.success, "0-arg client.notify() must be rejected instead of calling Object.notify()")
    }

    @Test
    fun `colliding registerModule leaks zero EventManager GameTickEvent listeners`() {
        val existingKillAura = object : ClientModule("KillAura", ModuleCategories.COMBAT) {}
        host.registerModule(existingKillAura)

        val hooksBefore = countGameTickHooks()
        Files.writeString(
            tempDir.resolve("collide_killaura.js"),
            """
            script.registerModule({
                name: "KillAura",
                category: "Combat",
                settings: { range: { type: "float", default: 3.0, min: 1.0, max: 6.0 } }
            });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val snapshot = engine.init(enableWatcher = false)
        val info = snapshot.scripts.single { it.fileName == "collide_killaura.js" }
        assertEquals(ScriptState.ERROR, info.state)
        assertNotNull(info.error)
        assertEquals(
            hooksBefore,
            countGameTickHooks(),
            "Failed colliding script.registerModule must not leak a GameTickEvent hook in EventManager",
        )
    }

    @Test
    fun `protected security modules cannot be toggled by scripts and runtime registerModule is rejected`() {
        val opsecMod = object : ClientModule("OpSec", ModuleCategories.SECURITY_FEATURES, state = true) {}
        val securityMod = object : ClientModule("Security", ModuleCategories.SECURITY_FEATURES, state = true) {}
        val antiExploitMod = object : ClientModule("AntiExploit", ModuleCategories.SECURITY_FEATURES, state = true) {}
        host.registerModule(opsecMod)
        host.registerModule(securityMod)
        host.registerModule(antiExploitMod)
        host.hardenedLockActive = false

        Files.writeString(
            tempDir.resolve("security_guard.js"),
            """
            script.registerCommand({
                name: "tamper",
                description: "Attempt to disable protected modules and late-register",
                exec: () => {
                    const r1 = client.setModuleEnabled("OpSec", false);
                    const r2 = client.setModuleEnabled("Security", false);
                    const r3 = client.setModuleEnabled("AntiExploit", false);
                    let lateBlocked = false;
                    try {
                        script.registerModule({ name: "LateDynamicMod", category: "Misc" });
                    } catch (e) {
                        lateBlocked = true;
                    }
                    return "opsec=" + r1 + ",sec=" + r2 + ",ae=" + r3 + ",lateBlocked=" + lateBlocked;
                }
            });
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        engine.init(enableWatcher = false)
        val result = engine.executeScriptCommand("tamper")
        assertTrue(result.found && result.success, "tamper command failed: ${result.message}")
        assertEquals("opsec=false,sec=false,ae=false,lateBlocked=true", result.message)
        assertTrue(opsecMod.enabled)
        assertTrue(securityMod.enabled)
        assertTrue(antiExploitMod.enabled)
        assertNull(host.findModule("LateDynamicMod"))
    }

    @Test
    @Suppress("LongMethod")
    fun `starter filename validation blocks traversal, coexistence toggle refuses overwrite, and hash dedup skips unchanged reload`() {
        assertThrows(IllegalArgumentException::class.java) { engine.createStarterScript("../../evil.js") }
        assertThrows(IllegalArgumentException::class.java) { engine.createStarterScript(".js") }
        assertThrows(IllegalArgumentException::class.java) { engine.createStarterScript("C:evil.js") }
        assertThrows(IllegalArgumentException::class.java) { engine.createStarterScript("dir\\evil.js") }
        assertThrows(IllegalArgumentException::class.java) { engine.createStarterScript("bad\u0000.js") }

        val enabledFile = tempDir.resolve("foo.js")
        val disabledFile = tempDir.resolve("foo.js.disabled")
        val enabledSrc = """script.registerModule({ name: "FooLiveMod", category: "Misc" });"""
        val disabledSrc = """script.registerModule({ name: "FooBackupMod", category: "Misc" });"""
        Files.writeString(enabledFile, enabledSrc, StandardCharsets.UTF_8)
        Files.writeString(disabledFile, disabledSrc, StandardCharsets.UTF_8)

        engine.init(enableWatcher = false)
        val initialModule = host.findModule("FooLiveMod")
        assertNotNull(initialModule)

        assertThrows(IllegalArgumentException::class.java) {
            engine.setScriptEnabled("foo.js", false)
        }
        assertEquals(enabledSrc, Files.readString(enabledFile, StandardCharsets.UTF_8))
        assertEquals(disabledSrc, Files.readString(disabledFile, StandardCharsets.UTF_8))
        assertSame(initialModule, host.findModule("FooLiveMod"))

        // Content-hash dedup skips reloading unchanged files on watcher events
        engine.reloadScript("foo.js", skipIfUnchanged = true)
        assertSame(initialModule, host.findModule("FooLiveMod"))

        // Explicit reloadAll always reloads
        engine.reloadAll()
        val afterReloadAll = host.findModule("FooLiveMod")
        assertNotNull(afterReloadAll)
        assertTrue(afterReloadAll !== initialModule)

        // Foreign non-sandboxed Context on thread never causes ClassCastException
        val foreignContext = Context.enter()
        try {
            val check = engine.sandboxCheckWithForeignContext()
            assertEquals("ok", check)
            assertSame(foreignContext, Context.getCurrentContext())
        } finally {
            Context.exit()
        }
    }

    private fun ScriptRuntimeEngine.sandboxCheckWithForeignContext(): String {
        val sandboxField = ScriptRuntimeEngine::class.java.getDeclaredField("sandbox").apply { isAccessible = true }
        val sandbox = sandboxField.get(this) as ScriptSandbox
        return sandbox.withSandboxedContext { cx ->
            val scope = sandbox.createHardenedScope(cx)
            cx.evaluateString(scope, "'ok'", "foreign-ctx-test.js", 1, null).toString()
        }
    }

    private fun countGameTickHooks(): Int {
        val tablesField = EventManager::class.java.getDeclaredField("tables").apply { isAccessible = true }
        val tables = tablesField.get(EventManager)
        val registryField = tables.javaClass.getDeclaredField("registry").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val registry = registryField.get(tables) as Map<Class<*>, Any>
        val tickRegistry = registry[GameTickEvent::class.java] ?: return 0
        val snapshotMethod = tickRegistry.javaClass.getMethod("getSnapshot")
        val hooks = snapshotMethod.invoke(tickRegistry) as Array<*>
        return hooks.size
    }

    private class FakeScriptHost : ScriptHost {
        val registeredModules = LinkedHashMap<String, ClientModule>()
        val chatMessages = CopyOnWriteArrayList<String>()
        val notifications = CopyOnWriteArrayList<Pair<String, String>>()

        @Volatile
        var hardenedLockActive: Boolean = false

        override val headlessModuleCallbacks: Boolean = true

        override fun registerModule(module: ClientModule) {
            val key = module.name.lowercase()
            check(key !in registeredModules) { "Module '${module.name}' is already registered." }
            registeredModules[key] = module
        }

        override fun unregisterModule(module: ClientModule) {
            registeredModules.remove(module.name.lowercase())
            if (module.enabled) {
                module.enabled = false
            }
            module.unregister()
        }

        override fun findModule(name: String): ClientModule? =
            registeredModules[name.lowercase()]

        override fun isHardenedLockActive(): Boolean = hardenedLockActive

        override fun isModuleBlockedByHardenedLock(module: ClientModule): Boolean = hardenedLockActive

        override fun chat(scriptName: String, message: String) {
            chatMessages.add("$scriptName:$message")
        }

        override fun notify(title: String, message: String) {
            notifications.add(title to message)
        }

        override fun playerSnapshot(): Map<String, Any?> = linkedMapOf(
            "x" to 10.0,
            "y" to 64.0,
            "z" to -20.0,
            "health" to 20.0,
            "food" to 20,
            "yaw" to 90.0,
            "pitch" to 0.0,
            "onGround" to true,
            "dimension" to "minecraft:overworld",
        )

        override fun serverSnapshot(): Map<String, Any?> = linkedMapOf(
            "software" to "Paper",
            "protocol" to "26.2",
            "isBedrock" to false,
            "posture" to if (hardenedLockActive) "HARDENED_ANTICHEAT" else "PAPER_OR_PURPUR",
            "hardenedLockActive" to hardenedLockActive,
        )

        override fun runOnMainThread(action: () -> Unit) {
            action()
        }

        override fun onModulesChanged() = Unit
    }
}
