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

import com.lambda.pathfinding.GoalOwnerTracker
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tests for the ownership guard behind owner-scoped cancellation: a task
 * may only cancel pathing while the goal it set is still the current goal,
 * so one consumer finishing never cancels another consumer's pathing.
 */
class GoalOwnerTrackerTest {

    @Test
    fun `owner of the current goal may cancel it`() {
        val tracker = GoalOwnerTracker<String>()
        val owner = Any()
        val goal = "goal"

        tracker.track(goal, owner)

        assertTrue(tracker.isCurrentGoalOf(goal, owner))
    }

    @Test
    fun `a different owner or a replaced goal may not cancel`() {
        val tracker = GoalOwnerTracker<String>()
        val owner = Any()
        val otherOwner = Any()
        val goal = "goal"

        tracker.track(goal, owner)

        assertFalse(tracker.isCurrentGoalOf(goal, otherOwner))
        assertFalse(tracker.isCurrentGoalOf("other goal", owner))
        assertFalse(tracker.isCurrentGoalOf(null, owner))
    }

    @Test
    fun `tracking a new goal and clearing both drop the previous ownership`() {
        val tracker = GoalOwnerTracker<String>()
        val owner = Any()

        tracker.track("first", owner)
        tracker.track("second", owner)

        assertFalse(tracker.isCurrentGoalOf("first", owner))
        assertTrue(tracker.isCurrentGoalOf("second", owner))

        tracker.clear()

        assertFalse(tracker.isCurrentGoalOf("second", owner))
    }

    @Test
    fun `a goal tracked without an owner belongs to nobody`() {
        val tracker = GoalOwnerTracker<String>()

        tracker.track("goal", null)

        assertFalse(tracker.isCurrentGoalOf("goal", Any()))
    }
}
