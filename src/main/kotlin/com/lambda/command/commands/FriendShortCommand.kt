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

import com.lambda.Lambda.mc
import com.lambda.brigadier.CommandResult.Companion.failure
import com.lambda.brigadier.CommandResult.Companion.success
import com.lambda.brigadier.argument.literal
import com.lambda.brigadier.argument.string
import com.lambda.brigadier.argument.value
import com.lambda.brigadier.executeWithResult
import com.lambda.brigadier.required
import com.lambda.command.LambdaCommand
import com.lambda.interaction.handler.handlers.FriendHandler
import com.lambda.network.mojang.getProfile
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.extension.CommandBuilder
import kotlinx.coroutines.runBlocking
import net.minecraft.command.CommandSource.suggestMatching
import java.util.UUID

/**
 * Short alias for adding a Friend by name, without going through the
 * legacy `friends add` subcommand. `friend remove <name>` mirrors it
 * for removal. The legacy `friends` command keeps working unchanged.
 */
@Suppress("unused")
object FriendShortCommand : LambdaCommand(
    name = "friend",
    aliases = setOf("addfriend"),
    usage = "friend <name> | friend remove <name>",
    description = "Add a friend by name, or remove one with friend remove <name>",
    examples = listOf("friend <name>", "friend remove <name>")
) {
    override fun CommandBuilder.create() {
        required(string("player name")) { player ->
            suggests { _, builder ->
                val playerNames = mc.networkHandler
                    ?.playerList
                    ?.map { it.profile.name }
                    ?.toList() ?: emptyList()

                suggestMatching(playerNames, builder)
            }

            executeWithResult {
                val name = player().value()

                runBlocking {
                    val profile = FriendHandler.latestGameProfile(name)
                        ?: return@runBlocking failure("Could not find the player")

                    if (FriendHandler.isFriend(profile.id))
                        return@runBlocking failure("This player is already in your friend list")

                    FriendHandler.befriend(profile)

                    info(FriendHandler.befriendedText(profile.name))
                    success()
                }
            }
        }

        required(literal("remove")) {
            required(string("player name")) { player ->
                suggests { _, builder ->
                    val playerNames = FriendHandler.friends.map { FriendHandler.friendDisplayName(it) }
                    suggestMatching(playerNames, builder)
                }

                executeWithResult {
                    val name = player().value()

                    runBlocking {
                        val uuid = FriendHandler.gameProfile(name)?.id
                            ?: getProfile(name).getOrNull()?.id
                            ?: runCatching { UUID.fromString(name) }.getOrNull()
                            ?: return@runBlocking failure("Could not resolve the player name")

                        if (!FriendHandler.isFriend(uuid))
                            return@runBlocking failure("This player is not in your friend list")

                        FriendHandler.unfriend(uuid)

                        info(FriendHandler.unfriendedText(name))
                        success()
                    }
                }
            }
        }
    }
}
