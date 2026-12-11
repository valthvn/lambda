/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.interaction.manager.managers.hotbar

import net.minecraft.client.network.ClientPlayerEntity
import net.minecraft.component.DataComponentTypes
import net.minecraft.item.Items
import net.minecraft.util.Hand

/**
 * Builds the [ActiveItemUse] exclusion state from the live player for the
 * Hidden Swap arbitration. While the player is actively using an item --
 * shielding with a blocks-attacks item, using the offhand, eating or
 * drinking a consumable, or drawing a bow or crossbow -- the visible item
 * must stay in hand, so no hidden swap may acquire or renew then.
 */
object PlayerHiddenSwapExclusions {

	fun activeItemUse(player: ClientPlayerEntity): ActiveItemUse {
		if (!player.isUsingItem) return ActiveItemUse(usingItem = false)

		val activeItem = player.getActiveItem()
		val shielding = activeItem.get(DataComponentTypes.BLOCKS_ATTACKS) != null ||
			activeItem.item == Items.SHIELD
		val drawingBow = activeItem.item == Items.BOW || activeItem.item == Items.CROSSBOW
		val consuming = activeItem.get(DataComponentTypes.FOOD) != null ||
			activeItem.get(DataComponentTypes.POTION_CONTENTS) != null ||
			activeItem.item == Items.MILK_BUCKET

		return ActiveItemUse(
			usingItem = true,
			offHandUse = player.getActiveHand() == Hand.OFF_HAND,
			shielding = shielding,
			drawingBow = drawingBow,
			consuming = consuming
		)
	}

	fun isExcluded(player: ClientPlayerEntity): Boolean =
		HiddenSwapExclusions.isExcluded(activeItemUse(player))
}
