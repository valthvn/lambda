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

package com.lambda.module.modules.render

import com.lambda.config.Group
import com.lambda.config.Tab
import com.lambda.config.blocks.OutlineSettings
import com.lambda.config.blocks.WorldLineSettings
import com.lambda.config.entries.onValueChange
import com.lambda.config.forEachSetting
import com.lambda.config.hide
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.config.settings.comparable.enumSetting
import com.lambda.config.settings.complex.colorSetting
import com.lambda.config.settings.numeric.doubleSetting
import com.lambda.config.withEdits
import com.lambda.event.events.PacketEvent
import com.lambda.event.events.WorldEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.event.listener.UnsafeListener.Companion.listenUnsafe
import com.lambda.graphics.mc.RenderBuilder
import com.lambda.graphics.mc.builder.box
import com.lambda.graphics.mc.builder.line
import com.lambda.graphics.mc.builder.outline
import com.lambda.graphics.mc.renderer.ImmediateRenderer.Companion.immediateRenderer
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.threading.runSafe
import com.lambda.util.BlockUtils.blockEntity
import com.lambda.util.math.multAlpha
import com.lambda.util.math.setAlpha
import net.minecraft.block.ChestBlock
import net.minecraft.block.entity.ChestBlockEntity
import net.minecraft.block.enums.ChestType
import net.minecraft.state.property.Properties
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Box
import net.minecraft.util.math.Vec3d
import java.awt.Color
import java.util.concurrent.ConcurrentHashMap

