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

package com.lambda.interaction.manager.managers.hotbar

/**
 * How a [HiddenSwapSession] relates to the client's selected slot.
 *
 * In [Silent] mode only the server-held slot changes (through held-slot
 * packets); the client selected slot, hotbar rendering, and first-person
 * hand stay with the player's own selection, and release returns the
 * server-held slot to the live client slot. In [Visible] mode the client
 * selected slot itself is moved to the session slot on acquire, and release
 * returns it to the slot captured when the session was acquired.
 */
enum class HiddenSwapMode {
	Silent,
	Visible
}

/**
 * The lifetime shape of a hidden swap session:
 * - [Hold]: the session owns the server-held slot until released. A new hold
 *   preempts a foreign owner only at strictly higher priority.
 * - [Pulse]: transiently preempts even a foreign owner, suspending its
 *   session, and resumes that session when the pulse ends.
 * - [Borrow]: covers an instantaneous action and returns the slot in the
 *   same tick phase when the borrow ends.
 */
enum class HiddenSwapKind {
	Hold,
	Pulse,
	Borrow
}

enum class HiddenSwapReason {
	Acquired,
	Renewed,
	Preempted,
	Pulsed,
	Borrowed,
	Resumed,
	Released,
	DeniedPriority,
	DeniedExcluded,
	DeniedInvalidSlot,
	DeniedNoSession,
	DeniedWrongOwner
}

/**
 * What a consumer asks the shared Hidden Swap arbitration for. The slot is
 * not part of the spec because the same consumer (for example PacketMine)
 * acquires different tool slots over time; it is passed at acquire time.
 *
 * [minHoldTicks] and [releaseDelayTicks] govern [HiddenSwapKind.Hold]
 * release: a hold is never released before it has been held for the minimum
 * number of ticks, and after release is requested (explicitly, or because
 * the owner stopped renewing) the release packet is delayed by the release
 * delay. Pulse and borrow sessions end immediately when their action ends,
 * so the two values do not delay their resume of a suspended owner.
 */
data class HiddenSwapSpec(
	val owner: String,
	val priority: Int,
	val kind: HiddenSwapKind = HiddenSwapKind.Hold,
	val mode: HiddenSwapMode = HiddenSwapMode.Silent,
	val minHoldTicks: Int = DEFAULT_MIN_HOLD_TICKS,
	val releaseDelayTicks: Int = DEFAULT_RELEASE_DELAY_TICKS,
	val consumerModule: String = owner
) {
	companion object {
		const val DEFAULT_MIN_HOLD_TICKS = 1
		const val DEFAULT_RELEASE_DELAY_TICKS = 3

		/** Reference scale (ADR-0003): mining sits below weapon use. */
		const val MINING_PRIORITY = 10
		const val WEAPON_PRIORITY = 20
	}
}

/**
 * The decision of one arbitration step. [serverTargetSlot] is the slot the
 * server-held slot should hold after the step (null means unchanged),
 * [packets] is the number of held-slot packets emitting it costs given the
 * actual server-held slot observed by the caller (0 when the target is
 * already held, 1 otherwise), and [clientFieldTargetSlot] is the slot the
 * client selected-slot field should be moved to (null means unchanged; only
 * visible transitions move it). [consumerModule] attributes an emitted
 * packet to the issuing module's Packet Budget.
 */
data class HiddenSwapOutcome(
	val acquired: Boolean,
	val reason: HiddenSwapReason,
	val serverTargetSlot: Int? = null,
	val packets: Int = 0,
	val clientFieldTargetSlot: Int? = null,
	val sessionActiveAfter: Boolean = false,
	val consumerModule: String? = null
)

/**
 * One live arbitration session. [capturedOriginalSlot] is the client
 * selected slot captured on acquire; visible release returns there.
 */
class HiddenSwapSession internal constructor(
	var spec: HiddenSwapSpec,
	var slot: Int,
	val capturedOriginalSlot: Int
) {
	internal var heldTicks = 0
	internal var renewedSinceLastTick = true
	internal var ticksSinceRenewal = 0
	internal var pendingRelease = false
	internal var releaseExplicit = false
	internal var releaseRequestedTick = -1

	val owner: String get() = spec.owner
	val mode: HiddenSwapMode get() = spec.mode
}

/**
 * The player's item-use state relevant to Hidden Swap exclusions, described
 * without Minecraft types so the predicate can be tested headlessly.
 * Shields, offhand use, eating (and drinking), and bow drawing always use
 * the visible item and are never hidden-swapped.
 */
