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

package com.lambda.interaction.manager.managers.hotbar

import com.lambda.config.blocks.HotbarConfig.SwapMode
import com.lambda.context.AutomatedSafeContext
import com.lambda.context.SafeContext
import com.lambda.event.Event
import com.lambda.event.events.ConnectionEvent
import com.lambda.event.events.InventoryEvent
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.event.listener.UnsafeListener.Companion.listenUnsafe
import com.lambda.interaction.manager.Manager
import com.lambda.interaction.manager.managers.hotbar.HotbarManager.activeRequest
import com.lambda.interaction.manager.managers.hotbar.HotbarManager.setActiveRequest
import com.lambda.interaction.manager.managers.hotbar.HotbarManager.setActiveSlot
import com.lambda.network.OutboundPacketCounter
import com.lambda.threading.runSafe
import net.minecraft.client.network.ClientPlayerEntity
import net.minecraft.item.ItemStack

/**
 * Manager responsible for handling the current selected hotbar index. It can be accessed from anywhere through a
 * [HotbarRequest]
 *
 * If requested with a [HotbarRequest] that has [HotbarRequest.keepTicks]
 * set to 0, assuming the request is accepted, the manager will only swap for the duration of the current [tickStage].
 * After which, the manager will end the request and swap back to the player's selected slot.
 *
 * Requests carrying a [HiddenSwapSpec] instead go through the shared
 * [HiddenSwapArbiter] in this layer (see the ticket 03 notes on
 * [handleHiddenSwapRequest]): in silent mode only the server-held slot
 * changes via held-slot packets, while the client selected slot field, the
 * hotbar rendering, and the first-person hand stay with the player's own
 * selection. The [activeSlot] fake applied by the player inventory mixin
 * (which makes the main-hand stack read as the server-held stack for
 * simulation) is only in effect inside a tick-stage window; between stages
 * it is cleared without a packet, so the server keeps the session slot
 * while rendering reads the player's real selection again.
 */
object HotbarManager : Manager<HotbarRequest>(1) {
	private var activeRequest: HotbarRequest? = null
	@JvmStatic var activeSlot: Int = -1
	private var activeRequestStage: Event? = null

	private val hiddenSwapArbiter = HiddenSwapArbiter()
	private val actAsHeldTracker = ActAsHeldTracker()

	/** The live Hidden Swap session, if any consumer currently holds one. */
	val hiddenSwapSession: HiddenSwapSession? get() = hiddenSwapArbiter.currentSession

	fun isHiddenSwapSessionActive(spec: HiddenSwapSpec, slot: Int, minHeldTicks: Int = 0): Boolean {
		val session = hiddenSwapArbiter.currentSession ?: return false
		return session.owner == spec.owner && session.slot == slot && session.heldTicks >= minHeldTicks
	}

	val serverSlot get() = runSafe {
		interaction.lastSelectedSlot
	} ?: -1
	//ToDo: something to manage stacks so the hotbar manager is strictly index based
	private var previousStack: ItemStack? = null
	private var swappedTicks = 0

	private var swapsThisTick = 0
	private var maxSwapsThisTick = 0
	private var swapDelay = 0

	override fun load(): String {
		super.load()

        listen<TickEvent.Post>({ Int.MIN_VALUE }) {
            swapsThisTick = 0
            if (swapDelay > 0) swapDelay--

			val currentStack = player.mainHandStack
			if (previousStack != currentStack) swappedTicks = 1
			else swappedTicks++
			previousStack = currentStack

			val activeInfo = activeRequest ?: return@listen
			// A legacy request may coexist with a Hidden Swap session whose
			// stage window owns activeSlot between stages; its keep ticks
			// must still expire instead of wedging on the slot mismatch.
			if (activeInfo.slot == activeSlot) activeInfo.swapPauseAge = swappedTicks
			activeInfo.activeRequestAge++
			activeInfo.keepTicks--
		}

		listen<TickEvent.Post>({ Int.MIN_VALUE }) {
			tickHiddenSwap()
		}

		// Resync the arbiter belief from every observed server-held change:
		// slot syncs this client emits (including deduped no-ops, which the
		// vanilla sync never sends a packet for) and corrections the server
		// forces. Belief only; the session reapplies on its next window.
		listenUnsafe<InventoryEvent.HotbarSlot.Update> { event ->
			hiddenSwapArbiter.onServerSlotChanged(event.slot)
		}
		listenUnsafe<InventoryEvent.HotbarSlot.Sync> { event ->
			hiddenSwapArbiter.onServerCorrection(event.slot)
		}
		listenUnsafe<ConnectionEvent.Disconnect> {
			resetHiddenSwap()
		}

		return "Loaded Hotbar Manager"
	}

