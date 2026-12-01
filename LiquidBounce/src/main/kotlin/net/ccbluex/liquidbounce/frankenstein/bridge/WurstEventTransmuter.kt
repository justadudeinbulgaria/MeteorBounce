/*
 * Wurst Event Transmuter.
 *
 * Posts synthetic Wurst events from LiquidBounce's event bus into Wurst's
 * EventManager so Wurst hacks can react to the game without their own mixins
 * (which stay inert inside the sandbox).
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.BlockShapeEvent
import net.ccbluex.liquidbounce.event.events.MouseRotationEvent
import net.ccbluex.liquidbounce.event.events.MouseScrollEvent as LBMouseScrollEvent
import net.ccbluex.liquidbounce.event.events.PlayerMoveEvent
import net.minecraft.world.level.block.Blocks
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.wurstclient.hacks.NbtFilterHack
import net.wurstclient.mixin.ServerboundMovePlayerPacketAccessor
import net.wurstclient.events.CactusCollisionShapeListener
import net.wurstclient.events.ConnectionPacketOutputListener
import net.wurstclient.events.MouseScrollListener
import net.wurstclient.events.MouseUpdateListener
import net.wurstclient.events.PlayerMoveListener
import net.ccbluex.liquidbounce.event.EventState
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.BlockBreakingProgressEvent
import net.ccbluex.liquidbounce.event.events.ChatSendEvent
import net.ccbluex.liquidbounce.event.events.DeathEvent
import net.ccbluex.liquidbounce.event.events.InputHandleEvent
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.PlayerNetworkMovementTickEvent
import net.ccbluex.liquidbounce.event.events.PlayerTickEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.WurstBridge
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.Direction
import net.minecraft.network.protocol.Packet
import net.minecraft.world.phys.BlockHitResult
import net.wurstclient.WurstClient
import net.wurstclient.event.CancellableEvent
import net.wurstclient.event.Event
import net.wurstclient.event.EventManager
import net.wurstclient.event.Listener
import net.wurstclient.events.BlockBreakingProgressListener
import net.wurstclient.events.ChatOutputListener
import net.wurstclient.events.DeathListener
import net.wurstclient.events.GUIRenderListener
import net.wurstclient.events.HandleInputListener
import net.wurstclient.events.KeyPressListener
import net.wurstclient.events.LeftClickListener
import net.wurstclient.events.MouseButtonPressListener
import net.wurstclient.events.PacketInputListener
import net.wurstclient.events.PacketOutputListener
import net.wurstclient.events.PlayerAttacksEntityListener
import net.wurstclient.events.PostMotionListener
import net.wurstclient.events.PreMotionListener
import net.wurstclient.events.RenderListener
import net.wurstclient.events.RightClickListener
import net.wurstclient.events.UpdateListener
import net.wurstclient.hack.Hack

/**
 * Each Wurst event is fired from the LiquidBounce hook at the same point upstream Wurst's own mixin
 * would fire it:
 * - Update: start of LocalPlayer.tick (LB [PlayerTickEvent])
 * - PreMotion/PostMotion: around LocalPlayer.sendPosition (LB [PlayerNetworkMovementTickEvent]),
 *   so rotation fakers (Killaura, Nuker...) rotate the packet that is actually sent
 * - HandleInput: Minecraft.handleKeybinds (where Wurst Killaura attacks)
 * - Right/LeftClick: Minecraft.startUseItem / startAttack, see MixinMinecraftWurst
 */
@Suppress("TooManyFunctions")
object WurstEventTransmuter : EventListener {

    /** Wurst's private listener map; read directly so listeners can be called one at a time. */
    private val listenerMapField = runCatching {
        EventManager::class.java.getDeclaredField("listenerMap").apply { isAccessible = true }
    }.onFailure {
        logger.warn("[Frankenstein] Wurst listener map unavailable, falling back to bulk dispatch: {}", it.message)
    }.getOrNull()