data class ActiveItemUse(
	val usingItem: Boolean,
	val offHandUse: Boolean = false,
	val shielding: Boolean = false,
	val drawingBow: Boolean = false,
	val consuming: Boolean = false
) {
	val excluded: Boolean
		get() = usingItem && (offHandUse || shielding || drawingBow || consuming)
}

object HiddenSwapExclusions {
	fun isExcluded(use: ActiveItemUse): Boolean = use.excluded
}

/**
 * Tracks nested "act as server-held" entry so the client selection can be
 * moved to the server-held slot around an action that genuinely requires
 * the real held item and restored when the outermost action exits. Only
 * the outermost [enter] captures the slot to restore; nested entries and
 * exits are no-ops for the client field.
 */
class ActAsHeldTracker {
	private var depth = 0
	private var capturedSlot = -1

	@get:Synchronized
	val nestedDepth: Int get() = depth

	/** Returns true when this is the outermost entry and [clientSlot] was captured. */
	@Synchronized
	fun enter(clientSlot: Int): Boolean {
		if (depth == 0) capturedSlot = clientSlot
		depth++
		return depth == 1
	}

	/** Returns the slot to restore when the outermost entry exits, otherwise null. */
	@Synchronized
	fun exit(): Int? {
		if (depth == 0) return null
		depth--
		if (depth != 0) return null
		val restoreSlot = capturedSlot
		capturedSlot = -1
		return restoreSlot
	}

	@Synchronized
	fun reset() {
		depth = 0
		capturedSlot = -1
	}
}

/**
 * The shared Hidden Swap arbitration state machine, built on the existing
 * hotbar management seam and reused by every consumer (PacketMine now,
 * KillAura and Deep Swap staging later, unchanged).
 *
 * The arbiter owns no Minecraft state. Callers pass the live client
 * selected slot and the actual server-held slot (the interaction manager's
 * last reported slot) on every call and apply the returned
 * [HiddenSwapOutcome]: move the client field when asked, emit the
 * held-slot packet when the target differs from the actual server-held
 * slot, and count that actual packet. Because packet counts are computed
 * against the actual server-held slot, redundant changes cost zero packets
 * and a server correction (see [onServerCorrection]) simply resyncs the
 * belief the next transition is computed against.
 *
 * One session owns the server-held slot at a time. A hold renews while its
 * owner keeps acquiring it; going one tick without renewal starts the
 * release countdown, honoring the session's minimum hold and release
 * delay. A pulse or borrow suspends the current session (whatever its
 * priority) and resumes it on end; ending either one from a failed action
 * still resumes, because callers end it in a finally block. Suspended
 * sessions keep their captured original slot and held age, so resuming is
 * a continuation, not a fresh acquisition.
 */
class HiddenSwapArbiter(initialServerHeldSlot: Int = -1) {

	private var beliefServerHeldSlot = initialServerHeldSlot
	private var current: HiddenSwapSession? = null
	private val suspended = ArrayDeque<HiddenSwapSession>()
	private var tickCount = 0

	/** The slot the arbiter believes the server currently holds. */
	@get:Synchronized
	val serverHeldSlot: Int get() = beliefServerHeldSlot

	@get:Synchronized
	val currentSession: HiddenSwapSession? get() = current

	@get:Synchronized
	val suspendedCount: Int get() = suspended.size

	@get:Synchronized
	val currentTick: Int get() = tickCount

	@Synchronized
	fun reset() {
		beliefServerHeldSlot = -1
		current = null
		suspended.clear()
		tickCount = 0
	}

	/**
	 * Resyncs the belief from an externally observed server-held change: a
	 * server correction packet, a vanilla slot sync, a user scroll, or a
	 * legacy hotbar request. The live session is not cancelled; the next
	 * transition is computed against this slot, so a correction is answered
	 * with a single re-apply packet when the session still wants its slot.
	 */
	@Synchronized
	fun onServerCorrection(slot: Int) {
		beliefServerHeldSlot = slot
	}

	/** Alias of [onServerCorrection] for client-side slot sync observations. */
	@Synchronized
	fun onServerSlotChanged(slot: Int) {
		beliefServerHeldSlot = slot
	}

