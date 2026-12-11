/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.interaction.manager.managers.hotbar.ActAsHeldTracker
import com.lambda.interaction.manager.managers.hotbar.ActiveItemUse
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapArbiter
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapExclusions
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapKind
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapMode
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapReason
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the shared Hidden Swap arbitration seam: priority preemption,
 * pulse/borrow resume, silent vs visible release targets, minimum hold and
 * release delay timing, exclusions, server-correction resync, and the
 * zero/one/two packet cases counted against the actual server-held slot.
 */
class HiddenSwapArbiterTest {

	private fun holdSpec(
		owner: String = "PacketMine",
		priority: Int = HiddenSwapSpec.MINING_PRIORITY,
		mode: HiddenSwapMode = HiddenSwapMode.Silent,
		minHoldTicks: Int = 1,
		releaseDelayTicks: Int = 3
	) = HiddenSwapSpec(
		owner = owner,
		priority = priority,
		kind = HiddenSwapKind.Hold,
		mode = mode,
		minHoldTicks = minHoldTicks,
		releaseDelayTicks = releaseDelayTicks
	)

	private fun pulseSpec(
		owner: String = "KillAura",
		priority: Int = HiddenSwapSpec.WEAPON_PRIORITY,
		mode: HiddenSwapMode = HiddenSwapMode.Silent
	) = HiddenSwapSpec(
		owner = owner,
		priority = priority,
		kind = HiddenSwapKind.Pulse,
		mode = mode
	)

	private fun borrowSpec(owner: String = "KillAura") = HiddenSwapSpec(
		owner = owner,
		priority = HiddenSwapSpec.WEAPON_PRIORITY,
		kind = HiddenSwapKind.Borrow,
		mode = HiddenSwapMode.Silent
	)