    /**
     * Per event: [calls, listener dispatches, failures]. Exposed through the bridge status API so it
     * is visible whether events actually reach Wurst's hacks.
     */
    val stats = java.util.concurrent.ConcurrentHashMap<String, LongArray>()

    private fun stat(name: String, index: Int) {
        stats.computeIfAbsent(name) { LongArray(3) }[index]++
    }

    /** Replacement packet currently being sent, so it isn't run through PacketOutput again. */
    private val bypassPacket = ThreadLocal<Packet<*>?>()

    fun register() {
        registerTickAndRenderEvents()
        registerInputEvents()
        registerWorldEvents()
        logger.info("[Frankenstein] Wurst event transmuter registered.")
    }

    private fun registerTickAndRenderEvents() {
        handler<PlayerTickEvent> {
            fire("Update", UpdateListener.UpdateEvent.INSTANCE)
        }

        handler<PlayerNetworkMovementTickEvent> { event ->
            when (event.state) {
                EventState.PRE -> fire("PreMotion", PreMotionListener.PreMotionEvent.INSTANCE)
                EventState.POST -> fire("PostMotion", PostMotionListener.PostMotionEvent.INSTANCE)
            }
        }

        handler<InputHandleEvent> {
            if (mc.player != null) fire("HandleInput", HandleInputListener.HandleInputEvent.INSTANCE)
        }

        handler<WorldRenderEvent> { event ->
            fire("Render", RenderListener.RenderEvent(event.poseStack, event.partialTicks))
        }

        handler<OverlayRenderEvent> { event ->
            if (mc.player != null) fire("GUIRender", GUIRenderListener.GUIRenderEvent(event.context, event.tickDelta))
        }

    }

    private fun registerInputEvents() {
        handler<KeyboardKeyEvent> { event ->
            fire("KeyPress", KeyPressListener.KeyPressEvent(event.keyCode, event.scanCode, event.action, event.mods), hacksOnly = true)
        }

        handler<MouseButtonEvent> { event ->
            fire("MouseButtonPress", MouseButtonPressListener.MouseButtonPressEvent(event.button, event.action), hacksOnly = true)
        }

        handler<BlockBreakingProgressEvent> { event ->
            // LB's event has no face; use the one being looked at, like upstream's hit result
            val side = (mc.hitResult as? BlockHitResult)?.direction ?: Direction.UP
            fire("BlockBreakingProgress", BlockBreakingProgressListener.BlockBreakingProgressEvent(event.pos, side))
        }

        handler<MouseRotationEvent> { event ->
            if (!hasListeners(MouseUpdateListener::class.java)) return@handler
            val wurstEvent = MouseUpdateListener.MouseUpdateEvent(event.cursorDeltaX, event.cursorDeltaY)
            fire("MouseUpdate", wurstEvent)
            event.cursorDeltaX = wurstEvent.deltaX
            event.cursorDeltaY = wurstEvent.deltaY
        }

        handler<LBMouseScrollEvent> { event ->
            if (hasListeners(MouseScrollListener::class.java)) {
                fire("MouseScroll", MouseScrollListener.MouseScrollEvent(event.vertical))
            }
        }

    }

    private fun registerWorldEvents() {
        handler<PacketEvent> { event -> onPacket(event) }

        handler<AttackEntityEvent> { event ->
            fire("PlayerAttacksEntity", PlayerAttacksEntityListener.PlayerAttacksEntityEvent(event.entity))
        }

        handler<ChatSendEvent> { event -> onChatSend(event) }

        handler<DeathEvent> {
            fire("Death", DeathListener.DeathEvent.INSTANCE)
        }

        handler<PlayerMoveEvent> {
            if (hasListeners(PlayerMoveListener::class.java)) {
                fire("PlayerMove", PlayerMoveListener.PlayerMoveEvent.INSTANCE)
            }
        }

        handler<BlockShapeEvent> { event ->
            // Collision checks are very hot: filter on the block before anything else
            if (!event.state.`is`(Blocks.CACTUS) || !hasListeners(CactusCollisionShapeListener::class.java)) {
                return@handler
            }
            val wurstEvent = CactusCollisionShapeListener.CactusCollisionShapeEvent()
            fire("CactusCollisionShape", wurstEvent)
            wurstEvent.collisionShape?.let { event.shape = it }
        }

    }

