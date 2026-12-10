/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.pathfinding.benchmark

import com.lambda.network.OutboundPacketCounter
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.pathfinding.PathfindingGoal
import net.minecraft.util.math.BlockPos

/**
 * Thrown when a benchmark run cannot start because the Pathfinding Backend
 * it would measure is missing or is not the expected candidate. Benchmark
 * runs fail loudly with this error instead of producing empty results.
 */
class BenchmarkBackendException(message: String) : IllegalStateException(message)

/**
 * The candidate id of [backend], derived from its implementation name:
 * `BaritonePathfindingBackend` measures as `baritone`. This is the id a
 * benchmark run names when it demands a specific candidate, and the id
 * every report records so results are never attributed to the wrong
 * backend.
 */
fun benchmarkCandidateId(backend: PathfindingBackend): String {
    val id = backend.javaClass.simpleName
        .removeSuffix("PathfindingBackend")
        .lowercase()
    return id.ifBlank { "unknown" }
}

/**
 * One client tick of measurements fed into a [BenchmarkSession].
 *
 * The packet triple comes from the outbound packet seam
 * ([OutboundPacketCounter]) at sample time, [grimFlagsTotal] is the running
 * total of Grim flags observed by the harness (file tail or manual entry),
 * and [cpuNanos] is the measured client-thread time of the previous
 * harness tick handler (zero on the first tick, then ignored).
 */
data class BenchmarkTickSample(
    val playerPos: BlockPos,
    val backendPathing: Boolean,
    val backendActive: Boolean,
    val totalPackets: Long,
    val sustainedPacketsPerSecond: Double,
    val burstPackets: Int,
    val grimFlagsTotal: Int,
    val cpuNanos: Long = 0
)

/** Events a [BenchmarkSession] emits from [BenchmarkSession.start] and [BenchmarkSession.step]. */
sealed interface BenchmarkEvent {
    /** An attempt started at the session start position; [attempt] is 1-based. */
    data class AttemptStarted(val attempt: Int) : BenchmarkEvent

    /** An attempt finished and its [result] is recorded. */
    data class AttemptFinished(val result: BenchmarkAttemptResult) : BenchmarkEvent

    /** Every requested attempt finished; [summary] aggregates them all. */
    data class SessionFinished(val summary: BenchmarkSummary) : BenchmarkEvent
}

/** Where a [BenchmarkSession] is in its lifecycle. */
enum class BenchmarkSessionState {
    /** Created but not started yet (no goal issued, no ticks accepted). */
    IDLE,

    /** An attempt is running towards its goal. */
    RUNNING,

    /** Between attempts, waiting for the player to return to the start position. */
    AWAITING_RESET,

    /** All requested attempts finished. */
    FINISHED,

    /** Stopped by the user before finishing. */
    STOPPED
}

/**
 * The measurements of one finished attempt.
 *
 * Path validity is the share of sampled ticks (ticks not yet in the goal)
 * on which the backend reported itself pathing or active: a backend that
 * silently drops its path before the goal loses validity. Packet peaks are
 * the largest sustained and burst readings sampled during the attempt from
 * the shared outbound packet counter. CPU figures are the average and
 * maximum client-thread time of the harness tick handler over the attempt.
 */
data class BenchmarkAttemptResult(
    val attempt: Int,
    val success: Boolean,
    val timedOut: Boolean,
    val ticksElapsed: Int,
    val repaths: Int,
    val sampledTicks: Int,
    val activeTicks: Int,
    val stationaryTicks: Int,
    val totalPackets: Long,
    val peakSustainedPacketsPerSecond: Double,
    val peakBurstPackets: Int,
    val cpuSampleCount: Int,
    val cpuTotalNanos: Long,
    val cpuMaxNanos: Long,
    val grimFlags: Int
) {
    /** Share of sampled ticks on which the backend was pathing or active. */
    val pathValidityFraction: Double
        get() = if (sampledTicks > 0) activeTicks.toDouble() / sampledTicks else 0.0

    /** Average harness tick handler time in nanoseconds, or zero without samples. */
    val cpuAvgNanos: Long
        get() = if (cpuSampleCount > 0) cpuTotalNanos / cpuSampleCount else 0L
}

/**
 * The aggregate result of a benchmark session over its completed attempts.
 */
