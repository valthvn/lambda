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

import com.lambda.context.AutomatedSafeContext
import com.lambda.interaction.manager.managers.hotbar.HotbarManager
import com.lambda.interaction.manager.managers.inventory.inventoryRequest
import com.lambda.network.OutboundPacketCounter
import com.lambda.util.BlockUtils.calcItemBlockBreakingDelta
import com.lambda.util.BlockUtils.canHarvest
import com.lambda.util.EnchantmentUtils.getEnchantment
import com.lambda.util.item.ItemUtils
import com.lambda.util.player.SlotUtils.inventorySlots
import net.minecraft.block.BlockState
import net.minecraft.enchantment.Enchantments
import net.minecraft.item.ItemStack
import net.minecraft.util.math.BlockPos

/**
 * The Minecraft-facing side of the shared Tool Search service: builds
 * [ToolCandidate]s from the player's 36 main-inventory stacks, ranks them
 * with [ToolSearch], and transfers a winning main-inventory candidate into
 * the hotbar through the existing inventory manager.
 *
 * Only `player.inventory.mainStacks` (slots 0..35) are ever read. The
 * offhand stack, ender chest contents, and the contents inside shulker
 * boxes are never searched: a pickaxe inside a shulker box item in the
 * main inventory is a nested stack, not a main stack, so it cannot win.
 *
 * Transferring into the hotbar is a single vanilla SWAP container click
 * through the inventory manager, so the displaced hotbar stack lands in
 * the candidate's home slot and the click stays inside the existing
 * packet-limit handling. Once the tool is in the hotbar, the shared
 * Hidden Swap arbitration in the hotbar manager holds it as the
 * server-held slot. Deep Swap staging (settle-gated clicks, bounded
 * sessions, restoring the displaced stack afterwards) lives in
 * [PlayerDeepSwap]; this service only ranks and finds candidates.
 *
 * The weapon side ranks the same 36 slots by a caller-supplied damage
 * score ([WeaponSearch]): KillAura's damage modes supply the score, a
 * main-inventory winner is Deep Swap staged through the same staging
 * service, and the shared Hidden Swap arbitration then holds the staged
 * or hotbar weapon as the server-held slot.
 */
object PlayerToolSearch {

	/** A candidate stack together with its ranking descriptor. */
	data class ToolChoice(val stack: ItemStack, val candidate: ToolCandidate)

	/** A weapon stack together with its damage-score ranking descriptor. */
	data class WeaponChoice(val stack: ItemStack, val candidate: WeaponCandidate)

	enum class StageResult {
		/** The transfer click was issued this call; the caller should defer its action this tick. */
		STAGED,

		/** The same transfer is already in flight; the caller should defer its action this tick. */

		PENDING,

		/** No transfer happened (already in the hotbar, or the click was rejected); the caller may proceed normally. */
		FAILED
	}

	private val transferGuard = ToolTransferGuard()

	/** The silk touch constraint implied by the current break settings. */
	context(automatedSafeContext: AutomatedSafeContext)
	fun silkTouchConstraint(): SilkTouchConstraint =
		SilkTouchConstraint.fromSettings(automatedSafeContext.breakConfig.forceSilkTouch, automatedSafeContext.breakConfig.avoidSilkTouch)

