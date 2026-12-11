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

import net.minecraft.block.entity.AbstractFurnaceBlockEntity
import net.minecraft.block.entity.BarrelBlockEntity
import net.minecraft.block.entity.BlockEntity
import net.minecraft.block.entity.BrewingStandBlockEntity
import net.minecraft.block.entity.ChestBlockEntity
import net.minecraft.block.entity.ChiseledBookshelfBlockEntity
import net.minecraft.block.entity.CrafterBlockEntity
import net.minecraft.block.entity.DecoratedPotBlockEntity
import net.minecraft.block.entity.DispenserBlockEntity
import net.minecraft.block.entity.EnderChestBlockEntity
import net.minecraft.block.entity.HopperBlockEntity
import net.minecraft.block.entity.ShulkerBoxBlockEntity
import net.minecraft.block.entity.TrappedChestBlockEntity
import java.awt.Color

/**
 * The storage categories Storage ESP distinguishes, each with its own
 * highlight color. [OTHER] covers every remaining container block entity
 * (furnaces, dispensers, droppers, hoppers, brewing stands, chiseled
 * bookshelves, crafters and decorated pots).
 */
enum class StorageKind {
	CHEST,
	TRAPPED_CHEST,
	BARREL,
	SHULKER,
	ENDER_CHEST,
	OTHER
}

/**
 * Storage ESP decision logic, extracted headlessly from the module so the
 * opened-state and fade contracts are testable without a client. The
 * semantics mirror the Meteor Storage ESP reference: opened containers can
 * be hidden or recolored, and highlights fade in across the fade distance
 * instead of popping in when a block is right next to the camera.
 */
object StorageEspCore {
	/** Highlights at or below this fade alpha are skipped entirely. */
	const val MIN_FADE_ALPHA = 0.075

	/**
	 * Fade factor for a storage block at [squaredDistance] from the camera:
	 * the ratio of the squared distance to the squared fade distance while
	 * inside the fade range, and full opacity beyond it. A non-positive
	 * fade distance disables fading. This mirrors the reference behavior,
	 * including that a block touching the camera is fully faded out.
	 */
	fun fadeAlpha(squaredDistance: Double, fadeDistance: Double): Double {
		if (fadeDistance <= 0.0) return 1.0
		val fadeSquared = fadeDistance * fadeDistance
		if (squaredDistance > fadeSquared) return 1.0
		return squaredDistance / fadeSquared
	}

	fun isVisible(alpha: Double) = alpha >= MIN_FADE_ALPHA

	fun storageKind(blockEntity: BlockEntity): StorageKind? = storageKind(blockEntity.javaClass)

	/**
	 * Classifies a block-entity class into its storage category, or null
	 * when it is not a storage block. Trapped chests are checked before
	 * plain chests because a trapped chest's block entity extends the
	 * plain chest's block entity class. Droppers classify through their
	 * dispenser superclass and the furnace family through the abstract
	 * furnace superclass, matching the reference "other" bucket.
	 */
	fun storageKind(type: Class<out BlockEntity>): StorageKind? = when {
		TrappedChestBlockEntity::class.java.isAssignableFrom(type) -> StorageKind.TRAPPED_CHEST
		ChestBlockEntity::class.java.isAssignableFrom(type) -> StorageKind.CHEST
		BarrelBlockEntity::class.java.isAssignableFrom(type) -> StorageKind.BARREL
		ShulkerBoxBlockEntity::class.java.isAssignableFrom(type) -> StorageKind.SHULKER
		EnderChestBlockEntity::class.java.isAssignableFrom(type) -> StorageKind.ENDER_CHEST
		AbstractFurnaceBlockEntity::class.java.isAssignableFrom(type) ||
			BrewingStandBlockEntity::class.java.isAssignableFrom(type) ||
			ChiseledBookshelfBlockEntity::class.java.isAssignableFrom(type) ||
			CrafterBlockEntity::class.java.isAssignableFrom(type) ||
			DecoratedPotBlockEntity::class.java.isAssignableFrom(type) ||
			DispenserBlockEntity::class.java.isAssignableFrom(type) ||
			HopperBlockEntity::class.java.isAssignableFrom(type) -> StorageKind.OTHER
		else -> null
	}

	/**
	 * Resolves the color a storage block renders with, or null when it must
	 * not render at all. Hiding opened containers wins over the opened
	 * color; an opened color with zero opacity means "no recoloring".
	 */
	fun resolveColor(opened: Boolean, hideOpened: Boolean, openedColor: Color, typeColor: Color): Color? = when {
		opened && hideOpened -> null
		opened && openedColor.alpha > 0 -> openedColor
		else -> typeColor
	}
}
