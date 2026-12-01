package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.FoundZone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.HazardKind
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneMode
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseHighlightsTest {
    @Test fun `players in range are outlined, close strangers and armed strangers are threats`() {
        assertEquals(HighlightTone.PLAYER, CruiseHighlights.playerTone(30.0, friend = false, armed = false, range = 48.0))
        assertEquals(HighlightTone.THREAT_PLAYER, CruiseHighlights.playerTone(16.0, friend = false, armed = false, range = 48.0))
        assertEquals(HighlightTone.THREAT_PLAYER, CruiseHighlights.playerTone(40.0, friend = false, armed = true, range = 48.0))
        assertEquals(HighlightTone.PLAYER, CruiseHighlights.playerTone(5.0, friend = true, armed = true, range = 48.0))
        assertNull(CruiseHighlights.playerTone(48.1, friend = false, armed = true, range = 48.0))
    }
    @Test fun `only projectiles moving toward the player count`() {
        assertTrue(CruiseHighlights.isIncoming(10.0, 0.0, 0.0, -1.0, 0.0, 0.0))
        assertFalse(CruiseHighlights.isIncoming(10.0, 0.0, 0.0, 1.0, 0.0, 0.0))
        assertFalse(CruiseHighlights.isIncoming(10.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        // Flying past: it comes a little closer, but it is not aimed here
        assertFalse(CruiseHighlights.isIncoming(10.0, 0.0, 0.0, -0.1, 0.0, 1.0))
        // An arrow that fell beside the player still drifts a hair: it is at rest
        assertFalse(CruiseHighlights.isIncoming(2.0, 0.0, 0.0, -0.001, 0.0, 0.0))
    }
    @Test fun `the nearest threat is named with its distance, and ahead when it is in the way`() {
        val c = listOf("Player Steve" to 23.4, "Lava" to 6.2)
        assertEquals("Lava 6 m ahead", CruiseHighlights.nearestLabel(c) { it == 1 })
        assertEquals("Lava 6 m", CruiseHighlights.nearestLabel(c) { false })
        assertNull(CruiseHighlights.nearestLabel(emptyList()) { true })
    }
    @Test fun `ahead is within 60 degrees of the body yaw, across the wrap`() {
        // Yaw 0 looks along +Z, yaw 90 along -X
        assertTrue(CruiseHighlights.isAhead(0.0, 10.0, 0f))
        assertTrue(CruiseHighlights.isAhead(-10.0, 0.0, 90f))
        assertFalse(CruiseHighlights.isAhead(0.0, -10.0, 0f))
        assertFalse(CruiseHighlights.isAhead(10.0, 0.0, 0f))
        assertTrue(CruiseHighlights.isAhead(-8.0, 10.0, 0f))
        assertFalse(CruiseHighlights.isAhead(-10.0, 5.0, 0f))
        assertTrue(CruiseHighlights.isAhead(1.0, -10.0, 175f + 360f))
        // Standing in it: nothing lies ahead
        assertFalse(CruiseHighlights.isAhead(0.0, 0.0, 0f))
    }
    @Test fun `ahead follows the way the player moves, and the body yaw only when standing`() {
        // Moving along +X (yaw -90) while the body looks along +Z, as under Baritone's free look
        val moving = TravelHeading().update(0.2, 0.0, bodyYaw = 0f)
        assertEquals(-90f, moving, 0.001f)
        assertTrue(CruiseHighlights.isAhead(10.0, 0.0, moving))
        assertFalse(CruiseHighlights.isAhead(0.0, 10.0, moving))
        assertEquals(180f, kotlin.math.abs(TravelHeading().update(0.0, -0.3, bodyYaw = 0f)), 0.001f)
        // Standing, or drifting a hair, with no heading known: the motion says nothing, the body yaw stands in
        assertEquals(40f, TravelHeading().update(0.0, 0.0, bodyYaw = 40f))
        assertEquals(40f, TravelHeading().update(0.01, -0.01, bodyYaw = 40f))
        // Slow but steady (sneaking over soul sand): the same answer on every scan, and it is the motion's
        val slow = TravelHeading()
        repeat(20) { assertEquals(-90f, slow.update(0.026, 0.0, bodyYaw = 40f), 0.001f) }
    }
    @Test fun `the travel heading outlives a short stop and is dropped after a long one`() {
        // Bridging backwards: the body looks along -Z (yaw 180) while the player moves along +Z (yaw 0)
        val heading = TravelHeading()
        assertEquals(0f, heading.update(0.0, 0.07, bodyYaw = 180f), 0.001f)
        // Stops to place a block, for less than two seconds of scans: still heading along +Z
        repeat(8) { assertEquals(0f, heading.update(0.0, 0.0, bodyYaw = 180f), 0.001f) }
        // Moves on, another way: the new motion counts at once
        assertEquals(-90f, heading.update(0.07, 0.0, bodyYaw = 180f), 0.001f)
        // A slow tick between two steps does not turn it either
        assertEquals(-90f, heading.update(0.0, 0.03, bodyYaw = 180f), 0.001f)
        // At rest for longer: the heading is forgotten and the body yaw stands in
        repeat(7) { assertEquals(-90f, heading.update(0.0, 0.0, bodyYaw = 180f), 0.001f) }
        assertEquals(180f, heading.update(0.0, 0.0, bodyYaw = 180f))
        // A new cruise starts without the old heading
        heading.update(0.0, 0.07, bodyYaw = 180f)
        heading.clear()
        assertEquals(180f, heading.update(0.0, 0.0, bodyYaw = 180f))
    }
    private fun zone(id: String, mode: ZoneMode = ZoneMode.AVOID, source: ZoneSource = ZoneSource.USER) =
        Zone.box(id, id, "overworld", 0, 60, 0, 4, 64, 4, mode, 5.0, source)

    private fun found(kind: HazardKind) = FoundZone(kind, zone(kind.name, source = ZoneSource.EVALUATED), "", kind.name)

    @Test fun `zone candidates are the lava, drop and trap finds and the profile's own zones`() {
        val finds = HazardKind.entries.map(::found)
        val own = listOf(zone("base"), zone("spawn", ZoneMode.FORBID))
        assertEquals(
            listOf("Lava", "Drop", "Trap", "Zone", "Forbidden zone"),
            CruiseHighlights.zoneCandidates(finds, own, zonesOn = true).map { it.second },
        )
    }
    @Test fun `a zone the rule engine marked around a threat is not a candidate`() {
        // RuleEngine.markZone builds its sphere without a source, so it reads as a user zone; it sits
        // around the threat player, who would otherwise be hidden behind "Zone 0 m"
        val marked = Zone.sphere("marked-1234", "Marked: Threat closing in: Steve", "overworld", 0, 64, 0, 12, ZoneMode.AVOID, 5.0)
        assertEquals(ZoneSource.USER, marked.source)
        assertEquals(
            listOf("base"),
            CruiseHighlights.zoneCandidates(emptyList(), listOf(zone("base"), marked), zonesOn = true).map { it.first.id },
        )
    }
    @Test fun `with the zones group off there are no zone candidates, found or own`() {
        assertEquals(
            emptyList<String>(),
            CruiseHighlights.zoneCandidates(listOf(found(HazardKind.LAVA)), listOf(zone("base")), zonesOn = false)
                .map { it.second },
        )
    }
}