@Suppress("unused")
object StorageEsp : Module(
	name = "Storage ESP",
	description = "Highlight storage blocks through walls with per-type colors",
	tag = ModuleTag.ESP
) {
	private enum class EspMode {
		Shader,
		Box,
		//ToDo: Implement
//		Frame
	}

	private const val GENERAL_TAB = "General"
	private const val COLORS_TAB = "Colors"

	private const val BOX_OUTLINE_GROUP = "Outline"
	private const val STORAGE_TYPES_GROUP = "Storage Types"
	private const val OPENED_GROUP = "Opened Rendering"

	@Tab(GENERAL_TAB) private val mode by enumSetting("Mode", EspMode.Shader)
	@Tab(GENERAL_TAB) private val depthTest by boolSetting("Depth Test", false, "Blend ESP renders into the world")

	//Shader Outline
	@Tab(GENERAL_TAB) private val outlineStyle by configBlock(OutlineSettings(this))
		.withEdits { forEachSetting { visibility { old -> { old() && mode == EspMode.Shader } } } }

	//Box
	@Tab(GENERAL_TAB) private var drawFilled: Boolean by boolSetting("Box Fill", true, "Fill storage boxes") { mode == EspMode.Box }
		.onValueChange { _, to -> if (!to && !drawOutline) drawOutline = true }
	@Tab(GENERAL_TAB) private val fillAlpha by doubleSetting("Filled Alpha", 0.2, 0.0..1.0, 0.05) { mode == EspMode.Box && drawFilled }
	@Tab(GENERAL_TAB) @Group(BOX_OUTLINE_GROUP) private var drawOutline: Boolean by boolSetting("Box Outline", true, "Draw box outlines") { mode == EspMode.Box }
		.onValueChange { _, to -> if (!to && !drawFilled) drawFilled = true }
	@Tab(GENERAL_TAB) @Group(BOX_OUTLINE_GROUP) private val outlineAlpha by doubleSetting("Outline Alpha", 0.8, 0.0..1.0, 0.05) { mode == EspMode.Box && drawOutline }
	@Tab(GENERAL_TAB) @Group(BOX_OUTLINE_GROUP) private val boxOutlineSettings by configBlock(WorldLineSettings(this))
		.withEdits {
			forEachSetting { visibility { old -> { old() && mode == EspMode.Box && drawOutline } } }
			hide(::color)
		}

	@Tab(GENERAL_TAB) private val tracers by boolSetting("Tracers", false, "Draw lines from the camera to storage blocks")
	@Tab(GENERAL_TAB) private val fadeDistance by doubleSetting(
		"Fade Distance", 6.0, 0.0..12.0, 0.5,
		"Distance over which storage highlights fade in; 0 disables fading"
	)

	@Tab(GENERAL_TAB) @Group(STORAGE_TYPES_GROUP) private val showChests by boolSetting("Chests", true)
	@Tab(GENERAL_TAB) @Group(STORAGE_TYPES_GROUP) private val showTrappedChests by boolSetting("Trapped Chests", true)
	@Tab(GENERAL_TAB) @Group(STORAGE_TYPES_GROUP) private val showBarrels by boolSetting("Barrels", true)
	@Tab(GENERAL_TAB) @Group(STORAGE_TYPES_GROUP) private val showShulkerBoxes by boolSetting("Shulker Boxes", true)
	@Tab(GENERAL_TAB) @Group(STORAGE_TYPES_GROUP) private val showEnderChests by boolSetting("Ender Chests", true)
	@Tab(GENERAL_TAB) @Group(STORAGE_TYPES_GROUP) private val showOtherStorage by boolSetting(
		"Other Storage", true,
		"Furnaces, dispensers, droppers, hoppers, brewing stands, chiseled bookshelves, crafters and decorated pots"
	)

	@Tab(COLORS_TAB) private val chestColor by colorSetting("Chest Color", Color(255, 160, 0), "The color of chests")
	@Tab(COLORS_TAB) private val trappedChestColor by colorSetting("Trapped Chest Color", Color(255, 0, 0), "The color of trapped chests")
	@Tab(COLORS_TAB) private val barrelColor by colorSetting("Barrel Color", Color(255, 160, 0), "The color of barrels")
	@Tab(COLORS_TAB) private val shulkerColor by colorSetting("Shulker Box Color", Color(255, 160, 0), "The color of shulker boxes")
	@Tab(COLORS_TAB) private val enderChestColor by colorSetting("Ender Chest Color", Color(120, 0, 255), "The color of ender chests")
	@Tab(COLORS_TAB) private val otherColor by colorSetting(
		"Other Color", Color(140, 140, 140),
		"The color of furnaces, dispensers, droppers, hoppers and other storage blocks"
	)

	@Tab(COLORS_TAB) @Group(OPENED_GROUP) private val hideOpened by boolSetting("Hide Opened", false, "Hide opened containers")
	@Tab(COLORS_TAB) @Group(OPENED_GROUP) private val openedColor by colorSetting(
		"Opened Color", Color(203, 90, 203, 0),
		"Optional color for opened containers; transparent disables recoloring"
	)

	// Positions of storage blocks the player has interacted with this
	// session, mirroring the reference opened-state cache. Cleared when
	// the world is left so stale positions never leak across worlds.
	private val interactedBlocks = ConcurrentHashMap.newKeySet<BlockPos>()

	init {
		listenUnsafe<WorldEvent.Leave> {
			interactedBlocks.clear()
		}

		listen<PacketEvent.Send.Pre> { event ->
			val packet = event.packet as? PlayerInteractBlockC2SPacket ?: return@listen
			val pos = packet.blockHitResult.blockPos.toImmutable()
			val target = blockEntity(pos) ?: return@listen
			if (StorageEspCore.storageKind(target) == null) return@listen

			interactedBlocks.add(pos)

			if (target is ChestBlockEntity) {
				val state = target.cachedState
				if (state.block !is ChestBlock) return@listen
				val chestType = state.get(Properties.CHEST_TYPE) ?: return@listen
				if (chestType == ChestType.SINGLE) return@listen

				val facing = state.get(Properties.HORIZONTAL_FACING) ?: return@listen
				val otherPos = if (chestType == ChestType.LEFT)
					pos.offset(facing.rotateYClockwise())
				else
					pos.offset(facing.rotateYCounterclockwise())
				interactedBlocks.add(otherPos.toImmutable())
			}
		}

		immediateRenderer("Storage ESP Immediate Renderer", depthTest = { depthTest }) {
			runSafe {
				BlockEntityEspCore.forEachBlockEntity { blockEntity ->
					val kind = StorageEspCore.storageKind(blockEntity) ?: return@forEachBlockEntity
					if (!isEnabled(kind)) return@forEachBlockEntity

					val color = StorageEspCore.resolveColor(
						blockEntity.pos in interactedBlocks,
						hideOpened,
						openedColor,
						colorFor(kind)
					) ?: return@forEachBlockEntity

					val center = Vec3d(
						blockEntity.pos.x + 0.5,
						blockEntity.pos.y + 0.5,
						blockEntity.pos.z + 0.5
					)
					val fade = StorageEspCore.fadeAlpha(cameraPos.squaredDistanceTo(center), fadeDistance)
					if (!StorageEspCore.isVisible(fade)) return@forEachBlockEntity

					if (tracers) line(cameraPos, center, color.multAlpha(fade))

					drawStorage(BlockEntityEspCore.boxesOf(blockEntity), blockEntity.pos, color, fade)
				}
			}
		}
	}

	private fun isEnabled(kind: StorageKind) = when (kind) {
		StorageKind.CHEST -> showChests
		StorageKind.TRAPPED_CHEST -> showTrappedChests
		StorageKind.BARREL -> showBarrels
		StorageKind.SHULKER -> showShulkerBoxes
		StorageKind.ENDER_CHEST -> showEnderChests
		StorageKind.OTHER -> showOtherStorage
	}

	private fun colorFor(kind: StorageKind) = when (kind) {
		StorageKind.CHEST -> chestColor
		StorageKind.TRAPPED_CHEST -> trappedChestColor
		StorageKind.BARREL -> barrelColor
		StorageKind.SHULKER -> shulkerColor
		StorageKind.ENDER_CHEST -> enderChestColor
		StorageKind.OTHER -> otherColor
	}

	private fun RenderBuilder.drawStorage(boxes: List<Box>, pos: BlockPos, color: Color, fade: Double) {
		when (mode) {
			EspMode.Shader -> outline(pos, outlineStyle.toStyle(color.multAlpha(fade)))
			EspMode.Box -> boxes.forEach { box ->
				box(box, boxOutlineSettings) {
					if (!drawFilled) hideFill()
					else if (!drawOutline) hideOutline()
					colors(color.setAlpha(fillAlpha * fade), color.setAlpha(outlineAlpha * fade))
				}
			}
		}
	}
}
