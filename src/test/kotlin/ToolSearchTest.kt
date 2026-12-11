/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.interaction.tools.HotbarSlotState
import com.lambda.interaction.tools.SilkTouchConstraint
import com.lambda.interaction.tools.ToolCandidate
import com.lambda.interaction.tools.ToolSearch
import com.lambda.interaction.tools.ToolTransferGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the shared Tool Search ranking seam: harvest capability and
 * silk-touch constraints first, then mining speed, with a hotbar candidate
 * preferred at equal quality so no packet is spent on a transfer.
 */
class ToolSearchTest {

    private fun candidate(
        slotIndex: Int,
        harvestCapable: Boolean = true,
        silkTouchSatisfied: Boolean = true,
        speed: Float = 1f,
        serverHeld: Boolean = false
    ) = ToolCandidate(
        slotIndex = slotIndex,
        harvestCapable = harvestCapable,
        silkTouchSatisfied = silkTouchSatisfied,
        speed = speed,
        inHotbar = slotIndex in 0..8,
        serverHeld = serverHeld
    )

    @Test
    fun `empty candidate list has no best tool`() {
        assertNull(ToolSearch.findBest(emptyList()))
        assertEquals(emptyList(), ToolSearch.ranked(emptyList()))
    }

    @Test
    fun `harvest capability beats raw speed`() {
        val fastWrongTool = candidate(slotIndex = 20, harvestCapable = false, speed = 30f)
        val slowRightTool = candidate(slotIndex = 3, harvestCapable = true, speed = 2f)

        assertEquals(slowRightTool, ToolSearch.findBest(listOf(fastWrongTool, slowRightTool)))
    }

    @Test
    fun `silk touch constraint beats speed and hotbar preference`() {
        // Forbidding silk touch: the non-silk main-inventory tool wins over a
        // faster silk-touch tool already in the hotbar.
        val silkHotbar = candidate(slotIndex = 1, silkTouchSatisfied = false, speed = 20f)
        val plainMain = candidate(slotIndex = 25, silkTouchSatisfied = true, speed = 3f)

        val best = ToolSearch.findBest(listOf(silkHotbar, plainMain))

        assertEquals(plainMain, best)
        assertTrue(ToolSearch.needsTransfer(best))
    }

    @Test
    fun `silk touch constraint values satisfy their matching stacks`() {
        assertTrue(SilkTouchConstraint.Require.satisfiedBy(hasSilkTouch = true))
        assertFalse(SilkTouchConstraint.Require.satisfiedBy(hasSilkTouch = false))
        assertTrue(SilkTouchConstraint.Forbid.satisfiedBy(hasSilkTouch = false))
        assertFalse(SilkTouchConstraint.Forbid.satisfiedBy(hasSilkTouch = true))
        assertTrue(SilkTouchConstraint.Any.satisfiedBy(hasSilkTouch = true))
        assertTrue(SilkTouchConstraint.Any.satisfiedBy(hasSilkTouch = false))
    }

    @Test
    fun `silk touch constraint is derived from the force and avoid settings`() {
        assertEquals(SilkTouchConstraint.Require, SilkTouchConstraint.fromSettings(force = true, avoid = false))
        assertEquals(SilkTouchConstraint.Forbid, SilkTouchConstraint.fromSettings(force = false, avoid = true))
        assertEquals(SilkTouchConstraint.Any, SilkTouchConstraint.fromSettings(force = false, avoid = false))
        // Force wins when both are set; the eligibility filters reject every
        // stack in that configuration, so the ranking never sees it in play.
        assertEquals(SilkTouchConstraint.Require, SilkTouchConstraint.fromSettings(force = true, avoid = true))
    }

    @Test
    fun `higher speed wins over a hotbar tool when quality is otherwise equal`() {
        val efficientMain = candidate(slotIndex = 30, speed = 12f)
        val plainHotbar = candidate(slotIndex = 4, speed = 8f)

        val best = ToolSearch.findBest(listOf(plainHotbar, efficientMain))

        assertEquals(efficientMain, best)
        assertTrue(ToolSearch.needsTransfer(best))
    }

    @Test
    fun `hotbar candidate is preferred at equal quality to save packets`() {
        val mainTool = candidate(slotIndex = 12, speed = 8f)
        val hotbarTool = candidate(slotIndex = 6, speed = 8f)

        val best = ToolSearch.findBest(listOf(mainTool, hotbarTool))

        assertEquals(hotbarTool, best)
        assertFalse(ToolSearch.needsTransfer(best))
    }

    @Test
    fun `server held candidate wins the remaining hotbar tie`() {
        val otherHotbar = candidate(slotIndex = 2, speed = 8f)
        val heldHotbar = candidate(slotIndex = 7, speed = 8f, serverHeld = true)

        assertEquals(heldHotbar, ToolSearch.findBest(listOf(otherHotbar, heldHotbar)))
    }

