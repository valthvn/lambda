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

package com.lambda.module.modules.player

import com.lambda.config.Group
import com.lambda.config.automation.setDefaultAutomationConfig
import com.lambda.config.blocks.BreakConfig.SwingMode
import com.lambda.config.editSetting
import com.lambda.config.editTypedSettings
import com.lambda.config.entries.disabled
import com.lambda.config.entries.onValueChange
import com.lambda.config.hide
import com.lambda.config.hideAllExcept
import com.lambda.config.settings.collections.itemCollectionSetting
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.config.settings.comparable.enumSetting
import com.lambda.config.settings.complex.colorSetting
import com.lambda.config.settings.numeric.floatSetting
import com.lambda.config.settings.numeric.intSetting
import com.lambda.config.withEdits
import com.lambda.context.SafeContext
import com.lambda.event.events.PlayerEvent
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.graphics.mc.builder.box
import com.lambda.graphics.mc.renderer.TickedRenderer.Companion.tickedRenderer
import com.lambda.interaction.construction.simulation.context.BreakContext
import com.lambda.interaction.construction.simulation.context.BuildContext
import com.lambda.interaction.construction.simulation.result.results.BreakResult
import com.lambda.interaction.construction.simulation.sim
import com.lambda.interaction.construction.verify.TargetState
import com.lambda.interaction.manager.managers.breaking.breakRequest
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapKind
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapMode
import com.lambda.interaction.manager.managers.hotbar.HiddenSwapSpec
import com.lambda.interaction.tools.PlayerToolSearch
import com.lambda.interaction.tools.ToolSearch
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.threading.runSafe
import com.lambda.threading.withSafeAutomated
import com.lambda.util.BlockUtils.blockState
import com.lambda.util.BlockUtils.isEmpty
import com.lambda.util.Describable
import com.lambda.util.NamedEnum
import com.lambda.util.math.distSq
import com.lambda.util.math.lerp
import com.lambda.util.math.setAlpha
import java.awt.Color
import java.util.concurrent.ConcurrentLinkedQueue
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Box

