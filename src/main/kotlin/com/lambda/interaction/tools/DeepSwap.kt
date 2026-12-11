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

package com.lambda.interaction.tools

/**
 * One input state as last sent to the server, described without Minecraft
 * types so the settle gate can be tested headlessly.
 */
data class SentInput(
	val forward: Boolean = false,
	val backward: Boolean = false,
	val left: Boolean = false,
	val right: Boolean = false,
	val jump: Boolean = false,
	val sneak: Boolean = false,
	val sprint: Boolean = false
) {
	/** Movement-clean: nothing held, including no sneak and no sprint. */
	val isClean: Boolean
		get() = !forward && !backward && !left && !right && !jump && !sneak && !sprint

	companion object {
		val ZERO = SentInput()
	}
}

/**
 * Situations that veto the one-tick input settle: a jump the player is
 * owed (jump held this tick, which zeroing would swallow) and standing
 * at a block edge (where the sneak the settle would clear is guarding
 * the edge).
 */
data class SettleVetoes(
	val jumpOwed: Boolean = false,
	val atEdge: Boolean = false
) {
	val vetoed: Boolean get() = jumpOwed || atEdge
}

/**
 * The Grim input settle gate for Deep Swap container clicks.
 *
 * A staging click may only be emitted on a movement-clean tick produced
 * by the settle: [requestSettle] arms the gate, the next input tick is
 * zeroed by the caller for exactly that one tick ([consumeArmedForInputTick]),
 * and a click is allowed on that same tick only when the last input
 * actually sent to the server is clean and no veto applies. The clean
 * window expires at the end of the tick ([onTickEnd]); after a click the
 * gate cools down for [cooldownTicks] before it can arm again, which
 * keeps staging clicks from bursting.
 */
class InputSettleGate(private val cooldownTicks: Int = DEFAULT_COOLDOWN_TICKS) {

	private var armed = false
	private var settleAppliedThisTick = false
	private var cooldownRemaining = 0

	/** Whether the next input tick will be zeroed. */
	val settleArmed: Boolean get() = armed

	/** Ticks left before the gate can arm again after a click. */
	val cooldownRemainingTicks: Int get() = cooldownRemaining

	/**
	 * Arms the settle for the next input tick. Returns false (and arms
	 * nothing) while a veto applies or the post-click cooldown is still
	 * running.
	 */
	fun requestSettle(vetoes: SettleVetoes): Boolean {
		if (vetoes.vetoed || cooldownRemaining > 0) return false
		armed = true
		return true
	}

	/** Disarms without zeroing (a veto arose on the settle tick itself). */
	fun cancelArmed() {
		armed = false
	}

	/**
	 * Called once per input tick: returns true exactly once after arming,
	 * meaning the caller zeroes the local input for this tick.
	 */
	fun consumeArmedForInputTick(): Boolean {
		if (!armed) return false
		armed = false
		settleAppliedThisTick = true
		return true
	}

	/**
	 * Whether a click may be emitted now: the settle was applied on this
	 * tick, the last input sent to the server is movement-clean, and no
	 * veto arose on this tick.
	 */
	fun isClickAllowed(lastSent: SentInput, vetoes: SettleVetoes): Boolean =
		settleAppliedThisTick && lastSent.isClean && !vetoes.vetoed

	/** Records a click emitted through the gate and starts the cooldown. */
	fun onClickExecuted() {
		settleAppliedThisTick = false
		cooldownRemaining = cooldownTicks
	}

	/** Ends the client tick: the clean window expires, the cooldown ticks down. */
	fun onTickEnd() {
		settleAppliedThisTick = false
		if (cooldownRemaining > 0) cooldownRemaining--
	}

	fun reset() {
		armed = false
		settleAppliedThisTick = false
		cooldownRemaining = 0
	}

	companion object {
		const val DEFAULT_COOLDOWN_TICKS = 3
	}
}

/**
 * Per-action-window click budget for Deep Swap clicks: each staging or
 * restore action is its own window and may emit at most
 * [maxClicksPerWindow] clicks inside it, so a single mining action can
 * never burst container clicks at the packet budget.
 */
class ActionWindowClickBudget(private val maxClicksPerWindow: Int = 1) {

	var clicksUsedInWindow: Int = 0
		private set

	/** Opens a new action window. */
	fun beginWindow() {
		clicksUsedInWindow = 0
	}

	/** Consumes one click of the current window, or returns false when spent. */
	fun tryConsume(): Boolean {
		if (clicksUsedInWindow >= maxClicksPerWindow) return false
		clicksUsedInWindow++
		return true
	}

	fun reset() {
		clicksUsedInWindow = 0
	}
}

/**
 * Swap-at-progress timing for Deep Swap: the main-inventory tool is
 * staged once the block's break progress reaches the configured point
 * (reference default 0.5, with optional randomness), instead of before
 * mining starts.
 */
object DeepSwapTiming {
	const val DEFAULT_SWAP_PROGRESS = 0.5f

	/**
	 * The effective swap point for one break: [base] shifted by a random
	 * amount within ±[randomness] ([random01] is a 0..1 sample), clamped
	 * to a valid progress fraction.
	 */
	fun effectiveSwapProgress(base: Float, randomness: Float, random01: Float): Float =
		(base + (random01.coerceIn(0f, 1f) * 2f - 1f) * randomness).coerceIn(0f, 1f)

	/** Whether break [progress] has reached [effectivePoint]. */
	fun hasReached(progress: Float, effectivePoint: Float): Boolean =
		progress >= effectivePoint

