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

package com.lambda.module.modules.world

import net.minecraft.util.math.BlockPos

/**
 * Identity of one selected Supply Container: a chest or shulker box block
 * at a position in a dimension. The dimension is part of the identity
 * because the same coordinates in another dimension are a different block.
 */
data class SupplyContainerId(
    val dimension: String,
    val x: Int,
    val y: Int,
    val z: Int
) {
    val pos: BlockPos get() = BlockPos(x, y, z)

    companion object {
        fun of(dimension: String, pos: BlockPos) =
            SupplyContainerId(dimension, pos.x, pos.y, pos.z)
    }
}

/**
 * Supply Container selection logic, extracted headlessly from the module
 * and its dedicated configuration so the toggle and persistence contract
 * is testable without a client.
 *
 * The persisted form is one string per selected container,
 * `dimension|x,y,z` (for example `minecraft:overworld|1,64,2`), stored by
 * `SupplyContainerConfig` in its own configuration category. Strings that
 * do not decode are skipped everywhere instead of crashing later runs:
 * a hand-edited or damaged entry must never take the selection down with
 * it, and a selected block that was broken in the world simply stops
 * being reported by [existing].
 */
object SupplyContainerSelection {

    /** The persisted form of [id]. */
    fun encode(id: SupplyContainerId): String =
        "${id.dimension}|${id.x},${id.y},${id.z}"

    /** Parses a persisted entry, or null when it is not a valid entry. */
    fun decode(value: String): SupplyContainerId? {
        val parts = value.split("|")
        if (parts.size != 2) return null

        val dimension = parts[0]
        if (dimension.isBlank()) return null

        val coords = parts[1].split(",")
        if (coords.size != 3) return null

        val x = coords[0].toIntOrNull() ?: return null
        val y = coords[1].toIntOrNull() ?: return null
        val z = coords[2].toIntOrNull() ?: return null
        return SupplyContainerId(dimension, x, y, z)
    }

    /**
     * Toggles [id] in [selected].
     *
     * @return the new membership: true when the container is now selected.
     */
    fun toggle(selected: MutableCollection<String>, id: SupplyContainerId): Boolean {
        val encoded = encode(id)
        return if (selected.remove(encoded)) false
        else {
            selected.add(encoded)
            true
        }
    }

    fun isSelected(selected: Collection<String>, id: SupplyContainerId): Boolean =
        encode(id) in selected

    /** Every decodable selection, in stored order, without duplicates. */
    fun all(selected: Collection<String>): List<SupplyContainerId> =
        selected.mapNotNull { decode(it) }.distinct()

    /** The decodable selections in [dimension] only. */
    fun inDimension(selected: Collection<String>, dimension: String): List<SupplyContainerId> =
        all(selected).filter { it.dimension == dimension }

    /**
     * The selections in [dimension] for which [exists] reports a block
     * that is still there. This is the seam later Auto Print runs consume:
     * broken or missing blocks (and entries in other dimensions) drop out
     * here instead of failing a run.
     */
    fun existing(
        selected: Collection<String>,
        dimension: String,
        exists: (SupplyContainerId) -> Boolean
    ): List<SupplyContainerId> =
        inDimension(selected, dimension).filter(exists)

    /**
     * Removes every entry that no longer decodes.
     *
     * @return how many entries were removed.
     */
    fun pruneInvalid(selected: MutableCollection<String>): Int {
        val invalid = selected.filter { decode(it) == null }
        selected.removeAll(invalid.toSet())
        return invalid.size
    }
}
