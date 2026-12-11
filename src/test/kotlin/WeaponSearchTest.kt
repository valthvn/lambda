/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.interaction.tools.WeaponCandidate
import com.lambda.interaction.tools.WeaponSearch
import com.lambda.interaction.tools.toDeepSwapCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the weapon side of the shared Tool Search seam used by
 * KillAura: the damage score supplied by the caller's damage mode ranks
 * first across all 36 inventory slots, with a hotbar weapon preferred at
 * equal score so no Deep Swap staging packet is spent on a tie.
 */
class WeaponSearchTest {

    private fun candidate(
        slotIndex: Int,
        score: Double,
        serverHeld: Boolean = false
    ) = WeaponCandidate(
        slotIndex = slotIndex,
        score = score,
        inHotbar = slotIndex in 0..8,
        serverHeld = serverHeld
    )

    @Test
    fun `empty candidate list has no best weapon`() {
        assertNull(WeaponSearch.findBest(emptyList()))
        assertEquals(emptyList(), WeaponSearch.ranked(emptyList()))
    }

    @Test
    fun `highest damage score wins across the whole inventory`() {
        val mainSword = candidate(slotIndex = 30, score = 18.0)
        val hotbarAxe = candidate(slotIndex = 4, score = 7.0)
        val fist = candidate(slotIndex = 0, score = 4.0)

        val best = WeaponSearch.findBest(listOf(fist, hotbarAxe, mainSword))

        assertEquals(mainSword, best)
        assertTrue(WeaponSearch.needsTransfer(best))
    }

    @Test
    fun `hotbar weapon is preferred at equal score to save the staging packet`() {
        val mainWeapon = candidate(slotIndex = 12, score = 9.0)
        val hotbarWeapon = candidate(slotIndex = 6, score = 9.0)

        val best = WeaponSearch.findBest(listOf(mainWeapon, hotbarWeapon))

        assertEquals(hotbarWeapon, best)
        assertFalse(WeaponSearch.needsTransfer(best))
    }

    @Test
    fun `server held weapon wins the remaining hotbar tie`() {
        val otherHotbar = candidate(slotIndex = 2, score = 8.0)
        val heldHotbar = candidate(slotIndex = 7, score = 8.0, serverHeld = true)

        assertEquals(heldHotbar, WeaponSearch.findBest(listOf(otherHotbar, heldHotbar)))
    }

    @Test
    fun `ranking is deterministic across equal weapons by slot index`() {
        val later = candidate(slotIndex = 21, score = 5.0)
        val earlier = candidate(slotIndex = 5, score = 5.0)
        val middle = candidate(slotIndex = 7, score = 5.0)

        assertEquals(listOf(earlier, middle, later), WeaponSearch.ranked(listOf(later, earlier, middle)))
    }

    @Test
    fun `needs transfer is only true for a main inventory weapon`() {
        assertTrue(WeaponSearch.needsTransfer(candidate(slotIndex = 9, score = 1.0)))
        assertFalse(WeaponSearch.needsTransfer(candidate(slotIndex = 8, score = 1.0)))
        assertFalse(WeaponSearch.needsTransfer(null))
    }

    @Test
    fun `main weapon beats the hotbar baseline only at a strictly better score`() {
        val baseline = candidate(slotIndex = 3, score = 6.0)

        assertTrue(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 20, score = 6.1), baseline))
        assertFalse(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 20, score = 6.0), baseline))
        assertFalse(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 20, score = 5.0), baseline))
        assertFalse(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 3, score = 99.0), baseline))
    }

    @Test
    fun `any main weapon beats a missing hotbar baseline`() {
        assertTrue(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 35, score = 0.5), null))
    }

    @Test
    fun `main weapon does not beat an equal server held hotbar baseline`() {
        val baseline = candidate(slotIndex = 1, score = 11.0, serverHeld = true)

        assertFalse(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 18, score = 11.0), baseline))
        assertTrue(WeaponSearch.beatsHotbarBaseline(candidate(slotIndex = 18, score = 11.1), baseline))
    }

    @Test
    fun `deep swap candidate carries the slot and damage score for staging eviction ranking`() {
        val weapon = candidate(slotIndex = 24, score = 13.5)

        val staging = weapon.toDeepSwapCandidate()

        assertEquals(24, staging.slotIndex)
        assertEquals(13.5f, staging.speed)
        assertFalse(staging.inHotbar)
    }
}
