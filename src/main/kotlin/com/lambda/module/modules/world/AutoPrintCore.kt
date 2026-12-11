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
 * Why an Auto Print session stopped. Every stop is final for the session:
 * it notifies in chat and only a manual re-enable (a fresh session)
 * resumes building.
 */
enum class AutoPrintStopReason(val description: String) {
    PLAYER_DEATH("you died"),
    SCHEMATIC_UNLOADED("the loaded Schematic was unloaded"),
    SCHEMATIC_CHANGED("the loaded Schematic changed"),
    PLACEMENT_RETRIES_EXHAUSTED("placement retries were exhausted"),
    MATERIAL_NOT_FOUND("a needed material was not found in any selected Supply Container"),
    SUPPLY_CONTAINER_UNREACHABLE("a Supply Container could not be reached"),
    INVENTORY_FULL("there is no inventory space for a fetched material")
}

/**
 * Placement ordering for Auto Print, extracted headlessly from the module
 * so the layering contract is testable without a client: strictly
 * bottom-up between layers, nearest feasible placement first within a
 * layer. "Feasible" (reachable, supportable, scaffoldable) is decided by
 * Printer's simulation inside the build task; this ordering only decides
 * which layer is being built and which placement is targeted first.
 */
object AutoPrintPlanner {

    /** The lowest y among [positions], or null when there is nothing to build. */
    fun lowestIncompleteLayerY(positions: Collection<BlockPos>): Int? =
        positions.minOfOrNull { it.y }

    /**
     * [positions] in build order: layer ascending, then nearest to
     * [playerPos] first, with coordinates as a deterministic tie-break.
     */
    fun orderForBuilding(positions: Collection<BlockPos>, playerPos: BlockPos): List<BlockPos> =
        positions.sortedWith(compareBy<BlockPos> { it.y }.then(nearestFirst(playerPos)))

    /**
     * The targets of the lowest incomplete layer only, nearest first.
     * Higher layers are never returned while a lower layer is incomplete,
     * which is what makes the build strictly bottom-up.
     */
    fun currentLayerTargets(positions: Collection<BlockPos>, playerPos: BlockPos): List<BlockPos> {
        val layerY = lowestIncompleteLayerY(positions) ?: return emptyList()
        return positions.filter { it.y == layerY }.sortedWith(nearestFirst(playerPos))
    }

    private fun nearestFirst(playerPos: BlockPos): Comparator<BlockPos> =
        compareBy<BlockPos> { distSq(it, playerPos) }
            .thenBy { it.x }
            .thenBy { it.z }
            .thenBy { it.y }

    private fun distSq(a: BlockPos, b: BlockPos): Long {
        val dx = (a.x - b.x).toLong()
        val dy = (a.y - b.y).toLong()
        val dz = (a.z - b.z).toLong()
        return dx * dx + dy * dy + dz * dz
    }
}

/**
 * The retry and safety-stop state of one Auto Print run, extracted
 * headlessly from the module. A session binds to the fingerprint of the
 * Schematic loaded when the run started; death, the Schematic being
 * unloaded or changed, a placement exhausting its retries, and the
 * supply fetching stops (material nowhere, container unreachable, no
 * inventory space) stop it.
 * Once stopped, a session reports its original stop reason forever —
 * resuming always means a new session, created by the module on manual
 * re-enable.
 *
 * @param maxRetries failed attempts per placement before a stop.
 */
class AutoPrintSession(private val maxRetries: Int) {

    init {
        require(maxRetries >= 1) { "maxRetries must be at least 1" }
    }

    /** The reason this session stopped, or null while it is still running. */
    var stopReason: AutoPrintStopReason? = null
        private set

    private var schematicFingerprint: String? = null
    private val failures = mutableMapOf<BlockPos, Int>()

    val isStopped: Boolean get() = stopReason != null

    /**
     * Binds the session to the currently loaded Schematic. The first
     * non-null fingerprint binds without stopping; a later null (unloaded)
     * or different (changed) fingerprint stops the session.
     *
     * @return the stop reason if the session stopped, else null.
     */
    fun bindSchematic(fingerprint: String?): AutoPrintStopReason? {
        stopReason?.let { return it }
        if (schematicFingerprint == null) {
            schematicFingerprint = fingerprint
            return null
        }
        return when {
            fingerprint == null -> stop(AutoPrintStopReason.SCHEMATIC_UNLOADED)
            fingerprint != schematicFingerprint -> stop(AutoPrintStopReason.SCHEMATIC_CHANGED)
            else -> null
        }
    }

    /** Player death always stops the session. */
    fun onPlayerDeath(): AutoPrintStopReason? =
        stopReason ?: stop(AutoPrintStopReason.PLAYER_DEATH)

    /** A needed material held by no selected Supply Container stops the session. */
    fun onMaterialNotFound(): AutoPrintStopReason? =
        stopReason ?: stop(AutoPrintStopReason.MATERIAL_NOT_FOUND)

    /** A Supply Container that cannot be reached or opened stops the session. */
    fun onSupplyContainerUnreachable(): AutoPrintStopReason? =
        stopReason ?: stop(AutoPrintStopReason.SUPPLY_CONTAINER_UNREACHABLE)

    /** A fetch with nowhere to put the items stops the session. */
    fun onInventoryFull(): AutoPrintStopReason? =
        stopReason ?: stop(AutoPrintStopReason.INVENTORY_FULL)

    /**
     * Records one failed attempt at [pos]. The session stops when the
     * failures for that placement reach the configured attempt budget.
     *
     * @return the stop reason if this failure exhausted the budget.
     */
    fun recordFailure(pos: BlockPos): AutoPrintStopReason? {
        stopReason?.let { return it }
        val count = (failures[pos] ?: 0) + 1
        failures[pos] = count
        return if (count >= maxRetries) stop(AutoPrintStopReason.PLACEMENT_RETRIES_EXHAUSTED) else null
    }

    /** A placement that now matches the Schematic clears its failures. */
    fun recordSuccess(pos: BlockPos) {
        failures.remove(pos)
    }

    fun failuresFor(pos: BlockPos): Int = failures[pos] ?: 0

    private fun stop(reason: AutoPrintStopReason): AutoPrintStopReason {
        stopReason = reason
        return reason
    }
}
