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

import com.lambda.interaction.handler.handlers.SocialClickAction
import com.lambda.interaction.handler.handlers.SocialClicks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SocialClickTest {

    @Test
    fun `plain middle click adds a friend when nothing else is satisfied`() {
        assertEquals(
            SocialClickAction.AddFriend,
            SocialClicks.choose(listOf(SocialClickAction.AddFriend to 0))
        )
    }

    @Test
    fun `shift middle click removes the friend instead of adding one`() {
        assertEquals(
            SocialClickAction.RemoveFriend,
            SocialClicks.choose(
                listOf(
                    SocialClickAction.AddFriend to 0,
                    SocialClickAction.RemoveFriend to 1
                )
            )
        )
    }

    @Test
    fun `alt middle click adds an enemy instead of a friend`() {
        assertEquals(
            SocialClickAction.AddEnemy,
            SocialClicks.choose(
                listOf(
                    SocialClickAction.AddFriend to 0,
                    SocialClickAction.AddEnemy to 1
                )
            )
        )
    }

    @Test
    fun `alt shift middle click removes the enemy above every other bind`() {
        assertEquals(
            SocialClickAction.RemoveEnemy,
            SocialClicks.choose(
                listOf(
                    SocialClickAction.AddFriend to 0,
                    SocialClickAction.RemoveFriend to 1,
                    SocialClickAction.AddEnemy to 1,
                    SocialClickAction.RemoveEnemy to 2
                )
            )
        )
    }

    @Test
    fun `no satisfied bind chooses nothing`() {
        assertNull(SocialClicks.choose(emptyList()))
    }

    @Test
    fun `removal wins a tie against adding at the same modifier count`() {
        assertEquals(
            SocialClickAction.RemoveEnemy,
            SocialClicks.choose(
                listOf(
                    SocialClickAction.AddFriend to 1,
                    SocialClickAction.RemoveEnemy to 1
                )
            )
        )
        assertEquals(
            SocialClickAction.AddEnemy,
            SocialClicks.choose(
                listOf(
                    SocialClickAction.RemoveFriend to 1,
                    SocialClickAction.AddEnemy to 1
                )
            )
        )
    }
}
