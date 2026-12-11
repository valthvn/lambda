/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.interaction.tools.DeepSwapSession
import com.lambda.interaction.tools.DeepSwapSessionRegistry
import com.lambda.interaction.tools.DeepSwapTiming
import com.lambda.interaction.tools.ToolCandidate
import com.lambda.interaction.tools.ToolSearch
import com.lambda.interaction.tools.shouldMaskStagedSlot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Headless seams for the PacketMine ghost-swap fix (ticket 29): a
 * main-inventory tool must stage immediately when the hotbar has no
 * harvest-capable baseline (obsidian with a pickaxe only in the main
 * inventory), staging sessions persist across consecutive blocks and
 * restore on the reference release-delay-plus-one idle timing, the
 * staging target is revalidated at click time, and HUD masking is a
 * true slot resolution (masked only while the staged item still sits
 * in the slot, never on the client-selected slot).
 */
class PacketMineGhostSwapTest {

    private fun candidate(
        slotIndex: Int,
        harvestCapable: Boolean = true,
        speed: Float = 1f
    ) = ToolCandidate(
        slotIndex = slotIndex,
        harvestCapable = harvestCapable,
        silkTouchSatisfied = true,
        speed = speed,
        inHotbar = slotIndex in 0..8
    )

    private fun session(hotbarSlot: Int, toolHomeSlot: Int) = DeepSwapSession(
        hotbarSlot = hotbarSlot,
        toolHomeSlot = toolHomeSlot,
        displacedWasEmpty = false,
        candidate = candidate(slotIndex = toolHomeSlot, speed = 9f)
    )

    // -- immediate staging without an effective hotbar baseline ----------------

    @Test
    fun `staging is immediate when there is no hotbar baseline`() {
        assertTrue(ToolSearch.baselineNeedsImmediateStage(null))
    }

    @Test
    fun `staging is immediate when the hotbar baseline cannot harvest`() {
        // Fists/junk in the hotbar against obsidian: the baseline delta is
        // near zero, so a progress-gated stage would take effectively
        // forever; the main-inventory pickaxe stages right away instead.
        val junk = candidate(slotIndex = 0, harvestCapable = false, speed = 0.01f)
        assertTrue(ToolSearch.baselineNeedsImmediateStage(junk))
        val fastJunk = candidate(slotIndex = 1, harvestCapable = false, speed = 30f)
        assertTrue(ToolSearch.baselineNeedsImmediateStage(fastJunk))
    }

    @Test
    fun `staging stays progress gated against a harvest capable baseline`() {
        val diamond = candidate(slotIndex = 0, harvestCapable = true, speed = 8f)
        assertFalse(ToolSearch.baselineNeedsImmediateStage(diamond))
    }

    // -- session persistence and reference idle restore timing -------------------

    @Test
    fun `idle restore follows the reference release delay plus one`() {
        assertEquals(4, DeepSwapTiming.idleRestoreTicks(releaseDelayTicks = 3))
        assertEquals(1, DeepSwapTiming.idleRestoreTicks(releaseDelayTicks = 0))
        assertFalse(DeepSwapTiming.idleRestoreDue(idleTicks = 3, releaseDelayTicks = 3))
        assertTrue(DeepSwapTiming.idleRestoreDue(idleTicks = 4, releaseDelayTicks = 3))
        assertFalse(DeepSwapTiming.idleRestoreDue(idleTicks = 0, releaseDelayTicks = 0))
        assertTrue(DeepSwapTiming.idleRestoreDue(idleTicks = 1, releaseDelayTicks = 0))
    }

    @Test
    fun `staging session persists across consecutive blocks`() {
        val registry = DeepSwapSessionRegistry()
        val staged = session(hotbarSlot = 8, toolHomeSlot = 30)
        assertTrue(registry.add(staged).added)

        // The next block finds the tool already in the hotbar: the live
        // session is reused, never staged a second time.
        assertEquals(staged, registry.sessionForHomeSlot(30))
        assertEquals(staged, registry.sessionForHotbarSlot(8))
        assertFalse(registry.add(session(hotbarSlot = 5, toolHomeSlot = 30)).added)
        assertEquals(1, registry.size)
    }

    // -- staging target revalidation at click time -------------------------------

    @Test
    fun `staging target must stay a valid non selected hotbar slot`() {
        assertTrue(DeepSwapTiming.isStagingTargetUsable(targetHotbarSlot = 5, selectedSlot = 0))
        assertFalse(DeepSwapTiming.isStagingTargetUsable(targetHotbarSlot = 0, selectedSlot = 0))
        assertFalse(DeepSwapTiming.isStagingTargetUsable(targetHotbarSlot = 9, selectedSlot = 0))
        assertFalse(DeepSwapTiming.isStagingTargetUsable(targetHotbarSlot = -1, selectedSlot = 0))
    }

    // -- HUD mask resolution ------------------------------------------------------

    @Test
    fun `staged slot is masked only while it still holds the staged item`() {
        val sessions = listOf(session(hotbarSlot = 8, toolHomeSlot = 30))
        assertTrue(
            shouldMaskStagedSlot(sessions, slot = 8, clientSelectedSlot = 0, hotbarShowsStagedItem = true)
        )
        // The item moved out of the staged slot by hand: stop masking it.
        assertFalse(
            shouldMaskStagedSlot(sessions, slot = 8, clientSelectedSlot = 0, hotbarShowsStagedItem = false)
        )
        // No session claims the slot.
        assertFalse(
            shouldMaskStagedSlot(sessions, slot = 3, clientSelectedSlot = 0, hotbarShowsStagedItem = true)
        )
        // Offhand and other non-hotbar slots are never masked.
        assertFalse(
            shouldMaskStagedSlot(sessions, slot = 40, clientSelectedSlot = 0, hotbarShowsStagedItem = true)
        )
    }

    @Test
    fun `client selected slot is never masked`() {
        val sessions = listOf(session(hotbarSlot = 8, toolHomeSlot = 30))
        assertFalse(
            shouldMaskStagedSlot(sessions, slot = 8, clientSelectedSlot = 8, hotbarShowsStagedItem = true)
        )
    }
}