    /** @return true if a Wurst hack cancelled the right click */
    fun onRightClick(): Boolean = fireCancellable("RightClick", RightClickListener.RightClickEvent())

    /** @return true if a Wurst hack cancelled the left click */
    fun onLeftClick(): Boolean = fireCancellable("LeftClick", LeftClickListener.LeftClickEvent())

    private fun onPacket(event: PacketEvent) {
        if (event.isCancelled) return

        when (event.origin) {
            TransferOrigin.INCOMING -> {
                val wurstEvent = PacketInputListener.PacketInputEvent(event.packet)
                fire("PacketInput", wurstEvent)
                if (wurstEvent.isCancelled) event.cancelEvent()
            }

            TransferOrigin.OUTGOING -> {
                if (bypassPacket.get() === event.packet) return

                val mutated = applyConnectionMutations(event.packet)
                if (mutated == null) {
                    event.cancelEvent()
                    return
                }

                // Connection-level listeners (UI-utils packet tools) see the packet first, as upstream
                val connectionEvent = ConnectionPacketOutputListener.ConnectionPacketOutputEvent(mutated)
                fire("ConnectionPacketOutput", connectionEvent)
                if (connectionEvent.isCancelled) {
                    event.cancelEvent()
                    return
                }
                if (connectionEvent.packet !== event.packet) {
                    event.cancelEvent()
                    sendBypassing(connectionEvent.packet)
                    return
                }

                val wurstEvent = PacketOutputListener.PacketOutputEvent(event.packet)
                fire("PacketOutput", wurstEvent)

                when {
                    wurstEvent.isCancelled -> event.cancelEvent()
                    wurstEvent.packet !== event.packet -> {
                        // LB packets are immutable: drop the original and send the hack's replacement
                        event.cancelEvent()
                        sendBypassing(wurstEvent.packet)
                    }
                }
            }
        }
    }

    /**
     * What upstream Wurst's ConnectionMixin.modifyPacket does before firing ConnectionPacketOutput.
     * NoFall (and the hacks that coordinate with it) work by rewriting movement packets here; without
     * this, Wurst NoFall never prevented fall damage.
     *
     * @return the packet to send (possibly replaced), or null to drop it
     */
    private fun applyConnectionMutations(packet: Packet<*>): Packet<*>? {
        if (!canFire()) return packet
        val hax = WurstClient.INSTANCE.hax

        return try {
            var result: Packet<*> = packet
            val vanillaOnly = WurstClient.INSTANCE.otfs.packetFirewallOtf.isVanillaOnlyPacketsMode
            if (result is ServerboundMovePlayerPacket && !vanillaOnly) {
                if (result.isOnGround && hax.autoFlyHack.shouldApplyPathAntiHunger()) {
                    (result as ServerboundMovePlayerPacketAccessor).setOnGround(false)
                }
                // Checks NoFall's enabled state itself
                result = hax.noFallHack.protectFlightMovementPacket(result)
            }
            if (NbtFilterHack.shouldCancelOutgoingPacket(result)) null else result
        } catch (t: Throwable) {
            EngineGuard.reportFailure("NoFall - Wurst", "ConnectionPacketOutput", t)
            packet
        }
    }

    private fun sendBypassing(packet: Packet<*>) {
        val connection = mc.connection?.connection ?: return
        bypassPacket.set(packet)
        try {
            connection.send(packet)
        } finally {
            bypassPacket.remove()
        }
    }

