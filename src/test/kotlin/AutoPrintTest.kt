/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.module.modules.world.AutoPrintPlanner
import com.lambda.module.modules.world.AutoPrintSession
import com.lambda.module.modules.world.AutoPrintStopReason
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the Auto Print core at its headless seams: bottom-up layer
 * ordering with nearest-first within a layer, and the retry/safety-stop
 * state logic. In-world placement itself is verified by the manual
 * checklist, not here.
 */
class AutoPrintTest {

    private fun pos(x: Int, y: Int, z: Int) = BlockPos(x, y, z)

    @Test
    fun `ordering is strictly bottom-up before distance`() {
        val player = pos(0, 64, 0)
        val positions = listOf(
            pos(1, 65, 0), // nearest, but one layer up
            pos(10, 64, 0), // far, but in the lowest layer
            pos(2, 64, 0)
        )

        val ordered = AutoPrintPlanner.orderForBuilding(positions, player)

        // The whole y=64 layer comes before y=65, nearest first within it.
        assertEquals(listOf(pos(2, 64, 0), pos(10, 64, 0), pos(1, 65, 0)), ordered)
    }

    @Test
    fun `current layer targets contain only the lowest incomplete layer`() {
        val player = pos(0, 64, 0)
        val positions = listOf(pos(3, 64, 0), pos(1, 64, 0), pos(1, 65, 0), pos(2, 66, 0))

        assertEquals(64, AutoPrintPlanner.lowestIncompleteLayerY(positions))
        assertEquals(
            listOf(pos(1, 64, 0), pos(3, 64, 0)),
            AutoPrintPlanner.currentLayerTargets(positions, player)
        )
    }

    @Test
    fun `an empty schematic has no layer and no targets`() {
        assertNull(AutoPrintPlanner.lowestIncompleteLayerY(emptyList()))
        assertTrue(AutoPrintPlanner.currentLayerTargets(emptyList(), pos(0, 64, 0)).isEmpty())
        assertTrue(AutoPrintPlanner.orderForBuilding(emptyList(), pos(0, 64, 0)).isEmpty())
    }

    @Test
    fun `a schematic is initially unbound and binds without stopping`() {
        val session = AutoPrintSession(maxRetries = 3)

        // No schematic loaded yet: idle, not a safety stop.
        assertNull(session.bindSchematic(null))
        assertNull(session.stopReason)

        assertNull(session.bindSchematic("schematic-a"))
        assertNull(session.bindSchematic("schematic-a"))
        assertNull(session.stopReason)
    }

    @Test
    fun `unloading the schematic after binding stops with the unload reason`() {
        val session = AutoPrintSession(maxRetries = 3)
        session.bindSchematic("schematic-a")

        assertEquals(AutoPrintStopReason.SCHEMATIC_UNLOADED, session.bindSchematic(null))
        assertEquals(AutoPrintStopReason.SCHEMATIC_UNLOADED, session.stopReason)
    }

    @Test
    fun `changing the schematic after binding stops with the changed reason`() {
        val session = AutoPrintSession(maxRetries = 3)
        session.bindSchematic("schematic-a")

        assertEquals(AutoPrintStopReason.SCHEMATIC_CHANGED, session.bindSchematic("schematic-b"))
    }

    @Test
    fun `player death stops the session`() {
        val session = AutoPrintSession(maxRetries = 3)
        session.bindSchematic("schematic-a")

        assertEquals(AutoPrintStopReason.PLAYER_DEATH, session.onPlayerDeath())
    }

    @Test
    fun `placement failures stop after the configured number of attempts`() {
        val session = AutoPrintSession(maxRetries = 3)
        val target = pos(5, 64, 5)

        assertNull(session.recordFailure(target))
        assertEquals(1, session.failuresFor(target))
        assertNull(session.recordFailure(target))
        assertEquals(2, session.failuresFor(target))

        assertEquals(AutoPrintStopReason.PLACEMENT_RETRIES_EXHAUSTED, session.recordFailure(target))
        assertEquals(3, session.failuresFor(target))
    }

    @Test
    fun `a successful placement clears its failure count`() {
        val session = AutoPrintSession(maxRetries = 2)
        val target = pos(5, 64, 5)

        assertNull(session.recordFailure(target))
        session.recordSuccess(target)
        assertEquals(0, session.failuresFor(target))

        // Two fresh failures are needed before the stop triggers again.
        assertNull(session.recordFailure(target))
        assertEquals(AutoPrintStopReason.PLACEMENT_RETRIES_EXHAUSTED, session.recordFailure(target))
    }

    @Test
    fun `failures are tracked per placement`() {
        val session = AutoPrintSession(maxRetries = 2)

        session.recordFailure(pos(1, 64, 0))
        session.recordFailure(pos(2, 64, 0))

        assertEquals(1, session.failuresFor(pos(1, 64, 0)))
        assertEquals(1, session.failuresFor(pos(2, 64, 0)))
        assertNull(session.stopReason)
    }

    @Test
    fun `a stopped session never resumes on its own`() {
        val session = AutoPrintSession(maxRetries = 3)
        session.bindSchematic("schematic-a")
        session.onPlayerDeath()

        // No later event revives it: binding, failures and death all keep
        // reporting the original stop. Resuming means a new session,
        // which the module creates only on manual re-enable.
        assertEquals(AutoPrintStopReason.PLAYER_DEATH, session.bindSchematic("schematic-a"))
        assertEquals(AutoPrintStopReason.PLAYER_DEATH, session.recordFailure(pos(1, 64, 1)))
        assertEquals(AutoPrintStopReason.PLAYER_DEATH, session.onPlayerDeath())

        val resumed = AutoPrintSession(maxRetries = 3)
        assertNull(resumed.bindSchematic("schematic-a"))
        assertNull(resumed.stopReason)
    }
}