	/**
	 * Acquires (or renews, preempts, pulses, or borrows) the server-held
	 * slot for [slot], which must be a hotbar slot. [excluded] marks an
	 * action that must always use the visible item; a same-owner session is
	 * then released immediately (visible use takes precedence over the
	 * release delay) and any other acquisition is denied, emitting nothing.
	 */
	@Synchronized
	fun acquire(
		spec: HiddenSwapSpec,
		slot: Int,
		clientSelectedSlot: Int,
		actualServerHeldSlot: Int,
		excluded: Boolean = false
	): HiddenSwapOutcome {
		beliefServerHeldSlot = actualServerHeldSlot

		if (slot !in 0..8) {
			return denied(HiddenSwapReason.DeniedInvalidSlot)
		}

		if (excluded) {
			val session = current
			if (session != null && session.owner == spec.owner) {
				return releaseCurrentLocked(clientSelectedSlot, actualServerHeldSlot, HiddenSwapReason.DeniedExcluded)
			}
			return denied(HiddenSwapReason.DeniedExcluded)
		}

		return when (spec.kind) {
			HiddenSwapKind.Hold -> acquireHold(spec, slot, clientSelectedSlot, actualServerHeldSlot)
			HiddenSwapKind.Pulse,
			HiddenSwapKind.Borrow -> acquireTransient(spec, slot, clientSelectedSlot, actualServerHeldSlot)
		}
	}

	/**
	 * Ends a pulse session, resuming its suspended owner (or releasing to
	 * the pulse's release target when nothing was suspended).
	 */
	@Synchronized
	fun endPulse(owner: String, clientSelectedSlot: Int, actualServerHeldSlot: Int): HiddenSwapOutcome =
		endTransient(owner, HiddenSwapKind.Pulse, clientSelectedSlot, actualServerHeldSlot)

	/** Ends a borrow session in the same tick phase it was taken. */
	@Synchronized
	fun endBorrow(owner: String, clientSelectedSlot: Int, actualServerHeldSlot: Int): HiddenSwapOutcome =
		endTransient(owner, HiddenSwapKind.Borrow, clientSelectedSlot, actualServerHeldSlot)

	/**
	 * Requests release of the owner's hold. The release itself happens in
	 * [tick] once the minimum hold and release delay are satisfied, and a
	 * renewal before then cancels it. Returns false when the owner does not
	 * hold the slot (transient sessions end via [endPulse]/[endBorrow]).
	 */
	@Synchronized
	fun requestRelease(owner: String): Boolean {
		val session = current ?: return false
		if (session.owner != owner || session.spec.kind != HiddenSwapKind.Hold) return false
		if (!session.pendingRelease) {
			session.pendingRelease = true
			session.releaseExplicit = true
			session.releaseRequestedTick = tickCount
		} else {
			session.releaseExplicit = true
		}
		return true
	}

	/**
	 * Releases the owner's session immediately, bypassing minimum hold and
	 * release delay (used when visible item use takes over). Resumes a
	 * suspended session when one exists.
	 */
	@Synchronized
	fun releaseNow(
		owner: String,
		clientSelectedSlot: Int,
		actualServerHeldSlot: Int
	): HiddenSwapOutcome {
		beliefServerHeldSlot = actualServerHeldSlot
		val session = current ?: return denied(HiddenSwapReason.DeniedNoSession)
		if (session.owner != owner) return denied(HiddenSwapReason.DeniedWrongOwner)
		return releaseCurrentLocked(clientSelectedSlot, actualServerHeldSlot, HiddenSwapReason.Released)
	}

	/**
	 * Advances time by one tick. Holds that were not renewed since the last
	 * tick begin their release countdown; a hold whose minimum hold and
	 * release delay are both satisfied is released (or its suspended owner
	 * resumed) and the outcome describes the packet that costs.
	 */
	@Synchronized
	fun tick(clientSelectedSlot: Int, actualServerHeldSlot: Int): HiddenSwapOutcome? {
		beliefServerHeldSlot = actualServerHeldSlot
		tickCount++
		val session = current ?: return null
		session.heldTicks++

		if (session.spec.kind != HiddenSwapKind.Hold) {
			session.renewedSinceLastTick = false
			return null
		}

		val renewed = session.renewedSinceLastTick
		session.renewedSinceLastTick = false
		if (renewed) {
			session.ticksSinceRenewal = 0
			if (!session.releaseExplicit) {
				session.pendingRelease = false
				session.releaseRequestedTick = -1
			}
		} else {
			session.ticksSinceRenewal++
			if (!session.pendingRelease) {
				session.pendingRelease = true
				session.releaseRequestedTick = tickCount
			}
		}

		val releaseDue = session.pendingRelease &&
			session.heldTicks >= session.spec.minHoldTicks &&
			tickCount - session.releaseRequestedTick >= session.spec.releaseDelayTicks
		if (!releaseDue) return null

		return releaseCurrentLocked(clientSelectedSlot, actualServerHeldSlot, HiddenSwapReason.Released)
	}

