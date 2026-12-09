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

package com.lambda.command.commands

import com.lambda.brigadier.argument.literal
import com.lambda.brigadier.argument.string
import com.lambda.brigadier.argument.value
import com.lambda.brigadier.execute
import com.lambda.brigadier.optional
import com.lambda.brigadier.required
import com.lambda.command.LambdaCommand
import com.lambda.module.ModuleRegistry
import com.lambda.network.OutboundPacketCounter
import com.lambda.network.OutboundPacketCounter.Snapshot
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.extension.CommandBuilder
import net.minecraft.command.CommandSource.suggestMatching

object PacketBudgetCommand : LambdaCommand(
    name = "packetbudget",
    usage = "packetbudget <start <module>|report [module]|stop|reset [module]>",
    description = "Measure outbound packets per module against a Packet Budget"
) {
    private val counter get() = OutboundPacketCounter.shared

    override fun CommandBuilder.create() {
        execute {
            reportAll()
        }

        required(literal("start")) {
            required(string("module")) { module ->
                suggests { _, builder ->
                    suggestMatching(ModuleRegistry.moduleNameMap.keys, builder)
                }
                execute {
                    val name = module().value()
                    counter.startMeasurement(name)
                    this@PacketBudgetCommand.info("Counting outbound packets for $name")
                }
            }
        }

        required(literal("report")) {
            execute {
                reportAll()
            }

            optional(string("module")) { module ->
                execute {
                    val name = module?.invoke(this)?.value()
                    if (name == null) reportAll() else report(counter.snapshot(name))
                }
            }
        }

        required(literal("stop")) {
            execute {
                val active = counter.activeModule
                counter.stopMeasurement()
                if (active == null) {
                    this@PacketBudgetCommand.info("No outbound packet measurement is active")
                } else {
                    report(counter.snapshot(active))
                }
            }
        }

        required(literal("reset")) {
            execute {
                counter.resetAll()
                this@PacketBudgetCommand.info("Cleared all outbound packet counts")
            }

            optional(string("module")) { module ->
                execute {
                    val name = module?.invoke(this)?.value()
                    if (name == null) {
                        counter.resetAll()
                        this@PacketBudgetCommand.info("Cleared all outbound packet counts")
                    } else {
                        counter.reset(name)
                        this@PacketBudgetCommand.info("Cleared outbound packet counts for $name")
                    }
                }
            }
        }
    }

    private fun reportAll() {
        val snapshots = counter.snapshots()
        if (snapshots.isEmpty()) {
            this.info("No outbound packets counted yet")
            return
        }

        this.info(snapshots.joinToString("\n") { format(it) })
    }

    private fun report(snapshot: Snapshot) {
        this.info(format(snapshot))
    }

    private fun format(snapshot: Snapshot): String =
        "${snapshot.module}: total=${snapshot.totalCount} " +
            "sustained=${snapshot.sustainedPacketsPerSecond} pps " +
            "burst=${snapshot.burstPackets} packets/${OutboundPacketCounter.BURST_WINDOW_MS}ms " +
            "(${snapshot.burstPacketsPerSecond} pps)"
}
