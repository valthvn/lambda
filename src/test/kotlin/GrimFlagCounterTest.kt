/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.pathfinding.benchmark.GrimFlagCounter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tests for counting Grim flags from local test-server log lines: only
 * lines that report a Grim check failure count, whatever else server
 * output says.
 */
class GrimFlagCounterTest {

    @Test
    fun `grim failure lines count and other lines do not`() {
        val lines = listOf(
            "[12:00:00] [GrimAC] Steve failed Simulation x1.234 (ping 12ms)",
            "[12:00:01] Steve: nice grimclean base",
            "[12:00:02] [Server] выполнено failed to load datapack",
            "[12:00:03] [Grim] Alex flagged Aim violation VL=3",
            "[12:00:04] [GrimAC] enabled for world",
            "[12:00:05] [grimac] Bob failed BadPackets"
        )

        assertEquals(3, GrimFlagCounter.countFlags(lines))
    }

    @Test
    fun `a single line is a flag only when grim and a failure word agree`() {
        assertTrue(GrimFlagCounter.isFlagLine("[GrimAC] Steve failed Simulation"))
        assertTrue(GrimFlagCounter.isFlagLine("[Grim] violation recorded for Steve"))
        assertFalse(GrimFlagCounter.isFlagLine("[GrimAC] enabled"))
        assertFalse(GrimFlagCounter.isFlagLine("Steve failed the jump puzzle"))
        assertFalse(GrimFlagCounter.isFlagLine(""))
    }

    @Test
    fun `no lines means no flags`() {
        assertEquals(0, GrimFlagCounter.countFlags(emptyList()))
    }
}
