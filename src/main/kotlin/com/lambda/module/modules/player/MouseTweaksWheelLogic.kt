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

import kotlin.math.abs

private fun signOf(value: Double): Double = when {
	value > 0.0 -> 1.0
	value < 0.0 -> -1.0
	else -> 0.0
}

/** Order matching (pull) slots are searched in; the reference default is last-to-first. */
enum class MouseTweaksWheelSearchOrder {
	FIRST_TO_LAST,
	LAST_TO_FIRST,
}

/**
 * How far one wheel event moves items: [PROPORTIONAL] moves one item per notch
 * of scroll delta, [ALWAYS_ONE] moves exactly one item per event.
 */
enum class MouseTweaksScrollScaling {
	PROPORTIONAL,
	ALWAYS_ONE,
	;

	/** Scales a scroll delta into item counts, sign carrying the direction. */
	fun scale(scrollDelta: Double): Double = when (this) {
		PROPORTIONAL -> scrollDelta
		ALWAYS_ONE -> signOf(scrollDelta)
	}
}

/** Wheel tweak settings; defaults match the reference configuration. */
data class MouseTweaksWheelSettings(
	val wheelEnabled: Boolean = true,
	val searchOrder: MouseTweaksWheelSearchOrder = MouseTweaksWheelSearchOrder.LAST_TO_FIRST,
	val scrollScaling: MouseTweaksScrollScaling = MouseTweaksScrollScaling.PROPORTIONAL,
)

/**
 * Snapshot of one container slot for a wheel event. [kind] identifies the
 * stack's item-and-components equality class within the screen (equal kinds
 * are mutually compatible, -1 means empty); the module assigns it. [stackMaxCount]
 * is the slot's capacity for the stack it holds, or for the hovered stack when
 * the slot is empty. [acceptsSelectedStack]/[acceptsCursorStack] are the
 * slot's vanilla can-insert answers for the hovered and cursor stacks.
 */
data class MouseTweaksWheelSlot(
	val slotId: Int,
	val stackCount: Int,
	val stackMaxCount: Int,
	val kind: Int,
	val isCraftingOutput: Boolean,
	val ignored: Boolean,
	val inPlayerInventory: Boolean,
	val isBundle: Boolean,
	val acceptsSelectedStack: Boolean,
	val acceptsCursorStack: Boolean,
)

/** Wheel outcome: clicks to perform, and whether the scroll was handled (vanilla scroll cancelled). */
data class MouseTweaksWheelResult(
	val clicks: List<MouseTweaksClick>,
	val handled: Boolean,
)

/** Put this on a container screen class to disable all native MouseTweaks tweaks on it. */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class MouseTweaksIgnore

/** Put this on a container screen class to disable only the wheel tweak on it. */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class MouseTweaksDisableWheelTweak

/**
 * Custom-screen opt-out, in Lambda terms: the outcome for a screen is decided
 * from the fully-qualified names of the annotations on its class. Lambda's own
 * [MouseTweaksIgnore]/[MouseTweaksDisableWheelTweak] are honored, as are the
 * reference annotations of the same names, so screens written against either
 * spelling opt out the same way.
 */
object MouseTweaksScreenPolicy {
	private val ignoreAnnotations = setOf(
		"com.lambda.module.modules.player.MouseTweaksIgnore",
		"yalter.mousetweaks.api.MouseTweaksIgnore",
	)
	private val wheelDisableAnnotations = setOf(
		"com.lambda.module.modules.player.MouseTweaksDisableWheelTweak",
		"yalter.mousetweaks.api.MouseTweaksDisableWheelTweak",
	)

	fun isMouseTweaksDisabled(annotationNames: Collection<String>): Boolean =
		annotationNames.any { it in ignoreAnnotations }

	fun isWheelTweakDisabled(annotationNames: Collection<String>): Boolean =
		isMouseTweaksDisabled(annotationNames) || annotationNames.any { it in wheelDisableAnnotations }
}

/**
 * Pure wheel push/pull state machine ported from MouseTweaks' `Main` (see the
 * license notice above): fractional scroll deltas accumulate across events, a
 * negative delta pushes items out of the hovered slot into matching slots in
 * the other inventory, a positive delta pulls from there into the hovered
 * slot. Bundles are excluded, as in the reference. Because one wheel event
 * plans a whole click sequence against the snapshots taken at event time, the
 * sequence is simulated on mutable copies of the slot counts so later steps
 * (and later pull sources) see the counts the earlier clicks will produce.
 */
