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

import com.lambda.interaction.tools.ActionWindowClickBudget
import com.lambda.interaction.tools.DeepSwapSession
import com.lambda.interaction.tools.DeepSwapSessionRegistry
import com.lambda.interaction.tools.DeepSwapTiming
import com.lambda.interaction.tools.HotbarSlotState
import com.lambda.interaction.tools.InputSettleGate
import com.lambda.interaction.tools.SentInput
import com.lambda.interaction.tools.SettleVetoes
import com.lambda.interaction.tools.ToolCandidate
import com.lambda.interaction.tools.ToolSearch
import com.lambda.interaction.tools.maskedHotbarSlots
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the Deep Swap staging seam (ticket 04): a main-inventory
 * candidate is staged only when it beats the hotbar baseline, staging
 * clicks are gated by the one-tick input settle evaluated against the
 * last input sent to the server, sessions are bounded and restorable,
 * and the hotbar HUD mask covers staged slots except the selected one.
 */
class DeepSwapTest {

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

    private fun session(
        hotbarSlot: Int,
        toolHomeSlot: Int,
        displacedWasEmpty: Boolean = false,
        speed: Float = 5f
    ) = DeepSwapSession(
        hotbarSlot = hotbarSlot,
        toolHomeSlot = toolHomeSlot,
        displacedWasEmpty = displacedWasEmpty,
        candidate = candidate(slotIndex = toolHomeSlot, speed = speed)
    )

    // -- beatsHotbarBaseline -------------------------------------------------

