/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.pathfinding.BaritonePathfindingBackend
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.pathfinding.benchmark.BenchmarkBackendException
import com.lambda.pathfinding.benchmark.BenchmarkEvent
import com.lambda.pathfinding.benchmark.benchmarkCandidateId
import com.lambda.pathfinding.benchmark.BenchmarkReport
import com.lambda.pathfinding.benchmark.BenchmarkScenarios
import com.lambda.pathfinding.benchmark.BenchmarkSession
import com.lambda.pathfinding.benchmark.BenchmarkSessionState
import com.lambda.pathfinding.benchmark.BenchmarkTickSample
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for the benchmark session engine at the Pathfinding Backend seam:
 * identical scenarios drive any backend through the interface, tick samples
 * carry the packet/CPU/Grim measurements, and missing or wrong backends
 * fail loudly instead of producing empty results.
 */
class BenchmarkSessionTest {

    private fun sample(
        x: Int,
        y: Int = 64,
        z: Int = 0,
        pathing: Boolean = true,
        active: Boolean = true,
        totalPackets: Long = 0,
        sustainedPps: Double = 0.0,
        burstPackets: Int = 0,
        grimFlagsTotal: Int = 0,
        cpuNanos: Long = 0
    ) = BenchmarkTickSample(
        playerPos = BlockPos(x, y, z),
        backendPathing = pathing,
        backendActive = active,
        totalPackets = totalPackets,
        sustainedPacketsPerSecond = sustainedPps,
        burstPackets = burstPackets,
        grimFlagsTotal = grimFlagsTotal,
        cpuNanos = cpuNanos
    )

    @Test
    fun `the baritone backend is the active candidate`() {
        // ADR-0001 selected Baritone as the single shipped Pathfinding
        // Backend: the active backend behind the interface is the Baritone
        // adapter, and benchmark reports label it baritone.
        assertSame(BaritonePathfindingBackend, PathfindingBackend.active)
        assertEquals("baritone", benchmarkCandidateId(PathfindingBackend.active))
    }

    @Test
    fun `a successful attempt records packets cpu grim and path validity`() {
        val backend = FakePathfindingBackend()
        val session = BenchmarkSession(backend, BenchmarkScenarios.byId("short-mining")!!, repeats = 1)

        val startEvents = session.start(BlockPos(0, 64, 0), grimFlagsTotal = 5)
        assertEquals(listOf(BenchmarkEvent.AttemptStarted(1)), startEvents)
        // The mining goal is a get-to-block goal 24 blocks east, resolved
        // through the backend interface.
        assertEquals(1, backend.pathedGoals.size)
        assertTrue(backend.pathedGoals.single().isInGoal(BlockPos(23, 64, 0)))

        session.step(sample(0, totalPackets = 10, sustainedPps = 10.0, burstPackets = 2, grimFlagsTotal = 5, cpuNanos = 100))
        // One tick where the backend reports neither pathing nor active:
        // sampled but not active, so it lowers path validity.
        session.step(
            sample(5, pathing = false, active = false, totalPackets = 25, sustainedPps = 18.0, burstPackets = 3, grimFlagsTotal = 6, cpuNanos = 200)
        )
        val events = session.step(
            sample(23, totalPackets = 40, sustainedPps = 12.0, burstPackets = 1, grimFlagsTotal = 9, cpuNanos = 300)
        )

        val finished = events.filterIsInstance<BenchmarkEvent.AttemptFinished>().single()
        val result = finished.result
        assertTrue(result.success)
        assertTrue(!result.timedOut)
        assertEquals(3, result.ticksElapsed)
        assertEquals(2, result.sampledTicks)
        assertEquals(1, result.activeTicks)
        assertEquals(0.5, result.pathValidityFraction)
        assertEquals(40L, result.totalPackets)
        assertEquals(18.0, result.peakSustainedPacketsPerSecond)
        assertEquals(3, result.peakBurstPackets)
        assertEquals(200L, result.cpuAvgNanos)
        assertEquals(300L, result.cpuMaxNanos)
        // Grim flags are the delta since the attempt started (9 - 5).
        assertEquals(4, result.grimFlags)

        val summary = session.summary()
        assertEquals("short-mining", summary.scenarioId)
        assertEquals("fake", summary.backendId)
        assertEquals(1, summary.completedAttempts)
        assertEquals(1, summary.successes)
        assertEquals(1.0, summary.successRate)
        assertEquals(BenchmarkSessionState.FINISHED, session.state)
        assertTrue(backend.cancelCount >= 1)
    }