class MouseTweaksWheelLogic {
	private var accumulatedScrollDelta = 0.0

	fun reset() {
		accumulatedScrollDelta = 0.0
	}

	/**
	 * Plans one scroll event over the hovered slot. [cursorKind] is the cursor
	 * stack's equality kind (-1 when empty); [cursorCompatibleWithSelected] is
	 * the reference compatibility test between cursor and hovered stacks.
	 */
	fun onMouseScrolled(
		slots: List<MouseTweaksWheelSlot>,
		hoveredSlotId: Int,
		cursor: MouseTweaksCursor,
		cursorKind: Int,
		cursorCompatibleWithSelected: Boolean,
		scrollDelta: Double,
		settings: MouseTweaksWheelSettings = MouseTweaksWheelSettings(),
	): MouseTweaksWheelResult {
		if (!settings.wheelEnabled) return UNHANDLED

		val hovered = slots.firstOrNull { it.slotId == hoveredSlotId } ?: return UNHANDLED
		if (hovered.ignored) return UNHANDLED

		// Bundles have their own vanilla scrolling; never interfere with it.
		if (hovered.isBundle) return UNHANDLED

		// Accumulate fractional deltas the way the reference does: a sign flip
		// discards what was accumulated, whole items are spent immediately.
		val scaledDelta = settings.scrollScaling.scale(scrollDelta)
		if (accumulatedScrollDelta != 0.0 && signOf(scaledDelta) != signOf(accumulatedScrollDelta)) {
			accumulatedScrollDelta = 0.0
		}
		accumulatedScrollDelta += scaledDelta
		val delta = accumulatedScrollDelta.toInt()
		accumulatedScrollDelta -= delta

		// Above a valid slot the scroll is always consumed, even when nothing moves.
		if (delta == 0) return HANDLED_EMPTY

		var numItemsToMove = abs(delta)
		val pushItems = delta < 0

		// Nothing to push from or pull the type of an empty slot.
		if (hovered.stackCount == 0) return HANDLED_EMPTY

		val sim = WheelSimulation(slots, cursor, cursorKind)
		val selected = sim.slot(hoveredSlotId) ?: return HANDLED_EMPTY

		if (selected.isCraftingOutput) {
			return handleCraftingOutput(sim, selected, pushItems, numItemsToMove, cursorCompatibleWithSelected)
		}

		// Holding a compatible stack cannot interact with the slot cleanly.
		if (!cursor.isEmpty && cursorCompatibleWithSelected) return HANDLED_EMPTY

		return if (pushItems) {
			push(sim, selected, numItemsToMove, cursor)
		} else {
			pull(sim, selected, numItemsToMove, cursor, settings.searchOrder)
		}
	}

	private fun handleCraftingOutput(
		sim: WheelSimulation,
		selected: WheelSimulation.SimSlot,
		pushItems: Boolean,
		numItemsToMove: Int,
		cursorCompatibleWithSelected: Boolean,
	): MouseTweaksWheelResult {
		// Pulling from a crafting output only works onto a compatible cursor stack.
		if (!cursorCompatibleWithSelected) return HANDLED_EMPTY

		if (sim.cursorCount == 0) {
			// Pulling into a crafting output slot does not work; pushing distributes a whole batch.
			if (!pushItems) return HANDLED_EMPTY

			var batches = numItemsToMove
			while (batches-- > 0) {
				if (selected.count == 0) break
				val targets = sim.findPushSlots(selected, selected.count, mustDistributeAll = true) ?: break
				if (targets.isEmpty()) break

				sim.clickLeft(selected)
				targets.forEachIndexed { index, target ->
					if (index == targets.lastIndex) {
						// Last slot takes the remainder with one left click.
						sim.clickLeft(target)
					} else {
						val times = (target.capacity - target.count).coerceAtLeast(0)
						repeat(times) { sim.clickRight(target) }
					}
				}
			}
		} else {
			// Retrieve batches onto the cursor, one left click per wheel item.
			repeat(numItemsToMove) { sim.clickLeft(selected) }
		}

		return MouseTweaksWheelResult(sim.clicks(), handled = true)
	}

