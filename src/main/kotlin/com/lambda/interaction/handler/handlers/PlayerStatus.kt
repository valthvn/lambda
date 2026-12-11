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

package com.lambda.interaction.handler.handlers

import java.awt.Color
import java.util.UUID

/**
 * Social status of a player identity. Friend and Enemy are mutually
 * exclusive; when a residual conflict contains both, Enemy wins.
 */
enum class PlayerStatus {
    Friend,
    Normal,
    Enemy
}

/**
 * Shared default colors for the three player statuses. Consumers use these
 * as their setting defaults, so a value the user customized (persisted in
 * their config) is preserved while fresh installs get these defaults.
 */
object PlayerStatusColors {
    val FRIEND = Color(0, 255, 255)
    val NORMAL = Color(0, 255, 0)
    val ENEMY = Color(255, 0, 0)
}

/**
 * Pure Friend/Enemy set logic, kept free of client state so the
 * exclusivity and precedence rules can be verified directly.
 */
object IdentitySets {

    fun resolve(isFriend: Boolean, isEnemy: Boolean): PlayerStatus = when {
        isEnemy -> PlayerStatus.Enemy
        isFriend -> PlayerStatus.Friend
        else -> PlayerStatus.Normal
    }

    /** Adds [uuid] to friends and removes it from enemies. Returns true if either set changed. */
    fun addFriend(friends: MutableCollection<UUID>, enemies: MutableCollection<UUID>, uuid: UUID): Boolean {
        val removedEnemy = enemies.remove(uuid)
        val addedFriend = if (uuid in friends) false else friends.add(uuid)
        return removedEnemy || addedFriend
    }

    /** Adds [uuid] to enemies and removes it from friends. Returns true if either set changed. */
    fun addEnemy(friends: MutableCollection<UUID>, enemies: MutableCollection<UUID>, uuid: UUID): Boolean {
        val removedFriend = friends.remove(uuid)
        val addedEnemy = if (uuid in enemies) false else enemies.add(uuid)
        return removedFriend || addedEnemy
    }

    /**
     * Drops every friend that is also an enemy, keeping the enemy entry.
     * Returns how many conflicting friend entries were removed.
     */
    fun pruneConflicts(friends: MutableCollection<UUID>, enemies: MutableCollection<UUID>): Int {
        val conflicts = friends.filter { it in enemies }
        friends.removeAll(conflicts.toSet())
        return conflicts.size
    }
}

/**
 * One action of the middle-click Friend/Enemy interaction family.
 * The removal variation of each list is its shifted counterpart.
 */
enum class SocialClickAction {
    AddFriend,
    RemoveFriend,
    AddEnemy,
    RemoveEnemy
}

/**
 * Pure resolution of simultaneously satisfied social click binds.
 *
 * Several binds can be satisfied by one press (a plain middle-click also
 * satisfies the shifted and alt binds), so the bind carrying the most
 * modifiers wins: with the default binds, plain middle-click adds a
 * Friend, shift+middle-click removes the Friend, alt+middle-click adds
 * an Enemy and alt+shift+middle-click removes the Enemy. Ties at the
 * same modifier count break deterministically toward removal, then
 * toward Enemies, so rebinding two actions onto the same combo still
 * has one stable winner instead of depending on listener order.
 */
object SocialClicks {

    /**
     * Chooses the winning action among the [satisfied] actions, each
     * paired with its bind's modifier count, or null when none apply.
     */
    fun choose(satisfied: List<Pair<SocialClickAction, Int>>): SocialClickAction? =
        satisfied.maxWithOrNull(
            compareBy<Pair<SocialClickAction, Int>> { (_, modifiers) -> modifiers }
                .thenBy { (action, _) -> priority(action) }
        )?.first

    private fun priority(action: SocialClickAction) = when (action) {
        SocialClickAction.RemoveEnemy -> 3
        SocialClickAction.AddEnemy -> 2
        SocialClickAction.RemoveFriend -> 1
        SocialClickAction.AddFriend -> 0
    }
}