data class BenchmarkSummary(
    val scenarioId: String,
    val backendId: String,
    val attempts: List<BenchmarkAttemptResult>,
    val stoppedEarly: Boolean = false
) {
    val completedAttempts: Int
        get() = attempts.size

    val successes: Int
        get() = attempts.count { it.success }

    /** Share of completed attempts that reached their goal. */
    val successRate: Double
        get() = if (attempts.isNotEmpty()) successes.toDouble() / attempts.size else 0.0

    /** Path validity over all attempts, weighted by sampled ticks. */
    val pathValidityFraction: Double
        get() {
            val sampled = attempts.sumOf { it.sampledTicks }
            val active = attempts.sumOf { it.activeTicks }
            return if (sampled > 0) active.toDouble() / sampled else 0.0
        }

    val totalPackets: Long
        get() = attempts.sumOf { it.totalPackets }

    val peakSustainedPacketsPerSecond: Double
        get() = attempts.maxOfOrNull { it.peakSustainedPacketsPerSecond } ?: 0.0

    val peakBurstPackets: Int
        get() = attempts.maxOfOrNull { it.peakBurstPackets } ?: 0

    /** [peakBurstPackets] expressed as a per-second rate over the burst window. */
    val peakBurstPacketsPerSecond: Double
        get() = peakBurstPackets * 1000.0 / OutboundPacketCounter.BURST_WINDOW_MS

    val cpuAvgNanos: Long
        get() {
            val count = attempts.sumOf { it.cpuSampleCount }
            val total = attempts.sumOf { it.cpuTotalNanos }
            return if (count > 0) total / count else 0L
        }

    val cpuMaxNanos: Long
        get() = attempts.maxOfOrNull { it.cpuMaxNanos } ?: 0L

    val grimFlags: Int
        get() = attempts.sumOf { it.grimFlags }

    val totalRepaths: Int
        get() = attempts.sumOf { it.repaths }

    val totalTicks: Int
        get() = attempts.sumOf { it.ticksElapsed }
}

/**
 * Runs one [BenchmarkScenario] against one [PathfindingBackend] candidate,
 * one client tick at a time.
 *
 * The session owns no clock, player or packet counter of its own: the
 * harness in the client feeds it a [BenchmarkTickSample] per tick and
 * reacts to the returned [BenchmarkEvent]s. Goals are resolved through the
 * backend interface from the attempt start position, so the identical
 * scenario measures any candidate unchanged. Exactly one [PathfindingBackend]
 * is active at a time; [expectedBackendId] names the candidate that must be
 * active, and a mismatch (or a backend that is not available) aborts the
 * run with a [BenchmarkBackendException] before any goal is issued.
 *
 * Between attempts the session waits at [BenchmarkSessionState.AWAITING_RESET]
 * until the player stands on the start position again, so repeats measure
 * the identical setup.
 */
