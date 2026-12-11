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

package com.lambda.module.modules.render

import com.lambda.config.Group
import com.lambda.config.blocks.WorldLineSettings
import com.lambda.config.entries.onValueChange
import com.lambda.config.forEachSetting
import com.lambda.config.hide
import com.lambda.config.settings.collections.blockCollectionSetting
import com.lambda.config.settings.collections.blockColorCollectionSetting
import com.lambda.config.settings.collections.onDeselect
import com.lambda.config.settings.collections.onSelect
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.config.settings.comparable.enumSetting
import com.lambda.config.settings.complex.colorSetting
import com.lambda.config.withEdits
import com.lambda.context.SafeContext
import com.lambda.graphics.mc.RenderBuilder
import com.lambda.graphics.mc.builder.box
import com.lambda.graphics.mc.renderer.ChunkedRenderer.Companion.chunkedRenderer
import com.lambda.graphics.util.DirectionMask
import com.lambda.graphics.util.DirectionMask.buildSideMesh
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.threading.runSafe
import com.lambda.util.BlockUtils.blockState
import com.lambda.util.extension.getBlockState
import com.lambda.util.world.toBlockPos
import net.minecraft.block.Block
import net.minecraft.block.Blocks
import net.minecraft.registry.Registries
import net.minecraft.util.math.Box
import java.awt.Color

/** Search's built-in block list: Block ESP's fresh-install default. */
private val SEARCH_DEFAULT_BLOCKS = setOf(
	Blocks.CHEST,
	Blocks.ENDER_CHEST,
	Blocks.NETHER_PORTAL,
	Blocks.END_PORTAL,
	Blocks.END_PORTAL_FRAME,
	Blocks.END_GATEWAY
)

/** Search's built-in block fill color, used for blocks without their own color. */
private val DEFAULT_FILL_COLOR = Color(100, 150, 255, 51)

/** Search's built-in block line color, used for blocks without their own color. */
private val DEFAULT_LINE_COLOR = Color(100, 150, 255, 128)

/**
 * Block ESP: highlights the configured blocks through walls, in the ESP
 * category beside Entity ESP and Storage ESP, each toggleable on its own.
 *
 * Built from the existing Search module's block highlighting, which stays
 * in place (its removal is a later contract). The mapping from Search:
 *
 * - The block list carries over: module-config migration copies an
 *   existing Search "Blocks" selection into this module, and fresh
 *   installs default to Search's built-in list above.
 * - Mesh, Fill, Outline, Block Outline Mode, and the outline line
 *   settings are new settings here with defaults equal to Search's
 *   built-ins; only the block list itself is migrated.
 * - Default Fill Color and Default Line Color default to Search's block
 *   fill and line colors and apply to every configured block without its
 *   own entry in Block Colors.
 * - Depth Test follows Entity ESP: off by default, so blocks render
 *   through walls.
 *
 * Search's entity highlighting, natural colors, and tracers have no Block
 * ESP counterpart and remain Search-only for now.
 *
 * Rendering is chunk-grouped through the shared chunked renderer, the
 * same seam Search uses: one buffer per loaded chunk, rebuilt within the
 * client's per-tick rebuild budget when blocks change, so distant chunks
 * cost no per-frame scanning. Blocks entering or leaving a chunk dirty
 * only that chunk (and its mesh neighbours at chunk borders).
 */