	/**
	 * Builds the ranking descriptor for one stack against [state] at [pos].
	 * The speed is the block-breaking delta, which already includes the
	 * efficiency bonus, so efficiency needs no separate ranking key.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun candidateFor(stack: ItemStack, slotIndex: Int, state: BlockState, pos: BlockPos): ToolCandidate =
		ToolCandidate(
			slotIndex = slotIndex,
			harvestCapable = stack.canHarvest(state),
			silkTouchSatisfied = silkTouchConstraint().satisfiedBy(stack.getEnchantment(Enchantments.SILK_TOUCH) > 0),
			speed = state.calcItemBlockBreakingDelta(pos, stack),
			inHotbar = slotIndex in 0..8,
			serverHeld = slotIndex == HotbarManager.serverSlot
		)

	/**
	 * Whether [stack] may be considered for breaking [state] at [pos] under
	 * the current break settings. This mirrors the eligibility filters the
	 * break simulation has always applied to its hotbar selection, so a
	 * tool staged into the hotbar by this service is exactly a tool the
	 * simulation will then accept.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun isEligible(stack: ItemStack, state: BlockState, pos: BlockPos, hasEfficientTool: Boolean): Boolean {
		if (stack.isEmpty) return false
		if (!stack.canMine(state, automatedSafeContext.world, pos, automatedSafeContext.player)) return false
		if (automatedSafeContext.breakConfig.efficientOnly && hasEfficientTool && stack.item.getMiningSpeed(stack, state) <= 1f) return false
		if (automatedSafeContext.breakConfig.suitableToolsOnly && state.isToolRequired && !stack.isSuitableFor(state)) return false
		if (automatedSafeContext.breakConfig.forceSilkTouch && stack.getEnchantment(Enchantments.SILK_TOUCH) <= 0) return false
		if (automatedSafeContext.breakConfig.avoidSilkTouch && stack.getEnchantment(Enchantments.SILK_TOUCH) > 0) return false
		if (automatedSafeContext.breakConfig.forceFortunePickaxe && stack.getEnchantment(Enchantments.FORTUNE) <= 0) return false
		return true
	}

	context(automatedSafeContext: AutomatedSafeContext)
	private fun hasEfficientTool(state: BlockState): Boolean =
		ItemUtils.TOOLS.any { it.getMiningSpeed(it.defaultStack, state) > 1f }

	/**
	 * Finds the best eligible tool for [state] at [pos] across all 36
	 * player inventory slots, or null when no stack is eligible.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun findBestTool(state: BlockState, pos: BlockPos): ToolChoice? {
		val stacks = automatedSafeContext.player.inventory.mainStacks
		val efficientToolAvailable = automatedSafeContext.breakConfig.efficientOnly && hasEfficientTool(state)

		val candidates = (0 until stacks.size.coerceAtMost(36)).mapNotNull { slotIndex ->
			val stack = stacks[slotIndex]
			if (isEligible(stack, state, pos, efficientToolAvailable)) {
				ToolChoice(stack, candidateFor(stack, slotIndex, state, pos))
			} else null
		}

		val best = ToolSearch.findBest(candidates.map { it.candidate }) ?: return null
		return candidates.first { it.candidate.slotIndex == best.slotIndex }
	}

	/**
	 * The best eligible hotbar tool for [state] at [pos] — the baseline a
	 * main-inventory candidate must beat before Deep Swap staging spends
	 * a click on it — or null when no hotbar stack is eligible.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun hotbarBaseline(state: BlockState, pos: BlockPos): ToolChoice? {
		val stacks = automatedSafeContext.player.inventory.mainStacks
		val efficientToolAvailable = automatedSafeContext.breakConfig.efficientOnly && hasEfficientTool(state)

		val candidates = (0..8).mapNotNull { slotIndex ->
			val stack = stacks.getOrNull(slotIndex) ?: return@mapNotNull null
			if (isEligible(stack, state, pos, efficientToolAvailable)) {
				ToolChoice(stack, candidateFor(stack, slotIndex, state, pos))
			} else null
		}

		val best = ToolSearch.findBest(candidates.map { it.candidate }) ?: return null
		return candidates.first { it.candidate.slotIndex == best.slotIndex }
	}

	/**
	 * The caller's preferred staging slot from a cheap-tool scan of the
	 * hotbar: the weakest eligible tool slot (the cheapest tool to
	 * displace), excluding the client-selected slot. Null when the
	 * hotbar holds no eligible tool at all.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun preferredStagingSlot(state: BlockState, pos: BlockPos, selectedSlot: Int): Int? {
		val candidates = hotbarSlotStates(state, pos)
			.mapNotNull { it.candidate }
			.filter { it.slotIndex != selectedSlot }
		return ToolSearch.ranked(candidates).lastOrNull()?.slotIndex
	}

	/** The current hotbar contents as transfer-target states for [state] at [pos]. */
	context(automatedSafeContext: AutomatedSafeContext)
	fun hotbarSlotStates(state: BlockState, pos: BlockPos): List<HotbarSlotState> {
		val stacks = automatedSafeContext.player.inventory.mainStacks
		val efficientToolAvailable = automatedSafeContext.breakConfig.efficientOnly && hasEfficientTool(state)

		return (0..8).map { slotIndex ->
			val stack = stacks.getOrNull(slotIndex) ?: ItemStack.EMPTY
			HotbarSlotState(
				slotIndex = slotIndex,
				isEmpty = stack.isEmpty,
				candidate = if (isEligible(stack, state, pos, efficientToolAvailable)) {
					candidateFor(stack, slotIndex, state, pos)
				} else null
			)
		}
	}

