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

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * One Enemy as shown by the Enemy list: the persisted identity, its
 * display name, whether it is currently online, its distance when it is
 * in range in the world, and when it was last seen online this session.
 */
data class EnemyEntry(
    val uuid: UUID,
    val name: String,
    val online: Boolean,
    val distanceBlocks: Double?,
    val lastSeenEpochMs: Long?
)

/**
 * Pure Enemy list entries and their display text, kept free of client
 * state so the ordering and formatting rules can be verified directly.
 *
 * Online Enemies come first, in-range ones nearest first, then online
 * ones without a world entity by name. Offline Enemies follow, most
 * recently seen first, then never-seen ones by name.
 */
object EnemyEntries {

    fun build(
        enemies: Collection<UUID>,
        names: Map<UUID, String>,
        onlineIds: Set<UUID>,
        distances: Map<UUID, Double>,
        lastSeen: Map<UUID, Long>
    ): List<EnemyEntry> =
        enemies.map { uuid ->
            val online = uuid in onlineIds
            EnemyEntry(
                uuid = uuid,
                name = names[uuid] ?: uuid.toString(),
                online = online,
                distanceBlocks = if (online) distances[uuid] else null,
                lastSeenEpochMs = lastSeen[uuid]
            )
        }.sortedWith(ENEMY_ORDER)

    fun stateText(entry: EnemyEntry, nowEpochMs: Long, showDistance: Boolean): String {
        val distance = entry.distanceBlocks
        return when {
            entry.online && showDistance && distance != null ->
                "Online - ${formatDistance(distance)}"
            entry.online -> "Online"
            entry.lastSeenEpochMs != null ->
                "Offline - last seen ${formatAgo(nowEpochMs - entry.lastSeenEpochMs)}"
            else -> "Offline - never seen"
        }
    }

    fun formatDistance(blocks: Double): String {
        val metres = blocks.coerceAtLeast(0.0).roundToLong()
        if (metres < 1_000) return "${metres}m"
        val tenths = (blocks.coerceAtLeast(0.0) / 100.0).roundToLong()
        return "${tenths / 10}.${tenths % 10}km"
    }

    fun formatAgo(deltaMs: Long): String {
        val delta = deltaMs.coerceAtLeast(0L)
        val seconds = delta / 1_000L
        val minutes = seconds / 60L
        val hours = minutes / 60L
        val days = hours / 24L
        return when {
            days > 0 -> "${days}d ago"
            hours > 0 -> "${hours}h ago"
            minutes > 0 -> "${minutes}m ago"
            else -> "just now"
        }
    }

    private val ENEMY_ORDER = Comparator<EnemyEntry> { first, second ->
        when {
            first.online != second.online -> if (first.online) -1 else 1
            first.online -> {
                val firstDistance = first.distanceBlocks
                val secondDistance = second.distanceBlocks
                when {
                    firstDistance != null && secondDistance == null -> -1
                    firstDistance == null && secondDistance != null -> 1
                    firstDistance != null && secondDistance != null && firstDistance != secondDistance ->
                        firstDistance.compareTo(secondDistance)
                    else -> first.name.lowercase().compareTo(second.name.lowercase())
                }
            }
            else -> {
                val firstSeen = first.lastSeenEpochMs
                val secondSeen = second.lastSeenEpochMs
                when {
                    firstSeen != null && secondSeen == null -> -1
                    firstSeen == null && secondSeen != null -> 1
                    firstSeen != null && secondSeen != null && firstSeen != secondSeen ->
                        secondSeen.compareTo(firstSeen)
                    else -> first.name.lowercase().compareTo(second.name.lowercase())
                }
            }
        }
    }
}

/**
 * Remembers when each Enemy was last seen online during this session.
 *
 * Sightings are fed in by the caller (only Enemies already in the
 * persisted Enemy set); this tracker never adds anyone to that set.
 * Identities that leave the set are dropped by [retain] so the map
 * stays bounded by the current membership.
 */
class EnemyPresenceTracker {
    private val seen = ConcurrentHashMap<UUID, Long>()

    fun observe(onlineEnemyIds: Collection<UUID>, nowEpochMs: Long) {
        onlineEnemyIds.forEach { seen[it] = nowEpochMs }
    }

    fun retain(enemyIds: Collection<UUID>) {
        val current = enemyIds.toSet()
        seen.keys.retainAll(current)
    }

    fun lastSeen(uuid: UUID): Long? = seen[uuid]

    fun snapshot(): Map<UUID, Long> = seen.toMap()
}
