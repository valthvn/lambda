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

package com.lambda.interaction.handler.handlers

import com.lambda.core.Loadable
import com.lambda.event.events.PacketEvent
import com.lambda.event.listener.UnsafeListener.Companion.listenUnsafe
import com.lambda.network.OutboundPacketCounter

/**
 * Feeds the shared [OutboundPacketCounter] from the existing packet flow:
 * every packet that passes [PacketEvent.Send.Post] is counted as an actual
 * outbound packet. Packets sent silently (bypassing the event bus) are
 * counted where they are emitted, in `PacketUtils.sendPacketSilently`.
 */
object PacketBudgetHandler : Loadable {
    override fun load(): String {
        listenUnsafe<PacketEvent.Send.Post> {
            OutboundPacketCounter.shared.recordOutbound()
        }

        return "Loaded Packet Budget counter"
    }
}