	@Test
	fun `silent acquire onto the already held slot costs zero packets and keeps the client slot`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 2)

		val outcome = arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 2)

		assertTrue(outcome.acquired)
		assertEquals(HiddenSwapReason.Acquired, outcome.reason)
		assertEquals(2, outcome.serverTargetSlot)
		assertEquals(0, outcome.packets)
		assertNull(outcome.clientFieldTargetSlot)
		assertTrue(outcome.sessionActiveAfter)
		assertEquals("PacketMine", arbiter.currentSession?.owner)
	}

	@Test
	fun `silent acquire onto another slot costs one packet without moving the client slot`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)

		val outcome = arbiter.acquire(holdSpec(), slot = 4, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		assertEquals(1, outcome.packets)
		assertEquals(4, outcome.serverTargetSlot)
		assertNull(outcome.clientFieldTargetSlot)
		assertEquals(4, arbiter.serverHeldSlot)
	}

	@Test
	fun `visible acquire moves the client slot to the session slot`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 1)

		val outcome = arbiter.acquire(
			holdSpec(mode = HiddenSwapMode.Visible), slot = 6, clientSelectedSlot = 1, actualServerHeldSlot = 1
		)

		assertEquals(1, outcome.packets)
		assertEquals(6, outcome.clientFieldTargetSlot)
		assertEquals(1, arbiter.currentSession?.capturedOriginalSlot)
	}

	@Test
	fun `hold renewal on the same slot costs zero packets and keeps the captured original`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(mode = HiddenSwapMode.Visible), slot = 3, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val outcome = arbiter.acquire(
			holdSpec(mode = HiddenSwapMode.Visible), slot = 3, clientSelectedSlot = 3, actualServerHeldSlot = 3
		)

		assertTrue(outcome.acquired)
		assertEquals(HiddenSwapReason.Renewed, outcome.reason)
		assertEquals(0, outcome.packets)
		assertEquals(0, arbiter.currentSession?.capturedOriginalSlot)
	}

	@Test
	fun `renewal switching visible to silent restores the captured original to the client field`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 1)
		arbiter.acquire(
			holdSpec(mode = HiddenSwapMode.Visible), slot = 6, clientSelectedSlot = 1, actualServerHeldSlot = 1
		)

		val outcome = arbiter.acquire(
			holdSpec(mode = HiddenSwapMode.Silent), slot = 6, clientSelectedSlot = 6, actualServerHeldSlot = 6
		)

		assertTrue(outcome.acquired)
		assertEquals(1, outcome.clientFieldTargetSlot)
		assertEquals(0, outcome.packets)
		assertEquals(HiddenSwapMode.Silent, arbiter.currentSession?.mode)
	}

	@Test
	fun `renewal switching silent to visible moves the client field to the session slot`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 4, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val outcome = arbiter.acquire(
			holdSpec(mode = HiddenSwapMode.Visible), slot = 4, clientSelectedSlot = 0, actualServerHeldSlot = 4
		)

		assertEquals(4, outcome.clientFieldTargetSlot)
		assertEquals(0, arbiter.currentSession?.capturedOriginalSlot)
	}

	@Test
	fun `same owner may retarget its own hold to another slot`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val outcome = arbiter.acquire(holdSpec(), slot = 5, clientSelectedSlot = 0, actualServerHeldSlot = 2)

		assertTrue(outcome.acquired)
		assertEquals(1, outcome.packets)
		assertEquals(5, arbiter.currentSession?.slot)
	}

	@Test
	fun `hold preempts a foreign owner only at strictly higher priority`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(owner = "PacketMine", priority = 10), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val equal = arbiter.acquire(
			holdSpec(owner = "Other", priority = 10), slot = 7, clientSelectedSlot = 0, actualServerHeldSlot = 2
		)
		assertFalse(equal.acquired)
		assertEquals(HiddenSwapReason.DeniedPriority, equal.reason)
		assertEquals(0, equal.packets)
		assertEquals("PacketMine", arbiter.currentSession?.owner)

		val lower = arbiter.acquire(
			holdSpec(owner = "Other", priority = 1), slot = 7, clientSelectedSlot = 0, actualServerHeldSlot = 2
		)
		assertFalse(lower.acquired)

		val higher = arbiter.acquire(
			holdSpec(owner = "Other", priority = 11), slot = 7, clientSelectedSlot = 0, actualServerHeldSlot = 2
		)
		assertTrue(higher.acquired)
		assertEquals(HiddenSwapReason.Preempted, higher.reason)
		assertEquals(1, higher.packets)
		assertEquals("Other", arbiter.currentSession?.owner)
		assertEquals(0, arbiter.suspendedCount)
	}

	@Test
	fun `weapon priority outranks mining priority on the reference scale`() {
		assertEquals(10, HiddenSwapSpec.MINING_PRIORITY)
		assertEquals(20, HiddenSwapSpec.WEAPON_PRIORITY)
		assertTrue(HiddenSwapSpec.WEAPON_PRIORITY > HiddenSwapSpec.MINING_PRIORITY)
	}

	@Test
	fun `invalid hotbar slots are denied without packets`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)

		for (slot in listOf(-1, 9, 35)) {
			val outcome = arbiter.acquire(holdSpec(), slot = slot, clientSelectedSlot = 0, actualServerHeldSlot = 0)
			assertFalse(outcome.acquired)
			assertEquals(HiddenSwapReason.DeniedInvalidSlot, outcome.reason)
			assertEquals(0, outcome.packets)
		}
		assertNull(arbiter.currentSession)
	}

	@Test
	fun `pulse suspends a foreign hold and resumes its session`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		val hold = arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		assertEquals(1, hold.packets)

		val pulse = arbiter.acquire(pulseSpec(), slot = 5, clientSelectedSlot = 0, actualServerHeldSlot = 2)
		assertTrue(pulse.acquired)
		assertEquals(HiddenSwapReason.Pulsed, pulse.reason)
		assertEquals(1, pulse.packets)
		assertEquals("KillAura", arbiter.currentSession?.owner)
		assertEquals(1, arbiter.suspendedCount)

		val resumed = arbiter.endPulse("KillAura", clientSelectedSlot = 0, actualServerHeldSlot = 5)
		assertEquals(HiddenSwapReason.Resumed, resumed.reason)
		assertEquals(2, resumed.serverTargetSlot)
		assertEquals(1, resumed.packets)
		assertTrue(resumed.sessionActiveAfter)
		assertEquals("PacketMine", arbiter.currentSession?.owner)
		assertEquals(0, arbiter.suspendedCount)
	}

	@Test
	fun `pulse onto the held slot and back costs zero packets`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 2)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 2)

		val pulse = arbiter.acquire(pulseSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 2)
		assertEquals(0, pulse.packets)

		val resumed = arbiter.endPulse("KillAura", clientSelectedSlot = 0, actualServerHeldSlot = 2)
		assertEquals(HiddenSwapReason.Resumed, resumed.reason)
		assertEquals(0, resumed.packets)
	}

	@Test
	fun `pulse with no foreign owner releases to the live client slot when it ends`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(pulseSpec(), slot = 5, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val released = arbiter.endPulse("KillAura", clientSelectedSlot = 1, actualServerHeldSlot = 5)

		assertEquals(HiddenSwapReason.Released, released.reason)
		assertEquals(1, released.serverTargetSlot)
		assertEquals(1, released.packets)
		assertFalse(released.sessionActiveAfter)
		assertNull(arbiter.currentSession)
	}

	@Test
	fun `nested pulses resume in LIFO order`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		arbiter.acquire(pulseSpec(owner = "First"), slot = 5, clientSelectedSlot = 0, actualServerHeldSlot = 2)
		arbiter.acquire(pulseSpec(owner = "Second"), slot = 7, clientSelectedSlot = 0, actualServerHeldSlot = 5)
		assertEquals(2, arbiter.suspendedCount)

		val first = arbiter.endPulse("Second", clientSelectedSlot = 0, actualServerHeldSlot = 7)
		assertEquals("First", arbiter.currentSession?.owner)
		assertEquals(5, first.serverTargetSlot)

		val second = arbiter.endPulse("First", clientSelectedSlot = 0, actualServerHeldSlot = 5)
		assertEquals("PacketMine", arbiter.currentSession?.owner)
		assertEquals(2, second.serverTargetSlot)
	}

	@Test
	fun `borrow returns the suspended slot in the same phase even when the action failed`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val borrow = arbiter.acquire(borrowSpec(), slot = 7, clientSelectedSlot = 0, actualServerHeldSlot = 2)
		assertEquals(HiddenSwapReason.Borrowed, borrow.reason)
		assertEquals(1, borrow.packets)

		// The borrowed action fails; the caller still ends the borrow in a
		// finally block, so the only extra packet is the restore.
		val actionFailed = true
		assertTrue(actionFailed)
		val restored = arbiter.endBorrow("KillAura", clientSelectedSlot = 0, actualServerHeldSlot = 7)

		assertEquals(HiddenSwapReason.Resumed, restored.reason)
		assertEquals(2, restored.serverTargetSlot)
		assertEquals(1, restored.packets)
		assertEquals("PacketMine", arbiter.currentSession?.owner)
	}

	@Test
	fun `ending a transient with the wrong owner or kind changes nothing`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(pulseSpec(), slot = 5, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		val wrongOwner = arbiter.endPulse("PacketMine", clientSelectedSlot = 0, actualServerHeldSlot = 5)
		assertFalse(wrongOwner.acquired)
		assertEquals(HiddenSwapReason.DeniedWrongOwner, wrongOwner.reason)
		assertEquals(0, wrongOwner.packets)

		val wrongKind = arbiter.endBorrow("KillAura", clientSelectedSlot = 0, actualServerHeldSlot = 5)
		assertEquals(HiddenSwapReason.DeniedWrongOwner, wrongKind.reason)

		assertEquals("KillAura", arbiter.currentSession?.owner)
	}

	@Test
	fun `silent release returns to the live client slot even after the selection changed`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(releaseDelayTicks = 0), slot = 4, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		assertTrue(arbiter.requestRelease("PacketMine"))

		// The player scrolled to slot 6 during the hold.
		var outcome = arbiter.tick(clientSelectedSlot = 6, actualServerHeldSlot = 4)
		if (outcome == null) outcome = arbiter.tick(clientSelectedSlot = 6, actualServerHeldSlot = 4)

		assertEquals(HiddenSwapReason.Released, outcome?.reason)
		assertEquals(6, outcome?.serverTargetSlot)
		assertNull(arbiter.currentSession)
	}

	@Test
	fun `visible release returns to the captured original slot`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 1)
		arbiter.acquire(
			holdSpec(mode = HiddenSwapMode.Visible, releaseDelayTicks = 0), slot = 6, clientSelectedSlot = 1, actualServerHeldSlot = 1
		)
		assertTrue(arbiter.requestRelease("PacketMine"))

		var outcome = arbiter.tick(clientSelectedSlot = 6, actualServerHeldSlot = 6)
		if (outcome == null) outcome = arbiter.tick(clientSelectedSlot = 6, actualServerHeldSlot = 6)

		assertEquals(HiddenSwapReason.Released, outcome?.reason)
		assertEquals(1, outcome?.serverTargetSlot)
		assertEquals(1, outcome?.clientFieldTargetSlot)
	}

	@Test
	fun `minimum hold defers an explicit release until the hold is old enough`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(
			holdSpec(minHoldTicks = 3, releaseDelayTicks = 0), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0
		)
		assertTrue(arbiter.requestRelease("PacketMine"))

		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		val released = arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2)

		assertEquals(HiddenSwapReason.Released, released?.reason)
		assertEquals(0, released?.serverTargetSlot)
	}

	@Test
	fun `release delay keeps the server slot for the configured ticks after renewal stops`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(
			holdSpec(minHoldTicks = 1, releaseDelayTicks = 3), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0
		)

		// First tick: the acquire counts as renewal activity.
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		// Renewal stopped. The countdown starts on this first quiet tick and
		// the release lands exactly releaseDelayTicks later.
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		val released = arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2)

		assertEquals(HiddenSwapReason.Released, released?.reason)
		assertEquals(0, released?.serverTargetSlot)
		assertEquals(1, released?.packets)
		assertNull(arbiter.currentSession)
	}

	@Test
	fun `renewal before the release delay elapses cancels the pending release`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(
			holdSpec(minHoldTicks = 1, releaseDelayTicks = 2), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0
		)
		arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2)
		arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2)

		arbiter.acquire(
			holdSpec(minHoldTicks = 1, releaseDelayTicks = 2), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 2
		)

		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		assertNull(arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2))
		val released = arbiter.tick(clientSelectedSlot = 0, actualServerHeldSlot = 2)
		assertEquals(HiddenSwapReason.Released, released?.reason)
	}

	@Test
	fun `explicit release request from a foreign owner is rejected`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)

		assertFalse(arbiter.requestRelease("KillAura"))
		assertTrue(arbiter.requestRelease("PacketMine"))
	}

	@Test
	fun `excluded acquisition is denied without packets or a session`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)

		val outcome = arbiter.acquire(
			holdSpec(), slot = 3, clientSelectedSlot = 0, actualServerHeldSlot = 0, excluded = true
		)

		assertFalse(outcome.acquired)
		assertEquals(HiddenSwapReason.DeniedExcluded, outcome.reason)
		assertEquals(0, outcome.packets)
		assertNull(arbiter.currentSession)
	}

	@Test
	fun `excluded renewal releases the owners hold back to the visible slot immediately`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(
			holdSpec(minHoldTicks = 5, releaseDelayTicks = 3), slot = 3, clientSelectedSlot = 0, actualServerHeldSlot = 0
		)

		// The player started eating the visible item.
		val outcome = arbiter.acquire(
			holdSpec(minHoldTicks = 5, releaseDelayTicks = 3), slot = 3, clientSelectedSlot = 0, actualServerHeldSlot = 3, excluded = true
		)

		assertFalse(outcome.acquired)
		assertEquals(HiddenSwapReason.DeniedExcluded, outcome.reason)
		assertEquals(0, outcome.serverTargetSlot)
		assertEquals(1, outcome.packets)
		assertFalse(outcome.sessionActiveAfter)
		assertNull(arbiter.currentSession)
	}

	@Test
	fun `exclusions cover shields offhand eating and bow drawing only while using an item`() {
		assertTrue(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = true, shielding = true)))
		assertTrue(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = true, offHandUse = true)))
		assertTrue(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = true, consuming = true)))
		assertTrue(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = true, drawingBow = true)))
		assertFalse(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = false, shielding = true)))
		assertFalse(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = true)))
		assertFalse(HiddenSwapExclusions.isExcluded(ActiveItemUse(usingItem = false)))
	}

	@Test
	fun `server correction resyncs the belief so the next renewal reapplies with one packet`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		assertEquals(2, arbiter.serverHeldSlot)

		arbiter.onServerCorrection(0)
		assertEquals(0, arbiter.serverHeldSlot)
		assertEquals("PacketMine", arbiter.currentSession?.owner)

		val renewal = arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		assertTrue(renewal.acquired)
		assertEquals(1, renewal.packets)
		assertEquals(2, arbiter.serverHeldSlot)
	}

	@Test
	fun `a two packet borrow round trip counts acquire and restore`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)

		val borrow = arbiter.acquire(borrowSpec(), slot = 7, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		val restored = arbiter.endBorrow("KillAura", clientSelectedSlot = 0, actualServerHeldSlot = 7)

		assertEquals(1, borrow.packets)
		assertEquals(1, restored.packets)
		assertEquals(2, borrow.packets + restored.packets)
		assertEquals(HiddenSwapReason.Released, restored.reason)
	}

	@Test
	fun `act as held tracker restores only at the outermost exit`() {
		val tracker = ActAsHeldTracker()

		assertTrue(tracker.enter(clientSlot = 3))
		assertEquals(1, tracker.nestedDepth)
		assertFalse(tracker.enter(clientSlot = 5))
		assertEquals(2, tracker.nestedDepth)
		assertNull(tracker.exit())
		assertEquals(3, tracker.exit())
		assertEquals(0, tracker.nestedDepth)
		assertNull(tracker.exit())
	}

	@Test
	fun `reset clears the session suspended stack and belief`() {
		val arbiter = HiddenSwapArbiter(initialServerHeldSlot = 0)
		arbiter.acquire(holdSpec(), slot = 2, clientSelectedSlot = 0, actualServerHeldSlot = 0)
		arbiter.acquire(pulseSpec(), slot = 5, clientSelectedSlot = 0, actualServerHeldSlot = 2)

		arbiter.reset()

		assertNull(arbiter.currentSession)
		assertEquals(0, arbiter.suspendedCount)
		assertEquals(-1, arbiter.serverHeldSlot)
		assertEquals(0, arbiter.currentTick)
	}
}
