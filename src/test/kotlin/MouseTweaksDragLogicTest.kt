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
import com.lambda.module.modules.player.MouseTweaksCursor
import com.lambda.module.modules.player.MouseTweaksDragLogic
import com.lambda.module.modules.player.MouseTweaksSettings
import com.lambda.module.modules.player.MouseTweaksSlot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MouseTweaksDragLogicTest {
	private val allOn = MouseTweaksSettings(rmbEnabled = true, lmbWithItemEnabled = true, lmbWithoutItemEnabled = true)

	private fun slot(
		id: Int,
		count: Int = 0,
		maxCount: Int = 64,
		compatible: Boolean = true,
		craftingOutput: Boolean = false,
		ignored: Boolean = false,
	) = MouseTweaksSlot(
		slotId = id,
		stackEmpty = count == 0,
		stackCount = count,
		stackMaxCount = maxCount,
		isCraftingOutput = craftingOutput,
		stacksCompatibleWithCursor = compatible,
		ignored = ignored,
	)

	private fun cursor(count: Int, maxCount: Int = 64, isBundle: Boolean = false) = MouseTweaksCursor(
		isEmpty = count == 0,
		count = count,
		maxCount = maxCount,
		isBundle = isBundle,
	)

	private fun MouseTweaksDragLogic.drag(
		button: MouseTweaksButton,
		entered: MouseTweaksSlot?,
		cursor: MouseTweaksCursor,
		shiftDown: Boolean = false,
		settings: MouseTweaksSettings = allOn,
	) = onMouseDragged(button, entered, cursor, shiftDown, settings)

	@Test
	fun rmbDragClicksOriginalSlotOnceOnLeaveAndEachEnteredSlotOnce() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.RIGHT, slot(0), cursor(10))

		val leaveOriginal = logic.drag(MouseTweaksButton.RIGHT, slot(1), cursor(10))
		assertTrue(leaveOriginal.suppressVanillaDrag)
		assertEquals(
			listOf(
				MouseTweaksClick(0, MouseTweaksButton.RIGHT, quickMove = false, times = 1),
				MouseTweaksClick(1, MouseTweaksButton.RIGHT, quickMove = false, times = 1),
			),
			leaveOriginal.clicks,
		)

		// Staying in the same slot does nothing; entering the next one clicks only it,
		// and the vanilla drag is suppressed only for the first exit.
		assertEquals(emptyList(), logic.drag(MouseTweaksButton.RIGHT, slot(1), cursor(8)).clicks)
		val next = logic.drag(MouseTweaksButton.RIGHT, slot(2), cursor(8))
		assertFalse(next.suppressVanillaDrag)
		assertEquals(listOf(MouseTweaksClick(2, MouseTweaksButton.RIGHT, quickMove = false, times = 1)), next.clicks)
	}

	@Test
	fun rmbDragSkipsCraftingOutputsFullAndIncompatibleSlots() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.RIGHT, slot(0), cursor(10))

		// The original slot is still clicked on leave; a crafting output is never clicked.
		val ontoOutput = logic.drag(MouseTweaksButton.RIGHT, slot(1, count = 4, craftingOutput = true), cursor(10))
		assertEquals(listOf(MouseTweaksClick(0, MouseTweaksButton.RIGHT, quickMove = false, times = 1)), ontoOutput.clicks)

		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.RIGHT, slot(2, count = 64, maxCount = 64), cursor(9)).clicks,
			"a full slot cannot take another item",
		)
		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.RIGHT, slot(3, count = 5, compatible = false), cursor(9)).clicks,
			"an incompatible stack is skipped",
		)
	}

	@Test
	fun rmbDragWithBundleSkipsCompatibilityAndFullChecksButNotCraftingOutputs() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.RIGHT, slot(0, count = 1, compatible = false), cursor(3, isBundle = true))

		val result = logic.drag(
			MouseTweaksButton.RIGHT,
			slot(1, count = 64, maxCount = 64, compatible = false),
			cursor(3, isBundle = true),
		)
		assertEquals(
			listOf(
				MouseTweaksClick(0, MouseTweaksButton.RIGHT, quickMove = false, times = 1),
				MouseTweaksClick(1, MouseTweaksButton.RIGHT, quickMove = false, times = 1),
			),
			result.clicks,
		)

		assertEquals(
			emptyList(),
			logic.drag(
				MouseTweaksButton.RIGHT,
				slot(2, count = 1, craftingOutput = true),
				cursor(2, isBundle = true),
			).clicks,
		)
	}

	@Test
	fun rmbDragIsNotArmedWithoutACursorStackOrWithTheSettingOff() {
		val emptyCursor = MouseTweaksDragLogic()
		emptyCursor.onMouseClicked(MouseTweaksButton.RIGHT, slot(0), cursor(0))
		val emptyResult = emptyCursor.drag(MouseTweaksButton.RIGHT, slot(1), cursor(0))
		assertFalse(emptyResult.suppressVanillaDrag)
		assertEquals(emptyList(), emptyResult.clicks)

		val disabled = MouseTweaksDragLogic()
		disabled.onMouseClicked(
			MouseTweaksButton.RIGHT,
			slot(0),
			cursor(10),
			settings = allOn.copy(rmbEnabled = false),
		)
		val disabledResult = disabled.drag(MouseTweaksButton.RIGHT, slot(1), cursor(10))
		assertFalse(disabledResult.suppressVanillaDrag)
		assertEquals(emptyList(), disabledResult.clicks)
	}

	@Test
	fun lmbDragWithItemMergesWithTwoClicksUnlessCraftingOutput() {
		val logic = MouseTweaksDragLogic()
		// Pressed with an empty cursor; vanilla picks the stack up on press.
		logic.onMouseClicked(MouseTweaksButton.LEFT, slot(0, count = 64), cursor(0))

		val merge = logic.drag(MouseTweaksButton.LEFT, slot(1, count = 10), cursor(10))
		assertFalse(merge.suppressVanillaDrag)
		assertEquals(
			listOf(MouseTweaksClick(1, MouseTweaksButton.LEFT, quickMove = false, times = 2)),
			merge.clicks,
		)

		// A crafting output merges onto the cursor with the first click, so no second click.
		val output = logic.drag(MouseTweaksButton.LEFT, slot(2, count = 4, craftingOutput = true), cursor(6))
		assertEquals(
			listOf(MouseTweaksClick(2, MouseTweaksButton.LEFT, quickMove = false, times = 1)),
			output.clicks,
		)
	}

	@Test
	fun lmbDragWithItemSkipsOverflowIncompatibleAndEmptySlots() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.LEFT, slot(0, count = 64), cursor(0))

		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.LEFT, slot(1, count = 60), cursor(10)).clicks,
			"10 + 60 does not fit into a stack of 64",
		)
		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.LEFT, slot(2, count = 5, compatible = false), cursor(10)).clicks,
		)
		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.LEFT, slot(3, count = 0), cursor(10)).clicks,
			"empty slots are left alone by the merge tweak",
		)
	}

	@Test
	fun lmbDragWithItemShiftVariantQuickMovesCompatibleSlotsOnly() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.LEFT, slot(0, count = 64), cursor(0))

		val quickMove = logic.drag(MouseTweaksButton.LEFT, slot(1, count = 10), cursor(10), shiftDown = true)
		assertEquals(
			listOf(MouseTweaksClick(1, MouseTweaksButton.LEFT, quickMove = true, times = 1)),
			quickMove.clicks,
		)
		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.LEFT, slot(2, count = 10, compatible = false), cursor(10), shiftDown = true).clicks,
		)
	}

	@Test
	fun shiftLmbDragWithoutItemQuickMovesEachEnteredNonEmptySlot() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.LEFT, slot(0), cursor(0))

		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.LEFT, slot(1, count = 12), cursor(0)).clicks,
			"without shift an empty-cursor drag does nothing",
		)
		val quickMove = logic.drag(MouseTweaksButton.LEFT, slot(2, count = 12), cursor(0), shiftDown = true)
		assertEquals(
			listOf(MouseTweaksClick(2, MouseTweaksButton.LEFT, quickMove = true, times = 1)),
			quickMove.clicks,
		)
		assertEquals(
			emptyList(),
			logic.drag(MouseTweaksButton.LEFT, slot(3, count = 0), cursor(0), shiftDown = true).clicks,
		)
	}

	@Test
	fun lmbDragPressedWithAnItemOnTheCursorIsLeftToVanilla() {
		val logic = MouseTweaksDragLogic()
		logic.onMouseClicked(MouseTweaksButton.LEFT, slot(0, count = 5), cursor(10))

		val result = logic.drag(MouseTweaksButton.LEFT, slot(1, count = 10), cursor(10))
		assertFalse(result.suppressVanillaDrag)
		assertEquals(emptyList(), result.clicks)

		// A second press with an item re-arms from scratch even if the first
		// release was never seen (e.g. the screen consumed it itself).
		val repress = MouseTweaksDragLogic()
		repress.onMouseClicked(MouseTweaksButton.LEFT, slot(0, count = 64), cursor(0))
		repress.onMouseClicked(MouseTweaksButton.LEFT, slot(3, count = 5), cursor(10))
		assertEquals(
			emptyList(),
			repress.drag(MouseTweaksButton.LEFT, slot(1, count = 10), cursor(10)).clicks,
		)
	}

	@Test
	fun eachLmbSettingDisablesOnlyItsOwnGesture() {
		val noWithItem = MouseTweaksDragLogic()
		noWithItem.onMouseClicked(MouseTweaksButton.LEFT, slot(0, count = 64), cursor(0))
		assertEquals(
			emptyList(),
			noWithItem.drag(
				MouseTweaksButton.LEFT,
				slot(1, count = 10),
				cursor(10),
				settings = allOn.copy(lmbWithItemEnabled = false),
			).clicks,
		)

		val noWithoutItem = MouseTweaksDragLogic()
		noWithoutItem.onMouseClicked(MouseTweaksButton.LEFT, slot(0), cursor(0))
		assertEquals(
			emptyList(),
			noWithoutItem.drag(
				MouseTweaksButton.LEFT,
				slot(1, count = 10),
				cursor(0),
				shiftDown = true,
				settings = allOn.copy(lmbWithoutItemEnabled = false),
			).clicks,
		)
	}

	@Test
	fun releaseAndResetDisarmTheDrag() {
		val released = MouseTweaksDragLogic()
		released.onMouseClicked(MouseTweaksButton.RIGHT, slot(0), cursor(10))
		released.onMouseReleased(MouseTweaksButton.RIGHT)
		assertEquals(
			emptyList(),
			released.drag(MouseTweaksButton.RIGHT, slot(1), cursor(10)).clicks,
		)

		val reset = MouseTweaksDragLogic()
		reset.onMouseClicked(MouseTweaksButton.RIGHT, slot(0), cursor(10))
		reset.reset()
		val afterReset = reset.drag(MouseTweaksButton.RIGHT, slot(1), cursor(10))
		assertFalse(afterReset.suppressVanillaDrag)
		assertEquals(emptyList(), afterReset.clicks)
	}
}
