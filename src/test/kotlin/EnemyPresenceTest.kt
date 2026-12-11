/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.interaction.handler.handlers.EnemyEntries
import com.lambda.interaction.handler.handlers.EnemyPresenceTracker
import java.util.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnemyPresenceTest {

    private val near = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val farOnline = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val recentOffline = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val unseen = UUID.fromString("00000000-0000-0000-0000-000000000004")
    private val removed = UUID.fromString("00000000-0000-0000-0000-000000000005")

    private val names = mapOf(
        near to "Near",
        farOnline to "Far",
        recentOffline to "Recent",
        unseen to "Unseen",
        removed to "Removed"
    )

    private fun entries(
        enemies: Collection<UUID> = listOf(near, farOnline, recentOffline, unseen),
        online: Set<UUID> = setOf(near, farOnline),
        distances: Map<UUID, Double> = mapOf(near to 12.0),
        lastSeen: Map<UUID, Long> = mapOf(recentOffline to 1_000L)
    ) = EnemyEntries.build(enemies, names, online, distances, lastSeen)

    @Test
    fun `online enemies come first with in-range enemies sorted by distance`() {
        val built = entries(
            online = setOf(near, farOnline),
            distances = mapOf(farOnline to 4.0, near to 12.0)
        )

        assertEquals(listOf("Far", "Near", "Recent", "Unseen"), built.map { it.name })
        assertEquals(4.0, built[0].distanceBlocks)
        assertEquals(12.0, built[1].distanceBlocks)
        assertTrue(built[0].online && built[1].online)
        assertTrue(built.drop(2).none { it.online })
    }

    @Test
    fun `an online enemy without a world entity has no distance`() {
        val built = entries(distances = emptyMap())

        val far = built.single { it.uuid == farOnline }
        assertTrue(far.online)
        assertNull(far.distanceBlocks)
    }

    @Test
    fun `offline enemies sort by most recently seen and never-seen last`() {
        val built = entries(
            lastSeen = mapOf(unseen to 2_000L, recentOffline to 5_000L)
        )

        assertEquals(listOf("Near", "Far", "Recent", "Unseen"), built.map { it.name })
        assertEquals(5_000L, built[2].lastSeenEpochMs)
        assertEquals(2_000L, built[3].lastSeenEpochMs)
    }

    @Test
    fun `a distance is only reported for an enemy that is online`() {
        val built = entries(
            online = setOf(near),
            distances = mapOf(recentOffline to 3.0)
        )

        assertNull(built.single { it.uuid == recentOffline }.distanceBlocks)
    }

    @Test
    fun `removing an enemy identity removes its entry`() {
        val built = entries(enemies = listOf(near, farOnline))

        assertEquals(listOf(near, farOnline), built.map { it.uuid })
        assertTrue(removed !in built.map { it.uuid })
    }

    @Test
    fun `state text covers online in-range online and offline last-seen`() {
        val now = 61_000L
        val built = entries(lastSeen = mapOf(recentOffline to 1_000L))
        val byUuid = built.associateBy { it.uuid }

        assertEquals("Online - 12m", EnemyEntries.stateText(byUuid.getValue(near), now, showDistance = true))
        assertEquals("Online", EnemyEntries.stateText(byUuid.getValue(near), now, showDistance = false))
        assertEquals("Online", EnemyEntries.stateText(byUuid.getValue(farOnline), now, showDistance = true))
        assertEquals("Offline - last seen 1m ago", EnemyEntries.stateText(byUuid.getValue(recentOffline), now, showDistance = true))
        assertEquals("Offline - never seen", EnemyEntries.stateText(byUuid.getValue(unseen), now, showDistance = true))
    }

    @Test
    fun `distance formatting rounds metres and switches to kilometres`() {
        assertEquals("0m", EnemyEntries.formatDistance(0.0))
        assertEquals("12m", EnemyEntries.formatDistance(12.4))
        assertEquals("13m", EnemyEntries.formatDistance(12.6))
        assertEquals("1.0km", EnemyEntries.formatDistance(1_000.0))
        assertEquals("1.2km", EnemyEntries.formatDistance(1_234.0))
    }

    @Test
    fun `last seen formatting covers seconds minutes hours and days`() {
        assertEquals("just now", EnemyEntries.formatAgo(0L))
        assertEquals("just now", EnemyEntries.formatAgo(59_999L))
        assertEquals("1m ago", EnemyEntries.formatAgo(60_000L))
        assertEquals("59m ago", EnemyEntries.formatAgo(59 * 60_000L))
        assertEquals("1h ago", EnemyEntries.formatAgo(3_600_000L))
        assertEquals("1d ago", EnemyEntries.formatAgo(86_400_000L))
        assertEquals("just now", EnemyEntries.formatAgo(-5_000L))
    }

    @Test
    fun `tracker records the latest sighting of each online enemy`() {
        val tracker = EnemyPresenceTracker()

        tracker.observe(listOf(near, farOnline), nowEpochMs = 1_000L)
        tracker.observe(listOf(near), nowEpochMs = 2_000L)

        assertEquals(2_000L, tracker.lastSeen(near))
        assertEquals(1_000L, tracker.lastSeen(farOnline))
        assertNull(tracker.lastSeen(recentOffline))
        assertEquals(mapOf(near to 2_000L, farOnline to 1_000L), tracker.snapshot())
    }

    @Test
    fun `tracker forgets enemies that are no longer in the enemy set`() {
        val tracker = EnemyPresenceTracker()
        tracker.observe(listOf(near, removed), nowEpochMs = 1_000L)

        tracker.retain(listOf(near))

        assertEquals(1_000L, tracker.lastSeen(near))
        assertNull(tracker.lastSeen(removed))
    }

    @Test
    fun `tracker snapshot is a copy`() {
        val tracker = EnemyPresenceTracker()
        tracker.observe(listOf(near), nowEpochMs = 1_000L)

        val snapshot = tracker.snapshot().toMutableMap()
        snapshot.remove(near)

        assertEquals(1_000L, tracker.lastSeen(near))
    }
}
