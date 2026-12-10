/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.pathfinding.benchmark.BenchmarkScenarios
import com.lambda.pathfinding.benchmark.PathBenchmarkAutoPlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests for the headless auto-run plan of the benchmark harness: the
 * scenario queue and repeats parsing, and the server commands a scenario
 * setup expands to when driven without a human at the keyboard.
 */
class PathBenchmarkAutoPlanTest {

    @Test
    fun `scenario queue parses comma separated ids in order`() {
        val parsed = PathBenchmarkAutoPlan.scenarioIds("long-flat, elytra-goal,short-mining")

        assertEquals(listOf("long-flat", "elytra-goal", "short-mining"), parsed.map { it.id })
    }

    @Test
    fun `scenario queue drops unknown and duplicate ids`() {
        val parsed = PathBenchmarkAutoPlan.scenarioIds("long-flat,nope,long-flat,degraded-terrain")

        assertEquals(listOf("long-flat", "degraded-terrain"), parsed.map { it.id })
    }

    @Test
    fun `scenario queue is empty without a usable value`() {
        assertEquals(emptyList(), PathBenchmarkAutoPlan.scenarioIds(null))
        assertEquals(emptyList(), PathBenchmarkAutoPlan.scenarioIds(""))
        assertEquals(emptyList(), PathBenchmarkAutoPlan.scenarioIds(" , ,"))
    }

    @Test
    fun `repeat count falls back to the default for unusable values`() {
        assertEquals(3, PathBenchmarkAutoPlan.repeatCount("3"))
        assertEquals(1, PathBenchmarkAutoPlan.repeatCount(null))
        assertEquals(1, PathBenchmarkAutoPlan.repeatCount("abc"))
        assertEquals(1, PathBenchmarkAutoPlan.repeatCount("0"))
        assertEquals(2, PathBenchmarkAutoPlan.repeatCount("-5", default = 2))
    }

    @Test
    fun `setup commands are the slash steps without the slash`() {
        val scenario = BenchmarkScenarios.byId("long-flat")!!
        val commands = PathBenchmarkAutoPlan.setupCommands(scenario)

        assertTrue(commands.none { it.startsWith("/") }, "commands must be sendable without a slash: $commands")
        assertTrue(commands.none { it.contains("Preparation") }, "instructions are not commands: $commands")
        assertTrue(commands.contains("fill ~ ~-1 ~-1 ~511 ~-1 ~1 minecraft:stone"))
        assertEquals("gamemode survival", commands.last())
    }

    @Test
    fun `elytra setups also equip the worn elytra`() {
        val elytra = BenchmarkScenarios.byId("elytra-goal")!!
        val commands = PathBenchmarkAutoPlan.setupCommands(elytra)

        assertEquals("item replace entity @s armor.chest with minecraft:elytra 1", commands.last())

        val walking = BenchmarkScenarios.byId("short-mining")!!
        assertTrue(
            PathBenchmarkAutoPlan.setupCommands(walking).none { it.contains("armor.chest") },
            "walking scenarios must not equip an elytra"
        )
    }
}