@Suppress("unused")
object BlockEsp : Module(
	name = "Block ESP",
	description = "Highlight arbitrary blocks through walls, grouped by chunk",
	tag = ModuleTag.ESP
) {
	private const val FILL_GROUP = "Fill"
	private const val OUTLINE_GROUP = "Outline"

	private val blocks by blockCollectionSetting("Blocks", SEARCH_DEFAULT_BLOCKS, description = "Blocks to highlight through walls")
		.onSelect { block -> setBlockColor(block, DEFAULT_LINE_COLOR); rebuildMesh(this) }
		.onDeselect { block -> removeBlockColor(block); rebuildMesh(this) }

	private val mesh by boolSetting("Mesh", true, "Connect similar adjacent blocks").onValueChange(::rebuildMesh)
	private val depthTest by boolSetting("Depth Test", false, "Blend ESP renders into the world").onValueChange(::rebuildMesh)

	@Group(FILL_GROUP) private var fill: Boolean by boolSetting("Fill", true, "Fill the faces of blocks").onValueChange(::rebuildMesh)
		.onValueChange { _, to -> if (!to) outline = true }
	@Group(FILL_GROUP) private val defaultFillColor by colorSetting("Default Fill Color", DEFAULT_FILL_COLOR, "Fill color for blocks without their own color") { fill }.onValueChange(::rebuildMesh)
	@Group(FILL_GROUP) private val blockColors by blockColorCollectionSetting(
		"Block Colors",
		SEARCH_DEFAULT_BLOCKS.map { BlockEspColors.encode(blockId(it), DEFAULT_LINE_COLOR) },
		"Per-block line colors. Selecting a block above adds its own entry here; fill uses the block color with the Default Fill Color alpha"
	) { fill || outline }.onValueChange(::rebuildMesh)

	@Group(OUTLINE_GROUP) private var outline: Boolean by boolSetting("Outline", true, "Draw the outlines of blocks").onValueChange(::rebuildMesh)
		.onValueChange { _, to -> if (!to) fill = true }
	@Group(OUTLINE_GROUP) private val defaultLineColor by colorSetting("Default Line Color", DEFAULT_LINE_COLOR, "Line color for blocks without their own color") { outline }.onValueChange(::rebuildMesh)
	@Group(OUTLINE_GROUP) private val blockOutlineMode by enumSetting("Block Outline Mode", DirectionMask.OutlineMode.And, "Outline mode") { outline }.onValueChange(::rebuildMesh)
	@Group(OUTLINE_GROUP) private val outlineConfig by configBlock(WorldLineSettings(this))
		.withEdits {
			hide(::color)
			forEachSetting {
				visibility { old -> { old() && outline } }
				onValueChange(::rebuildMesh)
			}
		}

	private val chunkedRenderer = chunkedRenderer("Block ESP Chunked Renderer", depthTest = { depthTest }) { position ->
		runSafe {
			val pos = position.toBlockPos()
			val state = blockState(pos)
			if (!BlockEspColors.isHighlighted(state.block, blocks)) return@chunkedRenderer

			val sides = if (mesh) {
				buildSideMesh(position) {
					BlockEspColors.isHighlighted(world.getBlockState(it).block, blocks)
				}
			} else DirectionMask.ALL

			val colors = BlockEspColors.resolve(blockId(state.block), blockColors, defaultFillColor, defaultLineColor)
			val shape = state.getOutlineShape(world, pos)
			val boxes =
				if (shape.isEmpty) listOf(Box(pos))
				else shape.boundingBoxes.map { it.offset(pos) }

			box(boxes, sides.inv(), colors.fill, colors.line)
		}
	}

	private fun RenderBuilder.box(boxes: List<Box>, ignoreSides: Int, fillColor: Color, lineColor: Color) {
		boxes.forEach { box ->
			box(box, outlineConfig) {
				hideSides(ignoreSides)
				if (fill) fillColor(fillColor) else hideFill()
				if (!outline) hideOutline()
				else {
					outlineColor(lineColor)
					outlineMode(blockOutlineMode)
				}
			}
		}
	}

	/** Gives a newly selected block its own color entry at the default line color. */
	private fun setBlockColor(block: Block, color: Color) {
		val updated = BlockEspColors.withBlockColor(blockColors, blockId(block), color)
		if (updated != blockColors) {
			blockColors.clear()
			blockColors.addAll(updated)
		}
	}

	/** Drops a deselected block's own color entry with the block itself. */
	private fun removeBlockColor(block: Block) {
		val updated = BlockEspColors.withoutBlockColor(blockColors, blockId(block))
		if (updated != blockColors) {
			blockColors.clear()
			blockColors.addAll(updated)
		}
	}

	private fun blockId(block: Block): String = Registries.BLOCK.getId(block).toString()

	private fun rebuildMesh(ctx: SafeContext, from: Any? = null, to: Any? = null): Unit = chunkedRenderer.rebuild()
}
