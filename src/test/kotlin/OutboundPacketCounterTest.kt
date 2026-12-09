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

import com.lambda.network.OutboundPacketCounter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests for the outbound packet counting seam used to measure a module's
 * Packet Budget: every actual outbound packet is counted, including the
 * zero-, one-, and two-packet cases of a single action.
 */
class OutboundPacketCounterTest {

    @Test
    fun `snapshot of a module with no packets is zero`() {
        val counter = OutboundPacketCounter()

        val snapshot = counter.snapshot("KillAura", nowMs = 1_000)

        assertEquals("KillAura", snapshot.module)
        assertEquals(0L, snapshot.totalCount)
        assertEquals(0.0, snapshot.sustainedPacketsPerSecond)
        assertEquals(0, snapshot.burstPackets)
    }

    @Test
    fun `one packet action counts as one packet`() {
        val counter = OutboundPacketCounter()
        counter.record("KillAura", timestampMs = 1_000)

        val snapshot = counter.snapshot("KillAura", nowMs = 1_000)

        assertEquals(1L, snapshot.totalCount)
        assertEquals(1.0, snapshot.sustainedPacketsPerSecond)
        assertEquals(1, snapshot.burstPackets)
    }

    @Test
    fun `two packet action at the same instant counts as two packets`() {
        val counter = OutboundPacketCounter()
        counter.record("PacketMine", timestampMs = 500)
        counter.record("PacketMine", timestampMs = 500)

        val snapshot = counter.snapshot("PacketMine", nowMs = 500)

        assertEquals(2L, snapshot.totalCount)
        assertEquals(2.0, snapshot.sustainedPacketsPerSecond)
        assertEquals(2, snapshot.burstPackets)
    }

    @Test
    fun `sustained rate only counts packets inside the trailing second`() {
        val counter = OutboundPacketCounter()
        // One packet every 100 ms from t=0 to t=1900.
        for (timestamp in 0L..1_900 step 100) {
            counter.record("KillAura", timestampMs = timestamp)
        }

        val snapshot = counter.snapshot("KillAura", nowMs = 1_900)

        assertEquals(20L, snapshot.totalCount)
        // Trailing window (900, 1900] holds the packets at 1000..1900.
        assertEquals(10.0, snapshot.sustainedPacketsPerSecond)
    }

    @Test
    fun `burst is the largest number of packets in any burst window and persists`() {
        val counter = OutboundPacketCounter()
        counter.record("MouseTweaks", timestampMs = 0)
        counter.record("MouseTweaks", timestampMs = 10)
        counter.record("MouseTweaks", timestampMs = 20)
        counter.record("MouseTweaks", timestampMs = 5_000)

        val snapshot = counter.snapshot("MouseTweaks", nowMs = 5_000)

        assertEquals(4L, snapshot.totalCount)
        assertEquals(3, snapshot.burstPackets)
        assertEquals(1.0, snapshot.sustainedPacketsPerSecond)
    }

    @Test
    fun `packets are counted per module`() {
        val counter = OutboundPacketCounter()
        counter.record("KillAura", timestampMs = 0)
        counter.record("KillAura", timestampMs = 10)
        counter.record("PacketMine", timestampMs = 10)

        assertEquals(2L, counter.snapshot("KillAura", nowMs = 10).totalCount)
        assertEquals(1L, counter.snapshot("PacketMine", nowMs = 10).totalCount)
        assertEquals(
            listOf("KillAura", "PacketMine"),
            counter.snapshots(nowMs = 10).map { it.module }
        )
    }

    @Test
    fun `active measurement receives outbound packets from the packet flow`() {
        val counter = OutboundPacketCounter()
        counter.startMeasurement("KillAura")
        counter.recordOutbound(timestampMs = 100)
        counter.recordOutbound(timestampMs = 110)
        counter.stopMeasurement()
        counter.recordOutbound(timestampMs = 120)

        assertEquals(2L, counter.snapshot("KillAura", nowMs = 120).totalCount)
        assertEquals(3L, counter.snapshot(OutboundPacketCounter.GLOBAL_MODULE, nowMs = 120).totalCount)
        assertNull(counter.activeModule)
    }

    @Test
    fun `starting a measurement resets the module and reset clears counts`() {
        val counter = OutboundPacketCounter()
        counter.record("KillAura", timestampMs = 0)
        counter.startMeasurement("KillAura")

        assertEquals(0L, counter.snapshot("KillAura", nowMs = 0).totalCount)
        assertEquals("KillAura", counter.activeModule)

        counter.recordOutbound(timestampMs = 10)
        counter.reset("KillAura")

        assertEquals(0L, counter.snapshot("KillAura", nowMs = 10).totalCount)
    }
}
