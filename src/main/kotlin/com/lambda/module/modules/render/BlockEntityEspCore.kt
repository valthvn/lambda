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

import com.lambda.context.SafeContext
import net.minecraft.block.entity.BlockEntity
import net.minecraft.util.math.Box

/**
 * The block-entity scan and box computation shared by the unified ESP
 * module and the split ESP modules (Storage ESP today, Block ESP later).
 *
 * This is the exact chunk walk the unified ESP module used for its
 * block-entity section: every loaded chunk's block entities are visited,
 * and a block entity's boxes are its outline shape's bounding boxes
 * offset to its position. Selection, colors and draw calls stay with the
 * calling module so each ESP module keeps its own settings.
 */
object BlockEntityEspCore {

	context(safeContext: SafeContext)
	fun forEachBlockEntity(action: (BlockEntity) -> Unit) {
		val chunks = safeContext.world.chunkManager.chunks.chunks
		(0 until chunks.length()).forEach { chunk ->
			chunks.get(chunk)?.blockEntities?.values?.forEach(action)
		}
	}

	context(safeContext: SafeContext)
	fun boxesOf(blockEntity: BlockEntity): List<Box> =
		blockEntity.cachedState.getOutlineShape(safeContext.world, blockEntity.pos).boundingBoxes.map { box ->
			box.offset(blockEntity.pos)
		}
}
