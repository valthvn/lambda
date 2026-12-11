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

package com.lambda.module.modules.enemy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.context.SafeContext
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.gui.core.observeSafe
import com.lambda.gui.hud.HudText
import com.lambda.interaction.handler.handlers.EnemyEntries
import com.lambda.interaction.handler.handlers.EnemyEntry
import com.lambda.interaction.handler.handlers.EnemyPresenceTracker
import com.lambda.interaction.handler.handlers.FriendHandler
import com.lambda.module.HudModule
import com.lambda.module.ModuleTag
import java.util.UUID

/**
 * The module in the Enemy category (shown with its UI label in the
 * ClickGUI) listing the user's Enemies as a toggleable HUD element.
 *
 * Membership stays manual-only: this module only reads the persisted
 * Enemy set and records when its members are seen online. It never
 * adds anyone, and removal stays with the shared Friends and Enemies
 * ClickGUI panel, which exercises the same exclusivity and persistence
 * rules as every other adding surface.
 */
@Suppress("unused")
object EnemyList : HudModule(
    name = "FDP List",
    description = "Lists your Enemies with online, last-seen, and distance state. Remove Enemies from the Friends and Enemies panel",
    tag = ModuleTag.ENEMIES
) {
    private val showDistance by boolSetting("Show Distance", true, "Show the distance to an Enemy when they are in range in the world")
    private val showOffline by boolSetting("Show Offline", true, "Also list Enemies who are not currently online, with their last-seen state")

    private val presence = EnemyPresenceTracker()

    private data class HudRows(val hasEnemies: Boolean, val rows: List<Pair<String, String>>)

    init {
        // Records sightings of identities already in the Enemy set, even
        // while this HUD is disabled, so last-seen stays current. No
        // event here (or anywhere) adds to that set automatically.
        listen<TickEvent.Post>(alwaysListen = true) {
            val enemies = FriendHandler.enemies.toSet()
            presence.retain(enemies)
            if (enemies.isEmpty()) return@listen
            presence.observe(onlineEnemyIds(enemies), System.currentTimeMillis())
        }
    }

    @Composable
    override fun Content() {
        val shown by observeSafe {
            val entries = enemyEntries()
            val distanceShown = showDistance
            val offlineShown = showOffline
            val now = System.currentTimeMillis()
            HudRows(
                hasEnemies = entries.isNotEmpty(),
                rows = entries
                    .filter { offlineShown || it.online }
                    .map { it.name to EnemyEntries.stateText(it, now, distanceShown) }
            )
        }
        val rows = shown?.rows.orEmpty()

        Column {
            if (rows.isEmpty()) {
                HudText(if (shown?.hasEnemies == true) "No enemies online" else "No enemies")
            } else {
                rows.forEach { (name, state) ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        HudText(name)
                        HudText(state)
                    }
                }
            }
        }
    }

    private fun SafeContext.onlineEnemyIds(enemies: Set<UUID>): Set<UUID> =
        connection.playerList
            .mapNotNull { entry -> entry.profile.id.takeIf { it in enemies } }
            .toSet()

    private fun SafeContext.enemyEntries(): List<EnemyEntry> {
        val enemies = FriendHandler.enemies.toSet()
        val onlineIds = onlineEnemyIds(enemies)
        val distances: Map<UUID, Double> = world.players
            .filter { it.uuid in enemies }
            .associate { it.uuid to player.distanceTo(it).toDouble() }
        val names = enemies.associateWith { uuid ->
            FriendHandler.gameProfile(uuid)?.name ?: uuid.toString()
        }
        return EnemyEntries.build(enemies, names, onlineIds, distances, presence.snapshot())
    }
}