	/**
	 * Swaps [choice]'s stack from its main-inventory slot into hotbar slot
	 * [targetHotbarSlot] with a single SWAP container click through the
	 * inventory manager. The displaced hotbar stack takes the candidate's
	 * home slot. The emitted click packet is attributed to [consumerModule]
	 * at the outbound packet seam, so transfer packets are included in the
	 * issuing module's reported Packet Budget rates.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun stageIntoHotbar(choice: ToolChoice, targetHotbarSlot: Int, consumerModule: String): StageResult {
		val candidate = choice.candidate
		if (candidate.inHotbar || targetHotbarSlot !in 0..8) return StageResult.FAILED

		val nowMs = System.currentTimeMillis()
		if (transferGuard.isPending(candidate.slotIndex, targetHotbarSlot, nowMs)) return StageResult.PENDING

		// The screen slot ids of the main inventory (9..35 in inventory
		// index terms) are not the inventory indices themselves except in
		// the player screen handler, so resolve the live slot object.
		val screenSlotId = automatedSafeContext.player.inventorySlots.getOrNull(candidate.slotIndex - 9)?.id ?: return StageResult.FAILED

		val request = automatedSafeContext.inventoryRequest {
			swapWithHotbar(screenSlotId, targetHotbarSlot)
		}
		// Do not queue for a later tick stage: done must mean the click was
		// issued by this call (see StageResult). A queued click would fire
		// after this call already reported FAILED, unrecorded by the guard
		// and uncounted under the consumer module.
		if (!request.submit(false).done) return StageResult.FAILED

		transferGuard.tryRecord(candidate.slotIndex, targetHotbarSlot, nowMs)

		// The click packet is counted globally by the packet budget
		// handler, and under the consumer module too while a measurement
		// for it is active. Record it explicitly only when no measurement
		// for the consumer is active, so the module's reported rates
		// always include the transfer without ever counting it twice.
		val counter = OutboundPacketCounter.shared
		if (counter.activeModule != consumerModule) {
			counter.record(consumerModule)
		}

		return StageResult.STAGED
	}

	/**
	 * Builds the weapon ranking descriptor for one stack at [slotIndex]
	 * from the caller's damage-mode [score] for that stack.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun weaponCandidateFor(slotIndex: Int, score: Double): WeaponCandidate =
		WeaponCandidate(
			slotIndex = slotIndex,
			score = score,
			inHotbar = slotIndex in 0..8,
			serverHeld = slotIndex == HotbarManager.serverSlot
		)

	/**
	 * Every non-empty stack among the player's 36 main-inventory slots as
	 * a weapon choice, scored by [score] (the caller's damage mode). The
	 * offhand, ender chest contents, and shulker-box contents are never
	 * included, exactly as for mining tools.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun weaponChoices(score: (ItemStack) -> Double): List<WeaponChoice> {
		val stacks = automatedSafeContext.player.inventory.mainStacks

		return (0 until stacks.size.coerceAtMost(36)).mapNotNull { slotIndex ->
			val stack = stacks[slotIndex]
			if (!stack.isEmpty) {
				WeaponChoice(stack, weaponCandidateFor(slotIndex, score(stack)))
			} else null
		}
	}

	/** The best weapon among [choices] under the shared weapon ranking. */
	fun bestWeapon(choices: List<WeaponChoice>): WeaponChoice? {
		val best = WeaponSearch.findBest(choices.map { it.candidate }) ?: return null
		return choices.first { it.candidate.slotIndex == best.slotIndex }
	}

	/**
	 * The best weapon already in the hotbar among [choices] — the baseline
	 * a main-inventory weapon must beat before Deep Swap staging spends a
	 * click on it — or null when the hotbar holds no weapon stack.
	 */
	fun hotbarWeaponBaseline(choices: List<WeaponChoice>): WeaponChoice? =
		bestWeapon(choices.filter { it.candidate.inHotbar })

	/**
	 * The current hotbar contents as staging-target states for a weapon
	 * Deep Swap: each non-empty hotbar stack contributes its weapon
	 * candidate mapped onto the Deep Swap ranking key, so the staging
	 * slot choice displaces the weakest weapon stack when no empty slot
	 * is available.
	 */
	context(automatedSafeContext: AutomatedSafeContext)
	fun hotbarWeaponSlotStates(choices: List<WeaponChoice>): List<HotbarSlotState> {
		val stacks = automatedSafeContext.player.inventory.mainStacks
		val bySlot = choices.associateBy { it.candidate.slotIndex }

		return (0..8).map { slotIndex ->
			val stack = stacks.getOrNull(slotIndex) ?: ItemStack.EMPTY
			HotbarSlotState(
				slotIndex = slotIndex,
				isEmpty = stack.isEmpty,
				candidate = bySlot[slotIndex]?.candidate?.toDeepSwapCandidate()
			)
		}
	}

	/**
	 * The Deep Swap staging descriptor for a main-inventory [choice]:
	 * the shared staging service ranks sessions by their mining
	 * candidate, so the weapon's damage score is mapped onto that key
	 * (see [toDeepSwapCandidate]).
	 */
	fun deepSwapChoice(choice: WeaponChoice): ToolChoice =
		ToolChoice(choice.stack, choice.candidate.toDeepSwapCandidate())
}