    @Test
    fun `ranking is deterministic across equal candidates by slot index`() {
        val later = candidate(slotIndex = 9, speed = 5f)
        val earlier = candidate(slotIndex = 5, speed = 5f)
        val middle = candidate(slotIndex = 7, speed = 5f)

        assertEquals(listOf(earlier, middle, later), ToolSearch.ranked(listOf(later, earlier, middle)))
    }

    @Test
    fun `transfer target prefers the empty slot farthest from the selected slot`() {
        val slots = listOf(
            HotbarSlotState(slotIndex = 0, isEmpty = false, candidate = candidate(0)),
            HotbarSlotState(slotIndex = 1, isEmpty = true),
            HotbarSlotState(slotIndex = 2, isEmpty = false, candidate = candidate(2)),
            HotbarSlotState(slotIndex = 8, isEmpty = true)
        )

        assertEquals(8, ToolSearch.chooseTransferTarget(slots, selectedSlot = 0))
        assertEquals(1, ToolSearch.chooseTransferTarget(slots, selectedSlot = 8))
    }

    @Test
    fun `transfer target does not stage into the selected slot when it is the only empty slot`() {
        // Staging into the selected slot would put the tool visibly in hand;
        // the non-tool stack in slot 3 is displaced instead.
        val slots = listOf(
            HotbarSlotState(slotIndex = 0, isEmpty = true),
            HotbarSlotState(slotIndex = 3, isEmpty = false, candidate = null),
            HotbarSlotState(slotIndex = 5, isEmpty = false, candidate = candidate(5, speed = 9f))
        )

        assertEquals(3, ToolSearch.chooseTransferTarget(slots, selectedSlot = 0))
    }

    @Test
    fun `transfer target prefers displacing a non tool stack over any tool`() {
        val slots = listOf(
            HotbarSlotState(slotIndex = 0, isEmpty = false, candidate = candidate(0, speed = 1f)),
            HotbarSlotState(slotIndex = 3, isEmpty = false, candidate = null),
            HotbarSlotState(slotIndex = 5, isEmpty = false, candidate = candidate(5, speed = 9f))
        )

        assertEquals(3, ToolSearch.chooseTransferTarget(slots, selectedSlot = 5))
    }

    @Test
    fun `transfer target displaces the weakest tool when the hotbar is full`() {
        val slots = listOf(
            HotbarSlotState(slotIndex = 0, isEmpty = false, candidate = candidate(0, speed = 2f)),
            HotbarSlotState(slotIndex = 4, isEmpty = false, candidate = candidate(4, speed = 20f)),
            HotbarSlotState(slotIndex = 7, isEmpty = false, candidate = candidate(7, speed = 8f))
        )

        assertEquals(0, ToolSearch.chooseTransferTarget(slots, selectedSlot = 4))
    }

    @Test
    fun `transfer target avoids the selected slot while an alternative exists`() {
        // The weakest tool sits in the selected slot; the next weakest is used.
        val slots = listOf(
            HotbarSlotState(slotIndex = 2, isEmpty = false, candidate = candidate(2, speed = 1f)),
            HotbarSlotState(slotIndex = 6, isEmpty = false, candidate = candidate(6, speed = 5f))
        )

        assertEquals(6, ToolSearch.chooseTransferTarget(slots, selectedSlot = 2))
    }

    @Test
    fun `transfer target falls back to the selected slot when it is the only slot`() {
        val slots = listOf(
            HotbarSlotState(slotIndex = 2, isEmpty = false, candidate = candidate(2, speed = 1f))
        )

        assertEquals(2, ToolSearch.chooseTransferTarget(slots, selectedSlot = 2))
    }

    @Test
    fun `transfer target is null when there are no hotbar slots`() {
        assertNull(ToolSearch.chooseTransferTarget(emptyList(), selectedSlot = 0))
    }

    @Test
    fun `transfer guard blocks repeating the same transfer inside the cooldown`() {
        val guard = ToolTransferGuard(cooldownMs = 1_000)

        assertTrue(guard.tryRecord(fromSlot = 20, toSlot = 3, nowMs = 100))
        assertFalse(guard.tryRecord(fromSlot = 20, toSlot = 3, nowMs = 500))
        assertTrue(guard.isPending(fromSlot = 20, toSlot = 3, nowMs = 500))
    }

    @Test
    fun `transfer guard allows a different transfer and the same transfer after the cooldown`() {
        val guard = ToolTransferGuard(cooldownMs = 1_000)
        guard.tryRecord(fromSlot = 20, toSlot = 3, nowMs = 100)

        assertTrue(guard.tryRecord(fromSlot = 21, toSlot = 3, nowMs = 200))
        assertFalse(guard.isPending(fromSlot = 20, toSlot = 3, nowMs = 200))
        assertTrue(guard.tryRecord(fromSlot = 21, toSlot = 3, nowMs = 1_200))
    }

    @Test
    fun `cleared transfer guard allows the transfer again`() {
        val guard = ToolTransferGuard(cooldownMs = 1_000)
        guard.tryRecord(fromSlot = 20, toSlot = 3, nowMs = 100)

        guard.clear()

        assertTrue(guard.tryRecord(fromSlot = 20, toSlot = 3, nowMs = 200))
    }
}
