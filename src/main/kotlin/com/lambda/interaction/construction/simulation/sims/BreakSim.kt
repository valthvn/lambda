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

package com.lambda.interaction.construction.simulation.sims

import com.lambda.context.AutomatedSafeContext
import com.lambda.interaction.construction.simulation.BreakSimInfo
import com.lambda.interaction.construction.simulation.Sim
import com.lambda.interaction.construction.simulation.SimDsl
import com.lambda.interaction.construction.simulation.SimInfo
import com.lambda.interaction.construction.simulation.context.BreakContext
import com.lambda.interaction.construction.simulation.result.BuildResult
import com.lambda.interaction.construction.simulation.result.results.BreakResult
import com.lambda.interaction.construction.simulation.result.results.GenericResult
import com.lambda.interaction.construction.simulation.sim
import com.lambda.interaction.construction.verify.TargetState
import com.lambda.interaction.container.containers.HotbarContainer
import com.lambda.interaction.container.selection.StackAndSlot
import com.lambda.interaction.container.selection.StackSelection
import com.lambda.interaction.container.selection.select
import com.lambda.interaction.container.selection.stackSelection
import com.lambda.interaction.handler.handlers.ContainerHandler.findStack
import com.lambda.interaction.manager.managers.rotating.RotationManager
import com.lambda.interaction.manager.managers.rotating.rotationRequest
import com.lambda.interaction.tools.PlayerToolSearch
import com.lambda.interaction.tools.ToolCandidate
import com.lambda.interaction.tools.ToolSearch
import com.lambda.util.BlockUtils.blockState
import com.lambda.util.BlockUtils.instantBreakable
import com.lambda.util.item.ItemStackUtils.inventoryIndexOrSelected
import com.lambda.util.player.RotationUtils.lookAtBlock
import com.lambda.util.world.raycast.RayCastUtils.blockResult
import net.minecraft.block.BlockState
import net.minecraft.block.FallingBlock
import net.minecraft.block.Waterloggable
import net.minecraft.enchantment.Enchantments
import net.minecraft.fluid.FlowableFluid
import net.minecraft.fluid.LavaFluid
import net.minecraft.fluid.WaterFluid
import net.minecraft.item.ItemStack
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Direction
import java.util.IdentityHashMap
import kotlin.jvm.optionals.getOrNull

@SimDsl
context(_: AutomatedSafeContext, dependent: Sim<*>)
internal suspend fun BreakSimInfo.simBreak() =
	with(BreakSim(this)) { simWithDependent(dependent) }