	private fun acquireHold(
		spec: HiddenSwapSpec,
		slot: Int,
		clientSelectedSlot: Int,
		actualServerHeldSlot: Int
	): HiddenSwapOutcome {
		val session = current
		if (session == null) {
			val created = newSession(spec, slot, clientSelectedSlot)
			current = created
			return transitionOutcome(
				acquired = true,
				reason = HiddenSwapReason.Acquired,
				target = slot,
				actualServerHeldSlot = actualServerHeldSlot,
				clientFieldTarget = fieldTargetOnAcquire(spec.mode, slot, false, clientSelectedSlot),
				consumerModule = spec.consumerModule
			)
		}

		if (session.owner == spec.owner) {
			// Renewal, possibly retargeting the owner's own slot. The
			// captured original and held age survive; the latest spec wins.
			val previousMode = session.mode
			session.spec = spec
			session.slot = slot
			session.renewedSinceLastTick = true
			session.pendingRelease = false
			session.releaseExplicit = false
			session.releaseRequestedTick = -1
			session.ticksSinceRenewal = 0
			return transitionOutcome(
				acquired = true,
				reason = HiddenSwapReason.Renewed,
				target = slot,
				actualServerHeldSlot = actualServerHeldSlot,
				clientFieldTarget = fieldTargetOnAcquire(
					spec.mode, slot,
					previousMode == HiddenSwapMode.Visible,
					session.capturedOriginalSlot
				),
				consumerModule = spec.consumerModule
			)
		}

		if (spec.priority <= session.spec.priority) {
			return denied(HiddenSwapReason.DeniedPriority)
		}

		// Strictly higher priority preempts. The displaced session is not
		// resumed later (only pulse and borrow suspend); any sessions it
		// had suspended under a transient are abandoned with it. A visible
		// displaced session hands its captured original to the new hold.
		val captured = if (session.mode == HiddenSwapMode.Visible) session.capturedOriginalSlot else clientSelectedSlot
		val created = newSession(spec, slot, captured)
		current = created
		suspended.clear()
		return transitionOutcome(
			acquired = true,
			reason = HiddenSwapReason.Preempted,
			target = slot,
			actualServerHeldSlot = actualServerHeldSlot,
			clientFieldTarget = fieldTargetOnAcquire(spec.mode, slot, session.mode == HiddenSwapMode.Visible, captured),
			consumerModule = spec.consumerModule
		)
	}

	private fun acquireTransient(
		spec: HiddenSwapSpec,
		slot: Int,
		clientSelectedSlot: Int,
		actualServerHeldSlot: Int
	): HiddenSwapOutcome {
		val reason = if (spec.kind == HiddenSwapKind.Pulse) HiddenSwapReason.Pulsed else HiddenSwapReason.Borrowed
		val session = current
		if (session == null) {
			current = newSession(spec, slot, clientSelectedSlot)
			return transitionOutcome(
				acquired = true,
				reason = reason,
				target = slot,
				actualServerHeldSlot = actualServerHeldSlot,
				clientFieldTarget = fieldTargetOnAcquire(spec.mode, slot, false, clientSelectedSlot),
				consumerModule = spec.consumerModule
			)
		}

		if (session.owner == spec.owner) {
			// The owner's own transient (or transient over its own hold)
			// replaces its session in place; nothing is suspended, so
			// ending it releases instead of resuming the owner.
			val previousWasVisible = session.mode == HiddenSwapMode.Visible
			session.spec = spec
			session.slot = slot
			session.renewedSinceLastTick = true
			session.pendingRelease = false
			session.releaseExplicit = false
			session.releaseRequestedTick = -1
			return transitionOutcome(
				acquired = true,
				reason = reason,
				target = slot,
				actualServerHeldSlot = actualServerHeldSlot,
				clientFieldTarget = fieldTargetOnAcquire(spec.mode, slot, previousWasVisible, session.capturedOriginalSlot),
				consumerModule = spec.consumerModule
			)
		}

		// Foreign owner: suspend it (whatever the priorities) and resume
		// it when this transient ends.
		val captured = if (session.mode == HiddenSwapMode.Visible) session.capturedOriginalSlot else clientSelectedSlot
		suspended.addLast(session)
		current = newSession(spec, slot, captured)
		return transitionOutcome(
			acquired = true,
			reason = reason,
			target = slot,
			actualServerHeldSlot = actualServerHeldSlot,
			clientFieldTarget = fieldTargetOnAcquire(spec.mode, slot, session.mode == HiddenSwapMode.Visible, captured),
			consumerModule = spec.consumerModule
		)
	}