	private fun push(
		sim: WheelSimulation,
		selected: WheelSimulation.SimSlot,
		numItemsToMoveIn: Int,
		cursor: MouseTweaksCursor,
	): MouseTweaksWheelResult {
		// The stack on the mouse originally held must fit into the selected slot.
		if (!cursor.isEmpty && !selected.acceptsCursorStack) return HANDLED_EMPTY

		var numItemsToMove = minOf(numItemsToMoveIn, selected.count)
		// Always non-null because mustDistributeAll is false.
		val targets = sim.findPushSlots(selected, numItemsToMove, mustDistributeAll = false) ?: return HANDLED_EMPTY

		// If no target slots were found, don't pick the items up in the first place.
		if (targets.isEmpty()) return HANDLED_EMPTY

		// Pick the items up (swapping with any incompatible cursor stack).
		sim.clickLeft(selected)

		for (target in targets) {
			// Right click the needed number of times; the last slot gets no
			// left-click optimization because fewer items than the whole
			// picked-up stack are usually being pushed.
			val times = minOf(target.capacity - target.count, numItemsToMove).coerceAtLeast(0)
			numItemsToMove -= times
			repeat(times) { sim.clickRight(target) }
		}

		// Put leftovers down and pick the original cursor stack back up.
		sim.clickLeft(selected)

		return MouseTweaksWheelResult(sim.clicks(), handled = true)
	}

	private fun pull(
		sim: WheelSimulation,
		selected: WheelSimulation.SimSlot,
		numItemsToMoveIn: Int,
		cursor: MouseTweaksCursor,
		searchOrder: MouseTweaksWheelSearchOrder,
	): MouseTweaksWheelResult {
		// Clip by the room left in the selected slot.
		var maxItemsToMove = (selected.capacity - selected.count).coerceAtLeast(0)
		var numItemsToMove = minOf(numItemsToMoveIn, maxItemsToMove)

		while (numItemsToMove > 0) {
			val target = sim.findPullSlot(selected, searchOrder) ?: break
			val itemsInTarget = target.count

			if (target.isCraftingOutput) {
				// One wheel item pulls one whole crafting batch, and only
				// when the selected slot has room for all of it.
				if (maxItemsToMove < itemsInTarget) break

				maxItemsToMove -= itemsInTarget
				numItemsToMove = minOf(numItemsToMove - 1, maxItemsToMove)

				if (!cursor.isEmpty && !selected.acceptsCursorStack) break

				sim.clickLeft(selected)
				sim.clickLeft(target)
				sim.clickLeft(selected)
				continue
			}

			val moveFromTarget = minOf(numItemsToMove, itemsInTarget)
			maxItemsToMove -= moveFromTarget
			numItemsToMove -= moveFromTarget

			if (!cursor.isEmpty && !target.acceptsCursorStack) break

			sim.clickLeft(target)
			if (moveFromTarget == itemsInTarget) {
				// Moving everything: one left click takes it all.
				sim.clickLeft(selected)
			} else {
				repeat(moveFromTarget) { sim.clickRight(selected) }
			}
			// Put leftovers back and restore the original cursor stack.
			sim.clickLeft(target)
		}

		return MouseTweaksWheelResult(sim.clicks(), handled = true)
	}

