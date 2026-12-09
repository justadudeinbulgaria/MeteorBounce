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

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Callable
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.NativeJavaObject
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.WrapFactory
import org.mozilla.javascript.WrappedException
import java.lang.reflect.Array as ReflectArray

/**
 * Thrown by the Rhino instruction/wall-clock watchdog when a script exceeds its execution budget.
 * Extends [Error] rather than [Exception] so user JavaScript `try { ... } catch (e) {}` blocks
 * cannot catch or suppress runaway loop termination.
 */
class ScriptTimeoutException(message: String) : Error(message)

/**
 * Thrown when a script attempts to access a restricted Java class or reflective handle.
 */
class ScriptSecurityException(message: String) : SecurityException(message)

/**
 * Strict allowlist [ClassShutter] permitting ONLY the three explicit MeteorBounce [ScriptApiBridge]
 * facades. Blocks reflection, process execution, I/O, networking, classloaders, and all JDK types.
 */
object ScriptClassShutter : ClassShutter {

    private val ALLOWED_EXACT_CLASSES = setOf(
        "net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge\$ScriptFacade",
        "net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge\$ClientFacade",
        "net.ccbluex.liquidbounce.frankenstein.scripts.ScriptApiBridge\$ModuleHandle",
    )

    override fun visibleToScripts(fullClassName: String): Boolean =
        fullClassName in ALLOWED_EXACT_CLASSES
}

/**
 * Safe JS function wrapper for `client.notify(title, message)` so 0-argument `client.notify()`
 * can never resolve to inherited [Object.notify].
 */
private class SafeNotifyFunction(
    private val facade: ScriptApiBridge.ClientFacade,
) : BaseFunction() {
    override fun call(
        cx: Context,
        scope: Scriptable,
        thisObj: Scriptable,
        args: Array<Any?>?,
    ): Any {
        if (args == null || args.size < 2) {
            throw IllegalArgumentException("client.notify(title, message) requires 2 arguments")
        }
        facade.notify(args[0], args[1])
        return Undefined.instance
    }

    override fun getArity(): Int = 2

    override fun getFunctionName(): String = "notify"
}

/**
 * Custom [NativeJavaObject] wrapper enforcing a strict per-facade method allowlist and blocking
 * Rhino LiveConnect explicit method signature lookups (`"getClass()"`, `"wait()"`, `"$..."`).
 */
private class SandboxedJavaObject(
    scope: Scriptable,
    javaObject: Any,
    staticType: Class<*>?,
) : NativeJavaObject(scope, javaObject, staticType) {

    private val allowedMembers: Set<String> = ALLOWED_FACADE_MEMBERS[javaObject.javaClass.name].orEmpty()
    private val allowedMemberList: List<String> = allowedMembers.toList()
    private val safeNotifyFn: SafeNotifyFunction? =
        (javaObject as? ScriptApiBridge.ClientFacade)?.let(::SafeNotifyFunction)

    private fun isAllowedProperty(name: String): Boolean {
        if (name.indexOf('(') >= 0 || name.indexOf(')') >= 0 || name.indexOf('$') >= 0) {
            return false
        }
        return name in allowedMembers
    }

    override fun has(name: String, start: Scriptable): Boolean =
        if (!isAllowedProperty(name)) false else super.has(name, start)

    override fun get(name: String, start: Scriptable): Any {
        if (!isAllowedProperty(name)) return Scriptable.NOT_FOUND
        if (name == "notify" && safeNotifyFn != null) return safeNotifyFn
        return super.get(name, start)
    }

    override fun getIds(): Array<Any> = Array(allowedMemberList.size) { idx -> allowedMemberList[idx] }

    companion object {
        private val ALLOWED_FACADE_MEMBERS: Map<String, Set<String>> = mapOf(
            ScriptApiBridge.ScriptFacade::class.java.name to linkedSetOf(
                "registerModule",
                "registerCommand",
            ),
            ScriptApiBridge.ClientFacade::class.java.name to linkedSetOf(
                "log",
                "chat",
                "notify",
                "isModuleEnabled",
                "setModuleEnabled",
                "player",
                "server",
            ),
            ScriptApiBridge.ModuleHandle::class.java.name to linkedSetOf(
                "on",
                "get",
                "set",
                "isEnabled",
                "setEnabled",
                "getName",
            ),
        )
    }
}

