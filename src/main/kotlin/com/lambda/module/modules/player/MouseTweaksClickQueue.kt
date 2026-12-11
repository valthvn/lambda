/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * Native MouseTweaks packet coalescing (the 2b2t deviation from upstream
 * MouseTweaks described in the module documentation).
 */

package com.lambda.module.modules.player

/**
 * Per-tick click coalescing for native MouseTweaks drag and wheel clicks.
 *
 * Mouse events can arrive many times per client tick (once per frame at high
 * FPS, once per entered slot while dragging), and the reference emits one
 * click per event immediately, which bursts far beyond a Packet Budget
 * during a long drag. Instead, every event's clicks are enqueued here as one
 * batch and drained under a per-tick allowance (the module's Packet Budget
 * setting): [advanceTick] refills the allowance once per tick and [drain]
 * spends it.
 *
 * Batches are kept whole whenever they fit in the remaining allowance, so a
 * merge pair or a wheel push/pull transaction is not split across ticks; a
 * single batch larger than the whole allowance is split at the allowance
 * boundary because it cannot be sent any other way. Queued clicks are never
 * dropped by the queue itself — the final movement of a drag or wheel
 * gesture drains over the following ticks — they are only discarded when the
 * caller clears the queue because the screen (or module) went away and the
 * clicks can no longer be executed safely.
 */
class MouseTweaksClickQueue {
	// Each batch holds expanded single clicks (times == 1), in click order.
	private val batches = ArrayDeque<List<MouseTweaksClick>>()
	private var allowanceLeft = 0

	/** Number of clicks still waiting to be sent. */
	val pendingClickCount: Int
		get() = batches.sumOf { it.size }

	/** Enqueues one event's clicks as a batch, expanding multi-click entries. */
	fun enqueue(clicks: List<MouseTweaksClick>) {
		if (clicks.isEmpty()) return
		val expanded = clicks.flatMap { click ->
			List(click.times.coerceAtLeast(1)) { click.copy(times = 1) }
		}
		if (expanded.isNotEmpty()) batches.addLast(expanded)
	}

	/** Refills the per-tick allowance; called once per client tick. */
	fun advanceTick(maxClicksPerTick: Int) {
		allowanceLeft = maxClicksPerTick.coerceAtLeast(0)
	}

	/**
	 * Takes up to the remaining allowance of clicks, in enqueue order,
	 * keeping batches whole unless the head batch alone exceeds the allowance.
	 */
	fun drain(): List<MouseTweaksClick> {
		if (allowanceLeft <= 0 || batches.isEmpty()) return emptyList()

		val drained = mutableListOf<MouseTweaksClick>()
		while (batches.isNotEmpty() && allowanceLeft > 0) {
			val batch = batches.first()

			if (batch.size > allowanceLeft) {
				// Keep the batch whole for the next tick, unless nothing has
				// been drained yet and the batch alone exceeds a full tick's
				// allowance, in which case it has to be split.
				if (drained.isNotEmpty()) break

				val taken = batch.take(allowanceLeft)
				drained.addAll(taken)
				allowanceLeft -= taken.size
				val remainder = batch.drop(taken.size)
				if (remainder.isEmpty()) {
					batches.removeFirst()
				} else {
					batches[0] = remainder
				}
				break
			}

			drained.addAll(batch)
			allowanceLeft -= batch.size
			batches.removeFirst()
		}

		return drained
	}

	/** Drops every queued click and the remaining allowance (screen closed, module disabled). */
	fun clear() {
		batches.clear()
		allowanceLeft = 0
	}
}
