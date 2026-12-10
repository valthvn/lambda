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

/**
 * Tracks which owner submitted the currently owned goal.
 *
 * Only the owner of the goal that is still current may cancel it, so a
 * consumer finishing its work cannot cancel pathing another consumer has
 * since taken over. A goal tracked without an owner belongs to nobody
 * and cannot be cancelled by ownership.
 */
internal class GoalOwnerTracker<T> {
    private var ownedGoal: T? = null
    private var goalOwner: Any? = null

    fun track(goal: T, owner: Any?) {
        ownedGoal = goal
        goalOwner = owner
    }

    fun isCurrentGoalOf(currentGoal: T?, owner: Any): Boolean =
        goalOwner === owner && ownedGoal === currentGoal

    fun clear() {
        ownedGoal = null
        goalOwner = null
    }
}
