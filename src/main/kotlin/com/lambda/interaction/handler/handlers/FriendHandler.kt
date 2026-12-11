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

import com.lambda.Lambda
import com.lambda.Lambda.LOG
import com.lambda.command.CommandRegistry
import com.lambda.command.commands.EnemyCommand
import com.lambda.command.commands.FriendCommand
import com.lambda.config.Config
import com.lambda.config.categories.FriendCategory
import com.lambda.config.serializers.FriendNames
import com.lambda.config.settings.collections.collectionSetting
import com.lambda.core.Loadable
import com.lambda.network.mojang.getProfile
import com.lambda.network.mojang.getProfilesByIds
import com.lambda.util.FolderRegistry
import com.lambda.util.text.ClickEvents
import com.lambda.util.text.buildText
import com.lambda.util.text.clickEvent
import com.lambda.util.text.literal
import com.lambda.util.text.styled
import com.lambda.util.text.text
import com.mojang.authlib.GameProfile
import net.minecraft.entity.player.PlayerEntity
import net.minecraft.text.Text
import java.awt.Color
import java.nio.file.Files
import java.util.*
import java.util.concurrent.ConcurrentHashMap

object FriendHandler : Config(
    "friends",
	FriendCategory
), Loadable {
    val friends by collectionSetting("friends", emptySet<UUID>(), serialize = true)
    val enemies by collectionSetting("enemies", emptySet<UUID>(), serialize = true)

    private val nameCacheFile by lazy { FolderRegistry.cache.resolve("friend-names.json").toFile() }
    private val cachedProfiles = ConcurrentHashMap<UUID, GameProfile>()

    fun befriend(profile: GameProfile): Boolean {
        cachedProfiles[profile.id] = profile
        return befriend(profile.id)
    }

    fun befriend(uuid: UUID) = IdentitySets.addFriend(friends, enemies, uuid)

    fun unfriend(profile: GameProfile): Boolean {
        return unfriend(profile.id)
    }

    fun unfriend(uuid: UUID): Boolean {
        val removed = friends.remove(uuid)
        if (uuid !in enemies) cachedProfiles.remove(uuid)
        return removed
    }

    fun addEnemy(profile: GameProfile): Boolean {
        cachedProfiles[profile.id] = profile
        return addEnemy(profile.id)
    }

    fun addEnemy(uuid: UUID) = IdentitySets.addEnemy(friends, enemies, uuid)

    fun removeEnemy(profile: GameProfile): Boolean {
        return removeEnemy(profile.id)
    }

    fun removeEnemy(uuid: UUID): Boolean {
        val removed = enemies.remove(uuid)
        if (uuid !in friends) cachedProfiles.remove(uuid)
        return removed
    }

    fun gameProfile(name: String): GameProfile? {
        return onlineProfile(name)
            ?.also { cachedProfiles[it.id] = it }
            ?: cachedProfiles.values.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    fun gameProfile(uuid: UUID): GameProfile? {
        return onlineProfile(uuid)
            ?.also { cachedProfiles[it.id] = it }
            ?: cachedProfiles[uuid]
    }

    suspend fun latestGameProfile(name: String): GameProfile? {
        return gameProfile(name)
            ?: getProfile(name)
                .getOrNull()
                ?.also { cachedProfiles[it.id] = it }
    }

    suspend fun latestGameProfile(uuid: UUID): GameProfile? {
        return gameProfile(uuid)
            ?: getProfile(uuid)
                .getOrNull()
                ?.also { cachedProfiles[it.id] = it }
    }

    fun isFriend(profile: GameProfile) = isFriend(profile.id)

    fun isFriend(name: String): Boolean {
        val online = onlineProfile(name) ?: return false
        return isFriend(online.id)
    }

    fun isFriend(uuid: UUID) = status(uuid) == PlayerStatus.Friend

    fun isEnemy(profile: GameProfile) = isEnemy(profile.id)

    fun isEnemy(name: String): Boolean {
        val online = onlineProfile(name) ?: return false
        return isEnemy(online.id)
    }

    fun isEnemy(uuid: UUID) = enemies.contains(uuid)

    fun status(profile: GameProfile) = status(profile.id)

    fun status(name: String): PlayerStatus {
        val online = onlineProfile(name) ?: return PlayerStatus.Normal
        return status(online.id)
    }

    fun status(uuid: UUID) = IdentitySets.resolve(friends.contains(uuid), enemies.contains(uuid))

    fun clear() {
        cachedProfiles.clear()
        friends.clear()
        enemies.clear()
    }

    fun pruneConflicts() {
        val pruned = IdentitySets.pruneConflicts(friends, enemies)
        if (pruned > 0) LOG.info("pruned $pruned friend entr${if (pruned == 1) "y" else "ies"} also marked as enemy")
    }

    fun displayName(uuid: UUID): String =
        gameProfile(uuid)?.name ?: uuid.toString().also { LOG.info("no cached name for player $uuid") }

    fun friendDisplayName(uuid: UUID): String = displayName(uuid)

    fun enemyDisplayName(uuid: UUID): String = displayName(uuid)

    fun loadNameCache() {
        if (!nameCacheFile.exists()) return
        val text = runCatching { nameCacheFile.readText() }.getOrNull() ?: return
        val parsed = runCatching { Lambda.mapper.readValue(text, FriendNames::class.java) }.getOrNull()?.names ?: return
        parsed.forEach { (uuid, name) ->
            cachedProfiles[uuid] = GameProfile(uuid, name)
        }
        LOG.info("friend-names.json: read ${parsed.size} name(s)")
    }

    fun saveNameCache() {
        val identities = (friends + enemies).distinct()
        val names = identities.mapNotNull { uuid -> cachedProfiles[uuid]?.name?.let { uuid to it } }.toMap()
        val json = runCatching { Lambda.mapper.writeValueAsString(FriendNames(names)) }.getOrNull() ?: return
        runCatching {
            nameCacheFile.parentFile.mkdirs()
            Files.writeString(nameCacheFile.toPath(), json)
        }
    }

    suspend fun resolveMissing() {
        val missing = (friends + enemies).distinct()
            .filter { gameProfile(it) == null }
        if (missing.isEmpty()) return
        val resolved = getProfilesByIds(missing)
        resolved.forEach { cachedProfiles[it.id] = it }
        saveNameCache()
        LOG.info("resolved ${resolved.size} of ${missing.size} missing player name(s)")
    }

    val PlayerEntity.isFriend: Boolean
        get() = isFriend(gameProfile)

    val PlayerEntity.isEnemy: Boolean
        get() = isEnemy(gameProfile)

    val PlayerEntity.status: PlayerStatus
        get() = status(gameProfile)

    fun PlayerEntity.befriend() = befriend(gameProfile)
    fun PlayerEntity.unfriend() = unfriend(gameProfile)
    fun PlayerEntity.addEnemy() = addEnemy(gameProfile)
    fun PlayerEntity.removeEnemy() = removeEnemy(gameProfile)

    override fun load() = "Loaded ${friends.size} friends, ${enemies.size} enemies"

    fun befriendedText(name: String): Text = befriendedText(Text.of(name))
    fun befriendedText(name: Text) = buildText {
	    literal(Color.GREEN, "Added ")
	    text(name)
	    literal(" to your friend list ")
	    clickEvent(ClickEvents.suggestCommand("${CommandRegistry.prefix}${FriendCommand.name} remove ${name.string}")) {
		    styled(underlined = true, color = Color.LIGHT_GRAY) {
			    literal("[Undo]")
		    }
	    }
    }

    fun unfriendedText(name: String): Text = unfriendedText(Text.of(name))
    fun unfriendedText(name: Text) = buildText {
	    literal(Color.RED, "Removed ")
	    text(name)
	    literal(" from your friend list ")
	    clickEvent(ClickEvents.suggestCommand("${CommandRegistry.prefix}${FriendCommand.name} add ${name.string}")) {
		    styled(underlined = true, color = Color.LIGHT_GRAY) {
			    literal("[Undo]")
		    }
	    }
    }

    fun enemiedText(name: String): Text = enemiedText(Text.of(name))
    fun enemiedText(name: Text) = buildText {
	    literal(Color.RED, "Added ")
	    text(name)
	    literal(" to your enemy list ")
	    clickEvent(ClickEvents.suggestCommand("${CommandRegistry.prefix}${EnemyCommand.name} remove ${name.string}")) {
		    styled(underlined = true, color = Color.LIGHT_GRAY) {
			    literal("[Undo]")
		    }
	    }
    }

    fun unenemiedText(name: String): Text = unenemiedText(Text.of(name))
    fun unenemiedText(name: Text) = buildText {
	    literal(Color.RED, "Removed ")
	    text(name)
	    literal(" from your enemy list ")
	    clickEvent(ClickEvents.suggestCommand("${CommandRegistry.prefix}${EnemyCommand.name} ${name.string}")) {
		    styled(underlined = true, color = Color.LIGHT_GRAY) {
			    literal("[Undo]")
		    }
	    }
    }

    private fun onlineProfile(name: String): GameProfile? {
        val playerList = Lambda.mc.networkHandler?.playerList ?: return null
        return playerList.firstOrNull { it.profile.name.equals(name, ignoreCase = true) }?.profile
    }

    private fun onlineProfile(uuid: UUID): GameProfile? {
        val playerList = Lambda.mc.networkHandler?.playerList ?: return null
        return playerList.firstOrNull { it.profile.id == uuid }?.profile
    }
}
