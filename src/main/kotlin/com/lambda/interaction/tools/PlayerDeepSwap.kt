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

import com.lambda.context.AutomatedSafeContext
import com.lambda.context.SafeContext
import com.lambda.interaction.manager.managers.inventory.inventoryRequest
import com.lambda.network.OutboundPacketCounter
import com.lambda.util.player.MovementUtils.update
import com.lambda.util.player.SlotUtils.inventorySlots
import net.minecraft.client.gui.DrawContext
import net.minecraft.client.input.Input
import net.minecraft.item.ItemStack
import net.minecraft.util.PlayerInput

/**
 * The Minecraft-facing Deep Swap staging service used by PacketMine:
 * real container SWAP clicks moving a main-inventory Tool Search winner
 * into a hotbar slot, gated by the one-tick Grim input settle (local
 * input zeroed for exactly one tick, evaluated against the last input
 * sent to the server, with edge and owed-jump vetoes) and budgeted one
 * click per action window. No click is armed or emitted while a
 * non-player container menu is open or the cursor carries an item:
 * pending actions defer until both clear, and a stage whose home
 * stack changed while deferred is dropped rather than staged.
 * Sessions are bounded (see
 * [DeepSwapSessionRegistry]); restoring a session swaps the tool back
 * to its home slot and returns the displaced stack to the hotbar slot
 * it was parked from. While a session is live the hotbar HUD masks the
 * displaced stack over the staged slot, except the client-selected
 * slot, which always shows the real stack. Every click is attributed
 * to the issuing module's Packet Budget, like the Tool Search transfer
 * clicks in [PlayerToolSearch].
 *
 * The module registers the event listeners that drive this service:
 * input zeroing on movement input updates, pending-click execution
 * after the input stage of a tick, tick-end housekeeping, and HUD
 * masking. This object itself only holds state and performs clicks.
 */
object PlayerDeepSwap {

	private sealed interface PendingAction {
		val consumerModule: String
	}

	private data class StageAction(
		val choice: PlayerToolSearch.ToolChoice,
		val targetHotbarSlot: Int,
		override val consumerModule: String
	) : PendingAction

	private data class RestoreAction(
		val session: DeepSwapSession,
		override val consumerModule: String
	) : PendingAction

	/** The bounded live staging sessions. */
	val registry = DeepSwapSessionRegistry()

	private val gate = InputSettleGate()
	private val budget = ActionWindowClickBudget()
	private val pending = ArrayDeque<PendingAction>()

	/** Hotbar fill hiding a staged tool whose displaced stack was empty. */
	private const val MASK_FILL_COLOR = 0xFF1B1B1B.toInt()

	val sessions: List<DeepSwapSession> get() = registry.sessions

	fun sessionForHomeSlot(toolHomeSlot: Int): DeepSwapSession? = registry.sessionForHomeSlot(toolHomeSlot)

	fun hasPendingStageFor(toolHomeSlot: Int): Boolean =
		pending.filterIsInstance<StageAction>().any { it.choice.candidate.slotIndex == toolHomeSlot }

	fun snapshotOf(input: PlayerInput): SentInput = SentInput(
		forward = input.forward(),
		backward = input.backward(),
		left = input.left(),
		right = input.right(),
		jump = input.jump(),
		sneak = input.sneak(),
		sprint = input.sprint()
	)

	/**
	 * The settle vetoes for the live player state: a jump the player is
	 * owed (jump held in this tick's input) and standing at a block edge
	 * while sneaking or moving (the sneak guarding that edge must not
	 * be zeroed away).
	 */
	context(safeContext: SafeContext)
	fun vetoes(): SettleVetoes {
		val player = safeContext.player
		val input = player.input.playerInput
		val jumpOwed = input.jump()
		val inputting = input.forward() || input.backward() || input.left() || input.right()
		val atEdge = player.isOnGround && (input.sneak() || inputting) && isNearSupportEdge()
		return SettleVetoes(jumpOwed = jumpOwed, atEdge = atEdge)
	}

	context(safeContext: SafeContext)
	private fun isNearSupportEdge(): Boolean {
		val player = safeContext.player
		val support = player.blockPos.down()
		if (safeContext.world.getBlockState(support).isAir) return false
		val box = player.boundingBox
		val distToEdge = minOf(
			box.minX - support.x,
			(support.x + 1) - box.maxX,
			box.minZ - support.z,
			(support.z + 1) - box.maxZ
		)
		return distToEdge < EDGE_THRESHOLD
	}

