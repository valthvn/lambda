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

import com.lambda.module.modules.player.MouseTweaksButton
import com.lambda.module.modules.player.MouseTweaksClick
import com.lambda.module.modules.player.MouseTweaksClickQueue
import com.lambda.module.modules.player.MouseTweaksCursor
import com.lambda.module.modules.player.MouseTweaksDisableWheelTweak
import com.lambda.module.modules.player.MouseTweaksIgnore
import com.lambda.module.modules.player.MouseTweaksScreenPolicy
import com.lambda.module.modules.player.MouseTweaksScrollScaling
import com.lambda.module.modules.player.MouseTweaksWheelLogic
import com.lambda.module.modules.player.MouseTweaksWheelSearchOrder
import com.lambda.module.modules.player.MouseTweaksWheelSettings
import com.lambda.module.modules.player.MouseTweaksWheelSlot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@MouseTweaksIgnore
private class IgnoredScreenStub

@MouseTweaksDisableWheelTweak
private class WheelOptOutScreenStub

private class PlainScreenStub

class MouseTweaksWheelLogicTest {
	private fun slot(
		id: Int,
		count: Int = 0,
		maxCount: Int = 64,
		kind: Int = 1,
		craftingOutput: Boolean = false,
		ignored: Boolean = false,
		inPlayerInventory: Boolean = false,
		bundle: Boolean = false,
		acceptsSelected: Boolean = true,
		acceptsCursor: Boolean = true,
	) = MouseTweaksWheelSlot(
		slotId = id,
		stackCount = count,
		stackMaxCount = maxCount,
		kind = if (count == 0) -1 else kind,
		isCraftingOutput = craftingOutput,
		ignored = ignored,
		inPlayerInventory = inPlayerInventory,
		isBundle = bundle,
		acceptsSelectedStack = acceptsSelected,
		acceptsCursorStack = acceptsCursor,
	)

	private fun cursor(count: Int) =
		MouseTweaksCursor(isEmpty = count == 0, count = count, maxCount = 64, isBundle = false)

	private fun left(id: Int) = MouseTweaksClick(id, MouseTweaksButton.LEFT, quickMove = false, times = 1)
	private fun right(id: Int) = MouseTweaksClick(id, MouseTweaksButton.RIGHT, quickMove = false, times = 1)

	private fun MouseTweaksWheelLogic.scroll(
		slots: List<MouseTweaksWheelSlot>,
		hoveredId: Int,
		cursorCount: Int = 0,
		cursorKind: Int = 1,
		cursorCompatible: Boolean = false,
		delta: Double,
		settings: MouseTweaksWheelSettings = MouseTweaksWheelSettings(),
	) = onMouseScrolled(
		slots = slots,
		hoveredSlotId = hoveredId,
		cursor = cursor(cursorCount),
		cursorKind = if (cursorCount == 0) -1 else cursorKind,
		cursorCompatibleWithSelected = cursorCompatible,
		scrollDelta = delta,
		settings = settings,
	)

	// Container slot 0 (10x kind 1), player slots 10 and 11 (64x kind 1 each).
	private val pullSlots = listOf(
		slot(0, count = 10),
		slot(10, count = 64, inPlayerInventory = true),
		slot(11, count = 64, inPlayerInventory = true),
	)

	@Test
	fun pullUsesLastToFirstSearchOrderByDefault() {
		val logic = MouseTweaksWheelLogic()
		val result = logic.scroll(pullSlots, hoveredId = 0, delta = 1.0)

		assertTrue(result.handled)
		assertEquals(listOf(left(11), right(0), left(11)), result.clicks)
	}

	@Test
	fun pullUsesFirstToLastSearchOrderWhenConfigured() {
		val logic = MouseTweaksWheelLogic()
		val settings = MouseTweaksWheelSettings(searchOrder = MouseTweaksWheelSearchOrder.FIRST_TO_LAST)
		val result = logic.scroll(pullSlots, hoveredId = 0, delta = 1.0, settings = settings)

		assertEquals(listOf(left(10), right(0), left(10)), result.clicks)
	}

	@Test
	fun proportionalScalingMovesMultipleItemsForMultipleNotches() {
		val logic = MouseTweaksWheelLogic()
		val result = logic.scroll(pullSlots, hoveredId = 0, delta = 3.0)

		assertEquals(listOf(left(11), right(0), right(0), right(0), left(11)), result.clicks)
	}