object PacketMine : Module(
	name = "PacketMine",
	description = "automatically breaks blocks, and does it faster",
	tag = ModuleTag.PLAYER
) {
	private val ignoreWhenHolding by itemCollectionSetting("Ignore When Holding", emptySet(), description = "These items won't initiate a break if held when attacking a block")
	private val rebreakMode by enumSetting("Rebreak Mode", RebreakMode.Manual, "The method used to re-break blocks after they've been broken once").disabled { !breakConfig.rebreak }
	private val breakRadius by intSetting("Break Radius", 0, 0..5, 1, "Selects and breaks all blocks within the break radius of the selected block")
	private val flatten by boolSetting("Flatten", true, "Wont allow breaking extra blocks under your players position") { breakRadius > 0 }
	private val queue by boolSetting("Queue", false, "Queues blocks to break so you can select multiple at once")
		.onValueChange { _, to -> if (!to) queuePositions.clear() }
	private val queueOrder by  enumSetting("Queue Order", QueueOrder.Standard, "Which end of the queue to break blocks from") { queue }
	private val hiddenSwapMode by enumSetting("Hidden Swap Mode", HiddenSwapMode.Silent, "Silent changes only the server-held slot so your hand and HUD stay put; Visible also moves your selected slot and restores the original afterwards") { breakConfig.swapMode.isEnabled() }
	private val hiddenSwapMinHoldTicks by intSetting("Hidden Swap Min Hold", HiddenSwapSpec.DEFAULT_MIN_HOLD_TICKS, 0..20, 1, "The minimum number of ticks a hidden swap holds the server-held tool slot before it may release", " ticks") { breakConfig.swapMode.isEnabled() }
	private val hiddenSwapReleaseDelayTicks by intSetting("Hidden Swap Release Delay", HiddenSwapSpec.DEFAULT_RELEASE_DELAY_TICKS, 0..20, 1, "The number of ticks to wait after mining stops renewing the hidden swap before the server-held slot returns to your selection", " ticks") { breakConfig.swapMode.isEnabled() }

	private const val REBREAK_RENDERS_GROUP = "ReBreak Renders"
	private const val QUEUE_RENDERS_GROUP = "Queue Renders"

	@Group(REBREAK_RENDERS_GROUP) private val renderRebreak by boolSetting("Render Rebreak", true, "Displays what block is being checked for rebreak")
	@Group(REBREAK_RENDERS_GROUP) private val rebreakColor by colorSetting("Rebreak Color", Color.RED) { renderRebreak }
	@Group(QUEUE_RENDERS_GROUP) private val renderQueue by boolSetting("Render Queue", true, "Adds renders to signify what block positions are queued")
	@Group(QUEUE_RENDERS_GROUP) private val renderSize by floatSetting("Render Size", 0.3f, 0.01f..1f, 0.01f, "The scale of the queue renders") { renderQueue }
	@Group(QUEUE_RENDERS_GROUP) private val renderMode by enumSetting("Render Mode", RenderMode.State, "The style of the queue renders") { renderQueue }
	@Group(QUEUE_RENDERS_GROUP) private val dynamicColor by boolSetting("Dynamic Color", true, "Interpolates the color between start and end") { renderQueue }
	@Group(QUEUE_RENDERS_GROUP) private val staticColor by colorSetting("Color", Color(255, 0, 0, 60)) { renderQueue && !dynamicColor }
	@Group(QUEUE_RENDERS_GROUP) private val startColor by colorSetting("Start Color", Color(255, 255, 0, 60), "The color of the start (closest to breaking) of the queue") { renderQueue && dynamicColor }
	@Group(QUEUE_RENDERS_GROUP) private val endColor by colorSetting("End Color", Color(255, 0, 0, 60), "The color of the end (farthest from breaking) of the queue") { renderQueue && dynamicColor }

	private val pendingActions = ConcurrentLinkedQueue<BuildContext>()

	private var breaks = 0

	private val breakPositions = arrayOfNulls<BlockPos>(2)
	private val queuePositions = ArrayList<MutableCollection<BlockPos>>()
	private val SafeContext.queueSorted
		get() = when (queueOrder) {
			QueueOrder.Standard,
			QueueOrder.Efficient -> queuePositions
			QueueOrder.Reversed -> queuePositions.asReversed()
			QueueOrder.Closest -> queuePositions.sortedBy {
				it.firstOrNull()
					?.toCenterPos()
					?.let { center ->
						center distSq player.pos
					} ?: Double.MAX_VALUE
			}
		}

	private var rebreakPos: BlockPos? = null
	private var attackedThisTick = false

	init {
		setDefaultAutomationConfig()
			.withEdits {
				hideAllExcept(::buildConfig, ::breakConfig, ::rotationConfig, ::hotbarConfig)
				buildConfig.apply {
					hide(
						::pathing,
						::spleefEntities,
						::maxBuildDependencies,
						::entityReach,
						::breakBlocks,
						::interactBlocks,
						::placeBlocks
					)
					::maxBuildDependencies.editSetting { defaultValue(0) }
				}
				breakConfig.apply {
					editTypedSettings(
						::avoidFluids,
						::avoidSupporting,
						::efficientOnly,
						::suitableToolsOnly
					) { defaultValue(false) }
					::swing.editSetting { defaultValue(SwingMode.Start) }
				}
				hotbarConfig::keepTicks.editSetting { defaultValue(0) }
			}

		listen<TickEvent.Post> {
			attackedThisTick = false
		}

		listen<PlayerEvent.Attack.Block> { event ->
			event.cancel()
			if (PathfindingBackend.active.isBreaking) interaction.updateBlockBreakingProgress(event.pos, event.side)
		}
		listen<PlayerEvent.Breaking.Update> { event ->
			event.cancel()
			if (player.mainHandStack.item in ignoreWhenHolding) return@listen
			val pos = event.pos
			val positions = mutableListOf<BlockPos>().apply {
				if (breakRadius <= 0) {
					add(pos)
					return@apply
				}
				BlockPos.iterateOutwards(pos, breakRadius, breakRadius, breakRadius).forEach { blockPos ->
					if (blockPos distSq pos <= (breakRadius * breakRadius) && (!flatten || (blockPos.y >= player.blockPos.y || blockPos == pos))) {
						add(blockPos.toImmutable())
					}
				}
			}
			positions.removeIf { breakPos ->
				(queue && queuePositions.any { it == breakPos }) || breakPos == breakPositions[1]
			}
			if (positions.isEmpty()) return@listen
			val activeBreaking = if (queue) {
				queuePositions.add(positions)
				breakPositions.toList() + queueSorted.flatten()
			} else {
				queuePositions.clear()
				queuePositions.add(positions)
				queuePositions.flatten() + if (breakConfig.doubleBreak) {
					breakPositions[1] ?: breakPositions[0]
				} else null
			}
			requestBreakManager(activeBreaking)
			attackedThisTick = true
			queuePositions.trimToSize()
		}

		listen<TickEvent.Input.Post> {
			if (!attackedThisTick) {
				requestBreakManager((breakPositions + queueSorted.flatten()).toList())
				if (!breakConfig.rebreak || (rebreakMode != RebreakMode.Auto /*&& rebreakMode != RebreakMode.AutoConstant*/)) return@listen
				val reBreak = rebreakPos ?: return@listen
				requestBreakManager(listOf(reBreak), true)
			}
		}

		tickedRenderer("PacketMine Ticked Renderer") {
			if (renderRebreak) {
				rebreakPos?.let { pos ->
					box(pos) {
						hideFill()
						outlineColor(rebreakColor)
					}
				}
			}
			if (!renderQueue) return@tickedRenderer
			runSafe {
				queueSorted.forEachIndexed { index, positions ->
					positions.forEach { pos ->
						val color = if (dynamicColor) lerp(index / queuePositions.size.toDouble(), startColor, endColor)
						else staticColor
						val boxes = when (renderMode) {
							RenderMode.State -> blockState(pos).getOutlineShape(world, pos).boundingBoxes
							RenderMode.Box -> listOf(Box(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
						}.map { lerp(renderSize.toDouble(), Box(it.center, it.center), it).offset(pos) }

						boxes.forEach { box ->
							box(box) {
								colors(color, color.setAlpha(1.0))
							}
						}
					}
				}
			}
		}

		onDisable {
			breakPositions[0] = null
			breakPositions[1] = null
			queuePositions.clear()
			rebreakPos = null
			attackedThisTick = false
		}
	}

	/**
	 * Asks the shared Tool Search service for the best tool for the first
	 * requested block across all 36 player inventory slots. When the winner
	 * sits in the main inventory it is swapped into the hotbar (one packet,
	 * counted against this module's Packet Budget) and the break is deferred
	 * to a later tick, by which time the existing hotbar selection finds the
	 * tool in the hotbar and mines with it. Returns true when a transfer was
	 * issued or is already in flight and the break request must be skipped
	 * this tick. Once the tool is in the hotbar, the shared Hidden Swap
	 * arbitration in the hotbar manager holds it as the server-held slot.
	 */
	private fun SafeContext.stageBestMainInventoryTool(requestPositions: Collection<BlockPos?>): Boolean {
		val pos = requestPositions.firstNotNullOfOrNull { it } ?: return false
		return withSafeAutomated {
			if (player.isCreative || !breakConfig.swapMode.isEnabled()) return@withSafeAutomated false
			val state = blockState(pos)
			if (state.isEmpty) return@withSafeAutomated false
			val choice = PlayerToolSearch.findBestTool(state, pos) ?: return@withSafeAutomated false
			if (!ToolSearch.needsTransfer(choice.candidate)) return@withSafeAutomated false
			val target = ToolSearch.chooseTransferTarget(
				PlayerToolSearch.hotbarSlotStates(state, pos),
				player.inventory.selectedSlot
			) ?: return@withSafeAutomated false
			when (PlayerToolSearch.stageIntoHotbar(choice, target, name)) {
				PlayerToolSearch.StageResult.STAGED,
				PlayerToolSearch.StageResult.PENDING -> true
				PlayerToolSearch.StageResult.FAILED -> false
			}
		}
	}

	private fun SafeContext.requestBreakManager(requestPositions: Collection<BlockPos?>, reBreaking: Boolean = false) {
		if (requestPositions.count { it != null } <= 0) return
		if (!reBreaking && stageBestMainInventoryTool(requestPositions)) return
		val breakContexts = withSafeAutomated {
			requestPositions
				.filterNotNull()
				.associateWith { TargetState.Empty }
				.sim()
				.filterIsInstance<BreakResult.Break>()
				.let {
					if (queueOrder == QueueOrder.Efficient) it.sorted()
					else it.sortedBy { ctx -> requestPositions.indexOf(ctx.pos) }
				}
				.map { it.context }

		}
		if (!reBreaking) {
			queuePositions.retainAllPositions(breakContexts)
		}
		breakRequest(breakContexts, pendingActions) {
			// Hotbar tools are held through the shared Hidden Swap
			// arbitration at mining priority: only the server-held slot
			// changes in Silent mode, and the actual held-slot packets
			// (zero, one, or two per transition) count against this
			// module's Packet Budget.
			hiddenSwap(
				HiddenSwapSpec(
					owner = name,
					priority = HiddenSwapSpec.MINING_PRIORITY,
					kind = HiddenSwapKind.Hold,
					mode = hiddenSwapMode,
					minHoldTicks = hiddenSwapMinHoldTicks,
					releaseDelayTicks = hiddenSwapReleaseDelayTicks,
					consumerModule = name
				)
			)
			onStart { onProgress(it) }
			onUpdate { onProgress(it) }
			onStop { removeBreak(it); breaks++ }
			onCancel { removeBreak(it, true) }
			onReBreakStart { rebreakPos = it }
			onReBreak { removeBreak(it); rebreakPos = it }
		}.submit()
	}

	private fun onProgress(blockPos: BlockPos) {
		queuePositions.removePos(blockPos)
		if (breakPositions.none { pos -> pos == blockPos }) {
			addBreak(blockPos)
		}
	}

	private fun addBreak(pos: BlockPos) {
		if (breakConfig.doubleBreak && breakPositions[0] != null) {
			breakPositions[1] = breakPositions[0]
		}
		breakPositions[0] = pos
		rebreakPos = null
	}

	private fun removeBreak(pos: BlockPos, includeReBreak: Boolean = false) {
		breakPositions.forEachIndexed { index, breakPos ->
			if (breakPos == pos) {
				breakPositions[index] = null
			}
		}
		if (includeReBreak && pos == rebreakPos) {
			rebreakPos = null
		}
	}

	private fun ArrayList<MutableCollection<BlockPos>>.removePos(element: BlockPos): Boolean {
		var anyRemoved = false
		removeIf {
			anyRemoved = anyRemoved or it.remove(element)
			return@removeIf it.isEmpty()
		}
		return anyRemoved
	}

	private fun ArrayList<MutableCollection<BlockPos>>.retainAllPositions(positions: Collection<BreakContext>): Boolean {
		var modified = false
		forEach {
			modified = modified or it.retainAll { pos ->
				positions.any { retain ->
					retain.blockPos == pos
				}
			}
		}
		return modified
	}

	private fun ArrayList<MutableCollection<BlockPos>>.any(predicate: (BlockPos) -> Boolean): Boolean {
		if (isEmpty()) return false
		forEach { if (it.any(predicate)) return true }
		return false
	}

	private enum class RebreakMode(
		override val displayName: String,
		override val description: String
	) : NamedEnum, Describable {
		Manual("Manual", "Re-break only when you trigger it explicitly."),
		Auto("Auto", "Automatically re-break when it’s beneficial or required."),
		//ToDo: Implement auto constant rebreak
//        AutoConstant("Auto (Constant)", "Continuously re-break as soon as conditions allow; most aggressive.")
	}

	private enum class QueueOrder(
		override val displayName: String,
		override val description: String
	) : NamedEnum, Describable {
		Standard("Standard", "Process in planned order (first in, first out)."),
		Reversed("Reversed", "Process in reverse planned order (last in, first out)."),
		Closest("Closest", "Process the closest targets first."),
		Efficient("Efficient", "Process the most efficient targets first.")
	}

	private enum class RenderMode(
		override val displayName: String,
		override val description: String
	) : NamedEnum, Describable {
		State("State", "Render the actual block state for preview."),
		Box("Box", "Render a simple box to show position and size.")
	}
}
