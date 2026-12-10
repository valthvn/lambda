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

package com.lambda.pathfinding

import net.minecraft.util.math.BlockPos
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A destination for the [PathfindingBackend], resolved by consumers only
 * through the backend interface. Goals are backend-neutral: the active
 * backend translates the goal it is given into its own pathfinding goal,
 * so consumers never construct backend-specific goal objects themselves.
 *
 * Custom goals (such as build simulations) implement this interface
 * directly and are handed to the backend as-is.
 */
interface PathfindingGoal {
    fun isInGoal(x: Int, y: Int, z: Int): Boolean

    fun heuristic(x: Int, y: Int, z: Int): Double

    fun isInGoal(pos: BlockPos): Boolean = isInGoal(pos.x, pos.y, pos.z)

    fun heuristic(pos: BlockPos): Double = heuristic(pos.x, pos.y, pos.z)
}

/** A goal that is only reached at one exact block. */
data class BlockGoal(val x: Int, val y: Int, val z: Int) : PathfindingGoal {
    constructor(pos: BlockPos) : this(pos.x, pos.y, pos.z)

    override fun isInGoal(x: Int, y: Int, z: Int): Boolean =
        this.x == x && this.y == y && this.z == z

    override fun heuristic(x: Int, y: Int, z: Int): Double =
        (abs(x - this.x) + abs(y - this.y) + abs(z - this.z)).toDouble()
}

/** A goal that is reached anywhere within [range] blocks of a block. */
data class NearGoal(val x: Int, val y: Int, val z: Int, val range: Int) : PathfindingGoal {
    constructor(pos: BlockPos, range: Int) : this(pos.x, pos.y, pos.z, range)

    override fun isInGoal(x: Int, y: Int, z: Int): Boolean {
        val dx = x - this.x
        val dy = y - this.y
        val dz = z - this.z
        return dx * dx + dy * dy + dz * dz <= range * range
    }

    override fun heuristic(x: Int, y: Int, z: Int): Double {
        val dx = (x - this.x).toDouble()
        val dy = (y - this.y).toDouble()
        val dz = (z - this.z).toDouble()
        return (sqrt(dx * dx + dy * dy + dz * dz) - range).coerceAtLeast(0.0)
    }
}

/** A goal that is reached at an x/z column, at any height. */
data class XZGoal(val x: Int, val z: Int) : PathfindingGoal {
    override fun isInGoal(x: Int, y: Int, z: Int): Boolean =
        this.x == x && this.z == z

    override fun heuristic(x: Int, y: Int, z: Int): Double =
        (abs(x - this.x) + abs(z - this.z)).toDouble()
}

/**
 * A goal that is reached at a block or beside it: on top of it, under it,
 * or next to it. One block below counts as beside, matching the goal
 * consumers used for stopping next to a block rather than pathing onto it.
 */
data class GetToBlockGoal(val x: Int, val y: Int, val z: Int) : PathfindingGoal {
    constructor(pos: BlockPos) : this(pos.x, pos.y, pos.z)

    override fun isInGoal(x: Int, y: Int, z: Int): Boolean =
        distance(x, y, z) <= 1

    override fun heuristic(x: Int, y: Int, z: Int): Double =
        (distance(x, y, z) - 1).coerceAtLeast(0).toDouble()

    private fun distance(x: Int, y: Int, z: Int): Int {
        val dy = y - this.y
        // Below the block is measured from the block above it, as the
        // previous goal implementation measured it.
        val adjustedDy = if (dy < 0) abs(dy + 1) else dy
        return abs(x - this.x) + adjustedDy + abs(z - this.z)
    }
}

/**
 * A goal inverted from another goal: pathing is directed away from the
 * origin goal, which itself is never reported as reached. Consumers
 * re-evaluate what they are waiting for instead of relying on reaching
 * this goal.
 */
data class InvertedGoal(val origin: PathfindingGoal) : PathfindingGoal {
    override fun isInGoal(x: Int, y: Int, z: Int): Boolean = false

    override fun heuristic(x: Int, y: Int, z: Int): Double =
        -origin.heuristic(x, y, z)
}