	@Test
	fun alwaysOneScalingMovesOneItemRegardlessOfNotches() {
		val logic = MouseTweaksWheelLogic()
		val settings = MouseTweaksWheelSettings(scrollScaling = MouseTweaksScrollScaling.ALWAYS_ONE)
		val result = logic.scroll(pullSlots, hoveredId = 0, delta = 3.0, settings = settings)

		assertEquals(listOf(left(11), right(0), left(11)), result.clicks)
	}

	@Test
	fun fractionalProportionalDeltasAccumulateAcrossEventsAndResetOnSignFlip() {
		val logic = MouseTweaksWheelLogic()

		val first = logic.scroll(pullSlots, hoveredId = 0, delta = 0.5)
		assertTrue(first.handled)
		assertEquals(emptyList(), first.clicks)

		val second = logic.scroll(pullSlots, hoveredId = 0, delta = 0.5)
		assertEquals(listOf(left(11), right(0), left(11)), second.clicks)

		// A sign flip discards the accumulated fraction instead of cancelling items.
		assertEquals(emptyList(), logic.scroll(pullSlots, hoveredId = 0, delta = 0.5).clicks)
		assertEquals(emptyList(), logic.scroll(pullSlots, hoveredId = 0, delta = -0.5).clicks)
		val pushSlots = listOf(
			slot(0, count = 10),
			slot(10, count = 0, inPlayerInventory = true),
		)
		val pushed = logic.scroll(pushSlots, hoveredId = 0, delta = -0.5)
		assertEquals(listOf(left(0), right(10), left(0)), pushed.clicks)
	}

	@Test
	fun pushDistributesToCompatibleSlotsBeforeEmptySlots() {
		val logic = MouseTweaksWheelLogic()
		val slots = listOf(
			slot(0, count = 10),
			slot(10, count = 60, inPlayerInventory = true),
			slot(11, count = 0, inPlayerInventory = true),
			slot(12, count = 5, kind = 2, inPlayerInventory = true),
			slot(13, count = 64, inPlayerInventory = true),
		)

		// 5 pushed: 4 fill slot 10 to full, the last one goes into empty slot 11.
		val result = logic.scroll(slots, hoveredId = 0, delta = -5.0)
		assertTrue(result.handled)
		assertEquals(
			listOf(left(0), right(10), right(10), right(10), right(10), right(11), left(0)),
			result.clicks,
		)
	}

	@Test
	fun pushPicksNothingUpWhenThereIsNowhereToPutItems() {
		val logic = MouseTweaksWheelLogic()
		val slots = listOf(
			slot(0, count = 10),
			slot(10, count = 64, inPlayerInventory = true),
			slot(11, count = 5, kind = 2, inPlayerInventory = true),
		)

		val result = logic.scroll(slots, hoveredId = 0, delta = -1.0)
		assertTrue(result.handled)
		assertEquals(emptyList(), result.clicks)
	}

	@Test
	fun pullMovesWholeSourceStackWithLeftClickAndSpansMultipleSources() {
		val logic = MouseTweaksWheelLogic()
		val slots = listOf(
			slot(0, count = 60),
			slot(10, count = 2, inPlayerInventory = true),
			slot(11, count = 5, inPlayerInventory = true),
		)
		val settings = MouseTweaksWheelSettings(searchOrder = MouseTweaksWheelSearchOrder.FIRST_TO_LAST)

		// Room for 4: all 2 from slot 10, then 2 of slot 11's 5.
		val result = logic.scroll(slots, hoveredId = 0, delta = 10.0, settings = settings)
		assertEquals(
			listOf(left(10), left(0), left(10), left(11), right(0), right(0), left(11)),
			result.clicks,
		)
	}

	@Test
	fun pullIntoFullSlotAndScrollOverEmptySlotMoveNothingButAreHandled() {
		val logic = MouseTweaksWheelLogic()

		val full = logic.scroll(
			listOf(slot(0, count = 64), slot(10, count = 64, inPlayerInventory = true)),
			hoveredId = 0,
			delta = 1.0,
		)
		assertTrue(full.handled)
		assertEquals(emptyList(), full.clicks)

		val empty = logic.scroll(
			listOf(slot(0, count = 0), slot(10, count = 64, inPlayerInventory = true)),
			hoveredId = 0,
			delta = 1.0,
		)
		assertTrue(empty.handled)
		assertEquals(emptyList(), empty.clicks)
	}

