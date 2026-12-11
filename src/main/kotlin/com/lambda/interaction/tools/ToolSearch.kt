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

package com.lambda.interaction.tools

import kotlin.math.abs

/**
 * Whether a candidate's silk touch state satisfies a consumer's constraint.
 * Derived from the caller's force/avoid silk touch settings: a block that
 * must drop itself requires silk touch, a block that must not drop itself
 * forbids it, and anything else accepts either.
 */
enum class SilkTouchConstraint {
	Require, Forbid, Any;

	fun satisfiedBy(hasSilkTouch: Boolean): Boolean = when (this) {
		Require -> hasSilkTouch
		Forbid -> !hasSilkTouch
		Any -> true
	}

	companion object {
		fun fromSettings(force: Boolean, avoid: Boolean): SilkTouchConstraint = when {
			force -> Require
			avoid -> Forbid
			else -> Any
		}
	}
}

/**
 * One player-inventory stack considered by [ToolSearch], described without
 * any Minecraft types so the ranking rules can be tested headlessly.
 *
 * [slotIndex] is the player inventory index: 0..8 for the hotbar and 9..35
 * for the main inventory. Only these 36 slots are ever candidates; the
 * offhand, ender chest contents, and the contents of shulker boxes are
 * never searched (see `PlayerToolSearch`, which builds candidates from the
 * 36 main stacks only).
 *
 * [speed] is the mining speed against the target block including the
 * efficiency bonus, as computed by the consumer-side adapter.
 */
data class ToolCandidate(
	val slotIndex: Int,
	val harvestCapable: Boolean,
	val silkTouchSatisfied: Boolean,
	val speed: Float,
	val inHotbar: Boolean = slotIndex in 0..8,
	val serverHeld: Boolean = false
)

/**
 * The live state of one hotbar slot for choosing where a main-inventory
 * candidate is transferred into the hotbar. A null [candidate] marks a
 * stack that is not a usable tool for the task, which is always the
 * preferred stack to displace.
 */
data class HotbarSlotState(
	val slotIndex: Int,
	val isEmpty: Boolean,
	val candidate: ToolCandidate? = null
)

/**
 * The shared Tool Search ranking: harvest capability and silk-touch
 * constraints first, then mining speed (including efficiency), preferring a
 * hotbar candidate at equal quality to save the packets a transfer would
 * cost. A main-inventory candidate therefore only wins when it is strictly
 * better than every hotbar candidate, which is exactly when transferring it
 * into the hotbar is worth its packet.
 */
object ToolSearch {

	fun compare(a: ToolCandidate, b: ToolCandidate): Int =
		compareValuesBy(a, b, { !it.harvestCapable }, { !it.silkTouchSatisfied }, { -it.speed }, { !it.inHotbar }, { !it.serverHeld }, { it.slotIndex })

	fun ranked(candidates: Iterable<ToolCandidate>): List<ToolCandidate> =
		candidates.sortedWith(::compare)

	fun findBest(candidates: Iterable<ToolCandidate>): ToolCandidate? =
		ranked(candidates).firstOrNull()

	/** Whether using [candidate] requires transferring it into the hotbar first. */
	fun needsTransfer(candidate: ToolCandidate?): Boolean =
		candidate != null && !candidate.inHotbar

	/**
	 * Whether the main-inventory [candidate] beats the hotbar [baseline]
	 * under the shared ranking, which is the Deep Swap staging condition:
	 * harvest capability and silk-touch constraints first (including
	 * blocks that forbid silk touch and blocks that require it), then
	 * speed including efficiency. At equal quality the hotbar baseline
	 * wins, so a Deep Swap click is only ever spent on a strictly better
	 * tool. With no hotbar baseline at all, any eligible main-inventory
	 * candidate beats it.
	 */
	fun beatsHotbarBaseline(candidate: ToolCandidate, baseline: ToolCandidate?): Boolean {
		if (candidate.inHotbar) return false
		if (baseline == null) return true
		return compare(candidate, baseline) < 0
	}

