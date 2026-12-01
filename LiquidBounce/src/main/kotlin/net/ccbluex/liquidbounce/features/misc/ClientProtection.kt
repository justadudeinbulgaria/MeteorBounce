/*
 * Client-side exploit mitigations.
 *
 * These run without user-visible modules; they just cancel malformed or
 * abusive inbound traffic before it reaches rendering / deserialization.
 */
package net.ccbluex.liquidbounce.features.misc

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.mojang.serialization.JsonOps
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.ChatReceiveEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleSecurity
import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization

object ClientProtection : EventListener {

    // Chat / component limits
    private const val MAX_CHAT_MESSAGE_LENGTH = 8192
    private const val MAX_CHAT_JSON_LENGTH = 32768
    private const val MAX_CHAT_COMPONENT_DEPTH = 16

    // Screen-open rate limiting
    private const val SCREEN_WINDOW_MS = 1000L
    private const val SCREEN_MAX_OPENS = 3
    private const val SCREEN_LOCKOUT_MS = 5000L
    private const val SCREEN_STARTUP_GRACE_MS = 10_000L

    private const val MS_TO_NS = 1_000_000L

    private val screenTimestamps = ArrayDeque<Long>()
    private var screenLockoutUntil = 0L
    private val screenProtectionStart = System.nanoTime()

    init {
        handler<ChatReceiveEvent> { onChatReceive(it) }
        handler<ScreenEvent> { onScreen(it) }
        handler<WorldChangeEvent> { resetScreenState() }
    }

    private fun onChatReceive(event: ChatReceiveEvent) {
        if (!ModuleSecurity.enabled || !ModuleSecurity.sanitizeChat) {
            return
        }

        runCatching {
            if (event.message.length > MAX_CHAT_MESSAGE_LENGTH) {
                logger.warn(
                    "[ClientProtection] Blocked oversized chat message ({} chars)",
                    event.message.length
                )
                event.cancelEvent()
                return@runCatching
            }

            if (!isComponentSafe(event.textData, event.message)) {
                event.cancelEvent()
            }
        }.onFailure {
            logger.error("[ClientProtection] Chat handler failed; blocking message to be safe", it)
            runCatching { event.cancelEvent() }
        }
    }

    private fun isComponentSafe(component: Component, flattenedMessage: String): Boolean {
        if (flattenedMessage.length > MAX_CHAT_MESSAGE_LENGTH) {
            return false
        }

        val result = runCatching {
            ComponentSerialization.CODEC.encodeStart(JsonOps.INSTANCE, component)
        }.getOrNull()

        val json = result?.result()?.orElse(null)
        if (json == null) {
            logger.warn("[ClientProtection] Blocked unencodable chat component")
            return false
        }

        val jsonString = json.toString()
        if (jsonString.length > MAX_CHAT_JSON_LENGTH) {
            logger.warn(
                "[ClientProtection] Blocked oversized chat component JSON ({} bytes)",
                jsonString.length
            )
            return false
        }

        if (depth(json) > MAX_CHAT_COMPONENT_DEPTH) {
            logger.warn(
                "[ClientProtection] Blocked deeply nested chat component (depth > {})",
                MAX_CHAT_COMPONENT_DEPTH
            )
            return false
        }

        return true
    }

    /**
     * Iterative depth measurement with an early abort.
     * Prevents StackOverflowError when a malicious component nests thousands of objects.
     */
    private fun depth(element: JsonElement): Int {
        var maxDepth = 0
        val stack = ArrayDeque<Pair<JsonElement, Int>>()
        stack.addLast(element to 1)

        while (stack.isNotEmpty()) {
            val (current, currentDepth) = stack.removeLast()
            if (currentDepth > maxDepth) {
                maxDepth = currentDepth
            }
            if (maxDepth > MAX_CHAT_COMPONENT_DEPTH) {
                return maxDepth
            }

            when (current) {
                is JsonObject -> {
                    for ((_, value) in current.entrySet()) {
                        stack.addLast(value to currentDepth + 1)
                    }
                }
                is JsonArray -> {
                    for (item in current) {
                        stack.addLast(item to currentDepth + 1)
                    }
                }
                else -> { /* primitives stop here */ }
            }
        }

        return maxDepth
    }

    private fun onScreen(event: ScreenEvent) {
        if (!ModuleSecurity.enabled || !ModuleSecurity.rateLimitScreens) {
            return
        }

        // Only throttle screen *opens*; always allow the user to close one.
        val screen = event.screen ?: return

        // Never block loading / transition screens; they can legitimately open
        // several times per second while a world or resources are preparing.
        if (isLoadingScreen(screen)) {
            return
        }

        val now = System.nanoTime()

        // Give the client a grace period during startup so legitimate initial
        // screen transitions (null -> loading -> title) do not trigger the lockout.
        if (now - screenProtectionStart < SCREEN_STARTUP_GRACE_MS * MS_TO_NS) {
            return
        }

        if (now < screenLockoutUntil) {
            logger.debug("[ClientProtection] Cancelled screen open during lockout")
            event.cancelEvent()
            return
        }

        val windowNs = SCREEN_WINDOW_MS * MS_TO_NS

        // Drop timestamps outside the sliding window
        while (screenTimestamps.isNotEmpty() &&
            screenTimestamps.first() < now - windowNs
        ) {
            screenTimestamps.removeFirst()
        }

        screenTimestamps.addLast(now)

        if (screenTimestamps.size > SCREEN_MAX_OPENS) {
            screenLockoutUntil = now + SCREEN_LOCKOUT_MS * MS_TO_NS
            logger.warn(
                "[ClientProtection] Screen-open spam detected; locking out for {} ms",
                SCREEN_LOCKOUT_MS
            )
            event.cancelEvent()
        }
    }

    /**
     * Clears rate-limiting state. Called when the user turns off screen protection
     * so a stale lockout does not surprise them on re-enable.
     */
    fun resetScreenState() {
        screenTimestamps.clear()
        screenLockoutUntil = 0L
    }

    private fun isLoadingScreen(screen: net.minecraft.client.gui.screens.Screen): Boolean {
        return when (screen.javaClass.simpleName) {
            "LoadingOverlay",
            "ProgressScreen",
            "ReceivingLevelScreen",
            "ConnectScreen",
            "ReconfiguringScreen",
            "GenericDirtMessageScreen",
            "LevelLoadingScreen" -> true
            else -> false
        }
    }

}