	@Test
	fun bundleSlotsAreExcludedAndLeaveTheScrollToVanilla() {
		val logic = MouseTweaksWheelLogic()
		val bundleSelected = logic.scroll(
			listOf(slot(0, count = 1, bundle = true), slot(10, count = 64, inPlayerInventory = true)),
			hoveredId = 0,
			delta = -1.0,
		)
		assertFalse(bundleSelected.handled)
		assertEquals(emptyList(), bundleSelected.clicks)

		// A bundle stack is never a pull source, even when it sorts first.
		val bundleSource = logic.scroll(
			listOf(
				slot(0, count = 10),
				slot(10, count = 64, inPlayerInventory = true),
				slot(11, count = 20, inPlayerInventory = true, bundle = true),
			),
			hoveredId = 0,
			delta = 1.0,
		)
		assertEquals(listOf(left(10), right(0), left(10)), bundleSource.clicks)
	}

	@Test
	fun compatibleCursorStackBlocksWheelUntilItIsPutDown() {
		val logic = MouseTweaksWheelLogic()
		val result = logic.scroll(
			pullSlots,
			hoveredId = 0,
			cursorCount = 5,
			cursorCompatible = true,
			delta = 1.0,
		)
		assertTrue(result.handled)
		assertEquals(emptyList(), result.clicks)
	}

	@Test
	fun pushWithIncompatibleCursorSwapsItOutAndBack() {
		val logic = MouseTweaksWheelLogic()
		val slots = listOf(
			slot(0, count = 10),
			slot(10, count = 0, inPlayerInventory = true),
		)
		val result = logic.scroll(
			slots,
			hoveredId = 0,
			cursorCount = 3,
			cursorKind = 2,
			cursorCompatible = false,
			delta = -1.0,
		)
		assertEquals(listOf(left(0), right(10), left(0)), result.clicks)
	}

	@Test
	fun craftingOutputWithCompatibleCursorRetrievesOnLeftClick() {
		val logic = MouseTweaksWheelLogic()
		val result = logic.scroll(
			listOf(slot(0, count = 4, craftingOutput = true)),
			hoveredId = 0,
			cursorCount = 60,
			cursorCompatible = true,
			delta = 1.0,
		)
		assertEquals(listOf(left(0)), result.clicks)
	}

	@Test
	fun craftingOutputPushDistributesWholeBatchWhenItFits() {
		val logic = MouseTweaksWheelLogic()
		val slots = listOf(
			slot(0, count = 4, craftingOutput = true),
			slot(10, count = 62, inPlayerInventory = true),
			slot(11, count = 0, inPlayerInventory = true),
		)

		// Batch of 4: 2 right clicks fill slot 10, the rest left-clicked into empty slot 11.
		// An empty cursor is compatible with the crafting output stack.
		val pushed = logic.scroll(slots, hoveredId = 0, cursorCompatible = true, delta = -1.0)
		assertEquals(listOf(left(0), right(10), right(10), left(11)), pushed.clicks)

		// Pulling into an empty cursor over a crafting output does nothing.
		val pulled = logic.scroll(slots, hoveredId = 0, cursorCompatible = true, delta = 1.0)
		assertTrue(pulled.handled)
		assertEquals(emptyList(), pulled.clicks)
	}

	@Test
	fun pullFromCraftingOutputTakesOneBatch() {
		val logic = MouseTweaksWheelLogic()
		val slots = listOf(
			slot(0, count = 10),
			slot(10, count = 4, craftingOutput = true, inPlayerInventory = true),
		)
		val result = logic.scroll(slots, hoveredId = 0, delta = 1.0)

		assertEquals(listOf(left(0), left(10), left(0)), result.clicks)
	}

	@Test
	fun noSlotIgnoredSlotAndDisabledWheelAreNotHandled() {
		val logic = MouseTweaksWheelLogic()

		assertFalse(logic.scroll(pullSlots, hoveredId = 99, delta = 1.0).handled)
		assertFalse(
			logic.scroll(
				listOf(slot(0, count = 10, ignored = true)),
				hoveredId = 0,
				delta = 1.0,
			).handled,
		)
		assertFalse(
			logic.scroll(
				pullSlots,
				hoveredId = 0,
				delta = 1.0,
				settings = MouseTweaksWheelSettings(wheelEnabled = false),
			).handled,
		)
	}

	@Test
	fun resetDiscardsAccumulatedFraction() {
		val logic = MouseTweaksWheelLogic()
		assertEquals(emptyList(), logic.scroll(pullSlots, hoveredId = 0, delta = 0.5).clicks)
		logic.reset()
		assertEquals(emptyList(), logic.scroll(pullSlots, hoveredId = 0, delta = 0.5).clicks)
		assertEquals(
			listOf(left(11), right(0), left(11)),
			logic.scroll(pullSlots, hoveredId = 0, delta = 0.5).clicks,
		)
	}
}

