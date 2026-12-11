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

import com.lambda.module.modules.combat.KillAuraPauseGates
import com.lambda.module.modules.combat.KillAuraPauseInput
import com.lambda.module.modules.combat.KillAuraPauseReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Headless tests for the KillAura pause gates (ticket 06): no
 * screen-open state ever gates attacks, the cursor-carries-an-item
 * deviation pauses unconditionally and resumes when the cursor
 * empties, and the configurable use/breaking/lag gates each pause
 * only while their setting is enabled and their state holds.
 * Deep Swap staging deferral is covered at the same seam: a
 * non-player container menu or a carried cursor stack defers
 * staging so no click can fire into that menu or an in-progress drag.
 */
class KillAuraPauseGatesTest {

    private fun input(
        cursorHasItem: Boolean = false,
        usingItem: Boolean = false,
        breakingBlock: Boolean = false,
        pingMs: Long = 0L,
        pauseOnUsingItem: Boolean = true,
        pauseOnBreakingBlock: Boolean = true,
        pauseOnLag: Boolean = true,
        lagThresholdMs: Int = 500,
        screenOpen: Boolean = false
    ) = KillAuraPauseInput(
        cursorHasItem = cursorHasItem,
        usingItem = usingItem,
        breakingBlock = breakingBlock,
        pingMs = pingMs,
        pauseOnUsingItem = pauseOnUsingItem,
        pauseOnBreakingBlock = pauseOnBreakingBlock,
        pauseOnLag = pauseOnLag,
        lagThresholdMs = lagThresholdMs,
        screenOpen = screenOpen
    )

    @Test
    fun `clear input does not pause`() {
        assertNull(KillAuraPauseGates.pauseReason(input(pingMs = 42)))
        assertFalse(KillAuraPauseGates.shouldPause(input(pingMs = 42)))
    }

    @Test
    fun `an open screen alone never pauses attacks`() {
        // Chest, shulker, or inventory open: same decision as no screen.
        assertNull(KillAuraPauseGates.pauseReason(input(pingMs = 42, screenOpen = true)))
        assertFalse(KillAuraPauseGates.shouldPause(input(screenOpen = true)))
    }

    @Test
    fun `cursor carrying an item pauses unconditionally`() {
        assertEquals(
            KillAuraPauseReason.CursorItem,
            KillAuraPauseGates.pauseReason(input(cursorHasItem = true))
        )
        // Even with every configurable gate turned off and no lag.
        assertEquals(
            KillAuraPauseReason.CursorItem,
            KillAuraPauseGates.pauseReason(
                input(
                    cursorHasItem = true,
                    pauseOnUsingItem = false,
                    pauseOnBreakingBlock = false,
                    pauseOnLag = false
                )
            )
        )
        // Resumes cleanly (per-tick, nothing latched) once empty.
        assertNull(KillAuraPauseGates.pauseReason(input(cursorHasItem = false)))
    }

    @Test
    fun `using an item pauses only when its gate is enabled`() {
        assertEquals(
            KillAuraPauseReason.UsingItem,
            KillAuraPauseGates.pauseReason(input(usingItem = true))
        )
        assertNull(
            KillAuraPauseGates.pauseReason(input(usingItem = true, pauseOnUsingItem = false))
        )
        assertNull(KillAuraPauseGates.pauseReason(input(usingItem = false)))
    }

    @Test
    fun `breaking a block pauses only when its gate is enabled`() {
        assertEquals(
            KillAuraPauseReason.BreakingBlock,
            KillAuraPauseGates.pauseReason(input(breakingBlock = true))
        )
        assertNull(
            KillAuraPauseGates.pauseReason(input(breakingBlock = true, pauseOnBreakingBlock = false))
        )
        assertNull(KillAuraPauseGates.pauseReason(input(breakingBlock = false)))
    }

    @Test
    fun `lag pauses only strictly above the threshold and only when enabled`() {
        assertEquals(
            KillAuraPauseReason.Lag,
            KillAuraPauseGates.pauseReason(input(pingMs = 501, lagThresholdMs = 500))
        )
        // Exactly at the threshold is not lag yet.
        assertNull(KillAuraPauseGates.pauseReason(input(pingMs = 500, lagThresholdMs = 500)))
        assertNull(KillAuraPauseGates.pauseReason(input(pingMs = 499, lagThresholdMs = 500)))
        // Gate off: arbitrarily high latency does not pause.
        assertNull(
            KillAuraPauseGates.pauseReason(input(pingMs = 5000, pauseOnLag = false))
        )
    }

    @Test
    fun `unknown latency never counts as lag`() {
        assertFalse(KillAuraPauseGates.isLagging(0, 500))
        assertFalse(KillAuraPauseGates.isLagging(500, 500))
        assertTrue(KillAuraPauseGates.isLagging(501, 500))
        // A known sample above a zero threshold does count.
        assertTrue(KillAuraPauseGates.isLagging(1, 0))
        assertFalse(KillAuraPauseGates.isLagging(0, 0))
    }

    @Test
    fun `pause gates still apply while a screen is open`() {
        // Screen openness changes nothing about the other gates.
        assertEquals(
            KillAuraPauseReason.CursorItem,
            KillAuraPauseGates.pauseReason(input(cursorHasItem = true, screenOpen = true))
        )
        assertEquals(
            KillAuraPauseReason.UsingItem,
            KillAuraPauseGates.pauseReason(input(usingItem = true, screenOpen = true))
        )
        assertEquals(
            KillAuraPauseReason.Lag,
            KillAuraPauseGates.pauseReason(input(pingMs = 900, screenOpen = true))
        )
    }

    @Test
    fun `deep swap staging defers for a non-player container menu`() {
        assertTrue(
            KillAuraPauseGates.shouldDeferDeepSwapStaging(
                nonPlayerContainerOpen = true,
                cursorHasItem = false
            )
        )
    }

    @Test
    fun `deep swap staging defers while the cursor carries an item`() {
        assertTrue(
            KillAuraPauseGates.shouldDeferDeepSwapStaging(
                nonPlayerContainerOpen = false,
                cursorHasItem = true
            )
        )
        assertTrue(
            KillAuraPauseGates.shouldDeferDeepSwapStaging(
                nonPlayerContainerOpen = true,
                cursorHasItem = true
            )
        )
    }

    @Test
    fun `deep swap staging proceeds with no container menu and an empty cursor`() {
        // Includes the player inventory screen, whose handler is the
        // player screen handler (nonPlayerContainerOpen = false).
        assertFalse(
            KillAuraPauseGates.shouldDeferDeepSwapStaging(
                nonPlayerContainerOpen = false,
                cursorHasItem = false
            )
        )
    }
}
