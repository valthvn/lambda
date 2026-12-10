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
    fun `unknown scenario ids resolve to null`() {
        assertEquals(null, BenchmarkScenarios.byId("highway-to-nowhere"))
        assertEquals(null, BenchmarkScenarios.byId("LONG-FLAT"))
    }
}