	/**
	 * Whether a winning main-inventory candidate must be staged
	 * immediately instead of waiting for the break-progress swap point:
	 * when there is no hotbar baseline at all, or the baseline cannot
	 * harvest the block (fists or junk against obsidian). Progress
	 * measured with such a baseline crawls at its near-zero delta, so
	 * gating the staging click on it would effectively never stage;
	 * the reference stages the deep tool on the first tick and only
	 * gates the server-held swap itself on break progress.
	 */
	fun baselineNeedsImmediateStage(baseline: ToolCandidate?): Boolean =
		baseline == null || !baseline.harvestCapable

	/**
	 * Chooses the hotbar slot a Deep Swap candidate is staged into, in
	 * precedence order: the designated staging slot, then the caller's
	 * preferred slot (its cheap-tool scan pick), then an automatically
	 * chosen empty slot farthest from the selected slot, then the
	 * weakest existing stack. The client-selected slot is skipped while
	 * any alternative exists, because staging into it would visibly put
	 * the tool in the player's hand.
	 */
	fun chooseStagingSlot(
		slots: List<HotbarSlotState>,
		selectedSlot: Int,
		designatedSlot: Int? = null,
		preferredSlot: Int? = null
	): Int? {
		val usable = slots.filter { it.slotIndex in 0..8 }
		if (usable.isEmpty()) return null
		val indices = usable.mapTo(HashSet()) { it.slotIndex }

		if (designatedSlot != null && designatedSlot in indices && designatedSlot != selectedSlot) {
			return designatedSlot
		}
		if (preferredSlot != null && preferredSlot in indices && preferredSlot != selectedSlot) {
			return preferredSlot
		}
		return chooseTransferTarget(slots, selectedSlot)
	}

	/**
	 * Chooses the hotbar slot a main-inventory candidate is swapped into:
	 * an empty slot farthest from the selected slot first, then the weakest
	 * existing tool (non-tool stacks count as weakest), avoiding the
	 * selected slot while any alternative exists.
	 */
	fun chooseTransferTarget(slots: List<HotbarSlotState>, selectedSlot: Int): Int? {
		val usable = slots.filter { it.slotIndex in 0..8 }
		if (usable.isEmpty()) return null

		usable.filter { it.isEmpty && it.slotIndex != selectedSlot }
			.maxWithOrNull(compareBy<HotbarSlotState> { abs(it.slotIndex - selectedSlot) }.thenBy { -it.slotIndex })
			?.let { return it.slotIndex }

		val pool = usable.takeIf { it.isNotEmpty() } ?: return null
		val nonSelected = pool.filter { it.slotIndex != selectedSlot }
		val choicePool = nonSelected.ifEmpty { pool }

		choicePool.filter { it.candidate == null }
			.maxWithOrNull(compareBy<HotbarSlotState> { abs(it.slotIndex - selectedSlot) }.thenBy { -it.slotIndex })
			?.let { return it.slotIndex }

		return ranked(choicePool.mapNotNull { it.candidate }).lastOrNull()?.slotIndex
	}
}

/**
 * Remembers the last transfer issued through Tool Search so the same
 * main-inventory stack is not swapped into the hotbar twice while the
 * first click is still in flight (which would swap it straight back).
 */
class ToolTransferGuard(private val cooldownMs: Long = DEFAULT_COOLDOWN_MS) {

	private var fromSlot = -1
	private var toSlot = -1
	private var stagedAtMs = 0L

	@Synchronized
	fun isPending(fromSlot: Int, toSlot: Int, nowMs: Long): Boolean =
		this.fromSlot == fromSlot && this.toSlot == toSlot && nowMs - stagedAtMs in 0 until cooldownMs

	/**
	 * Records a transfer of [fromSlot] into [toSlot] at [nowMs] and returns
	 * true, unless the same transfer is already pending inside the
	 * cooldown, in which case nothing is recorded and false is returned.
	 */
	@Synchronized
	fun tryRecord(fromSlot: Int, toSlot: Int, nowMs: Long): Boolean {
		if (isPending(fromSlot, toSlot, nowMs)) return false
		this.fromSlot = fromSlot
		this.toSlot = toSlot
		stagedAtMs = nowMs
		return true
	}

	@Synchronized
	fun clear() {
		fromSlot = -1
		toSlot = -1
		stagedAtMs = 0L
	}

	companion object {
		const val DEFAULT_COOLDOWN_MS = 1_000L
	}
}
