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
package net.ccbluex.liquidbounce.frankenstein.elytra

import io.netty.buffer.Unpooled
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The pilot's chunk store writes: chunks packed off to the side and published whole, block updates (single and
 * section-wide) through the locked native set-block. Skipped where the native library lacks them.
 */
class ElytraChunkStoreTest {

    private var ctx = 0L

    @BeforeEach
    fun requireNative() {
        assumeTrue(ElytraNative.available, "native elytra pathfinder with locked chunk writes not available")
        ctx = ElytraNative.newContext(128)
    }

    @AfterEach
    fun freeContext() {
        if (ctx != 0L) ElytraNative.free(ctx)
    }

    private fun clear(y: Double) = ElytraNative.visible(ctx, V3(0.5, y, 0.5), V3(10.5, y, 0.5))

    @Test
    fun `an inserted chunk is solid where it was packed`() {
        val chunk = ChunkBuffer()
        chunk.putSection(4, SectionBits.FULL_SECTION)
        chunk.putSection(6, SectionBits.pack { it == (5 shl 8 or (0 shl 4) or 5) }!!)
        assertTrue(ElytraNative.insertChunk(ctx, 0, 0, chunk))
        assertFalse(clear(70.5), "a full section blocks the ray")
        assertFalse(clear(101.5), "a single packed block blocks the ray")
        assertTrue(clear(90.5), "an unpacked section is air")
    }

    @Test
    fun `re-inserting a chunk replaces it whole`() {
        val chunk = ChunkBuffer()
        chunk.putSection(4, SectionBits.FULL_SECTION)
        ElytraNative.insertChunk(ctx, 0, 0, chunk)
        chunk.clear()
        assertTrue(ElytraNative.insertChunk(ctx, 0, 0, chunk))
        assertTrue(clear(70.5))
    }

    @Test
    fun `a locked block write is seen by raycasts and needs the chunk`() {
        ElytraNative.insertChunk(ctx, 0, 0, ChunkBuffer())
        assertTrue(ElytraNative.setBlock(ctx, 5, 90, 0, true))
        assertFalse(clear(90.5))
        assertTrue(ElytraNative.setBlock(ctx, 5, 90, 0, false))
        assertTrue(clear(90.5))
        assertFalse(ElytraNative.setBlock(ctx, 100, 90, 100, true), "absent chunk")
    }

    // Covers the packet-to-writes path ElytraChunkFeed's ChunkDeltaUpdateEvent handler uses; the handler itself needs a
    // live ClientLevel and is not unit tested
    @Test
    fun `a section-wide update reaches the store`() {
        MinecraftBootstrap.ensureInitialized()
        ElytraNative.insertChunk(ctx, 0, 0, ChunkBuffer())
        val stone = Blocks.STONE.defaultBlockState()
        apply(sectionUpdate(BlockPos(5, 90, 0) to stone, BlockPos(6, 90, 0) to stone, BlockPos(2, 91, 0) to Blocks.RED_MUSHROOM.defaultBlockState()))
        assertFalse(clear(90.5))
        assertTrue(clear(91.5), "mushrooms are not solid")
        apply(sectionUpdate(BlockPos(5, 90, 0) to Blocks.AIR.defaultBlockState(), BlockPos(6, 90, 0) to Blocks.AIR.defaultBlockState()))
        assertTrue(clear(90.5))
    }

    @Test
    fun `block writes outside the stored height are dropped`() {
        MinecraftBootstrap.ensureInitialized()
        val writes = ElytraBlockWrites(minY = 0, maxHeight = 128)
        writes.add(BlockPos(1, -1, 1), Blocks.STONE.defaultBlockState())
        writes.add(BlockPos(1, 128, 1), Blocks.STONE.defaultBlockState())
        assertTrue(writes.isEmpty)
    }

    private fun apply(packet: ClientboundSectionBlocksUpdatePacket) {
        val writes = ElytraBlockWrites(minY = 0, maxHeight = 128)
        packet.runUpdates(writes::add)
        writes.apply(ctx)
    }

    /** A packet as the server sends it: all positions inside one section */
    private fun sectionUpdate(vararg updates: Pair<BlockPos, BlockState>): ClientboundSectionBlocksUpdatePacket {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        SectionPos.STREAM_CODEC.encode(buf, SectionPos.of(updates.first().first))
        buf.writeVarInt(updates.size)
        for ((pos, state) in updates) {
            buf.writeVarLong(Block.getId(state).toLong() shl 12 or SectionPos.sectionRelativePos(pos).toLong())
        }
        return ClientboundSectionBlocksUpdatePacket.STREAM_CODEC.decode(buf)
    }
}