    @Test
    fun `an attempt that never reaches its goal times out as a failure`() {
        val backend = FakePathfindingBackend()
        val scenario = BenchmarkScenarios.byId("short-mining")!!
        val session = BenchmarkSession(backend, scenario, repeats = 1)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)

        var events: List<BenchmarkEvent> = emptyList()
        repeat(scenario.timeoutTicks) {
            events = session.step(sample(1))
        }

        val result = events.filterIsInstance<BenchmarkEvent.AttemptFinished>().single().result
        assertTrue(!result.success)
        assertTrue(result.timedOut)
        assertEquals(scenario.timeoutTicks, result.ticksElapsed)
        assertEquals(0.0, session.summary().successRate)
    }

    @Test
    fun `a missing backend fails loudly and issues no goal`() {
        val backend = FakePathfindingBackend(available = false)
        val session = BenchmarkSession(backend, BenchmarkScenarios.byId("long-flat")!!, repeats = 1)

        val error = assertFailsWith<BenchmarkBackendException> {
            session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)
        }

        assertTrue(error.message!!.contains("not available"), error.message!!)
        assertTrue(backend.pathedGoals.isEmpty())
        assertTrue(backend.elytraGoals.isEmpty())
    }

    @Test
    fun `the wrong backend fails loudly instead of measuring the wrong candidate`() {
        val backend = FakePathfindingBackend()
        val session = BenchmarkSession(
            backend,
            BenchmarkScenarios.byId("long-flat")!!,
            repeats = 1,
            expectedBackendId = "baritone"
        )

        val error = assertFailsWith<BenchmarkBackendException> {
            session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)
        }

        assertTrue(error.message!!.contains("baritone"), error.message!!)
        assertTrue(error.message!!.contains("fake"), error.message!!)
        assertTrue(backend.pathedGoals.isEmpty())
    }

    @Test
    fun `repeats wait for a reset to the start position and aggregate the success rate`() {
        val backend = FakePathfindingBackend()
        val scenario = BenchmarkScenarios.byId("short-mining")!!
        val session = BenchmarkSession(backend, scenario, repeats = 2)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)

        // Attempt 1 succeeds immediately (already beside the goal block).
        session.step(sample(23, totalPackets = 7))
        assertEquals(BenchmarkSessionState.AWAITING_RESET, session.state)

        // Standing anywhere else does not start attempt 2.
        assertTrue(session.step(sample(50)).isEmpty())
        assertEquals(BenchmarkSessionState.AWAITING_RESET, session.state)

        // Returning to the start position starts attempt 2 with the same goal.
        val events = session.step(sample(0))
        assertEquals(listOf(BenchmarkEvent.AttemptStarted(2)), events)
        assertEquals(2, backend.pathedGoals.size)

        // Attempt 2 stalls until it times out.
        var lastEvents: List<BenchmarkEvent> = emptyList()
        repeat(scenario.timeoutTicks) {
            lastEvents = session.step(sample(1, totalPackets = 9))
        }

        val summary = lastEvents.filterIsInstance<BenchmarkEvent.SessionFinished>().single().summary
        assertEquals(2, summary.completedAttempts)
        assertEquals(1, summary.successes)
        assertEquals(0.5, summary.successRate)
        assertEquals(16L, summary.totalPackets)
        assertEquals(BenchmarkSessionState.FINISHED, session.state)
    }

    @Test
    fun `frequent repathing reissues goals on reach and on the repath interval`() {
        val backend = FakePathfindingBackend()
        val scenario = BenchmarkScenarios.byId("frequent-repathing")!!
        val session = BenchmarkSession(backend, scenario, repeats = 1)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)
        assertEquals(1, backend.pathedGoals.size)

        // Standing on the first goal issues the second.
        session.step(sample(40, 64, 0))
        assertEquals(2, backend.pathedGoals.size)
        assertTrue(backend.pathedGoals.last().isInGoal(BlockPos(40, 64, 40)))

        // Not reaching the second goal reissues it after the interval.
        repeat(scenario.repathIntervalTicks - 1) {
            session.step(sample(40, 64, 10))
        }
        assertEquals(2, backend.pathedGoals.size)
        session.step(sample(40, 64, 10))
        assertEquals(3, backend.pathedGoals.size)

        // Reaching the second goal issues the final one.
        session.step(sample(40, 64, 40))
        assertEquals(4, backend.pathedGoals.size)
        assertTrue(backend.pathedGoals.last().isInGoal(BlockPos(0, 64, 40)))

        val events = session.step(sample(0, 64, 40))
        val result = events.filterIsInstance<BenchmarkEvent.AttemptFinished>().single().result
        assertTrue(result.success)
        // Reissues after the initial goal: goal 2, interval reissue, goal 3.
        assertEquals(3, result.repaths)
    }

    @Test
    fun `elytra scenarios path through the elytra entry point and succeed on the column`() {
        val backend = FakePathfindingBackend()
        val session = BenchmarkSession(backend, BenchmarkScenarios.byId("elytra-goal")!!, repeats = 1)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)

        assertTrue(backend.pathedGoals.isEmpty())
        assertEquals(1, backend.elytraGoals.size)
        assertTrue(backend.elytraGoals.single().isInGoal(BlockPos(200, 90, 200)))

        val events = session.step(sample(200, 90, 200))
        assertTrue(events.filterIsInstance<BenchmarkEvent.AttemptFinished>().single().result.success)
    }

    @Test
    fun `stopping mid-attempt discards the partial attempt and cancels the backend`() {
        val backend = FakePathfindingBackend()
        val session = BenchmarkSession(backend, BenchmarkScenarios.byId("long-flat")!!, repeats = 3)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)
        session.step(sample(10))

        session.stop()

        assertEquals(BenchmarkSessionState.STOPPED, session.state)
        assertEquals(0, session.summary().completedAttempts)
        assertEquals(0.0, session.summary().successRate)
        assertTrue(session.summary().stoppedEarly)
        assertTrue(backend.cancelCount >= 1)
    }

    @Test
    fun `stationary ticks are counted while an attempt runs`() {
        val backend = FakePathfindingBackend()
        val session = BenchmarkSession(backend, BenchmarkScenarios.byId("short-mining")!!, repeats = 1)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 0)

        session.step(sample(3))
        session.step(sample(3))
        session.step(sample(3))
        val events = session.step(sample(23))

        val result = events.filterIsInstance<BenchmarkEvent.AttemptFinished>().single().result
        assertEquals(2, result.stationaryTicks)
    }

    @Test
    fun `the report carries every measured metric`() {
        val backend = FakePathfindingBackend()
        val session = BenchmarkSession(backend, BenchmarkScenarios.byId("short-mining")!!, repeats = 1)
        session.start(BlockPos(0, 64, 0), grimFlagsTotal = 5)
        session.step(sample(0, totalPackets = 10, sustainedPps = 10.0, burstPackets = 2, grimFlagsTotal = 5, cpuNanos = 100))
        session.step(sample(23, totalPackets = 40, sustainedPps = 12.0, burstPackets = 1, grimFlagsTotal = 9, cpuNanos = 300))

        val report = BenchmarkReport.format(session.summary(), grimSource = "manual entry")

        assertTrue(report.contains("scenario=short-mining"), report)
        assertTrue(report.contains("backend=fake"), report)
        assertTrue(report.contains("successRate=100.0%"), report)
        assertTrue(report.contains("peakSustained=12.0pps"), report)
        assertTrue(report.contains("peakBurst=2"), report)
        assertTrue(report.contains("cpuPerTickAvg=0.0002ms"), report)
        assertTrue(report.contains("cpuPerTickMax=0.0003ms"), report)
        assertTrue(report.contains("grimFlags=4"), report)
        assertTrue(report.contains("pathValidity=100.0%"), report)
    }
}
