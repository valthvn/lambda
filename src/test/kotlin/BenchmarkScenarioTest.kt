/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.pathfinding.benchmark.BenchmarkMode
import com.lambda.pathfinding.benchmark.BenchmarkScenarios
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests for the benchmark scenario definitions: each ADR-0001 criterion is
 * defined exactly once, resolves its goal through the Pathfinding Backend
 * interface from any start position, and documents a reproducible setup.
 */
class BenchmarkScenarioTest {

    @Test
    fun `the five ADR-0001 criteria are each defined once`() {
        val ids = BenchmarkScenarios.all.map { it.id }

        assertEquals(
            listOf("long-flat", "degraded-terrain", "elytra-goal", "short-mining", "frequent-repathing"),
            ids
        )
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `every scenario documents a reproducible setup and a finite timeout`() {
        for (scenario in BenchmarkScenarios.all) {
            assertTrue(scenario.setupSteps.isNotEmpty(), "${scenario.id} has no setup steps")
            assertTrue(scenario.setupSteps.all { it.isNotBlank() }, "${scenario.id} has a blank setup step")
            assertTrue(scenario.timeoutTicks > 0, "${scenario.id} has no timeout")
            assertTrue(scenario.goalSpecs.isNotEmpty(), "${scenario.id} has no goal")
            // Every setup ends by switching the player to survival play.
            assertEquals("/gamemode survival", scenario.setupSteps.last(), scenario.id)
        }
    }

    @Test
    fun `goals resolve through the backend interface relative to the start position`() {
        val backend = FakePathfindingBackend()
        val start = BlockPos(10, 64, -20)

        val longFlat = BenchmarkScenarios.byId("long-flat")!!
        assertTrue(longFlat.goalSpecs.single().resolve(backend, start).isInGoal(BlockPos(522, 64, -20)))
        assertTrue(!longFlat.goalSpecs.single().resolve(backend, start).isInGoal(BlockPos(10, 64, -20)))

        val degraded = BenchmarkScenarios.byId("degraded-terrain")!!
        assertTrue(degraded.goalSpecs.single().resolve(backend, start).isInGoal(BlockPos(106, 64, 28)))

        val elytra = BenchmarkScenarios.byId("elytra-goal")!!
        assertEquals(BenchmarkMode.ELYTRA, elytra.mode)
        assertTrue(elytra.goalSpecs.single().resolve(backend, start).isInGoal(BlockPos(210, 120, 180)))

        val mining = BenchmarkScenarios.byId("short-mining")!!
        assertTrue(mining.goalSpecs.single().resolve(backend, start).isInGoal(BlockPos(33, 64, -20)))
        assertTrue(mining.goalSpecs.single().resolve(backend, start).isInGoal(BlockPos(35, 64, -20)))

        val repathing = BenchmarkScenarios.byId("frequent-repathing")!!
        assertEquals(3, repathing.goalSpecs.size)
        assertTrue(repathing.goalSpecs[0].resolve(backend, start).isInGoal(BlockPos(50, 64, -20)))
        assertTrue(repathing.goalSpecs[1].resolve(backend, start).isInGoal(BlockPos(50, 64, 20)))
        assertTrue(repathing.goalSpecs[2].resolve(backend, start).isInGoal(BlockPos(10, 64, 20)))
        assertTrue(repathing.repathIntervalTicks > 0)

        // Walking scenarios never repath on a timer.
        for (scenario in BenchmarkScenarios.all.filter { it.id != "frequent-repathing" }) {
            assertEquals(0, scenario.repathIntervalTicks, scenario.id)
            assertEquals(1, scenario.goalSpecs.size, scenario.id)
        }
    }

    @Test
    fun `long-range setups forceload their chunks before filling`() {
        // Fill commands fail atomically when any target chunk is unloaded, so
        // setups whose extent outruns the view distance must forceload first.
        for (id in listOf("long-flat", "degraded-terrain", "elytra-goal")) {
            val scenario = BenchmarkScenarios.byId(id)!!
            val commands = scenario.setupSteps.filter { it.startsWith("/") }

            assertTrue(commands.first().startsWith("/forceload add"), "$id must forceload before its fills: $commands")

            // The server refuses forceload areas over 256 chunks; an oversized
            // guard loads nothing and the fills then fail atomically.
            val corners = commands.first().removePrefix("/forceload add ").split(" ").map { it.removePrefix("~").toInt() }
            assertEquals(4, corners.size, "$id forceload must name both corners: ${commands.first()}")
            val chunksX = Math.floorDiv(corners[2], 16) - Math.floorDiv(corners[0], 16) + 1
            val chunksZ = Math.floorDiv(corners[3], 16) - Math.floorDiv(corners[1], 16) + 1
            assertTrue(chunksX * chunksZ <= 256, "$id forceload covers ${chunksX}x$chunksZ chunks, over the 256 limit")
        }

        // Short-range setups stay inside the loaded radius and need no guard.
        for (id in listOf("short-mining", "frequent-repathing")) {
            val scenario = BenchmarkScenarios.byId(id)!!

            assertTrue(
                scenario.setupSteps.none { it.startsWith("/forceload") },
                "$id setup is short-range; a forceload guard is not expected"
            )
        }
    }

    @Test
    fun `every setup fill stays within the server block limit`() {
        // /fill rejects volumes over 32768 blocks atomically; large setups
        // must be tiled into multiple commands (see the elytra scenario).
        for (scenario in BenchmarkScenarios.all) {
            for (step in scenario.setupSteps.filter { it.startsWith("/fill ") }) {
                val corners = step.removePrefix("/fill ").split(" ").dropLast(1)
                    .map { if (it == "~") 0 else it.removePrefix("~").toInt() }
                assertEquals(6, corners.size, "${scenario.id} fill must name both corners: $step")
                val volume = (corners[3] - corners[0] + 1) * (corners[4] - corners[1] + 1) * (corners[5] - corners[2] + 1)

                assertTrue(volume in 1..32768, "${scenario.id} fill $step covers $volume blocks, over the 32768 limit")
            }
        }
    }

    @Test
    fun `unknown scenario ids resolve to null`() {
        assertEquals(null, BenchmarkScenarios.byId("highway-to-nowhere"))
        assertEquals(null, BenchmarkScenarios.byId("LONG-FLAT"))
    }
}