    @Test
    fun `main candidate beats baseline only when strictly better`() {
        val baseline = candidate(slotIndex = 3, speed = 8f)
        assertTrue(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 20, speed = 12f), baseline))
        // Equal quality stays with the hotbar tool: no packet is spent.
        assertFalse(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 20, speed = 8f), baseline))
        assertFalse(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 20, speed = 4f), baseline))
    }

    @Test
    fun `main candidate beats a baseline that fails harvest or silk constraints`() {
        // Block requires harvest capability: fast wrong tool in hotbar loses.
        val wrongHotbar = candidate(slotIndex = 1, harvestCapable = false, speed = 30f)
        assertTrue(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 21, speed = 2f), wrongHotbar))

        // Block forbids silk touch: faster silk tool in hotbar loses to a
        // slower plain main-inventory tool.
        val silkHotbar = candidate(slotIndex = 2, silkTouchSatisfied = false, speed = 20f)
        assertTrue(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 22, speed = 3f), silkHotbar))

        // Block requires silk touch: plain hotbar tool loses to silk main tool.
        val plainHotbar = candidate(slotIndex = 4, silkTouchSatisfied = false, speed = 20f)
        val silkMain = candidate(slotIndex = 23, silkTouchSatisfied = true, speed = 3f)
        assertTrue(ToolSearch.beatsHotbarBaseline(silkMain, plainHotbar))
    }

    @Test
    fun `main candidate beats a missing baseline and hotbar candidates never deep swap`() {
        assertTrue(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 25, speed = 1f), null))
        assertFalse(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 5, speed = 99f), candidate(slotIndex = 3, speed = 1f)))
        assertFalse(ToolSearch.beatsHotbarBaseline(candidate(slotIndex = 5, speed = 99f), null))
    }

    // -- chooseStagingSlot precedence -----------------------------------------

    private fun hotbarSlots() = listOf(
        HotbarSlotState(slotIndex = 0, isEmpty = false, candidate = candidate(0, speed = 1f)),
        HotbarSlotState(slotIndex = 3, isEmpty = true),
        HotbarSlotState(slotIndex = 5, isEmpty = false, candidate = candidate(5, speed = 2f)),
        HotbarSlotState(slotIndex = 8, isEmpty = true)
    )

    @Test
    fun `designated staging slot wins over preferred and empty slots`() {
        val slots = hotbarSlots()
        assertEquals(5, ToolSearch.chooseStagingSlot(slots, selectedSlot = 0, designatedSlot = 5, preferredSlot = 0))
        assertEquals(5, ToolSearch.chooseStagingSlot(slots, selectedSlot = 0, designatedSlot = 5, preferredSlot = null))
    }

    @Test
    fun `caller preferred cheap tool slot wins over an empty far slot`() {
        val slots = hotbarSlots()
        // Slot 8 is empty and farthest from 0, but the caller's cheap-tool
        // scan picked slot 5, which takes precedence.
        assertEquals(5, ToolSearch.chooseStagingSlot(slots, selectedSlot = 0, designatedSlot = null, preferredSlot = 5))
    }

    @Test
    fun `staging slot falls back to empty farthest from selected`() {
        val slots = hotbarSlots()
        assertEquals(8, ToolSearch.chooseStagingSlot(slots, selectedSlot = 0))
        assertEquals(3, ToolSearch.chooseStagingSlot(slots, selectedSlot = 8))
    }

    @Test
    fun `designated or preferred selected slot is skipped`() {
        val slots = hotbarSlots()
        // Designated slot is the selected slot: fall through to preferred.
        assertEquals(5, ToolSearch.chooseStagingSlot(slots, selectedSlot = 0, designatedSlot = 0, preferredSlot = 5))
        // Preferred slot is selected too: fall through to the empty far slot.
        assertEquals(8, ToolSearch.chooseStagingSlot(slots, selectedSlot = 0, designatedSlot = null, preferredSlot = 0))
    }

    @Test
    fun `staging slot is null when no hotbar slot can be used`() {
        assertNull(ToolSearch.chooseStagingSlot(emptyList(), selectedSlot = 0, designatedSlot = 3, preferredSlot = 4))
    }

    // -- sessions: bounds, eviction, duplicates, restore target ----------------

    @Test
    fun `session registry is bounded at three and evicts the weakest`() {
        val registry = DeepSwapSessionRegistry()
        val strong = session(hotbarSlot = 1, toolHomeSlot = 10, speed = 20f)
        val mid = session(hotbarSlot = 2, toolHomeSlot = 11, speed = 10f)
        val weak = session(hotbarSlot = 3, toolHomeSlot = 12, speed = 2f)
        val extra = session(hotbarSlot = 4, toolHomeSlot = 13, speed = 15f)

        assertTrue(registry.add(strong).added)
        assertTrue(registry.add(mid).added)
        assertTrue(registry.add(weak).added)
        assertEquals(3, registry.size)
        assertEquals(weak, registry.weakestSession())

        val result = registry.add(extra)
        assertTrue(result.added)
        assertEquals(weak, result.evicted)
        assertEquals(3, registry.size)
        assertFalse(registry.isStaged(3))
        assertTrue(registry.isStaged(4))
    }

    @Test
    fun `session registry rejects duplicate hotbar and home slots`() {
        val registry = DeepSwapSessionRegistry()
        registry.add(session(hotbarSlot = 2, toolHomeSlot = 15))

        assertFalse(registry.add(session(hotbarSlot = 2, toolHomeSlot = 16)).added)
        assertFalse(registry.add(session(hotbarSlot = 3, toolHomeSlot = 15)).added)
        assertEquals(1, registry.size)
    }

    @Test
    fun `displaced stack restores to the tool home slot`() {
        val staged = session(hotbarSlot = 4, toolHomeSlot = 21, displacedWasEmpty = false)
        // The SWAP back puts the tool home and the displaced stack in its
        // original hotbar slot at the same time.
        assertEquals(21, staged.restoreHomeSlot(isMainSlotEmpty = { false }))
    }

    @Test
    fun `tool restores to the first empty main slot when its home stack was empty`() {
        val staged = session(hotbarSlot = 4, toolHomeSlot = 30, displacedWasEmpty = true)
        // Slots 9 and 12 are empty; the first one wins over the home slot 30.
        assertEquals(9, staged.restoreHomeSlot(isMainSlotEmpty = { it == 9 || it == 12 }))
        // No empty main slot at all: fall back to the home slot.
        assertEquals(30, staged.restoreHomeSlot(isMainSlotEmpty = { false }))
    }

    // -- HUD masking ------------------------------------------------------------

    @Test
    fun `hud mask covers staged slots except the client selected slot`() {
        val sessions = listOf(
            session(hotbarSlot = 2, toolHomeSlot = 10),
            session(hotbarSlot = 5, toolHomeSlot = 11),
            session(hotbarSlot = 7, toolHomeSlot = 12)
        )
        assertEquals(listOf(2, 7), maskedHotbarSlots(sessions, clientSelectedSlot = 5))
        assertEquals(listOf(2, 5, 7), maskedHotbarSlots(sessions, clientSelectedSlot = 0))
        assertEquals(emptyList(), maskedHotbarSlots(emptyList(), clientSelectedSlot = 0))
    }

    // -- input settle gate -------------------------------------------------------

    @Test
    fun `settle zeroes exactly one input tick and then allows a click on clean last sent input`() {
        val gate = InputSettleGate(cooldownTicks = 3)

        assertTrue(gate.requestSettle(SettleVetoes()))
        assertTrue(gate.consumeArmedForInputTick())
        // The zeroing is spent: a second input tick is not zeroed again.
        assertFalse(gate.consumeArmedForInputTick())

        assertTrue(gate.isClickAllowed(SentInput.ZERO, SettleVetoes()))
        // A dirty last-sent input (movement/sneak/sprint keys) blocks the click.
        assertFalse(gate.isClickAllowed(SentInput(forward = true), SettleVetoes()))
        assertFalse(gate.isClickAllowed(SentInput(sneak = true), SettleVetoes()))
        assertFalse(gate.isClickAllowed(SentInput(sprint = true), SettleVetoes()))
    }

    @Test
    fun `click is not allowed before a settle or after its tick expires`() {
        val gate = InputSettleGate(cooldownTicks = 3)
        assertFalse(gate.isClickAllowed(SentInput.ZERO, SettleVetoes()))

        gate.requestSettle(SettleVetoes())
        gate.consumeArmedForInputTick()
        // Settle tick passes without a click: the clean window expires.
        gate.onTickEnd()
        assertFalse(gate.isClickAllowed(SentInput.ZERO, SettleVetoes()))
    }

    @Test
    fun `jump owed and edge vetoes block arming the settle`() {
        val gate = InputSettleGate(cooldownTicks = 3)
        assertFalse(gate.requestSettle(SettleVetoes(jumpOwed = true)))
        assertFalse(gate.requestSettle(SettleVetoes(atEdge = true)))
        assertTrue(gate.requestSettle(SettleVetoes()))
    }

    @Test
    fun `vetoes appearing on the click tick also block the click`() {
        val gate = InputSettleGate(cooldownTicks = 3)
        gate.requestSettle(SettleVetoes())
        gate.consumeArmedForInputTick()

        assertFalse(gate.isClickAllowed(SentInput.ZERO, SettleVetoes(jumpOwed = true)))
        assertFalse(gate.isClickAllowed(SentInput.ZERO, SettleVetoes(atEdge = true)))
        assertTrue(gate.isClickAllowed(SentInput.ZERO, SettleVetoes()))
    }

    @Test
    fun `cancelling an armed settle prevents the zero tick and the click`() {
        val gate = InputSettleGate(cooldownTicks = 3)
        gate.requestSettle(SettleVetoes())
        // A veto arose on the settle tick itself (evaluated before zeroing).
        gate.cancelArmed()

        assertFalse(gate.settleArmed)
        assertFalse(gate.consumeArmedForInputTick())
        assertFalse(gate.isClickAllowed(SentInput.ZERO, SettleVetoes()))
        // No click happened, so no cooldown: a later settle can arm again.
        assertTrue(gate.requestSettle(SettleVetoes()))
    }

    @Test
    fun `cooldown blocks rearming until it elapses`() {
        val gate = InputSettleGate(cooldownTicks = 3)
        gate.requestSettle(SettleVetoes())
        gate.consumeArmedForInputTick()
        gate.onClickExecuted()

        assertFalse(gate.requestSettle(SettleVetoes()))
        gate.onTickEnd()
        assertFalse(gate.requestSettle(SettleVetoes()))
        gate.onTickEnd()
        gate.onTickEnd()
        assertTrue(gate.requestSettle(SettleVetoes()))
    }

    @Test
    fun `sent input is clean only when every field is released`() {
        assertTrue(SentInput.ZERO.isClean)
        assertTrue(SentInput().isClean)
        assertFalse(SentInput(backward = true).isClean)
        assertFalse(SentInput(left = true).isClean)
        assertFalse(SentInput(right = true).isClean)
        assertFalse(SentInput(jump = true).isClean)
    }

    // -- per-action-window click budget -------------------------------------------

    @Test
    fun `click budget allows one click per action window`() {
        val budget = ActionWindowClickBudget(maxClicksPerWindow = 1)

        assertTrue(budget.tryConsume())
        assertFalse(budget.tryConsume())
        assertEquals(1, budget.clicksUsedInWindow)

        budget.beginWindow()
        assertEquals(0, budget.clicksUsedInWindow)
        assertTrue(budget.tryConsume())
        assertFalse(budget.tryConsume())
    }

    // -- swap-at-progress timing -----------------------------------------------------

    @Test
    fun `effective swap progress defaults to the reference half point`() {
        assertEquals(0.5f, DeepSwapTiming.DEFAULT_SWAP_PROGRESS)
        assertEquals(0.5f, DeepSwapTiming.effectiveSwapProgress(base = 0.5f, randomness = 0f, random01 = 0.9f))
        assertEquals(0.5f, DeepSwapTiming.effectiveSwapProgress(base = 0.5f, randomness = 0f, random01 = 0.1f))
    }

    @Test
    fun `swap randomness shifts the point within its amplitude and clamps`() {
        assertEquals(0.6f, DeepSwapTiming.effectiveSwapProgress(base = 0.5f, randomness = 0.1f, random01 = 1f))
        assertEquals(0.4f, DeepSwapTiming.effectiveSwapProgress(base = 0.5f, randomness = 0.1f, random01 = 0f))
        assertEquals(1f, DeepSwapTiming.effectiveSwapProgress(base = 0.95f, randomness = 0.2f, random01 = 1f))
        assertEquals(0f, DeepSwapTiming.effectiveSwapProgress(base = 0.05f, randomness = 0.2f, random01 = 0f))
    }

    @Test
    fun `progress reaches the swap point at the configured fraction`() {
        assertFalse(DeepSwapTiming.hasReached(progress = 0.49f, effectivePoint = 0.5f))
        assertTrue(DeepSwapTiming.hasReached(progress = 0.5f, effectivePoint = 0.5f))
        assertTrue(DeepSwapTiming.hasReached(progress = 0.9f, effectivePoint = 0.5f))
        assertTrue(DeepSwapTiming.hasReached(progress = 0f, effectivePoint = 0f))
    }
}
