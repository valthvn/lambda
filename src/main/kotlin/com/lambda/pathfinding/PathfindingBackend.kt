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

/**
 * The internal Pathfinding Backend interface: the single seam through
 * which every consumer reaches pathfinding.
 *
 * Exactly one backend is active at a time ([active]). It exposes exactly
 * what consumers use today — resolving goals, starting and cancelling
 * pathing (including elytra pathing), reporting pathing state, the
 * current goal and command prefix, and checking the backend's selection —
 * and nothing more. Swapping the backend means implementing this
 * interface, not rewriting the consumers.
 */
interface PathfindingBackend {
    /** Whether the backend implementation is loaded and usable. */
    val isAvailable: Boolean

    /** Whether the backend is currently pathing. */
    val isPathing: Boolean

    /** Whether the backend is currently breaking a block. */
    val isBreaking: Boolean

    /** Whether the backend is active (pathing, calculating a goal, etc.). */
    val isActive: Boolean

    /** The goal the backend is currently working towards, if any. */
    val currentGoal: PathfindingGoal?

    /** The chat prefix that drives the backend itself, if it has one. */
    val commandPrefix: String?

    /** A goal at one exact block. */
    fun goalBlock(pos: BlockPos): PathfindingGoal = BlockGoal(pos)

    /** A goal anywhere within [range] blocks of a block. */
    fun goalNear(pos: BlockPos, range: Int): PathfindingGoal = NearGoal(pos, range)

    /** A goal inverted from [goal], directing pathing away from it. */
    fun goalInverted(goal: PathfindingGoal): PathfindingGoal = InvertedGoal(goal)

    /** An elytra-style goal at an x/z column, at any height. */
    fun goalXZ(x: Int, z: Int): PathfindingGoal = XZGoal(x, z)

    /** A goal that stops beside a block rather than on top of it. */
    fun goalGetToBlock(pos: BlockPos): PathfindingGoal = GetToBlockGoal(pos)

    /** Sets [goal] and starts pathing to it, owned by [owner] if given. */
    fun setGoalAndPath(goal: PathfindingGoal, owner: Any? = null)

    /** Sets [goal] without starting to path. */
    fun setGoal(goal: PathfindingGoal)

    /** Sets [goal] and starts elytra pathing to it. */
    fun setGoalAndElytraPath(goal: PathfindingGoal)

    /** Cancels all backend pathing. */
    fun cancel()

    /**
     * Cancels pathing only while [owner] still owns the current goal, so
     * a consumer finishing cannot cancel another consumer's pathing.
     */
    fun cancel(owner: Any)

    /** Whether [pos] is inside any of the backend's current selections. */
    fun isInSelection(pos: BlockPos): Boolean

    companion object {
        /** The single active Pathfinding Backend. */
        @JvmStatic
        val active: PathfindingBackend = BaritonePathfindingBackend
    }
}