class MouseTweaksClickQueueTest {
	private fun click(id: Int, button: MouseTweaksButton = MouseTweaksButton.LEFT, times: Int = 1) =
		MouseTweaksClick(id, button, quickMove = false, times = times)

	@Test
	fun drainNeverExceedsThePerTickAllowanceAndDropsNothing() {
		val queue = MouseTweaksClickQueue()
		queue.enqueue((0 until 12).map { click(it) })

		val drained = mutableListOf<MouseTweaksClick>()
		var ticks = 0
		while (queue.pendingClickCount > 0 && ticks++ < 10) {
			queue.advanceTick(5)
			val thisTick = queue.drain()
			assertTrue(thisTick.size <= 5, "one tick must stay within the Packet Budget allowance")
			drained.addAll(thisTick)
		}

		assertEquals((0 until 12).map { click(it) }, drained)
		assertEquals(0, queue.pendingClickCount)
	}

	@Test
	fun batchesAreNotSplitAcrossTicksWhenTheyFitTheNextTick() {
		val queue = MouseTweaksClickQueue()
		queue.enqueue(listOf(click(1), click(2), click(3)))
		queue.enqueue(listOf(click(4), click(5), click(6)))

		queue.advanceTick(5)
		// The second batch does not fit the remaining allowance, so it waits whole.
		assertEquals(listOf(click(1), click(2), click(3)), queue.drain())

		queue.advanceTick(5)
		assertEquals(listOf(click(4), click(5), click(6)), queue.drain())
	}

	@Test
	fun oversizedHeadBatchIsSplitAtTheAllowanceBoundary() {
		val queue = MouseTweaksClickQueue()
		queue.enqueue(listOf(click(1), click(2), click(3), click(4), click(5), click(6)))

		queue.advanceTick(4)
		assertEquals(listOf(click(1), click(2), click(3), click(4)), queue.drain())

		queue.advanceTick(4)
		assertEquals(listOf(click(5), click(6)), queue.drain())
	}

	@Test
	fun multiClickEntriesExpandInOrderAndClearDropsTheBacklog() {
		val queue = MouseTweaksClickQueue()
		queue.enqueue(listOf(click(7, times = 2), click(8, MouseTweaksButton.RIGHT)))

		queue.advanceTick(10)
		assertEquals(
			listOf(click(7), click(7), click(8, MouseTweaksButton.RIGHT)),
			queue.drain(),
		)

		queue.enqueue(listOf(click(9)))
		queue.clear()
		assertEquals(0, queue.pendingClickCount)
		queue.advanceTick(10)
		assertEquals(emptyList(), queue.drain())
	}

	@Test
	fun noAllowanceMeansNoClicksLeave() {
		val queue = MouseTweaksClickQueue()
		queue.enqueue(listOf(click(1)))

		assertEquals(emptyList(), queue.drain())
		assertEquals(1, queue.pendingClickCount)
	}
}

class MouseTweaksScreenPolicyTest {
	private fun annotationNames(cls: Class<*>): List<String> =
		cls.annotations.mapNotNull { it.annotationClass.qualifiedName }

	@Test
	fun lambdaAnnotationsOptOutAtRuntime() {
		val ignored = annotationNames(IgnoredScreenStub::class.java)
		assertTrue(MouseTweaksScreenPolicy.isMouseTweaksDisabled(ignored))
		assertTrue(MouseTweaksScreenPolicy.isWheelTweakDisabled(ignored))

		val noWheel = annotationNames(WheelOptOutScreenStub::class.java)
		assertFalse(MouseTweaksScreenPolicy.isMouseTweaksDisabled(noWheel))
		assertTrue(MouseTweaksScreenPolicy.isWheelTweakDisabled(noWheel))

		val plain = annotationNames(PlainScreenStub::class.java)
		assertFalse(MouseTweaksScreenPolicy.isMouseTweaksDisabled(plain))
		assertFalse(MouseTweaksScreenPolicy.isWheelTweakDisabled(plain))
	}

	@Test
	fun referenceAnnotationNamesOptOutTheSameWay() {
		assertTrue(
			MouseTweaksScreenPolicy.isMouseTweaksDisabled(
				listOf("yalter.mousetweaks.api.MouseTweaksIgnore"),
			),
		)
		assertTrue(
			MouseTweaksScreenPolicy.isWheelTweakDisabled(
				listOf("yalter.mousetweaks.api.MouseTweaksDisableWheelTweak"),
			),
		)
		assertTrue(
			MouseTweaksScreenPolicy.isWheelTweakDisabled(
				listOf("yalter.mousetweaks.api.MouseTweaksIgnore"),
			),
		)
	}
}