	override fun SafeContext.onOpen() {
		// A Hidden Swap session owns the stage window: re-apply its slot as
		// the simulated main hand for this stage (packet only if the server
		// does not already hold it) and skip the legacy re-apply.
		if (hiddenSwapArbiter.currentSession != null) {
			applyHiddenSwapWindow()
			return
		}
		if (activeRequest != null) setActiveSlot()
	}

	override fun SafeContext.onClose() {
		if (hiddenSwapArbiter.currentSession != null) {
			// End of the stage window: drop the simulated main hand without
			// a packet. The server keeps the session slot; rendering reads
			// the player's real selected slot again until the next stage.
			activeSlot = -1
			return
		}
		checkResetSwap()
	}

	/**
	 * If the [activeRequest] is not null, being kept, and the [request]'s slot matches the [activeSlot], the
	 * [request]'s swapPauseAge is set to the swapped ticks and the request is denied. Otherwise, the active
	 * request is set and it attempts to set the active slot.
	 *
	 * @see setActiveRequest
	 * @see setActiveSlot
	 */
	override fun AutomatedSafeContext.handleRequest(request: HotbarRequest) {
		if (request.slot !in 0..8) return
		request.hiddenSwapSpec?.let { spec ->
			handleHiddenSwapRequest(request, spec)
			return
		}
		if (request.nowOrNothing && tickStage !in hotbarConfig.tickStageMask) return

		activeRequest?.let { active ->
			if (active.activeRequestAge <= 0 && active.keepTicks > 0) {
				if (activeSlot == request.slot) request.swapPauseAge = swappedTicks
				return
			}
		}

		setActiveRequest(request)
		if (!setActiveSlot() && request.nowOrNothing) {
			activeRequest = null
			activeSlot = -1
		}
	}

	/**
	 * Routes a Hidden Swap request through the shared arbitration: the
	 * arbiter decides acquisition against the live client slot and the
	 * actual server-held slot (with shield/offhand/eating/bow exclusions),
	 * and the outcome is applied through [applyHiddenSwapOutcome]. An
	 * acquired session supersedes any legacy request the manager was
	 * keeping; a denied request (priority, exclusion, wrong stage) emits
	 * nothing beyond the arbiter's release restore when the requesting
	 * owner itself had to give the visible item back.
	 */
	private fun AutomatedSafeContext.handleHiddenSwapRequest(request: HotbarRequest, spec: HiddenSwapSpec) {
		if (request.nowOrNothing && tickStage !in hotbarConfig.tickStageMask) return

		val outcome = hiddenSwapArbiter.acquire(
			spec = spec,
			slot = request.slot,
			clientSelectedSlot = player.inventory.selectedSlot,
			actualServerHeldSlot = serverSlot,
			excluded = PlayerHiddenSwapExclusions.isExcluded(player)
		)

		if (outcome.acquired) {
			activeRequest = null
			activeSlot = -1
			request.swapPauseAge = swappedTicks
		}

		applyHiddenSwapOutcome(outcome)
	}

	private fun SafeContext.tickHiddenSwap() {
		val outcome = hiddenSwapArbiter.tick(
			clientSelectedSlot = player.inventory.selectedSlot,
			actualServerHeldSlot = serverSlot
		) ?: return
		applyHiddenSwapOutcome(outcome)
	}

