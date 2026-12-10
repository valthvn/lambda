/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.pathfinding.PathfindingBackend
import com.lambda.pathfinding.PathfindingGoal
import net.minecraft.util.math.BlockPos

/**
 * A fake Pathfinding Backend for benchmark tests: named like a real backend
 * so the candidate id derived from it is "fake", and it records every goal
 * handed to it through the interface.
 */
class FakePathfindingBackend(var available: Boolean = true) : PathfindingBackend {
    override val isPathing = false
    override val isBreaking = false
    override val isActive = false
    override val currentGoal: PathfindingGoal? = null
    override val commandPrefix: String? = null

    override val isAvailable: Boolean
        get() = available

    val pathedGoals = mutableListOf<PathfindingGoal>()
    val elytraGoals = mutableListOf<PathfindingGoal>()
    val setGoals = mutableListOf<PathfindingGoal>()
    var cancelCount = 0

    override fun setGoalAndPath(goal: PathfindingGoal, owner: Any?) {
        pathedGoals += goal
    }

    override fun setGoal(goal: PathfindingGoal) {
        setGoals += goal
    }

    override fun setGoalAndElytraPath(goal: PathfindingGoal) {
        elytraGoals += goal
    }

    override fun cancel() {
        cancelCount++
    }

    override fun cancel(owner: Any) {
        cancelCount++
    }

    override fun isInSelection(pos: BlockPos) = false
}
