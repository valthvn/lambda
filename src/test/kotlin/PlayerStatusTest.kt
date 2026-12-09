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

import com.lambda.interaction.handler.handlers.IdentitySets
import com.lambda.interaction.handler.handlers.PlayerStatus
import com.lambda.interaction.handler.handlers.PlayerStatusColors
import java.awt.Color
import java.util.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerStatusTest {

    private val first = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6")
    private val second = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @Test
    fun `enemy wins over friend when both contain the identity`() {
        assertEquals(PlayerStatus.Enemy, IdentitySets.resolve(isFriend = true, isEnemy = true))
        assertEquals(PlayerStatus.Friend, IdentitySets.resolve(isFriend = true, isEnemy = false))
        assertEquals(PlayerStatus.Enemy, IdentitySets.resolve(isFriend = false, isEnemy = true))
        assertEquals(PlayerStatus.Normal, IdentitySets.resolve(isFriend = false, isEnemy = false))
    }

    @Test
    fun `adding a friend removes the identity from enemies`() {
        val friends = mutableListOf<UUID>()
        val enemies = mutableListOf(first)

        assertTrue(IdentitySets.addFriend(friends, enemies, first))
        assertEquals(listOf(first), friends)
        assertEquals(emptyList(), enemies)

        assertFalse(IdentitySets.addFriend(friends, enemies, first))
        assertEquals(listOf(first), friends)
    }

    @Test
    fun `adding an enemy removes the identity from friends`() {
        val friends = mutableListOf(first)
        val enemies = mutableListOf<UUID>()

        assertTrue(IdentitySets.addEnemy(friends, enemies, first))
        assertEquals(emptyList<UUID>(), friends)
        assertEquals(listOf(first), enemies)

        assertFalse(IdentitySets.addEnemy(friends, enemies, first))
        assertEquals(listOf(first), enemies)
    }

    @Test
    fun `adding resolves a residual conflict in the targeted set`() {
        val friends = mutableListOf(first)
        val enemies = mutableListOf(first)

        assertTrue(IdentitySets.addFriend(friends, enemies, first))
        assertEquals(listOf(first), friends)
        assertEquals(emptyList<UUID>(), enemies)

        val friends2 = mutableListOf(first)
        val enemies2 = mutableListOf(first)
        assertTrue(IdentitySets.addEnemy(friends2, enemies2, first))
        assertEquals(emptyList<UUID>(), friends2)
        assertEquals(listOf(first), enemies2)
    }

    @Test
    fun `pruning conflicts keeps enemies and drops overlapping friends only`() {
        val friends = mutableListOf(first, second)
        val enemies = mutableListOf(first)

        assertEquals(1, IdentitySets.pruneConflicts(friends, enemies))
        assertEquals(listOf(second), friends)
        assertEquals(listOf(first), enemies)
        assertEquals(0, IdentitySets.pruneConflicts(friends, enemies))
    }

    @Test
    fun `default status colors are friend blue-cyan normal green and enemy red`() {
        assertEquals(Color(0, 255, 255), PlayerStatusColors.FRIEND)
        assertEquals(Color(0, 255, 0), PlayerStatusColors.NORMAL)
        assertEquals(Color(255, 0, 0), PlayerStatusColors.ENEMY)
        assertTrue(
            setOf(PlayerStatusColors.FRIEND, PlayerStatusColors.NORMAL, PlayerStatusColors.ENEMY).size == 3
        )
    }
}
