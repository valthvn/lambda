/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.pathfinding.benchmark

import com.lambda.network.OutboundPacketCounter
import java.util.Locale

/**
 * Formats a [BenchmarkSummary] as the plain-text benchmark report: one
 * `key=value` line per measured metric, followed by one line per attempt.
 * The text is printed in chat and written to the report file, so a run's
 * numbers survive outside the game unchanged.
 */
object BenchmarkReport {

    fun format(summary: BenchmarkSummary, grimSource: String): String {
        val scenario = BenchmarkScenarios.byId(summary.scenarioId)
        val lines = mutableListOf(
            "Pathfinding benchmark report",
            "scenario=${summary.scenarioId} (${scenario?.title ?: "unknown"})",
            "backend=${summary.backendId}",
            "mode=${scenario?.mode?.name ?: "unknown"}",
            "attempts=${summary.completedAttempts} successes=${summary.successes} " +
                "successRate=${percent(summary.successRate)}",
            "pathValidity=${percent(summary.pathValidityFraction)} " +
                "(activeTicks=${summary.attempts.sumOf { it.activeTicks }}, " +
                "sampledTicks=${summary.attempts.sumOf { it.sampledTicks }})",
            "packets: total=${summary.totalPackets} " +
                "peakSustained=${oneDecimal(summary.peakSustainedPacketsPerSecond)}pps " +
                "peakBurst=${summary.peakBurstPackets} packets/${OutboundPacketCounter.BURST_WINDOW_MS}ms " +
                "(${oneDecimal(summary.peakBurstPacketsPerSecond)}pps)",
            "cpuPerTickAvg=${millis(summary.cpuAvgNanos)}ms cpuPerTickMax=${millis(summary.cpuMaxNanos)}ms " +
                "(samples=${summary.attempts.sumOf { it.cpuSampleCount }})",
            "grimFlags=${summary.grimFlags} (source: $grimSource)",
            "repaths=${summary.totalRepaths} ticks=${summary.totalTicks} " +
                "stationaryTicks=${summary.attempts.sumOf { it.stationaryTicks }}",
            "stoppedEarly=${summary.stoppedEarly}"
        )

        summary.attempts.forEach { attempt ->
            lines += "attempt ${attempt.attempt}: success=${attempt.success} timedOut=${attempt.timedOut} " +
                "ticks=${attempt.ticksElapsed} repaths=${attempt.repaths} " +
                "validity=${percent(attempt.pathValidityFraction)} " +
                "packets=${attempt.totalPackets} peakSustained=${oneDecimal(attempt.peakSustainedPacketsPerSecond)}pps " +
                "peakBurst=${attempt.peakBurstPackets} cpuAvg=${millis(attempt.cpuAvgNanos)}ms " +
                "cpuMax=${millis(attempt.cpuMaxNanos)}ms grimFlags=${attempt.grimFlags}"
        }

        return lines.joinToString("\n")
    }

    private fun percent(fraction: Double): String =
        String.format(Locale.ROOT, "%.1f%%", fraction * 100.0)

    private fun oneDecimal(value: Double): String =
        String.format(Locale.ROOT, "%.1f", value)

    private fun millis(nanos: Long): String =
        String.format(Locale.ROOT, "%.4f", nanos / 1_000_000.0)
}
