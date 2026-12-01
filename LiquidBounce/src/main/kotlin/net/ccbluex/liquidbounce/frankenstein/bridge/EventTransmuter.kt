/*
 * Event Transmuter (Work Component A).
 *
 * Listens to LiquidBounce's native event bus and posts equivalent synthetic
 * events into the headless Meteor event bus so Meteor addons can react to the
 * game without installing their own mixins.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import meteordevelopment.meteorclient.MeteorClient
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent as MetAttackEntityEvent
import meteordevelopment.meteorclient.events.entity.player.PlayerMoveEvent as MetPlayerMoveEvent
import meteordevelopment.meteorclient.events.game.GameJoinedEvent
import meteordevelopment.meteorclient.events.game.GameLeftEvent
import meteordevelopment.meteorclient.events.game.OpenScreenEvent
import meteordevelopment.meteorclient.events.meteor.KeyInputEvent
import meteordevelopment.meteorclient.events.meteor.MouseScrollEvent as MetMouseScrollEvent
import meteordevelopment.meteorclient.events.packets.PacketEvent
import meteordevelopment.meteorclient.events.world.ServerConnectBeginEvent
import meteordevelopment.meteorclient.events.world.TickEvent
import meteordevelopment.meteorclient.utils.misc.input.KeyAction
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseScrollEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent as LBPacketEvent
import net.ccbluex.liquidbounce.event.events.PlayerMoveEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.ServerConnectEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin as LBTransferOrigin
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.input.KeyEvent

@Suppress("TooManyFunctions")
object EventTransmuter : EventListener {

    fun register() {
        handler<GameTickEvent> { onTickPre() }
        handler<net.ccbluex.liquidbounce.event.events.PlayerPostTickEvent> { onTickPost() }
        handler<LBPacketEvent> { onPacket(it) }
        handler<PlayerMoveEvent> { onPlayerMove(it) }
        handler<AttackEntityEvent> { onAttackEntity(it) }
        handler<ScreenEvent> { onScreen(it) }
        handler<KeyboardKeyEvent> { onKey(it) }
        handler<net.ccbluex.liquidbounce.event.events.KeyboardCharEvent> { onChar(it) }
        handler<net.ccbluex.liquidbounce.event.events.MouseButtonEvent> { onMouseButton(it) }
        handler<MouseScrollEvent> { onMouseScroll(it) }
        handler<DisconnectEvent> { onDisconnect() }
        handler<ServerConnectEvent> { onServerConnect(it) }
        handler<net.ccbluex.liquidbounce.event.events.WorldChangeEvent> { onWorldChange(it) }
        handler<net.ccbluex.liquidbounce.event.events.WorldRenderEvent> { onWorldRender(it) }
        handler<net.ccbluex.liquidbounce.event.events.ScreenRenderEvent> { onScreenRender(it) }
    }

    /**
     * LB's WorldChangeEvent fires from updateLevelInEngines while the new
     * ClientPacketListener is not yet attached to Minecraft. Meteor subscribers
     * (e.g. Commands.onJoin rebuilding the command tree) expect a live
     * connection, so the event is deferred to the first tick where one exists.
     *
     * WorldChangeEvent also fires on respawn and dimension change, but Meteor expects
     * GameJoinedEvent once per connection: Modules.onGameJoined re-subscribes every
     * active module, and orbit doesn't dedupe, so a second post leaves modules
     * subscribed twice and impossible to fully disable.
     */
    @Volatile
    private var gameJoinedPending = false

    /** Connection the last GameJoinedEvent was posted for; null while not joined. */
    private var joinedConnection: Any? = null

    private fun onTickPre() {
        val connection = mc.connection
        if (gameJoinedPending && connection != null && mc.player != null) {
            gameJoinedPending = false
            if (connection !== joinedConnection) {
                joinedConnection = connection
                postSafely("GameJoinedEvent") { ModuleProxy.duringMeteorLifecycle { MeteorDispatch.post(GameJoinedEvent.get()) } }
            }
        }
        postSafely("TickEvent.Pre") { MeteorDispatch.post(TickEvent.Pre.get()) }
    }

    private fun onTickPost() {
        postSafely("TickEvent.Post") { MeteorDispatch.post(TickEvent.Post.get()) }
    }

    private fun onPacket(event: LBPacketEvent) {
        val connection = mc.connection?.connection ?: return
        val synthetic = when (event.origin) {
            LBTransferOrigin.INCOMING -> PacketEvent.Receive(event.packet, connection)
            LBTransferOrigin.OUTGOING -> PacketEvent.Send(event.packet, connection)
        }
        if (event.isCancelled) synthetic.cancel()
        postSafely("PacketEvent") { MeteorDispatch.post(synthetic) }
        if (synthetic.isCancelled) event.cancelEvent()
    }

    private fun onPlayerMove(event: PlayerMoveEvent) {
        // Copy: Meteor modules mutate the vector in place, and it may be a shared constant like Vec3.ZERO
        val movement = event.movement
        val synthetic = MetPlayerMoveEvent.get(event.type, net.minecraft.world.phys.Vec3(movement.x, movement.y, movement.z))
        postSafely("PlayerMoveEvent") { MeteorDispatch.post(synthetic) }
        event.movement = synthetic.movement
    }

    private fun onAttackEntity(event: AttackEntityEvent) {
        val synthetic = MetAttackEntityEvent.get(event.entity)
        if (event.isCancelled) synthetic.cancel()
        postSafely("AttackEntityEvent") { MeteorDispatch.post(synthetic) }
        if (synthetic.isCancelled) event.cancelEvent()
    }

    private fun onScreen(event: ScreenEvent) {
        val screen = event.screen ?: return
        val synthetic = OpenScreenEvent.get(screen)
        if (event.isCancelled) synthetic.cancel()
        postSafely("OpenScreenEvent") { MeteorDispatch.post(synthetic) }
        if (synthetic.isCancelled) event.cancelEvent()
    }

    private fun onKey(event: KeyboardKeyEvent) {
        val keyEvent = KeyEvent(event.keyCode, event.scanCode, event.mods)
        val action = KeyAction.get(event.action)
        postSafely("KeyInputEvent") { MeteorDispatch.post(KeyInputEvent.get(keyEvent, action)) }
    }

    private fun onChar(event: net.ccbluex.liquidbounce.event.events.KeyboardCharEvent) {
        val synthetic = meteordevelopment.meteorclient.events.meteor.CharTypedEvent.get(event.codePoint.toChar())
        postSafely("CharTypedEvent") { MeteorDispatch.post(synthetic) }
    }

    private fun onMouseButton(event: net.ccbluex.liquidbounce.event.events.MouseButtonEvent) {
        val info = net.minecraft.client.input.MouseButtonInfo(event.button, event.mods)
        val mouse = mc.mouseHandler
        val x = mouse?.xpos() ?: 0.0
        val y = mouse?.ypos() ?: 0.0
        val buttonEvent = net.minecraft.client.input.MouseButtonEvent(x, y, info)
        val action = KeyAction.get(event.action)
        val synthetic = meteordevelopment.meteorclient.events.meteor.MouseClickEvent.get(buttonEvent, action)
        postSafely("MouseClickEvent") { MeteorDispatch.post(synthetic) }
    }

    private fun onMouseScroll(event: MouseScrollEvent) {
        postSafely("MouseScrollEvent") { MeteorDispatch.post(MetMouseScrollEvent.get(event.vertical)) }
    }

    private fun onDisconnect() {
        gameJoinedPending = false
        if (joinedConnection == null) return
        joinedConnection = null
        postSafely("GameLeftEvent") { ModuleProxy.duringMeteorLifecycle { MeteorDispatch.post(GameLeftEvent.get()) } }
    }

    private fun onServerConnect(event: ServerConnectEvent) {
        postSafely("ServerConnectBeginEvent") {
            MeteorDispatch.post(
                ServerConnectBeginEvent.get(event.address, event.serverInfo)
            )
        }
    }

    private fun onWorldChange(event: net.ccbluex.liquidbounce.event.events.WorldChangeEvent) {
        if (event.world != null) {
            gameJoinedPending = true
        }
    }

    private var renderer: meteordevelopment.meteorclient.renderer.Renderer3D? = null
    private var depthRenderer: meteordevelopment.meteorclient.renderer.Renderer3D? = null

    // Set when pipeline construction fails: skip the event for the rest of the
    // session instead of throwing (and logging) on every single frame.
    private var worldRenderBroken = false

    private fun onWorldRender(event: net.ccbluex.liquidbounce.event.events.WorldRenderEvent) {
        if (worldRenderBroken) return

        // Fast-path: if FastMeteor is enabled and no Meteor render modules are active, skip entirely
        if (net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance.running &&
            net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance.fastMeteor
        ) {
            val active = runCatching {
                meteordevelopment.meteorclient.systems.modules.Modules.get().getActive()
            }.getOrNull()
            if (active == null || active.none { it.category.name.equals("Render", ignoreCase = true) }) {
                return
            }
        }

        if (renderer == null || depthRenderer == null) {
            runCatching {
                renderer = meteordevelopment.meteorclient.renderer.Renderer3D(
                    meteordevelopment.meteorclient.renderer.MeteorRenderPipelines.WORLD_COLORED_LINES,
                    meteordevelopment.meteorclient.renderer.MeteorRenderPipelines.WORLD_COLORED
                )
                depthRenderer = meteordevelopment.meteorclient.renderer.Renderer3D(
                    meteordevelopment.meteorclient.renderer.MeteorRenderPipelines.WORLD_COLORED_LINES_DEPTH,
                    meteordevelopment.meteorclient.renderer.MeteorRenderPipelines.WORLD_COLORED_DEPTH
                )
            }.onFailure {
                worldRenderBroken = true
                logger.error("[Frankenstein] Meteor 3D render pipeline unavailable; Render3DEvent disabled.", it)
                return
            }
        }
        val pos = runCatching { event.camera.position() }.getOrElse {
            logger.warn("[Frankenstein] Render3DEvent skipped: camera position unavailable ({})", it.message)
            return
        }
        val synthetic = meteordevelopment.meteorclient.events.render.Render3DEvent.get(
            event.poseStack,
            renderer,
            depthRenderer,
            event.partialTicks,
            pos.x,
            pos.y,
            pos.z
        )
        postSafely("Render3DEvent") {
            renderer?.begin()
            depthRenderer?.begin()
            try {
                MeteorDispatch.post(synthetic)
            } finally {
                // Always balance begin() with render(), even if a subscriber
                // throws — otherwise the meshes stay in "building" state and
                // every following frame fails with "already building".
                runCatching { renderer?.render(event.poseStack) }
                runCatching { depthRenderer?.render(event.poseStack) }
            }
        }
    }

    // Cached after first resolution: with the stubbed Fonts class the result is
    // constant, and TextRenderer.get() otherwise walks Systems/Config lookups
    // every frame.
    private var textRendererResolved = false
    private var cachedTextRenderer: meteordevelopment.meteorclient.renderer.text.TextRenderer? = null

    private fun onScreenRender(event: net.ccbluex.liquidbounce.event.events.ScreenRenderEvent) {
        // Renderer2D is initialized by ReflectInit during sandbox boot; if that
        // never ran, there is no 2D pipeline — skip instead of spamming NPEs.
        val renderer2d = meteordevelopment.meteorclient.renderer.Renderer2D.COLOR ?: return
        // Fonts is stubbed in the headless sandbox, so the custom text renderer
        // may be unavailable; TextRenderer.get() then returns null.
        if (!textRendererResolved) {
            cachedTextRenderer = meteordevelopment.meteorclient.renderer.text.TextRenderer.get()
            textRendererResolved = true
        }
        val textRenderer = cachedTextRenderer
        val synthetic = meteordevelopment.meteorclient.events.render.Render2DEvent.get(
            event.context,
            event.context.guiWidth(),
            event.context.guiHeight(),
            event.partialTicks
        )
        postSafely("Render2DEvent") {
            renderer2d.begin()
            textRenderer?.begin(event.context)
            try {
                MeteorDispatch.post(synthetic)
            } finally {
                // Always balance begin() with render()/end(), even if a
                // subscriber throws — otherwise the mesh stays in "building"
                // state and every following frame fails with "already building".
                runCatching { renderer2d.render() }
                runCatching { textRenderer?.end() }
            }
        }
    }

    private inline fun postSafely(name: String, block: () -> Unit) {
        runCatching(block).onFailure {
            if (FailureLogThrottle.shouldLog(name)) {
                logger.error(
                    "[Frankenstein] EventTransmuter failed to post {} (repeats throttled)",
                    name, it
                )
            }
        }
    }
}