	/** Re-applies the live session inside a stage window (see [onOpen]). */
	private fun SafeContext.applyHiddenSwapWindow() {
		val session = hiddenSwapArbiter.currentSession ?: return
		activeSlot = session.slot
		emitHiddenSwapTarget(session.slot, session.spec.consumerModule)
	}

	/**
	 * Applies one arbitration outcome: moves the client selected-slot field
	 * only when the outcome asks for it (visible transitions), then makes
	 * the server-held slot the target. While a session stays active the
	 * target is also the simulated main hand for the rest of the stage
	 * window; on release the simulated main hand is dropped first so the
	 * emitted sync reads the restored client slot.
	 */
	private fun SafeContext.applyHiddenSwapOutcome(outcome: HiddenSwapOutcome) {
		outcome.clientFieldTargetSlot?.let { player.inventory.selectedSlot = it }
		val target = outcome.serverTargetSlot ?: return
		activeSlot = if (outcome.sessionActiveAfter) target else -1
		emitHiddenSwapTarget(target, outcome.consumerModule)
	}

	/**
	 * Emits the held-slot packet for [target] through the vanilla sync,
	 * which itself dedupes against the last reported slot; the packet is
	 * only counted when the actual server-held slot changed, so zero, one,
	 * and two packet cases all report truthfully against the consumer's
	 * Packet Budget. The packet is already counted globally (and under an
	 * active measurement) by the packet budget handler, so it is recorded
	 * under [consumerModule] explicitly only when no measurement for that
	 * module is active, matching the tool transfer accounting.
	 */
	private fun SafeContext.emitHiddenSwapTarget(target: Int, consumerModule: String?) {
		val before = serverSlot
		if (before == target) return
		interaction.syncSelectedSlot()
		if (serverSlot == before) return
		val counter = OutboundPacketCounter.shared
		if (consumerModule != null && counter.activeModule != consumerModule) {
			counter.record(consumerModule)
		}
		hiddenSwapArbiter.onServerSlotChanged(serverSlot)
	}

	private fun resetHiddenSwap() {
		hiddenSwapArbiter.reset()
		actAsHeldTracker.reset()
		activeSlot = -1
	}

	/**
	 * Runs [action] as a pulse: transiently takes the server-held slot for
	 * [slot] (suspending any foreign session), and resumes that session in
	 * a finally block so a failed action emits nothing beyond the action
	 * and its restore. Returns null without running [action] when the pulse
	 * is denied (invalid slot, or an excluded visible item use).
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun <T> withHiddenSwapPulse(spec: HiddenSwapSpec, slot: Int, action: () -> T): T? =
		withHiddenSwapTransient(spec, slot, HiddenSwapKind.Pulse, hiddenSwapArbiter::endPulse, action)

	/**
	 * Runs [action] as a borrow: covers an instantaneous action on [slot]
	 * and returns the slot in the same tick phase. Like
	 * [withHiddenSwapPulse], the restore runs in a finally block, so a
	 * failed action emits nothing beyond the action and its restore.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun <T> withHiddenSwapBorrow(spec: HiddenSwapSpec, slot: Int, action: () -> T): T? =
		withHiddenSwapTransient(spec, slot, HiddenSwapKind.Borrow, hiddenSwapArbiter::endBorrow, action)

	private context(automatedSafeContext: AutomatedSafeContext)
	fun <T> withHiddenSwapTransient(
		spec: HiddenSwapSpec,
		slot: Int,
		kind: HiddenSwapKind,
		endTransient: (owner: String, clientSelectedSlot: Int, actualServerHeldSlot: Int) -> HiddenSwapOutcome,
		action: () -> T
	): T? {
		val outcome = hiddenSwapArbiter.acquire(
			spec = spec.copy(kind = kind),
			slot = slot,
			clientSelectedSlot = automatedSafeContext.player.inventory.selectedSlot,
			actualServerHeldSlot = serverSlot,
			excluded = PlayerHiddenSwapExclusions.isExcluded(automatedSafeContext.player)
		)
		automatedSafeContext.applyHiddenSwapOutcome(outcome)
		if (!outcome.acquired) return null
		return try {
			action()
		} finally {
			val endOutcome = endTransient(
				spec.owner,
				automatedSafeContext.player.inventory.selectedSlot,
				serverSlot
			)
			automatedSafeContext.applyHiddenSwapOutcome(endOutcome)
		}
	}

	/**
	 * The narrow transient act-as-held exception: moves the client
	 * selected slot to the server-held session slot around [action] (for
	 * code paths that read the selected-slot field directly instead of the
	 * simulated main hand) and restores it immediately afterwards.
	 * Nested-safe through [ActAsHeldTracker]. Outside a Hidden Swap session
	 * this is a plain call.
	 */
	fun <T> withActAsHeld(player: ClientPlayerEntity, action: () -> T): T {
		val session = hiddenSwapArbiter.currentSession ?: return action()
		return withActAsHeldServerSlot(player, session.slot, action)
	}