	private fun endTransient(
		owner: String,
		kind: HiddenSwapKind,
		clientSelectedSlot: Int,
		actualServerHeldSlot: Int
	): HiddenSwapOutcome {
		beliefServerHeldSlot = actualServerHeldSlot
		val session = current ?: return denied(HiddenSwapReason.DeniedNoSession)
		if (session.owner != owner || session.spec.kind != kind) {
			return denied(HiddenSwapReason.DeniedWrongOwner)
		}
		return releaseCurrentLocked(clientSelectedSlot, actualServerHeldSlot, HiddenSwapReason.Released)
	}

	private fun releaseCurrentLocked(
		clientSelectedSlot: Int,
		actualServerHeldSlot: Int,
		finalReason: HiddenSwapReason
	): HiddenSwapOutcome {
		val outgoing = current ?: return denied(HiddenSwapReason.DeniedNoSession)

		if (suspended.isNotEmpty()) {
			val resumed = suspended.removeLast()
			current = resumed
			resumed.renewedSinceLastTick = true
			resumed.pendingRelease = false
			resumed.releaseExplicit = false
			resumed.releaseRequestedTick = -1
			resumed.ticksSinceRenewal = 0
			return transitionOutcome(
				acquired = true,
				reason = HiddenSwapReason.Resumed,
				target = resumed.slot,
				actualServerHeldSlot = actualServerHeldSlot,
				clientFieldTarget = fieldTargetOnResume(outgoing, resumed),
				consumerModule = outgoing.spec.consumerModule
			)
		}

		current = null
		val target = releaseTarget(outgoing, clientSelectedSlot)
		return transitionOutcome(
			acquired = false,
			reason = finalReason,
			target = target,
			actualServerHeldSlot = actualServerHeldSlot,
			clientFieldTarget = if (outgoing.mode == HiddenSwapMode.Visible) outgoing.capturedOriginalSlot else null,
			consumerModule = outgoing.spec.consumerModule
		)
	}

	private fun newSession(spec: HiddenSwapSpec, slot: Int, capturedOriginalSlot: Int): HiddenSwapSession =
		HiddenSwapSession(spec, slot, capturedOriginalSlot).apply { renewedSinceLastTick = true }

	/** Silent release goes to the live client slot; visible to the captured original. */
	private fun releaseTarget(session: HiddenSwapSession, clientSelectedSlot: Int): Int =
		if (session.mode == HiddenSwapMode.Visible) session.capturedOriginalSlot else clientSelectedSlot

	private fun fieldTargetOnAcquire(
		mode: HiddenSwapMode,
		slot: Int,
		previousWasVisible: Boolean,
		captured: Int
	): Int? = when {
		mode == HiddenSwapMode.Visible -> slot
		previousWasVisible -> captured
		else -> null
	}

	private fun fieldTargetOnResume(outgoing: HiddenSwapSession, resumed: HiddenSwapSession): Int? = when {
		resumed.mode == HiddenSwapMode.Visible -> resumed.slot
		outgoing.mode == HiddenSwapMode.Visible -> outgoing.capturedOriginalSlot
		else -> null
	}

	private fun transitionOutcome(
		acquired: Boolean,
		reason: HiddenSwapReason,
		target: Int,
		actualServerHeldSlot: Int,
		clientFieldTarget: Int?,
		consumerModule: String?
	): HiddenSwapOutcome {
		val packets = if (target != actualServerHeldSlot) 1 else 0
		beliefServerHeldSlot = target
		return HiddenSwapOutcome(
			acquired = acquired,
			reason = reason,
			serverTargetSlot = target,
			packets = packets,
			clientFieldTargetSlot = clientFieldTarget,
			sessionActiveAfter = current != null,
			consumerModule = consumerModule
		)
	}

	private fun denied(reason: HiddenSwapReason): HiddenSwapOutcome = HiddenSwapOutcome(
		acquired = false,
		reason = reason,
		serverTargetSlot = null,
		packets = 0,
		clientFieldTargetSlot = null,
		sessionActiveAfter = current != null,
		consumerModule = null
	)
}