	/**
	 * Queues a staging click for [choice] into [targetHotbarSlot]. When
	 * the bounded sessions are full, a restore of the weakest session
	 * is queued ahead of the stage so the bound holds. Returns false
	 * when the same tool is already staged or already queued.
	 */
	context(safeContext: SafeContext)
	fun queueStage(
		choice: PlayerToolSearch.ToolChoice,
		targetHotbarSlot: Int,
		consumerModule: String
	): Boolean {
		val homeSlot = choice.candidate.slotIndex
		if (registry.sessionForHomeSlot(homeSlot) != null || hasPendingStageFor(homeSlot)) {
			pumpSettle()
			return false
		}
		if (registry.size >= DeepSwapSessionRegistry.MAX_SESSIONS) {
			registry.weakestSession()?.let { weakest ->
				if (pending.filterIsInstance<RestoreAction>().none { it.session.hotbarSlot == weakest.hotbarSlot }) {
					pending.addLast(RestoreAction(weakest, consumerModule))
				}
			}
		}
		pending.addLast(StageAction(choice, targetHotbarSlot, consumerModule))
		pumpSettle()
		return true
	}

	/** Queues the restore click for [session], unless one is already pending. */
	context(safeContext: SafeContext)
	fun queueRestore(session: DeepSwapSession, consumerModule: String) {
		if (pending.filterIsInstance<RestoreAction>().any { it.session.hotbarSlot == session.hotbarSlot }) return
		pending.addLast(RestoreAction(session, consumerModule))
		pumpSettle()
	}

	/** Queues restore clicks for every live session. */
	context(safeContext: SafeContext)
	fun queueRestoreAll(consumerModule: String) {
		registry.sessions.forEach { queueRestore(it, consumerModule) }
	}

	/** Arms the settle for the next input tick when a click is pending. */
	context(safeContext: SafeContext)
	fun pumpSettle() {
		if (pending.isEmpty()) return
		if (stagingBlocked()) return
		gate.requestSettle(vetoes())
	}

	/**
	 * Whether a staging click must not be armed or emitted right now:
	 * a non-player container menu (chest, shulker, ...) is the current
	 * screen handler, so a click could land in that menu's slot space,
	 * or the cursor carries an item, so a click could corrupt an
	 * in-progress drag. Pending actions stay queued and resume once
	 * neither condition holds; KillAura additionally pauses attacking
	 * itself while the cursor carries an item (ticket 06).
	 */
	context(safeContext: SafeContext)
	private fun stagingBlocked(): Boolean {
		val player = safeContext.player
		return player.currentScreenHandler !== player.playerScreenHandler ||
			!player.currentScreenHandler.cursorStack.isEmpty
	}

	/**
	 * Zeroes the local input for this tick when the settle is armed.
	 * The vetoes are evaluated against this tick's input before it is
	 * zeroed (zeroing would hide a held jump or the edge sneakguard);
	 * a veto here disarms instead of zeroing. The next input packet
	 * sent to the server is then movement-clean, and evaluated against
	 * the last input sent at click time.
	 */
	context(safeContext: SafeContext)
	fun onInputUpdate(input: Input) {
		if (!gate.settleArmed) return
		if (stagingBlocked()) {
			gate.cancelArmed()
			return
		}
		if (vetoes().vetoed) {
			gate.cancelArmed()
			return
		}
		if (gate.consumeArmedForInputTick()) {
			input.update(0.0, 0.0, jump = false, sneak = false, sprint = false)
		}
	}