	fun <T> withActAsHeldServerSlot(player: ClientPlayerEntity, serverHeldSlot: Int, action: () -> T): T {
		if (serverHeldSlot !in 0..8) return action()
		val outermost = actAsHeldTracker.enter(player.inventory.selectedSlot)
		if (outermost) player.inventory.selectedSlot = serverHeldSlot
		return try {
			action()
		} finally {
			actAsHeldTracker.exit()?.let { player.inventory.selectedSlot = it }
		}
	}

	private fun AutomatedSafeContext.setActiveRequest(request: HotbarRequest) {
		maxSwapsThisTick = hotbarConfig.swapsPerTick
		activeRequest = request
		activeRequestStage = tickStage
	}

	/**
	 * Sets the [activeSlot]. This also calls syncSelectedSlot to
	 * update the server to keep predictability.
	 *
	 * @see net.minecraft.client.network.ClientPlayerInteractionManager.syncSelectedSlot
	 */
	private fun SafeContext.setActiveSlot(): Boolean {
		activeRequest?.let { activeRequest ->
			if (serverSlot != activeRequest.slot) {
				if (tickStage !in activeRequest.hotbarConfig.tickStageMask) return false
				if (swapsThisTick + 1 > maxSwapsThisTick || swapDelay > 0) return false
				swapsThisTick++
				swappedTicks = 0
				swapDelay = activeRequest.hotbarConfig.swapDelay
			} else activeRequest.swapPauseAge = swappedTicks
			if (activeRequest.slot == activeSlot) return true
			activeSlot = activeRequest.slot
			if (activeRequest.hotbarConfig.swapMode == SwapMode.Permanent)
				player.inventory.selectedSlot = activeRequest.slot
			interaction.syncSelectedSlot()
		}
		return true
	}

	/**
	 * Called after every [tickStage] closes. This method checks if the current [activeRequest] should be stopped.
	 * This action is counted as another swap, so the conditions for a regular swap must be met. If the requests
	 * [com.lambda.config.blocks.HotbarConfig.tickStageMask] does not contain the current tick stage, no actions can be performed.
	 *
	 * @see net.minecraft.client.network.ClientPlayerInteractionManager.syncSelectedSlot
	 */
	private fun SafeContext.checkResetSwap() {
		activeRequest?.let { active ->
			if (active.keepTicks <= 0) {
				if (active.keepTicks == 0 && tickStage != activeRequestStage) return
				if (active.hotbarConfig.swapMode == SwapMode.Permanent) {
					activeRequest = null
					activeSlot = -1
					return
				}
				val canStopSwap = swapsThisTick < maxSwapsThisTick
				if (tickStage in active.hotbarConfig.tickStageMask && canStopSwap) {
					val prevSlot = activeSlot
					activeRequest = null
					activeSlot = -1
					interaction.syncSelectedSlot()
					if (serverSlot != prevSlot) swapsThisTick++
				}
			}
		}
	}
}
