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
 *
 * Portions of this file are adapted from MouseTweaks by Ivan Molodetskikh
 * (https://github.com/yalter/mousetweaks, branch minecraft-1.21.1), ported to
 * Lambda's module system and Minecraft 1.21.11 mappings. MouseTweaks is
 * distributed under the BSD 3-Clause License:
 *
 * Copyright (c) 2023, Ivan Molodetskikh
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its
 *    contributors may be used to endorse or promote products derived from
 *    this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */

package com.lambda.module.modules.player

/** Mouse buttons the drag tweaks react to; [value] is the vanilla click button id. */
enum class MouseTweaksButton(val value: Int) {
	LEFT(0),
	RIGHT(1),
}

/** The three core drag tweaks, each individually toggleable. */
data class MouseTweaksSettings(
	val rmbEnabled: Boolean = true,
	val lmbWithItemEnabled: Boolean = true,
	val lmbWithoutItemEnabled: Boolean = true,
)

/** Snapshot of the stack carried on the mouse cursor at one event. */
data class MouseTweaksCursor(
	val isEmpty: Boolean,
	val count: Int,
	val maxCount: Int,
	val isBundle: Boolean,
)

/**
 * Snapshot of one container slot at one event. [stacksCompatibleWithCursor]
 * is the reference compatibility test: either stack empty, or same item with
 * same components.
 */
data class MouseTweaksSlot(
	val slotId: Int,
	val stackEmpty: Boolean,
	val stackCount: Int,
	val stackMaxCount: Int,
	val isCraftingOutput: Boolean,
	val stacksCompatibleWithCursor: Boolean,
	val ignored: Boolean,
)

/** One vanilla slot click the drag logic asks the caller to perform. */
data class MouseTweaksClick(
	val slotId: Int,
	val button: MouseTweaksButton,
	val quickMove: Boolean,
	val times: Int,
)

/**
 * Outcome of a drag event: the slot clicks to perform through the vanilla
 * slot-click path, and whether the vanilla quick-craft drag must be
 * suppressed so the same gesture does not send a second, duplicate drag.
 */
data class MouseTweaksDragResult(
	val clicks: List<MouseTweaksClick>,
	val suppressVanillaDrag: Boolean,
)

/**
 * Pure drag state machine ported from MouseTweaks' `Main` (see the license
 * notice above): which gestures are armed, which slot was last entered, and
 * which clicks each newly entered slot receives. It knows nothing about
 * Minecraft types; the module snapshots live slots/cursor stacks into the
 * value types above and executes the returned clicks.
 */
class MouseTweaksDragLogic {
	private var oldSelectedSlot: MouseTweaksSlot? = null
	private var canDoLmbDrag = false
	private var canDoRmbDrag = false
	private var rmbTweakLeftOriginalSlot = false

	fun reset() {
		oldSelectedSlot = null
		canDoLmbDrag = false
		canDoRmbDrag = false
		rmbTweakLeftOriginalSlot = false
	}

	/**
	 * Arms the tweaks for a button press. A left press only arms the LMB
	 * tweaks when the cursor is empty (vanilla then picks the stack up);
	 * a right press only arms the RMB tweak when the cursor carries a stack
	 * and the tweak is enabled, leaving vanilla dragging alone otherwise.
	 */
	fun onMouseClicked(
		button: MouseTweaksButton,
		slot: MouseTweaksSlot?,
		cursor: MouseTweaksCursor,
		settings: MouseTweaksSettings = MouseTweaksSettings(),
	) {
		oldSelectedSlot = slot

		// Each press re-arms from scratch, so a release the screen consumes
		// itself (e.g. switching creative tabs) cannot leave a tweak armed.
		when (button) {
			MouseTweaksButton.LEFT -> canDoLmbDrag = cursor.isEmpty
			MouseTweaksButton.RIGHT -> {
				canDoRmbDrag = !cursor.isEmpty && settings.rmbEnabled
				if (canDoRmbDrag) rmbTweakLeftOriginalSlot = false
			}
		}
	}

	fun onMouseReleased(button: MouseTweaksButton) {
		when (button) {
			MouseTweaksButton.LEFT -> canDoLmbDrag = false
			MouseTweaksButton.RIGHT -> canDoRmbDrag = false
		}
	}

	fun onMouseDragged(
		button: MouseTweaksButton,
		enteredSlot: MouseTweaksSlot?,
		cursor: MouseTweaksCursor,
		shiftDown: Boolean = false,
		settings: MouseTweaksSettings = MouseTweaksSettings(),
	): MouseTweaksDragResult {
		// No slot change, nothing to do (also covers staying outside all slots).
		if (enteredSlot?.slotId == oldSelectedSlot?.slotId) {
			return MouseTweaksDragResult(emptyList(), suppressVanillaDrag = false)
		}

		val clicks = mutableListOf<MouseTweaksClick>()
		var suppressVanillaDrag = false

		// Leaving the original slot for the first time: suppress the vanilla
		// RMB quick-craft drag and put one item into the original slot.
		if (canDoRmbDrag && button == MouseTweaksButton.RIGHT && !rmbTweakLeftOriginalSlot) {
			rmbTweakLeftOriginalSlot = true
			suppressVanillaDrag = true
			oldSelectedSlot?.let { rmbClickIfAllowed(it, cursor)?.let(clicks::add) }
		}

		oldSelectedSlot = enteredSlot
		if (enteredSlot == null || enteredSlot.ignored) {
			return MouseTweaksDragResult(clicks, suppressVanillaDrag)
		}

		when (button) {
			MouseTweaksButton.LEFT -> {
				if (!canDoLmbDrag || enteredSlot.stackEmpty) return MouseTweaksDragResult(clicks, suppressVanillaDrag)

				if (cursor.isEmpty) {
					// Shift-LMB drag without an item quick-moves each entered slot.
					if (settings.lmbWithoutItemEnabled && shiftDown) {
						clicks += MouseTweaksClick(enteredSlot.slotId, MouseTweaksButton.LEFT, quickMove = true, times = 1)
					}
				} else {
					// LMB drag with an item.
					if (!settings.lmbWithItemEnabled || !enteredSlot.stacksCompatibleWithCursor) {
						return MouseTweaksDragResult(clicks, suppressVanillaDrag)
					}

					if (shiftDown) {
						// Shift variant: quick-move the entered slot's stack.
						clicks += MouseTweaksClick(enteredSlot.slotId, MouseTweaksButton.LEFT, quickMove = true, times = 1)
					} else if (cursor.count + enteredSlot.stackCount <= cursor.maxCount) {
						// Merge the cursor stack into the slot, then take it back.
						// A crafting output already merges onto the cursor with
						// the first click, so it needs no second click.
						val times = if (enteredSlot.isCraftingOutput) 1 else 2
						clicks += MouseTweaksClick(enteredSlot.slotId, MouseTweaksButton.LEFT, quickMove = false, times = times)
					}
				}
			}

			MouseTweaksButton.RIGHT -> {
				if (canDoRmbDrag) {
					rmbClickIfAllowed(enteredSlot, cursor)?.let(clicks::add)
				}
			}
		}

		return MouseTweaksDragResult(clicks, suppressVanillaDrag)
	}

	/** The RMB distribute click for one slot, if the reference rules allow it. */
	private fun rmbClickIfAllowed(slot: MouseTweaksSlot, cursor: MouseTweaksCursor): MouseTweaksClick? {
		if (cursor.isEmpty || slot.ignored || slot.isCraftingOutput) return null

		// Bundles skip the compatibility and fullness checks entirely, so a
		// bundle held on the cursor can still be RMB-dragged into slots.
		if (!cursor.isBundle) {
			if (!slot.stacksCompatibleWithCursor) return null
			if (slot.stackCount == slot.stackMaxCount) return null
		}

		return MouseTweaksClick(slot.slotId, MouseTweaksButton.RIGHT, quickMove = false, times = 1)
	}
}
