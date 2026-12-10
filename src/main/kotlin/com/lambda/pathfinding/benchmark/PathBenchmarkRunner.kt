/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.pathfinding.benchmark

import com.lambda.Lambda.mc
import com.lambda.event.events.ConnectionEvent
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.network.OutboundPacketCounter
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.CommunicationUtils.logError
import net.minecraft.entity.EquipmentSlot
import net.minecraft.item.Items
import net.minecraft.util.math.BlockPos
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Drives benchmark sessions in the running client.
 *
 * Every client tick the runner samples the player position, the backend's
 * pathing state, the shared outbound packet counter (ticket 01's seam,
 * attributed to [PACKET_MODULE] for the duration of an attempt) and the
 * Grim flags observed from the local test server, then feeds the sample to
 * the active [BenchmarkSession]. CPU per tick is the measured client-thread
 * time of this tick handler (building the sample and stepping the session),
 * carried into the next tick's sample; it does not include pathfinding
 * computation on backend threads. Finished sessions are reported in chat
 * and written to `lambda/path-bench/` in the game directory.
 *
 * Grim flags come from tailing a test-server log file (`grimfile`) and/or
 * manual entry (`grim add`, for flags seen in the server console). With
 * neither source configured the report says so instead of silently
 * claiming zero flags.
 */
object PathBenchmarkRunner {

    /** Packet-counter module the active attempt's packets are attributed to. */
    const val PACKET_MODULE = "PathBenchmark"

    private val counter: OutboundPacketCounter
        get() = OutboundPacketCounter.shared

    private var session: BenchmarkSession? = null
    private val pendingQueue = ArrayDeque<BenchmarkScenario>()
    private var pendingRepeats = 1
    private var pendingExpectedBackend: String? = null

    private var pendingCpuNanos = 0L

    private var grimFile: File? = null
    private var grimFileOffset = 0L
    private var grimFileFlags = 0
    private var manualGrimFlags = 0

    /** The last formatted report (including setup steps), if any run finished. */
    var lastReport: String? = null
        private set

    /** Lifecycle state of the active session, or null when no session is running. */
    val activeSessionState: BenchmarkSessionState?
        get() = session?.state

    /** The position the active session's attempts start from, if any. */
    val activeStartPosition: BlockPos?
        get() = session?.startPosition

    init {
        listen<TickEvent.Pre>(alwaysListen = true) {
            val current = session ?: return@listen
            onTick(current, player.blockPos)
        }

        listen<ConnectionEvent.Disconnect> {
            if (session != null) {
                logError("Benchmark aborted: disconnected from the server (no report produced)")
                session = null
                pendingQueue.clear()
                counter.stopMeasurement()
            }
        }

        // Headless auto-run mode stays inert (and registers no listener)
        // unless vendetta.pathbench.auto names scenarios to run.
        PathBenchmarkAutoDriver.initialize()
    }

    /**
     * Starts [scenario] now, discarding any queued scenarios.
     * Returns false (loudly, in chat) when it cannot start.
     */
    fun startScenario(scenario: BenchmarkScenario, repeats: Int, expectedBackendId: String?): Boolean {
        pendingQueue.clear()
        return startNow(scenario, repeats, expectedBackendId)
    }

    private fun startNow(scenario: BenchmarkScenario, repeats: Int, expectedBackendId: String?): Boolean {
        if (session != null) {
            logError("Benchmark scenario '${session!!.scenario.id}' is already running; stop it first")
            return false
        }

        val player = mc.player
        if (player == null || mc.world == null) {
            logError("Cannot start benchmark '${scenario.id}': not in a world")
            return false
        }

        if (scenario.mode == BenchmarkMode.ELYTRA &&
            !player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA)
        ) {
            logError("Cannot start benchmark '${scenario.id}': no elytra worn in the chest slot")
            return false
        }

