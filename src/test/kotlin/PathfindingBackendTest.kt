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

import com.lambda.pathfinding.PathfindingBackend
import com.lambda.pathfinding.PathfindingGoal
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for the Pathfinding Backend interface seam: a backend that only
 * implements the state and pathing operations inherits the goal factories
 * consumers resolve goals through, and each factory builds the goal those
 * consumers used before the prefactor. Owner-scoped cancellation is
 * exercised through the backend calls themselves.
 */
class PathfindingBackendTest {

    private class StubBackend : PathfindingBackend {
        override val isAvailable = true
        override val isPathing = false
        override val isBreaking = false
        override val isActive = false
        override val currentGoal: PathfindingGoal? = null
        override val commandPrefix: String? = null

        val pathedGoals = mutableListOf<Pair<PathfindingGoal, Any?>>()
        var cancelCount = 0
        val ownerCancels = mutableListOf<Any>()

        override fun setGoalAndPath(goal: PathfindingGoal, owner: Any?) {
            pathedGoals += goal to owner
        }

        override fun setGoal(goal: PathfindingGoal) = Unit

        override fun setGoalAndElytraPath(goal: PathfindingGoal) = Unit

        override fun cancel() {
            cancelCount++
        }

        override fun cancel(owner: Any) {
            ownerCancels += owner
        }

        override fun isInSelection(pos: BlockPos) = false
    }

    @Test
    fun `goal factories build the goals consumers resolve`() {
        val backend = StubBackend()
        val pos = BlockPos(3, 64, -7)

        assertTrue(backend.goalBlock(pos).isInGoal(pos))
        assertFalse(backend.goalBlock(pos).isInGoal(BlockPos(4, 64, -7)))
        assertTrue(backend.goalNear(pos, 2).isInGoal(BlockPos(5, 64, -7)))
        assertFalse(backend.goalNear(pos, 2).isInGoal(BlockPos(6, 64, -7)))
        assertFalse(backend.goalInverted(backend.goalBlock(pos)).isInGoal(pos))
        assertTrue(backend.goalXZ(3, -7).isInGoal(3, 0, -7))
        assertTrue(backend.goalGetToBlock(pos).isInGoal(BlockPos(4, 64, -7)))
    }

    @Test
    fun `setGoalAndPath and cancel reach the backend with the goal and owner`() {
        val backend = StubBackend()
        val owner = Any()
        val goal = backend.goalBlock(BlockPos(1, 2, 3))

        backend.setGoalAndPath(goal, owner)
        backend.cancel()
        backend.cancel(owner)

        assertSame(goal, backend.pathedGoals.single().first)
        assertSame(owner, backend.pathedGoals.single().second)
        assertEquals(1, backend.cancelCount)
        assertSame(owner, backend.ownerCancels.single())
    }
}