	/**
	 * Idle ticks before staged tools restore once mining stops: the
	 * reference schedules the restore one tick past the swap release
	 * delay and refreshes that countdown every tick mining is active,
	 * so sessions persist across consecutive blocks and only restore
	 * after [releaseDelayTicks] + 1 consecutive idle ticks.
	 */
	fun idleRestoreTicks(releaseDelayTicks: Int): Int =
		(releaseDelayTicks + 1).coerceAtLeast(1)

	/** Whether [idleTicks] consecutive idle ticks reach the restore point. */
	fun idleRestoreDue(idleTicks: Int, releaseDelayTicks: Int): Boolean =
		idleTicks >= idleRestoreTicks(releaseDelayTicks)

	/**
	 * Whether [targetHotbarSlot] may still receive a staging click right
	 * now: a valid hotbar slot that is not the client-selected slot.
	 * Revalidated at click time because the player may have scrolled
	 * onto the queued target while the settle was pending; staging
	 * into the selected slot would visibly put the tool in hand.
	 */
	fun isStagingTargetUsable(targetHotbarSlot: Int, selectedSlot: Int): Boolean =
		targetHotbarSlot in 0..8 && targetHotbarSlot != selectedSlot
}

/**
 * One live Deep Swap staging: the tool that came from main-inventory
 * slot [toolHomeSlot] now sits in hotbar slot [hotbarSlot], and the
 * stack it displaced is parked in [toolHomeSlot] (or nowhere, when the
 * hotbar slot was empty). [candidate] is the ranking snapshot taken at
 * staging time and decides eviction weakness.
 */
data class DeepSwapSession(
	val hotbarSlot: Int,
	val toolHomeSlot: Int,
	val displacedWasEmpty: Boolean,
	val candidate: ToolCandidate
) {
	/**
	 * The main-inventory slot the restore SWAP targets: the tool's home
	 * slot, or the first empty main slot when the displaced stack was
	 * empty (there is nothing parked to bring back, so the tool returns
	 * to whichever main slot is free, its home slot when none is).
	 */
	fun restoreHomeSlot(isMainSlotEmpty: (Int) -> Boolean): Int {
		if (!displacedWasEmpty) return toolHomeSlot
		return (9..35).firstOrNull(isMainSlotEmpty) ?: toolHomeSlot
	}
}

/** Result of adding a session to the bounded registry. */
data class SessionAddResult(val added: Boolean, val evicted: DeepSwapSession? = null)

/**
 * The bounded set of live Deep Swap sessions (at most [maxSessions]).
 * Adding beyond the bound evicts the weakest session (the worst ranked
 * under [ToolSearch]); the caller is responsible for restoring the
 * evicted session's displaced stack. Duplicate hotbar or home slots are
 * rejected so a tool can never be staged twice at once.
 */
class DeepSwapSessionRegistry(private val maxSessions: Int = MAX_SESSIONS) {

	private val live = mutableListOf<DeepSwapSession>()

	val sessions: List<DeepSwapSession> get() = live.toList()
	val size: Int get() = live.size

	fun sessionForHotbarSlot(slot: Int): DeepSwapSession? =
		live.firstOrNull { it.hotbarSlot == slot }

	fun sessionForHomeSlot(toolHomeSlot: Int): DeepSwapSession? =
		live.firstOrNull { it.toolHomeSlot == toolHomeSlot }

	fun isStaged(hotbarSlot: Int): Boolean = sessionForHotbarSlot(hotbarSlot) != null

	/** The worst ranked live session under the shared Tool Search rules. */
	fun weakestSession(): DeepSwapSession? =
		live.maxWithOrNull { a, b -> ToolSearch.compare(a.candidate, b.candidate) }

	fun add(session: DeepSwapSession): SessionAddResult {
		if (live.any { it.hotbarSlot == session.hotbarSlot || it.toolHomeSlot == session.toolHomeSlot }) {
			return SessionAddResult(added = false)
		}
		var evicted: DeepSwapSession? = null
		if (live.size >= maxSessions) {
			evicted = weakestSession()
			evicted?.let { live.remove(it) }
		}
		live.add(session)
		return SessionAddResult(added = true, evicted = evicted)
	}

	fun remove(hotbarSlot: Int): DeepSwapSession? {
		val session = sessionForHotbarSlot(hotbarSlot) ?: return null
		live.remove(session)
		return session
	}

	fun clear() {
		live.clear()
	}

	companion object {
		const val MAX_SESSIONS = 3
	}
}

/**
 * The hotbar slots whose displaced stack the hotbar HUD masks while a
 * Deep Swap session is live: every staged slot except the
 * client-selected slot, which always shows the real stack.
 */
fun maskedHotbarSlots(sessions: Iterable<DeepSwapSession>, clientSelectedSlot: Int): List<Int> =
	sessions.map { it.hotbarSlot }.filter { it != clientSelectedSlot }

/**
 * Whether hotbar slot [slot] should render its displaced stack instead
 * of the staged stack right now: a live session claims the slot, the
 * slot is not the client-selected one (the selected slot always shows
 * the real stack, so the hand cannot visibly swap; staging itself
 * never targets the selected slot), and the slot still holds the
 * staged item ([hotbarShowsStagedItem] is false once the player moved
 * it by hand, after which the real contents show again).
 */
fun shouldMaskStagedSlot(
	sessions: Iterable<DeepSwapSession>,
	slot: Int,
	clientSelectedSlot: Int,
	hotbarShowsStagedItem: Boolean
): Boolean {
	if (slot == clientSelectedSlot || !hotbarShowsStagedItem) return false
	return sessions.any { it.hotbarSlot == slot }
}