        val newSession = BenchmarkSession(PathfindingBackend.active, scenario, repeats, expectedBackendId)
        counter.startMeasurement(PACKET_MODULE)
        try {
            newSession.start(player.blockPos, totalGrimFlags())
        } catch (error: BenchmarkBackendException) {
            counter.stopMeasurement()
            logError(error.message ?: "Benchmark backend error")
            return false
        }

        session = newSession
        pendingCpuNanos = 0L
        info(
            "Benchmark started: scenario=${scenario.id} backend=${benchmarkCandidateId(PathfindingBackend.active)} " +
                "mode=${scenario.mode} attempts=$repeats packets counted under module '$PACKET_MODULE'"
        )
        if (grimFile == null && manualGrimFlags == 0) {
            info("No Grim flag source configured (use grimfile <path> or grim add <n>): grimFlags will read 0")
        }
        return true
    }

    /** Queues every scenario, starting the first now; later ones start via [startNext]. */
    fun startAll(repeats: Int, expectedBackendId: String?) {
        if (session != null) {
            logError("Benchmark scenario '${session!!.scenario.id}' is already running; stop it first")
            return
        }

        pendingRepeats = repeats
        pendingExpectedBackend = expectedBackendId
        pendingQueue.clear()
        pendingQueue.addAll(BenchmarkScenarios.all.drop(1))

        if (!startNow(BenchmarkScenarios.all.first(), repeats, expectedBackendId)) {
            pendingQueue.clear()
        }
    }

    /** Starts the next queued scenario from the current position, e.g. for `run-all`. */
    fun startNext() {
        if (session != null) {
            info("Benchmark scenario '${session!!.scenario.id}' is still running")
            return
        }
        val next = pendingQueue.removeFirstOrNull()
        if (next == null) {
            info("No queued benchmark scenario. Use run <scenario> or run-all first")
            return
        }
        if (!startNow(next, pendingRepeats, pendingExpectedBackend)) {
            pendingQueue.addFirst(next)
        }
    }

    /** Stops the active session, reporting completed attempts if there are any. */
    fun stop() {
        val current = session
        if (current == null) {
            info("No benchmark is running")
            return
        }

        pendingQueue.clear()
        current.stop()
        counter.stopMeasurement()

        if (current.summary().completedAttempts > 0) {
            finishSession(current)
        } else {
            session = null
            info("Benchmark stopped before any attempt completed: no report produced")
        }
    }

    fun statusText(): String {
        val current = session
        val text = when {
            current != null ->
                "scenario=${current.scenario.id} state=${current.state} " +
                    "backend=${benchmarkCandidateId(PathfindingBackend.active)} " +
                    "attempts=${current.summary().completedAttempts}/${current.repeats}"

            pendingQueue.isNotEmpty() ->
                "awaiting next scenario: ${pendingQueue.first().id} (build its setup, then run next)"

            else -> "no benchmark running"
        }
        return "$text grimSource=${grimSourceLabel()}"
    }

    /** Points the Grim flag tail at [path], or clears it when [path] is null. */
    fun setGrimFile(path: String?) {
        if (path == null) {
            grimFile = null
            grimFileOffset = 0L
            info("Grim log file cleared; flags are manual-only now")
            return
        }

        val file = File(path)
        if (!file.exists()) {
            logError("Grim log file not found: $path")
            return
        }

        grimFile = file
        // Only flags written from now on count; sessions baseline at start.
        grimFileOffset = file.length()
        info("Counting Grim flags from $path (lines added from now on)")
    }

    /** Records [count] Grim flags observed manually, e.g. from the server console. */
    fun addGrimFlags(count: Int) {
        manualGrimFlags += count
        info("Recorded $count Grim flag(s); total manual flags this session: $manualGrimFlags")
    }

    fun grimSourceLabel(): String = when {
        grimFile != null -> "file:${grimFile!!.absolutePath}"
        manualGrimFlags > 0 -> "manual entry"
        else -> "none configured"
    }

    private fun totalGrimFlags(): Int = grimFileFlags + manualGrimFlags

    private fun onTick(current: BenchmarkSession, playerPos: BlockPos) {
        val startedAt = System.nanoTime()

        pollGrimFile()
        val snapshot = counter.snapshot(PACKET_MODULE)
        val backend = PathfindingBackend.active
        val sample = BenchmarkTickSample(
            playerPos = playerPos,
            backendPathing = backend.isPathing,
            backendActive = backend.isActive,
            totalPackets = snapshot.totalCount,
            sustainedPacketsPerSecond = snapshot.sustainedPacketsPerSecond,
            burstPackets = snapshot.burstPackets,
            grimFlagsTotal = totalGrimFlags(),
            cpuNanos = pendingCpuNanos
        )
        val events = current.step(sample)
        pendingCpuNanos = System.nanoTime() - startedAt

        for (event in events) {
            when (event) {
                is BenchmarkEvent.AttemptStarted -> {
                    counter.startMeasurement(PACKET_MODULE)
                    if (event.attempt > 1) {
                        info("Attempt ${event.attempt} started")
                    }
                }

                is BenchmarkEvent.AttemptFinished -> {
                    counter.stopMeasurement()
                    val result = event.result
                    info(
                        "Attempt ${result.attempt} finished: success=${result.success} " +
                            "ticks=${result.ticksElapsed} packets=${result.totalPackets} " +
                            "grimFlags=${result.grimFlags}"
                    )
                    if (current.state == BenchmarkSessionState.AWAITING_RESET) {
                        info("Return to the start position to begin attempt ${result.attempt + 1}")
                    }
                }

                is BenchmarkEvent.SessionFinished -> finishSession(current)
            }
        }
    }

    private fun finishSession(finished: BenchmarkSession) {
        val summary = finished.summary()
        val scenario = finished.scenario
        val report = BenchmarkReport.format(summary, grimSourceLabel()) +
            "\n\nScenario setup (${scenario.id}):\n" + scenario.setupSteps.joinToString("\n")
        lastReport = report

        session = null
        val file = writeReport(summary, report)
        info(BenchmarkReport.format(summary, grimSourceLabel()))
        if (file != null) {
            info("Report written to ${file.absolutePath}")
        } else {
            info("Report could not be written to disk; it is available via the report command")
        }

        val next = pendingQueue.firstOrNull()
        if (next != null) {
            info(
                "Next queued scenario: ${next.id} (${next.title}). Build its setup " +
                    "(pathbench scenario ${next.id}), stand at its origin, then run pathbench next"
            )
        }
    }

    private fun writeReport(summary: BenchmarkSummary, report: String): File? {
        return try {
            val directory = File(mc.runDirectory, "lambda/path-bench")
            directory.mkdirs()
            val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
            val file = File(directory, "${summary.scenarioId}-${summary.backendId}-$timestamp.txt")
            file.writeText(report + "\n")
            file
        } catch (error: Exception) {
            logError("Failed to write benchmark report: ${error.message}")
            null
        }
    }

    private fun pollGrimFile() {
        val file = grimFile ?: return
        try {
            if (!file.exists()) return
            val length = file.length()
            if (length < grimFileOffset) {
                grimFileOffset = 0L
            }
            if (length <= grimFileOffset) return

            val toRead = minOf(length - grimFileOffset, MAX_GRIM_READ_BYTES)
            val bytes = ByteArray(toRead.toInt())
            RandomAccessFile(file, "r").use { randomAccess ->
                randomAccess.seek(grimFileOffset)
                randomAccess.readFully(bytes)
            }
            grimFileOffset += bytes.size
            grimFileFlags += GrimFlagCounter.countFlags(bytes.toString(Charsets.UTF_8).lines())
        } catch (error: Exception) {
            grimFile = null
            logError("Failed to read Grim log ${file.absolutePath}: ${error.message}; file tail disabled")
        }
    }

    private const val MAX_GRIM_READ_BYTES = 1_000_000L
}
