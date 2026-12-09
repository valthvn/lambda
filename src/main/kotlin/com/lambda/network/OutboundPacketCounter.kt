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

package com.lambda.network

/**
 * Counts outbound packets per module so a feature's Packet Budget — a sustained
 * rate plus a burst allowance — can be measured from actual emitted packets,
 * including the zero-, one-, and two-packet cases of a single action.
 *
 * Every recorded packet is timestamped. A [Snapshot] reports:
 * - [Snapshot.totalCount]: all packets recorded for the module since it was last reset.
 * - [Snapshot.sustainedPacketsPerSecond]: packets inside the trailing
 *   [SUSTAINED_WINDOW_MS] window at snapshot time; numerically a per-second rate.
 * - [Snapshot.burstPackets]: the largest number of packets recorded inside any
 *   single [BURST_WINDOW_MS] window, observed over the module's whole history
 *   since it was last reset.
 *
 * The packet flow records through [recordOutbound], which always counts into
 * [GLOBAL_MODULE] and additionally into the module of the active measurement
 * started with [startMeasurement], if any. Code that knows which module emitted
 * a packet may instead attribute it directly with [record].
 *
 * Timestamps are expected to be non-decreasing, as with a wall clock.
 */
class OutboundPacketCounter(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    data class Snapshot(
        val module: String,
        val totalCount: Long,
        val sustainedPacketsPerSecond: Double,
        val burstPackets: Int
    ) {
        /** [burstPackets] expressed as a per-second rate over the burst window. */
        val burstPacketsPerSecond: Double
            get() = burstPackets * 1000.0 / BURST_WINDOW_MS
    }

    private class Bucket {
        var totalCount = 0L
        var burstPackets = 0

        // Retained only for the sustained window; older timestamps are pruned,
        // while totalCount and burstPackets above are kept for the whole measurement.
        val timestamps = ArrayDeque<Long>()
    }

    private val lock = Any()
    private val buckets = mutableMapOf<String, Bucket>()

    @Volatile
    var activeModule: String? = null
        private set

    /**
     * Records one outbound packet emitted while no specific module is known:
     * always under [GLOBAL_MODULE], and under [activeModule] during a measurement.
     */
    fun recordOutbound(timestampMs: Long = clock()) {
        record(GLOBAL_MODULE, timestampMs)
        activeModule?.takeIf { it != GLOBAL_MODULE }?.let { record(it, timestampMs) }
    }

    /** Records one outbound packet attributed to [module]. */
    fun record(module: String, timestampMs: Long = clock()) {
        synchronized(lock) {
            val bucket = buckets.getOrPut(module) { Bucket() }
            bucket.timestamps.addLast(timestampMs)
            bucket.totalCount++

            while (bucket.timestamps.isNotEmpty() && bucket.timestamps.first() <= timestampMs - SUSTAINED_WINDOW_MS) {
                bucket.timestamps.removeFirst()
            }

            val burst = bucket.timestamps.count { it > timestampMs - BURST_WINDOW_MS && it <= timestampMs }
            if (burst > bucket.burstPackets) bucket.burstPackets = burst
        }
    }

    /** Starts counting outbound packets under [module], resetting its previous counts. */
    fun startMeasurement(module: String) {
        reset(module)
        activeModule = module
    }

    /** Stops attributing outbound packets to the active measurement module. */
    fun stopMeasurement() {
        activeModule = null
    }

    /** Clears the counts of [module]; its next snapshot reports zeros. */
    fun reset(module: String) {
        synchronized(lock) { buckets.remove(module) }
    }

    /** Clears every module's counts and stops the active measurement. */
    fun resetAll() {
        synchronized(lock) { buckets.clear() }
        activeModule = null
    }

    /** Reports the counts of [module]; a module with no recorded packets reports zeros. */
    fun snapshot(module: String, nowMs: Long = clock()): Snapshot {
        synchronized(lock) {
            val bucket = buckets[module] ?: return Snapshot(module, 0L, 0.0, 0)

            while (bucket.timestamps.isNotEmpty() && bucket.timestamps.first() <= nowMs - SUSTAINED_WINDOW_MS) {
                bucket.timestamps.removeFirst()
            }

            val sustained = bucket.timestamps.count { it > nowMs - SUSTAINED_WINDOW_MS && it <= nowMs }
            return Snapshot(module, bucket.totalCount, sustained.toDouble(), bucket.burstPackets)
        }
    }

    /** Reports the counts of every module with recorded packets, ordered by module name. */
    fun snapshots(nowMs: Long = clock()): List<Snapshot> =
        synchronized(lock) { buckets.keys.sorted() }.map { snapshot(it, nowMs) }

    companion object {
        /** Bucket that receives every outbound packet, measured or not. */
        const val GLOBAL_MODULE = "global"

        const val SUSTAINED_WINDOW_MS = 1_000L
        const val BURST_WINDOW_MS = 100L

        /** Shared counter fed by the existing packet flow. */
        val shared = OutboundPacketCounter()
    }
}