/**
 * WrapFactory that unwraps Java primitives into native JS primitives, converts [Map],
 * [Collection], and safe primitive/String Java arrays into pure JS objects/arrays (zero Java
 * reflection surface), and rejects direct Java construction, classes, or non-allowlisted objects.
 */
private object SandboxedWrapFactory : WrapFactory() {

    private const val MAX_WRAPPED_ARRAY_LENGTH = 4096

    init {
        isJavaPrimitiveWrap = false
    }

    override fun wrap(cx: Context, scope: Scriptable, obj: Any?, staticType: Class<*>?): Any? = when {
        obj == null || obj === Undefined.instance || obj is Scriptable -> obj
        obj is Class<*> || obj is ClassLoader || obj is Package ->
            throw ScriptSecurityException("Blocked reflective Java handle: ${obj.javaClass.name}")
        obj.javaClass.isArray -> wrapJavaArrayAsJsArray(cx, scope, obj)
        obj is Map<*, *> -> wrapMapAsJsObject(cx, scope, obj)
        obj is Collection<*> -> wrapCollectionAsJsArray(cx, scope, obj)
        else -> super.wrap(cx, scope, obj, staticType)
    }

    override fun wrapNewObject(cx: Context, scope: Scriptable, obj: Any?): Scriptable {
        throw ScriptSecurityException("Direct Java object construction is blocked in script sandbox")
    }

    override fun wrapJavaClass(cx: Context, scope: Scriptable, javaClass: Class<*>): Scriptable {
        throw ScriptSecurityException("Direct Java class access is blocked: ${javaClass.name}")
    }

    override fun wrapAsJavaObject(
        cx: Context,
        scope: Scriptable,
        javaObject: Any,
        staticType: Class<*>?,
    ): Scriptable {
        val className = javaObject.javaClass.name
        if (!ScriptClassShutter.visibleToScripts(className)) {
            throw ScriptSecurityException("Access to Java class '$className' is blocked by ScriptSandbox")
        }
        return SandboxedJavaObject(scope, javaObject, staticType)
    }

    private fun wrapJavaArrayAsJsArray(cx: Context, scope: Scriptable, array: Any): Scriptable {
        val componentType = array.javaClass.componentType
        val isSafeComponent = componentType.isPrimitive ||
            componentType == String::class.java ||
            componentType == Boolean::class.javaObjectType ||
            Number::class.java.isAssignableFrom(componentType)
        if (!isSafeComponent) {
            throw ScriptSecurityException(
                "Direct Java array wrapping is blocked for component type '${componentType.name}'",
            )
        }
        val length = ReflectArray.getLength(array)
        if (length > MAX_WRAPPED_ARRAY_LENGTH) {
            throw ScriptSecurityException(
                "Java array length ($length) exceeds sandbox maximum ($MAX_WRAPPED_ARRAY_LENGTH)",
            )
        }
        val elements = Array<Any?>(length) { idx ->
            val rawElem = ReflectArray.get(array, idx)
            when (rawElem) {
                is Char -> rawElem.toString()
                else -> wrap(cx, scope, rawElem, null)
            }
        }
        return cx.newArray(scope, elements)
    }

    private fun wrapMapAsJsObject(cx: Context, scope: Scriptable, map: Map<*, *>): Scriptable {
        val jsObj = cx.newObject(scope)
        for ((key, value) in map) {
            val keyStr = key?.toString() ?: continue
            val wrapped = wrap(cx, scope, value, null)
            ScriptableObject.putProperty(jsObj, keyStr, wrapped)
        }
        return jsObj
    }

    private fun wrapCollectionAsJsArray(cx: Context, scope: Scriptable, items: Collection<*>): Scriptable {
        if (items.size > MAX_WRAPPED_ARRAY_LENGTH) {
            throw ScriptSecurityException(
                "Collection size (${items.size}) exceeds sandbox maximum ($MAX_WRAPPED_ARRAY_LENGTH)",
            )
        }
        val elements = Array<Any?>(items.size) { null }
        var idx = 0
        for (item in items) {
            elements[idx++] = wrap(cx, scope, item, null)
        }
        return cx.newArray(scope, elements)
    }
}