    private fun onChatSend(event: ChatSendEvent) {
        val wurstEvent = ChatOutputListener.ChatOutputEvent(event.message)
        fire("ChatOutput", wurstEvent, hacksOnly = true)

        when {
            wurstEvent.isCancelled -> event.cancelEvent()
            wurstEvent.isModified -> {
                event.cancelEvent()
                mc.connection?.sendChat(wurstEvent.message)
            }
        }
    }

    private fun fireCancellable(name: String, event: CancellableEvent<*>): Boolean {
        fire(name, event)
        return event.isCancelled
    }

    /**
     * Calls every Wurst listener of the event's type individually, mirroring EventManager.fireImpl but
     * containing each listener's failure instead of letting it abort the loop and raise a crash report.
     *
     * @param hacksOnly skip Wurst's own processors. Its KeybindProcessor (KeyPress) would apply Wurst's
     * default binds (R = Killaura, U = Freecam...) on top of LiquidBounce's, and its CommandProcessor
     * (ChatOutput) would claim LiquidBounce's "." commands.
     */
    internal fun fire(name: String, event: Event<*>, hacksOnly: Boolean = false) {
        if (!canFire()) return
        stat(name, 0)

        val snapshot = listenerSnapshot(event)
        if (snapshot == null) {
            if (!hacksOnly) fireBulk(name, event)
            return
        }

        @Suppress("UNCHECKED_CAST")
        val typedEvent = event as Event<Listener>
        for (listener in snapshot) {
            if (listener == null || hacksOnly && listener !is Hack) continue
            val start = System.nanoTime()
            try {
                stat(name, 1)
                typedEvent.fire(arrayListOf(listener))
            } catch (t: Throwable) {
                stat(name, 2)
                reportFailure(listener, name, t)
            }
            ModuleCostTracker.record(costName(listener), System.nanoTime() - start)
        }
    }

    private fun canFire() = WurstBridge.sandboxState == WurstBridge.SandboxState.ONLINE &&
        mc.player != null && WurstClient.INSTANCE.isEnabled

    /**
     * Cheap check for hot hooks (fluid, flying speed and collision checks run many times per tick):
     * skip building an event when no Wurst hack listens for it.
     */
    @Suppress("UNCHECKED_CAST")
    internal fun hasListeners(type: Class<out Listener>): Boolean {
        if (!canFire()) return false
        val field = listenerMapField ?: return true
        val listenerMap = field.get(WurstClient.INSTANCE.eventManager) as Map<Class<*>, List<Listener?>>
        return !listenerMap[type].isNullOrEmpty()
    }

    /**
     * Copy of the listeners registered for the event's type (listeners (de)register themselves while
     * handling events), or null when Wurst's listener map can't be read.
     */
    @Suppress("UNCHECKED_CAST")
    private fun listenerSnapshot(event: Event<*>): List<Listener?>? {
        val field = listenerMapField ?: return null
        val listenerMap = field.get(WurstClient.INSTANCE.eventManager) as Map<Class<*>, List<Listener?>>
        val listeners = listenerMap[event.listenerType].orEmpty()

        return try {
            ArrayList(listeners)
        } catch (_: ConcurrentModificationException) {
            emptyList()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun fireBulk(name: String, event: Event<*>) {
        runCatching { EventManager.fire(event as Event<Listener>) }.onFailure {
            if (FailureLogThrottle.shouldLog(name)) logger.warn("[Frankenstein] Wurst event {} failed: {}", name, it.message)
        }
    }

    private fun costName(listener: Listener) =
        if (listener is Hack) "${listener.name} - Wurst" else "Wurst: ${listener.javaClass.simpleName}"

    private fun reportFailure(listener: Listener, eventName: String, throwable: Throwable) {
        if (listener is Hack) {
            EngineGuard.reportFailure("${listener.name} - Wurst", eventName, throwable)
        } else if (FailureLogThrottle.shouldLog("$eventName/${listener.javaClass.name}")) {
            logger.warn("[Frankenstein] Wurst listener {} failed handling {}", listener.javaClass.simpleName, eventName, throwable)
        }
    }
}