	/**
	 * Mutable simulation of slot counts and kinds under the clicks being
	 * planned, starting from the event snapshots. Click transitions mirror
	 * vanilla pickup semantics: left click moves/merges/swaps whole stacks,
	 * right click moves one item (or half a stack onto an empty cursor).
	 */
	private class WheelSimulation(
		slots: List<MouseTweaksWheelSlot>,
		cursor: MouseTweaksCursor,
		cursorKind: Int,
	) {
		class SimSlot(snapshot: MouseTweaksWheelSlot) {
			val slotId = snapshot.slotId
			var count = snapshot.stackCount
			var kind = snapshot.kind
			val capacity = snapshot.stackMaxCount
			val isCraftingOutput = snapshot.isCraftingOutput
			val ignored = snapshot.ignored
			val inPlayerInventory = snapshot.inPlayerInventory
			val isBundle = snapshot.isBundle
			val acceptsSelectedStack = snapshot.acceptsSelectedStack
			val acceptsCursorStack = snapshot.acceptsCursorStack
		}

		private val simSlots = slots.map { SimSlot(it) }
		private val plannedClicks = mutableListOf<MouseTweaksClick>()

		var cursorCount = cursor.count
		var cursorKindValue = cursorKind

		fun clicks(): List<MouseTweaksClick> = plannedClicks.toList()

		fun slot(slotId: Int): SimSlot? = simSlots.firstOrNull { it.slotId == slotId }

		fun clickLeft(slot: SimSlot) {
			plannedClicks += MouseTweaksClick(slot.slotId, MouseTweaksButton.LEFT, quickMove = false, times = 1)
			when {
				cursorCount == 0 -> {
					cursorCount = slot.count
					cursorKindValue = slot.kind
					slot.count = 0
					slot.kind = -1
				}
				slot.count == 0 -> {
					slot.count = cursorCount
					slot.kind = cursorKindValue
					cursorCount = 0
					cursorKindValue = -1
				}
				slot.kind == cursorKindValue -> {
					val moved = minOf(cursorCount, (slot.capacity - slot.count).coerceAtLeast(0))
					slot.count += moved
					cursorCount -= moved
					if (cursorCount == 0) cursorKindValue = -1
				}
				else -> {
					val slotCount = slot.count
					val slotKind = slot.kind
					slot.count = cursorCount
					slot.kind = cursorKindValue
					cursorCount = slotCount
					cursorKindValue = slotKind
				}
			}
		}

		fun clickRight(slot: SimSlot) {
			plannedClicks += MouseTweaksClick(slot.slotId, MouseTweaksButton.RIGHT, quickMove = false, times = 1)
			when {
				cursorCount == 0 -> {
					if (slot.count > 0) {
						val taken = (slot.count + 1) / 2
						cursorCount = taken
						cursorKindValue = slot.kind
						slot.count -= taken
						if (slot.count == 0) slot.kind = -1
					}
				}
				slot.count == 0 -> {
					slot.count = 1
					slot.kind = cursorKindValue
					if (--cursorCount == 0) cursorKindValue = -1
				}
				slot.kind == cursorKindValue && slot.count < slot.capacity -> {
					slot.count++
					if (--cursorCount == 0) cursorKindValue = -1
				}
			}
		}

		/** Finds a same-kind, non-empty slot in the other inventory, in the configured search order. */
		fun findPullSlot(selected: SimSlot, searchOrder: MouseTweaksWheelSearchOrder): SimSlot? {
			val findInPlayerInventory = !selected.inPlayerInventory
			val indices = if (searchOrder == MouseTweaksWheelSearchOrder.FIRST_TO_LAST) {
				simSlots.indices
			} else {
				simSlots.indices.reversed()
			}

			for (index in indices) {
				val slot = simSlots[index]
				if (slot.ignored || slot.isBundle) continue
				if (slot.inPlayerInventory != findInPlayerInventory) continue
				if (slot.count == 0 || slot.kind != selected.kind) continue
				return slot
			}

			return null
		}

		/**
		 * Finds slots in the other inventory to push into: compatible non-empty
		 * slots first (in list order, as in the reference), then empty slots
		 * that accept the pushed stack. Null only when [mustDistributeAll] is
		 * set and the items do not fit everywhere required.
		 */
		fun findPushSlots(selected: SimSlot, itemCount: Int, mustDistributeAll: Boolean): List<SimSlot>? {
			if (itemCount <= 0) return emptyList()

			val findInPlayerInventory = !selected.inPlayerInventory
			var remaining = itemCount
			val result = mutableListOf<SimSlot>()
			val goodEmptySlots = mutableListOf<SimSlot>()

			for (slot in simSlots) {
				if (remaining <= 0) break
				if (slot.ignored || slot.isBundle || slot.isCraftingOutput) continue
				if (slot.inPlayerInventory != findInPlayerInventory) continue

				if (slot.count == 0) {
					if (slot.acceptsSelectedStack) goodEmptySlots += slot
				} else if (slot.kind == selected.kind && slot.count < slot.capacity) {
					result += slot
					remaining -= minOf(remaining, slot.capacity - slot.count)
				}
			}

			for (slot in goodEmptySlots) {
				if (remaining <= 0) break
				result += slot
				remaining -= minOf(remaining, slot.capacity)
			}

			if (mustDistributeAll && remaining > 0) return null
			return result
		}
	}

	private companion object {
		val UNHANDLED = MouseTweaksWheelResult(emptyList(), handled = false)
		val HANDLED_EMPTY = MouseTweaksWheelResult(emptyList(), handled = true)
	}
}