/**
 * Context subclass carrying per-invocation watchdog counters.
 */
internal class SandboxedScriptContext(
    factory: ContextFactory,
) : Context(factory) {
    var budgetActive: Boolean = false
    var totalInstructions: Long = 0L
    var startTimeNanos: Long = 0L
    var maxInstructions: Long = ScriptSandbox.DEFAULT_MAX_INSTRUCTIONS
    var maxWallTimeMs: Long = ScriptSandbox.DEFAULT_MAX_WALL_TIME_MS
}

/**
 * Sandboxed Rhino 1.8.0 [ContextFactory] forcing interpreted mode so instruction observation is
 * always active, enforcing [ScriptClassShutter], [SandboxedWrapFactory], stack depth limits, and
 * per-invocation instruction + wall-clock watchdogs.
 */
class SandboxedScriptContextFactory(
    private val defaultMaxInstructions: Long = ScriptSandbox.DEFAULT_MAX_INSTRUCTIONS,
    private val defaultMaxWallTimeMs: Long = ScriptSandbox.DEFAULT_MAX_WALL_TIME_MS,
) : ContextFactory() {

    override fun makeContext(): Context = SandboxedScriptContext(this).apply {
        setInterpretedMode(true)
        languageVersion = Context.VERSION_ES6
        instructionObserverThreshold = OBSERVER_STEP_INSTRUCTIONS
        maximumInterpreterStackDepth = MAX_INTERPRETER_STACK_DEPTH
        setClassShutter(ScriptClassShutter)
        wrapFactory = SandboxedWrapFactory
        maxInstructions = defaultMaxInstructions
        maxWallTimeMs = defaultMaxWallTimeMs
    }

    override fun hasFeature(cx: Context, featureIndex: Int): Boolean = when (featureIndex) {
        Context.FEATURE_ENHANCED_JAVA_ACCESS -> false
        Context.FEATURE_E4X -> false
        Context.FEATURE_ENABLE_XML_SECURE_PARSING -> true
        Context.FEATURE_LOCATION_INFORMATION_IN_ERROR -> true
        else -> super.hasFeature(cx, featureIndex)
    }

    override fun observeInstructionCount(cx: Context, instructionCount: Int) {
        val scx = cx as? SandboxedScriptContext ?: return
        scx.totalInstructions += instructionCount.toLong()
        if (scx.totalInstructions > scx.maxInstructions) {
            throw ScriptTimeoutException(
                "Script exceeded instruction budget (${scx.totalInstructions} > ${scx.maxInstructions} ops)",
            )
        }
        val startNanos = scx.startTimeNanos
        if (startNanos > 0L) {
            val elapsedMs = (System.nanoTime() - startNanos) / NANOS_PER_MILLI
            if (elapsedMs > scx.maxWallTimeMs) {
                throw ScriptTimeoutException(
                    "Script exceeded wall-clock budget (${elapsedMs}ms > ${scx.maxWallTimeMs}ms)",
                )
            }
        }
    }

    override fun doTopCall(
        callable: Callable,
        cx: Context,
        scope: Scriptable,
        thisObj: Scriptable,
        args: Array<Any?>?,
    ): Any? {
        val scx = cx as? SandboxedScriptContext
        val startedHere = scx != null && !scx.budgetActive
        if (startedHere && scx != null) {
            scx.budgetActive = true
            scx.totalInstructions = 0L
            scx.startTimeNanos = System.nanoTime()
        }
        return try {
            super.doTopCall(callable, cx, scope, thisObj, args)
        } finally {
            if (startedHere && scx != null) {
                scx.budgetActive = false
                scx.totalInstructions = 0L
                scx.startTimeNanos = 0L
            }
        }
    }

    companion object {
        private const val OBSERVER_STEP_INSTRUCTIONS = 10_000
        private const val MAX_INTERPRETER_STACK_DEPTH = 256
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

/**
 * Entry point for creating hardened JS scopes and executing scripts/callbacks under the watchdog.
 */
class ScriptSandbox(
    private val maxInstructions: Long = DEFAULT_MAX_INSTRUCTIONS,
    private val maxWallTimeMs: Long = DEFAULT_MAX_WALL_TIME_MS,
) {
    private val contextFactory = SandboxedScriptContextFactory(
        defaultMaxInstructions = maxInstructions,
        defaultMaxWallTimeMs = maxWallTimeMs,
    )

    @Suppress("CognitiveComplexMethod")
    fun <T> withSandboxedContext(
        instructionBudget: Long = maxInstructions,
        wallTimeBudgetMs: Long = maxWallTimeMs,
        block: (Context) -> T,
    ): T {
        val existing = Context.getCurrentContext()
        var foreignContext: Context? = null
        var foreignDepth = 0
        if (existing != null && existing !is SandboxedScriptContext) {
            foreignContext = existing
            while (Context.getCurrentContext() === existing) {
                Context.exit()
                foreignDepth++
            }
        }
        return try {
            val cx = contextFactory.enterContext(null) as SandboxedScriptContext
            val prevActive = cx.budgetActive
            val prevMaxOps = cx.maxInstructions
            val prevMaxMs = cx.maxWallTimeMs
            if (!prevActive) {
                cx.budgetActive = true
                cx.totalInstructions = 0L
                cx.startTimeNanos = System.nanoTime()
                cx.maxInstructions = instructionBudget
                cx.maxWallTimeMs = wallTimeBudgetMs
            }
            try {
                block(cx)
            } finally {
                if (!prevActive) {
                    cx.budgetActive = false
                    cx.totalInstructions = 0L
                    cx.startTimeNanos = 0L
                    cx.maxInstructions = prevMaxOps
                    cx.maxWallTimeMs = prevMaxMs
                }
                Context.exit()
            }
        } finally {
            if (foreignContext != null && foreignDepth > 0) {
                val foreignFactory = foreignContext.factory
                repeat(foreignDepth) {
                    foreignFactory.enterContext(foreignContext)
                }
            }
        }
    }

    fun createHardenedScope(cx: Context): ScriptableObject {
        val scope = cx.initSafeStandardObjects()
        for (globalName in BLOCKED_GLOBAL_NAMES) {
            if (ScriptableObject.hasProperty(scope, globalName)) {
                runCatching { scope.setAttributes(globalName, 0) }
            }
            scope.delete(globalName)
            ScriptableObject.deleteProperty(scope, globalName)
        }
        cx.evaluateString(scope, HARDENED_SCOPE_BOOTSTRAP_JS, "<sandbox-bootstrap>", 1, null)
        return scope
    }

    fun evaluateScript(
        sourceName: String,
        source: String,
        configureScope: (Context, ScriptableObject) -> Unit,
    ): ScriptableObject = withSandboxedContext { cx ->
        val scope = createHardenedScope(cx)
        configureScope(cx, scope)
        (cx as? SandboxedScriptContext)?.let { scx ->
            scx.totalInstructions = 0L
            scx.startTimeNanos = System.nanoTime()
        }
        cx.evaluateString(scope, source, sourceName, 1, null)
        scope
    }

    fun invokeCallback(
        scope: ScriptableObject,
        callback: Callable,
        args: Array<Any?> = emptyArray(),
    ): Any? = withSandboxedContext { cx ->
        callback.call(cx, scope, scope, args)
    }

    fun invokeCommandCallback(
        scope: ScriptableObject,
        callback: Callable,
        args: List<String>,
    ): Any? = withSandboxedContext { cx ->
        val jsArgs = cx.newArray(scope, Array<Any?>(args.size) { args[it] })
        callback.call(cx, scope, scope, arrayOf(jsArgs))
    }

    companion object {
        const val DEFAULT_MAX_INSTRUCTIONS = 250_000L
        const val DEFAULT_MAX_WALL_TIME_MS = 250L
        const val MAX_BOOTSTRAP_STRING_LEN = 65_536
        const val MAX_BOOTSTRAP_ARRAY_JOIN_LEN = 4_096
        const val MAX_BOOTSTRAP_JSON_DEPTH = 32

        internal val BLOCKED_GLOBAL_NAMES = listOf(
            "Packages",
            "java",
            "javax",
            "org",
            "com",
            "edu",
            "net",
            "JavaAdapter",
            "JavaImporter",
            "importClass",
            "importPackage",
            "BigInt",
            "ArrayBuffer",
            "SharedArrayBuffer",
            "DataView",
            "Int8Array",
            "Uint8Array",
            "Uint8ClampedArray",
            "Int16Array",
            "Uint16Array",
            "Int32Array",
            "Uint32Array",
            "Float32Array",
            "Float64Array",
            "BigInt64Array",
            "BigUint64Array",
        )

        private val HARDENED_SCOPE_BOOTSTRAP_JS = """
            (function () {
                "use strict";
                const MAX_STRING_LEN = $MAX_BOOTSTRAP_STRING_LEN;
                const MAX_ARRAY_JOIN_LEN = $MAX_BOOTSTRAP_ARRAY_JOIN_LEN;
                const MAX_JSON_LEN = $MAX_BOOTSTRAP_STRING_LEN;
                const MAX_JSON_DEPTH = $MAX_BOOTSTRAP_JSON_DEPTH;
                const _String = String;
                const _Number = Number;
                const _isFinite = Number.isFinite;
                const _isNaN = Number.isNaN;
                const _floor = Math.floor;
                const _RangeError = RangeError;
                const _TypeError = TypeError;
                const _defineProperty = Object.defineProperty;
                const _charCodeAt = String.prototype.charCodeAt;

                function sealMethod(target, name, fn) {
                    _defineProperty(target, name, {
                        value: fn,
                        writable: false,
                        enumerable: false,
                        configurable: false
                    });
                }

                const origRepeat = String.prototype.repeat;
                if (typeof origRepeat === "function") {
                    sealMethod(String.prototype, "repeat", function repeat(count) {
                        if (this == null) throw new _TypeError("String.prototype.repeat called on null or undefined");
                        const str = _String(this);
                        const raw = _Number(count);
                        const n = _isNaN(raw) ? 0 : raw;
                        if (n < 0 || !_isFinite(n)) {
                            throw new _RangeError("Invalid repeat count");
                        }
                        const times = _floor(n);
                        if (times === 0 || str.length === 0) return "";
                        if (times > MAX_STRING_LEN || str.length * times > MAX_STRING_LEN) {
                            throw new _RangeError("String.prototype.repeat exceeds sandbox limit (" + MAX_STRING_LEN + ")");
                        }
                        return origRepeat.call(str, times);
                    });
                }

                const origPadStart = String.prototype.padStart;
                if (typeof origPadStart === "function") {
                    sealMethod(String.prototype, "padStart", function padStart(targetLength, padString) {
                        if (this == null) throw new _TypeError("String.prototype.padStart called on null or undefined");
                        const str = _String(this);
                        const target = _Number(targetLength);
                        if (str.length > MAX_STRING_LEN || target === Infinity || (_isFinite(target) && target > MAX_STRING_LEN)) {
                            throw new _RangeError("String.prototype.padStart exceeds sandbox limit (" + MAX_STRING_LEN + ")");
                        }
                        return arguments.length < 2
                            ? origPadStart.call(str, targetLength)
                            : origPadStart.call(str, targetLength, padString);
                    });
                }

                const origPadEnd = String.prototype.padEnd;
                if (typeof origPadEnd === "function") {
                    sealMethod(String.prototype, "padEnd", function padEnd(targetLength, padString) {
                        if (this == null) throw new _TypeError("String.prototype.padEnd called on null or undefined");
                        const str = _String(this);
                        const target = _Number(targetLength);
                        if (str.length > MAX_STRING_LEN || target === Infinity || (_isFinite(target) && target > MAX_STRING_LEN)) {
                            throw new _RangeError("String.prototype.padEnd exceeds sandbox limit (" + MAX_STRING_LEN + ")");
                        }
                        return arguments.length < 2
                            ? origPadEnd.call(str, targetLength)
                            : origPadEnd.call(str, targetLength, padString);
                    });
                }

                const origJoin = Array.prototype.join;
                if (typeof origJoin === "function") {
                    sealMethod(Array.prototype, "join", function join(separator) {
                        if (this == null) throw new _TypeError("Array.prototype.join called on null or undefined");
                        const rawLen = _Number(this.length);
                        if (rawLen === Infinity) {
                            throw new _RangeError("Array.prototype.join length exceeds sandbox limit (" + MAX_ARRAY_JOIN_LEN + ")");
                        }
                        const len = _isNaN(rawLen) || rawLen <= 0 ? 0 : _floor(rawLen);
                        if (len > MAX_ARRAY_JOIN_LEN) {
                            throw new _RangeError("Array.prototype.join length exceeds sandbox limit (" + MAX_ARRAY_JOIN_LEN + ")");
                        }
                        const sep = separator === undefined ? "," : _String(separator);
                        if (len > 1 && sep.length * (len - 1) > MAX_STRING_LEN) {
                            throw new _RangeError("Array.prototype.join result exceeds sandbox limit (" + MAX_STRING_LEN + ")");
                        }
                        var total = 0;
                        var parts = [];
                        for (var i = 0; i < len; i++) {
                            if (i > 0) {
                                total += sep.length;
                                if (total > MAX_STRING_LEN) {
                                    throw new _RangeError("Array.prototype.join result exceeds sandbox limit (" + MAX_STRING_LEN + ")");
                                }
                            }
                            var elem = this[i];
                            var part = (elem === undefined || elem === null) ? "" : _String(elem);
                            total += part.length;
                            if (total > MAX_STRING_LEN) {
                                throw new _RangeError("Array.prototype.join result exceeds sandbox limit (" + MAX_STRING_LEN + ")");
                            }
                            parts[i] = part;
                        }
                        return origJoin.call(parts, sep);
                    });
                }

                if (typeof JSON === "object" && JSON !== null && typeof JSON.parse === "function") {
                    const origJsonParse = JSON.parse;
                    sealMethod(JSON, "parse", function parse(text, reviver) {
                        var str = _String(text);
                        if (str.length > MAX_JSON_LEN) {
                            throw new _RangeError("JSON.parse input exceeds sandbox limit (" + MAX_JSON_LEN + ")");
                        }
                        var depth = 0;
                        var inString = false;
                        var escaped = false;
                        for (var i = 0; i < str.length; i++) {
                            var ch = _charCodeAt.call(str, i);
                            if (inString) {
                                if (escaped) {
                                    escaped = false;
                                } else if (ch === 92) {
                                    escaped = true;
                                } else if (ch === 34) {
                                    inString = false;
                                }
                            } else if (ch === 34) {
                                inString = true;
                            } else if (ch === 123 || ch === 91) {
                                depth++;
                                if (depth > MAX_JSON_DEPTH) {
                                    throw new _RangeError("JSON.parse nesting depth exceeds sandbox limit (" + MAX_JSON_DEPTH + ")");
                                }
                            } else if (ch === 125 || ch === 93) {
                                if (depth > 0) depth--;
                            }
                        }
                        return arguments.length > 1
                            ? origJsonParse.call(JSON, str, reviver)
                            : origJsonParse.call(JSON, str);
                    });
                }
            })();
        """.trimIndent()

        /**
         * Returns `true` ONLY for truly unrecoverable JVM errors ([ThreadDeath], [InternalError],
         * [UnknownError]). Script-induced [StackOverflowError] and [OutOfMemoryError] are isolated
         * instead of crashing the Minecraft client.
         */
        internal fun isFatalJvmError(throwable: Throwable): Boolean = when (throwable) {
            is StackOverflowError, is OutOfMemoryError -> false
            is VirtualMachineError, is ThreadDeath -> true
            else -> false
        }

        fun formatError(throwable: Throwable): String = when (throwable) {
            is ScriptTimeoutException -> throwable.message ?: "Script execution timed out"
            is ScriptSecurityException -> "Security: ${throwable.message ?: "Blocked by sandbox"}"
            is StackOverflowError -> "Script exceeded call stack depth (StackOverflowError)"
            is OutOfMemoryError -> "Script exceeded memory limit (OutOfMemoryError)"
            is WrappedException -> formatRhinoError(
                throwable,
                throwable.wrappedException?.message ?: throwable.details(),
            )
            is RhinoException -> formatRhinoError(throwable, throwable.details())
            else -> throwable.message ?: throwable.javaClass.simpleName
        }

        private fun formatRhinoError(ex: RhinoException, detail: String): String {
            val line = ex.lineNumber()
            val location = if (line > 0) " (line $line)" else ""
            return "$detail$location"
        }
    }
}
