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

import com.lambda.pathfinding.BlockGoal
import com.lambda.pathfinding.GetToBlockGoal
import com.lambda.pathfinding.InvertedGoal
import com.lambda.pathfinding.NearGoal
import com.lambda.pathfinding.XZGoal
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tests for the backend-neutral goals consumers resolve through the
 * Pathfinding Backend interface. The satisfaction rules mirror the goals
 * consumers used through the previous direct backend calls: an exact block,
 * a block within a range, an x/z column at any height, standing beside a
 * block, and an inverted goal that is only left by re-evaluating the result.
 */
class PathfindingGoalTest {

    @Test
    fun `block goal is in goal only at its block`() {
        val goal = BlockGoal(BlockPos(10, 64, -5))

        assertTrue(goal.isInGoal(10, 64, -5))
        assertTrue(goal.isInGoal(BlockPos(10, 64, -5)))
        assertFalse(goal.isInGoal(9, 64, -5))
        assertFalse(goal.isInGoal(10, 65, -5))
        assertFalse(goal.isInGoal(10, 64, -4))
    }

    @Test
    fun `block goal heuristic is smaller closer to the block`() {
        val goal = BlockGoal(0, 0, 0)

        assertTrue(goal.heuristic(1, 0, 0) < goal.heuristic(5, 0, 0))
        assertEquals(0.0, goal.heuristic(0, 0, 0))
    }

    @Test
    fun `near goal is in goal within its range of the block`() {
        val goal = NearGoal(BlockPos(0, 64, 0), 3)

        assertTrue(goal.isInGoal(0, 64, 0))
        assertTrue(goal.isInGoal(3, 64, 0))
        assertTrue(goal.isInGoal(0, 64, -3))
        assertFalse(goal.isInGoal(4, 64, 0))
        assertFalse(goal.isInGoal(0, 64, 4))
    }

    @Test
    fun `near goal heuristic reaches zero inside the range and grows outside it`() {
        val goal = NearGoal(0, 64, 0, 3)

        assertEquals(0.0, goal.heuristic(0, 64, 0))
        assertTrue(goal.heuristic(6, 64, 0) > goal.heuristic(0, 64, 0))
    }

    @Test
    fun `xz goal is in goal at its column at any height`() {
        val goal = XZGoal(7, -2)

        assertTrue(goal.isInGoal(7, 64, -2))
        assertTrue(goal.isInGoal(7, -500, -2))
        assertFalse(goal.isInGoal(8, 64, -2))
        assertFalse(goal.isInGoal(7, 64, -3))
    }

    @Test
    fun `get to block goal is in goal at and beside the block but not away from it`() {
        val goal = GetToBlockGoal(BlockPos(0, 64, 0))

        assertTrue(goal.isInGoal(1, 64, 0))
        assertTrue(goal.isInGoal(0, 65, 0))
        assertTrue(goal.isInGoal(0, 64, -1))
        assertTrue(goal.isInGoal(0, 64, 0))
        assertFalse(goal.isInGoal(2, 64, 0))
        assertFalse(goal.isInGoal(1, 64, 1))
    }

    @Test
    fun `inverted goal never reports in goal and reverses the heuristic`() {
        val goal = InvertedGoal(BlockGoal(0, 0, 0))

        assertFalse(goal.isInGoal(0, 0, 0))
        assertFalse(goal.isInGoal(50, 0, 0))
        assertTrue(goal.heuristic(0, 0, 0) > goal.heuristic(50, 0, 0))
    }
}
