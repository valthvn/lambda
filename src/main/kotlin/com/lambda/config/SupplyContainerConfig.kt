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

package com.lambda.config

import com.lambda.Lambda.LOG
import com.lambda.config.categories.SupplyContainerCategory
import com.lambda.config.settings.collections.collectionSetting
import com.lambda.core.Loadable
import com.lambda.module.modules.world.SupplyContainerId
import com.lambda.module.modules.world.SupplyContainerSelection

/**
 * The persisted Supply Container selection, kept in its own configuration
 * category so it survives client restarts independently of module
 * settings and is never rewritten by a module config save.
 *
 * This is the state later Auto Print tickets consume: the fetch loop
 * (ticket 26) reads the active selections through [existing] and the
 * elytra travel (ticket 27) goes through the same seams. Toggling saves
 * immediately, so a selection is not lost to a crash before the periodic
 * category save runs.
 */
object SupplyContainerConfig : Loadable, Config("Supply Containers", SupplyContainerCategory) {

	/** The persisted selection entries, one encoded container per entry. */
	val selection by collectionSetting("Selected Supply Containers", emptySet<String>(), serialize = true)

	/** Toggles [id] and persists the result. Returns the new membership. */
	fun toggle(id: SupplyContainerId): Boolean {
		val nowSelected = SupplyContainerSelection.toggle(selection, id)
		SupplyContainerCategory.trySaveToFile()
		return nowSelected
	}

	fun isSelected(id: SupplyContainerId): Boolean =
		SupplyContainerSelection.isSelected(selection, id)

	/** Every decodable selected container, in stored order. */
	fun all(): List<SupplyContainerId> = SupplyContainerSelection.all(selection)

	/** The selected containers in [dimension] only. */
	fun inDimension(dimension: String): List<SupplyContainerId> =
		SupplyContainerSelection.inDimension(selection, dimension)

	/**
	 * The selected containers in [dimension] whose block still exists
	 * according to [exists]. Broken or missing blocks drop out here
	 * instead of crashing a later Auto Print run.
	 */
	fun existing(dimension: String, exists: (SupplyContainerId) -> Boolean): List<SupplyContainerId> =
		SupplyContainerSelection.existing(selection, dimension, exists)

	/** Drops entries that no longer decode. Returns how many were removed. */
	fun pruneInvalidEntries(): Int {
		val pruned = SupplyContainerSelection.pruneInvalid(selection)
		if (pruned > 0) LOG.info("pruned $pruned invalid Supply Container entr${if (pruned == 1) "y" else "ies"}")
		return pruned
	}
}