class BenchmarkSession(
    private val backend: PathfindingBackend,
    val scenario: BenchmarkScenario,
    val repeats: Int = 1,
    private val expectedBackendId: String? = null
) {
    init {
        require(repeats >= 1) { "A benchmark session needs at least one attempt" }
    }

    var state: BenchmarkSessionState = BenchmarkSessionState.IDLE
        private set

    /** The position attempts start from (and repeats reset to), once started. */
    val startPosition: BlockPos?
        get() = anchorPos

    private val completedAttempts = mutableListOf<BenchmarkAttemptResult>()

    private var anchorPos: BlockPos? = null
    private var currentAttempt = 0
    private var goals: List<PathfindingGoal> = emptyList()
    private var goalIndex = 0

    private var ticksElapsed = 0
    private var ticksSinceGoalIssued = 0
    private var repaths = 0
    private var sampledTicks = 0
    private var activeTicks = 0
    private var stationaryTicks = 0
    private var lastPos: BlockPos? = null
    private var peakSustainedPps = 0.0
    private var peakBurstPackets = 0
    private var latestTotalPackets = 0L
    private var cpuSampleCount = 0
    private var cpuTotalNanos = 0L
    private var cpuMaxNanos = 0L
    private var grimBaseline = 0
    private var latestGrimFlagsTotal = 0

    /**
     * Starts attempt 1 from [startPos], issuing the scenario's first goal
     * through the backend. Throws [BenchmarkBackendException] when the
     * backend is not available or is not [expectedBackendId].
     */
    fun start(startPos: BlockPos, grimFlagsTotal: Int): List<BenchmarkEvent> {
        requireUsableBackend()
        anchorPos = startPos
        beginAttempt(1, grimFlagsTotal)
        return listOf(BenchmarkEvent.AttemptStarted(1))
    }

    /** Advances the session by one tick with the measurements in [sample]. */
    fun step(sample: BenchmarkTickSample): List<BenchmarkEvent> {
        return when (state) {
            BenchmarkSessionState.AWAITING_RESET -> {
                val anchor = anchorPos ?: return emptyList()
                if (sample.playerPos == anchor) {
                    beginAttempt(currentAttempt + 1, sample.grimFlagsTotal)
                    listOf(BenchmarkEvent.AttemptStarted(currentAttempt))
                } else {
                    emptyList()
                }
            }

            BenchmarkSessionState.RUNNING -> stepRunning(sample)
            BenchmarkSessionState.IDLE,
            BenchmarkSessionState.FINISHED,
            BenchmarkSessionState.STOPPED -> emptyList()
        }
    }

    /**
     * Stops the session, cancelling backend pathing. An attempt still in
     * progress is discarded; the summary covers completed attempts only.
     */
    fun stop() {
        if (state == BenchmarkSessionState.RUNNING || state == BenchmarkSessionState.AWAITING_RESET) {
            backend.cancel()
            state = BenchmarkSessionState.STOPPED
        }
    }

    /** The aggregate over the attempts completed so far. */
    fun summary(): BenchmarkSummary = BenchmarkSummary(
        scenarioId = scenario.id,
        backendId = benchmarkCandidateId(backend),
        attempts = completedAttempts.toList(),
        stoppedEarly = state == BenchmarkSessionState.STOPPED
    )

    private fun stepRunning(sample: BenchmarkTickSample): List<BenchmarkEvent> {
        ticksElapsed++
        ticksSinceGoalIssued++
        latestTotalPackets = sample.totalPackets
        latestGrimFlagsTotal = sample.grimFlagsTotal
        if (sample.sustainedPacketsPerSecond > peakSustainedPps) {
            peakSustainedPps = sample.sustainedPacketsPerSecond
        }
        if (sample.burstPackets > peakBurstPackets) {
            peakBurstPackets = sample.burstPackets
        }
        if (sample.cpuNanos > 0) {
            cpuSampleCount++
            cpuTotalNanos += sample.cpuNanos
            if (sample.cpuNanos > cpuMaxNanos) cpuMaxNanos = sample.cpuNanos
        }

        val currentGoal = goals[goalIndex]
        val previousPos = lastPos
        lastPos = sample.playerPos

        if (currentGoal.isInGoal(sample.playerPos)) {
            return if (goalIndex < goals.lastIndex) {
                goalIndex++
                issueCurrentGoal()
                repaths++
                emptyList()
            } else {
                finishAttempt(success = true, timedOut = false)
            }
        }

        sampledTicks++
        if (sample.backendPathing || sample.backendActive) {
            activeTicks++
        }
        if (previousPos != null && sample.playerPos == previousPos) {
            stationaryTicks++
        }

        if (ticksElapsed >= scenario.timeoutTicks) {
            return finishAttempt(success = false, timedOut = true)
        }

        if (scenario.repathIntervalTicks > 0 && ticksSinceGoalIssued >= scenario.repathIntervalTicks) {
            issueCurrentGoal()
            repaths++
        }

        return emptyList()
    }

    private fun finishAttempt(success: Boolean, timedOut: Boolean): List<BenchmarkEvent> {
        backend.cancel()
        val result = BenchmarkAttemptResult(
            attempt = currentAttempt,
            success = success,
            timedOut = timedOut,
            ticksElapsed = ticksElapsed,
            repaths = repaths,
            sampledTicks = sampledTicks,
            activeTicks = activeTicks,
            stationaryTicks = stationaryTicks,
            totalPackets = latestTotalPackets,
            peakSustainedPacketsPerSecond = peakSustainedPps,
            peakBurstPackets = peakBurstPackets,
            cpuSampleCount = cpuSampleCount,
            cpuTotalNanos = cpuTotalNanos,
            cpuMaxNanos = cpuMaxNanos,
            grimFlags = (latestGrimFlagsTotal - grimBaseline).coerceAtLeast(0)
        )
        completedAttempts += result

        val events = mutableListOf<BenchmarkEvent>(BenchmarkEvent.AttemptFinished(result))
        if (completedAttempts.size < repeats) {
            state = BenchmarkSessionState.AWAITING_RESET
        } else {
            state = BenchmarkSessionState.FINISHED
            events += BenchmarkEvent.SessionFinished(summary())
        }
        return events
    }

    private fun beginAttempt(attempt: Int, grimFlagsTotal: Int) {
        requireUsableBackend()
        val anchor = anchorPos ?: error("Benchmark session started without a start position")
        currentAttempt = attempt
        goals = scenario.goalSpecs.map { it.resolve(backend, anchor) }
        goalIndex = 0
        ticksElapsed = 0
        ticksSinceGoalIssued = 0
        repaths = 0
        sampledTicks = 0
        activeTicks = 0
        stationaryTicks = 0
        lastPos = null
        peakSustainedPps = 0.0
        peakBurstPackets = 0
        latestTotalPackets = 0L
        cpuSampleCount = 0
        cpuTotalNanos = 0L
        cpuMaxNanos = 0L
        grimBaseline = grimFlagsTotal
        latestGrimFlagsTotal = grimFlagsTotal
        state = BenchmarkSessionState.RUNNING
        issueCurrentGoal()
    }

    private fun issueCurrentGoal() {
        val goal = goals[goalIndex]
        when (scenario.mode) {
            BenchmarkMode.WALK -> backend.setGoalAndPath(goal, owner = this)
            BenchmarkMode.ELYTRA -> backend.setGoalAndElytraPath(goal)
        }
        ticksSinceGoalIssued = 0
    }

    private fun requireUsableBackend() {
        val actualId = benchmarkCandidateId(backend)
        if (!backend.isAvailable) {
            throw BenchmarkBackendException(
                "Pathfinding backend '$actualId' is not available (missing backend); " +
                    "benchmark of scenario '${scenario.id}' aborted, no results produced"
            )
        }
        val expected = expectedBackendId
        if (expected != null && expected.lowercase() != actualId) {
            throw BenchmarkBackendException(
                "Wrong pathfinding backend for benchmark: expected '$expected' but the active " +
                    "backend is '$actualId'; benchmark of scenario '${scenario.id}' aborted, " +
                    "no results produced"
            )
        }
    }
}