class BreakSim internal constructor(simInfo: SimInfo)
	: Sim<BreakResult>(),
	SimInfo by simInfo
{
	override fun dependentUpon(buildResult: BuildResult) =
		BreakResult.Dependency(pos, buildResult)

	override suspend fun AutomatedSafeContext.sim() {
		if (!world.worldBorder.contains(pos)) {
			result(BreakResult.OutOfBorder(pos))
			return
		}

		if (breakConfig.avoidSupporting) player.supportingBlockPos.getOrNull()?.let { support ->
			if (support != pos) return@let
			result(BreakResult.PlayerOnTop(pos, state))
			return
		}

		if (!state.fluidState.isEmpty && state.isReplaceable) {
			result(BreakResult.Submerge(pos, state))
			sim(pos, state, TargetState.Solid(emptySet()))
			return
		}

		if (breakConfig.avoidFluids && affectsFluids()) return

		val (swapStack, stackSelection) = getSwapStack() ?: return
		val instant = instantBreakable(
			state, pos,
			if (breakConfig.swapMode.isEnabled()) swapStack else player.mainHandStack,
			breakConfig.breakThreshold
		)

		val shape = state.getOutlineShape(world, pos)

		if (shape.boundingBoxes.map { it.offset(pos) }.any { it.contains(pov) }) {
			val currentCast = RotationManager.activeRotation.rayCast(buildConfig.blockReach, pov)
			currentCast?.blockResult?.let { blockHit ->
				val rotationRequest = lookAtBlock(pos)?.rotation?.let { rotationRequest { rotation(it) } } ?: return
				val breakContext = BreakContext(
					blockHit,
					rotationRequest,
					swapStack.inventoryIndexOrSelected,
					stackSelection,
					instant,
					true,
					state,
					this
				)
				result(BreakResult.Break(pos, breakContext))
			}
			return
		}

		val validHits = scanShape(pov, shape, pos, Direction.entries.toSet(), null) ?: return

		val bestHit = buildConfig.pointSelection.select(validHits) ?: return
		val rotationRequest = rotationRequest { rotation(bestHit.rotation) }

		val breakContext = BreakContext(
			bestHit.hit.blockResult ?: return,
			rotationRequest,
			swapStack.inventoryIndexOrSelected,
			stackSelection,
			instant,
			false,
			state,
			this
		)

		result(BreakResult.Break(pos, breakContext))
		return
	}

	private fun AutomatedSafeContext.getSwapStack(): Pair<ItemStack, StackSelection>? {
		// Rank hotbar candidates with the shared Tool Search rules (harvest
		// capability and silk-touch constraints first, then mining speed
		// including efficiency) so the tool picked here is the same tool
		// Tool Search would pick. Candidates are precomputed by stack
		// identity because the comparator runs outside this context.
		val candidatesByStack = IdentityHashMap<ItemStack, ToolCandidate>()
		player.inventory.mainStacks.take(9).forEachIndexed { slotIndex, stack ->
			if (!stack.isEmpty) candidatesByStack[stack] = PlayerToolSearch.candidateFor(stack, slotIndex, state, pos)
		}
		val stackSelection =
			stackSelection(1) {
				countEmptyAsOne()
				alwaysWholeStacks()
				canMine(state, pos)
				if (breakConfig.efficientOnly) isEfficientForBreaking(state)
				if (breakConfig.suitableToolsOnly) isSuitableForBreaking(state)
				if (breakConfig.forceSilkTouch) withEnchantment(Enchantments.SILK_TOUCH)
				if (breakConfig.avoidSilkTouch) withoutEnchantment(Enchantments.SILK_TOUCH)
				if (breakConfig.forceFortunePickaxe) withEnchantment(Enchantments.FORTUNE)
				sortedWith {
					object : Comparator<StackAndSlot<*>> {
						override fun compare(a: StackAndSlot<*>, b: StackAndSlot<*>): Int {
							val candidateA = candidatesByStack[a.stack]
							val candidateB = candidatesByStack[b.stack]
							return when {
								candidateA == null && candidateB == null -> 0
								candidateA == null -> 1
								candidateB == null -> -1
								else -> ToolSearch.compare(candidateA, candidateB)
							}
						}
					}
				}
			}

		val bestStack = findStack(stackSelection, HotbarContainer.select())
			?: run {
				result(GenericResult.WrongItemSelection(pos, stackSelection, player.mainHandStack))
				return null
			}

		return Pair(bestStack, stackSelection)
	}

	private suspend fun AutomatedSafeContext.affectsFluids(): Boolean {
		val affectedBlocks = hashSetOf(pos)
		val checkQueue = hashSetOf(pos)

		while (checkQueue.isNotEmpty()) {
			val checkPos = checkQueue.first()
			checkQueue.remove(checkPos)
			for (offset in Direction.entries) {
				val adjacentPos = checkPos.offset(offset)

				if (blockState(adjacentPos).block !is FallingBlock) continue
				if (adjacentPos in affectedBlocks) continue

				if (offset == Direction.UP || FallingBlock.canFallThrough(blockState(adjacentPos.down()))) {
					checkQueue.add(adjacentPos)
					affectedBlocks.add(adjacentPos)
				}
			}
		}

		val affectedFluids = affectedBlocks.fold(hashMapOf<BlockPos, BlockState>()) { accumulator, affectedPos ->
			Direction.entries.forEach { offset ->
				if (offset == Direction.DOWN) return@forEach

				val offsetPos = affectedPos.offset(offset)
				val offsetState = blockState(offsetPos)
				val fluidState = offsetState.fluidState
				val fluid = fluidState.fluid

				if (fluidState.isEmpty || fluid !is FlowableFluid) return@forEach

				if (offset == Direction.UP) {
					accumulator[offsetPos] = offsetState
					return@fold accumulator
				}

				if (offsetState.block is Waterloggable) {
					accumulator[offsetPos] = offsetState
					return@fold accumulator
				}

				val levelDecreasePerBlock =
					when (fluid) {
						is WaterFluid -> fluid.getLevelDecreasePerBlock(world)
						is LavaFluid -> fluid.getLevelDecreasePerBlock(world)
						else -> 0
					}

				if (fluidState.level - levelDecreasePerBlock > 0) {
					accumulator[offsetPos] = offsetState
					return@fold accumulator
				}
			}

			return@fold accumulator
		}

		if (affectedFluids.isNotEmpty()) {
			if (breakConfig.fillFluids) {
				affectedFluids.forEach { (fluidPos, fluidState) ->
					result(BreakResult.Submerge(fluidPos, fluidState))
					sim(fluidPos, fluidState, TargetState.Solid(emptySet()))
				}
			}
			result(BreakResult.BlockedByFluid(pos, state, affectedFluids.keys))
			return true
		}

		return false
	}
}