	/**
	 * Emits at most one pending click, and only on the movement-clean
	 * tick the settle produced: the last input sent to the server must
	 * be clean and no veto may apply. A failed inventory submit leaves
	 * the action queued for the next settle window.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun executePendingClick() {
		if (pending.isEmpty()) return
		if (stagingBlocked()) return
		if (!gate.isClickAllowed(snapshotOf(automatedSafeContext.player.lastPlayerInput), vetoes())) return

		budget.beginWindow()
		if (!budget.tryConsume()) return

		when (val action = pending.first()) {
			is StageAction -> executeStage(action)
			is RestoreAction -> executeRestore(action)
		}
	}

	context(automatedSafeContext: AutomatedSafeContext)
	private fun executeStage(action: StageAction): Boolean {
		val player = automatedSafeContext.player
		val homeSlot = action.choice.candidate.slotIndex
		val homeStack = player.inventory.mainStacks.getOrNull(homeSlot)
		if (homeStack == null || homeStack.isEmpty ||
			!ItemStack.areEqual(homeStack, action.choice.stack)
		) {
			// The tool left its home slot while queued, or a different
			// stack took its place (for example moved by hand while a
			// screen was open, deferring this click past a drag); drop
			// the stage instead of staging the wrong stack.
			pending.removeFirst()
			return false
		}
		val screenSlotId = player.inventorySlots.getOrNull(homeSlot - 9)?.id ?: return false
		val displacedWasEmpty = player.inventory.mainStacks.getOrNull(action.targetHotbarSlot)?.isEmpty ?: true

		val request = automatedSafeContext.inventoryRequest {
			swapWithHotbar(screenSlotId, action.targetHotbarSlot)
		}
		if (!request.submit(false).done) return false

		val session = DeepSwapSession(
			hotbarSlot = action.targetHotbarSlot,
			toolHomeSlot = homeSlot,
			displacedWasEmpty = displacedWasEmpty,
			candidate = action.choice.candidate
		)
		registry.add(session).evicted?.let { evicted ->
			// Safety net for the bound: a session evicted at execution
			// time still gets its displaced stack restored.
			pending.addLast(RestoreAction(evicted, action.consumerModule))
		}
		recordClick(action.consumerModule)
		gate.onClickExecuted()
		pending.removeFirst()
		return true
	}

	context(automatedSafeContext: AutomatedSafeContext)
	private fun executeRestore(action: RestoreAction): Boolean {
		val player = automatedSafeContext.player
		val session = action.session
		val stagedStack = player.inventory.mainStacks.getOrNull(session.hotbarSlot)
		if (stagedStack == null || stagedStack.isEmpty) {
			// The staged tool is gone (moved by hand); drop the stale session.
			registry.remove(session.hotbarSlot)
			pending.removeFirst()
			return false
		}
		val restoreSlot = session.restoreHomeSlot { slot ->
			player.inventory.mainStacks.getOrNull(slot)?.isEmpty ?: true
		}
		val screenSlotId = player.inventorySlots.getOrNull(restoreSlot - 9)?.id ?: return false

		val request = automatedSafeContext.inventoryRequest {
			swapWithHotbar(screenSlotId, session.hotbarSlot)
		}
		if (!request.submit(false).done) return false

		registry.remove(session.hotbarSlot)
		recordClick(action.consumerModule)
		gate.onClickExecuted()
		pending.removeFirst()
		return true
	}

	/**
	 * Counts one emitted click packet under [consumerModule] at the
	 * outbound packet seam, unless a measurement for that module is
	 * active (in which case the global handler already counted it).
	 */
	private fun recordClick(consumerModule: String) {
		val counter = OutboundPacketCounter.shared
		if (counter.activeModule != consumerModule) {
			counter.record(consumerModule)
		}
	}

	/** Ends the client tick for the settle gate (clean window and cooldown). */
	fun onTickEnd() {
		gate.onTickEnd()
	}

	/** Drops all staging state (disconnect: the server resends the inventory). */
	fun resetAll() {
		registry.clear()
		pending.clear()
		gate.reset()
		budget.reset()
	}

	/**
	 * Masks the displaced stack over each staged hotbar slot in the
	 * hotbar HUD only, except the client-selected slot, which always
	 * shows the real stack. Slots whose displaced stack was empty are
	 * blanked. The coordinates match the vanilla hotbar item layout:
	 * items are 16px sprites at centre − 90 + slot·20 + 2, height − 19.
	 */
	context(safeContext: SafeContext)
	fun renderHudMask(context: DrawContext) {
		val player = safeContext.player
		val mc = safeContext.mc
		if (registry.size == 0 || mc.currentScreen != null) return
		val selectedSlot = player.inventory.selectedSlot
		for (session in registry.sessions) {
			if (session.hotbarSlot == selectedSlot) continue
			val x = context.scaledWindowWidth / 2 - 90 + session.hotbarSlot * 20 + 2
			val y = context.scaledWindowHeight - 19
			val displaced = player.inventory.mainStacks.getOrNull(session.toolHomeSlot)
			if (displaced == null || displaced.isEmpty) {
				context.fill(x, y, x + 16, y + 16, MASK_FILL_COLOR)
			} else {
				context.drawItem(displaced, x, y)
				context.drawStackOverlay(mc.textRenderer, displaced, x, y)
			}
		}
	}

	private const val EDGE_THRESHOLD = 0.25
}
