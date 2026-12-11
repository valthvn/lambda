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

package com.lambda.gui.menu

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lambda.gui.component.Button
import com.lambda.gui.component.Centered
import com.lambda.gui.component.Dialog
import com.lambda.gui.component.ScrollColumn
import com.lambda.gui.component.Text
import com.lambda.gui.component.TextInput
import com.lambda.gui.core.observe
import com.lambda.gui.theme.LambdaTheme
import com.lambda.gui.theme.Look
import com.lambda.gui.theme.Type
import com.lambda.interaction.handler.handlers.FriendHandler
import com.lambda.threading.runGameScheduled
import com.lambda.threading.runIO
import java.util.UUID

private fun socialDisplayName(uuid: UUID) =
	FriendHandler.gameProfile(uuid)?.name ?: uuid.toString()

/**
 * ClickGUI management panels for the Friend and Enemy lists. Adding a
 * player to one panel removes them from the other list immediately,
 * matching the exclusivity rule every other adding surface enforces.
 */
@Composable
internal fun SocialsDialog(onDismiss: () -> Unit) {
	val friends by observe {
		FriendHandler.friends
			.map { it to socialDisplayName(it) }
			.sortedBy { it.second.lowercase() }
	}
	val enemies by observe {
		FriendHandler.enemies
			.map { it to socialDisplayName(it) }
			.sortedBy { it.second.lowercase() }
	}
	var status by remember { mutableStateOf("") }

	LaunchedEffect(Unit) {
		runIO { FriendHandler.resolveMissing() }
	}

	fun addSocial(name: String, enemy: Boolean, done: (Boolean) -> Unit) {
		status = "Looking up $name..."
		runIO {
			val profile = FriendHandler.latestGameProfile(name)
			runGameScheduled {
				when {
					profile == null -> {
						status = "Could not find player \"$name\""
						done(false)
					}
					enemy && FriendHandler.isEnemy(profile.id) -> {
						status = "${profile.name} is already an enemy"
						done(false)
					}
					!enemy && FriendHandler.isFriend(profile.id) -> {
						status = "${profile.name} is already a friend"
						done(false)
					}
					enemy -> {
						FriendHandler.addEnemy(profile)
						status = "Added ${profile.name} to enemies"
						done(true)
					}
					else -> {
						FriendHandler.befriend(profile)
						status = "Added ${profile.name} to friends"
						done(true)
					}
				}
			}
		}
	}

	fun removeSocial(uuid: UUID, name: String, enemy: Boolean) {
		val removed =
			if (enemy) FriendHandler.removeEnemy(uuid)
			else FriendHandler.unfriend(uuid)
		status =
			if (removed) "Removed $name from ${if (enemy) "enemies" else "friends"}"
			else "$name is not in ${if (enemy) "your enemy list" else "your friend list"}"
	}

	Dialog(onDismiss) { dismiss ->
		Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
			Text("Friends and Enemies", style = Type.title)
			Text(
				"Middle-click a player to add a Friend, Shift+Middle-click to remove. " +
					"Alt+Middle-click adds an Enemy, Alt+Shift+Middle-click removes it. " +
					"Adding to one list removes the player from the other.",
				color = LambdaTheme.colors.onSurfaceVariant
			)
			SocialPanel(
				title = "Friends (${friends.size})",
				entries = friends,
				placeholder = "Player name",
				emptyText = "No friends yet. Add one above, or middle-click a player.",
				onAdd = { name, done -> addSocial(name, enemy = false, done) },
				onRemove = { uuid, name -> removeSocial(uuid, name, enemy = false) }
			)
			SocialPanel(
				title = "Enemies (${enemies.size})",
				entries = enemies,
				placeholder = "Player name",
				emptyText = "No enemies yet. Add one above, or Alt+Middle-click a player.",
				onAdd = { name, done -> addSocial(name, enemy = true, done) },
				onRemove = { uuid, name -> removeSocial(uuid, name, enemy = true) }
			)
			if (status.isNotBlank()) {
				Text(status, color = LambdaTheme.colors.onSurfaceVariant)
			}
			Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
				Spacer(Modifier.weight(1f))
				Button("Close", onClick = dismiss)
			}
		}
	}
}

@Composable
private fun SocialPanel(
	title: String,
	entries: List<Pair<UUID, String>>,
	placeholder: String,
	emptyText: String,
	onAdd: (name: String, done: (Boolean) -> Unit) -> Unit,
	onRemove: (uuid: UUID, name: String) -> Unit
) {
	val colors = LambdaTheme.colors
	var input by remember { mutableStateOf("") }

	fun submit() {
		val name = input.trim()
		if (name.isEmpty()) return
		input = ""
		onAdd(name) { added -> if (!added && input.isBlank()) input = name }
	}

	Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
		Text(title, style = Type.title)
		Row(
			verticalAlignment = Centered.VERTICALLY,
			horizontalArrangement = Arrangement.spacedBy(4.dp),
			modifier = Modifier.fillMaxWidth()
		) {
			TextInput(
				value = input,
				onValueChange = { input = it },
				modifier = Modifier.weight(1f),
				placeholder = placeholder,
				onDone = { submit() }
			)
			Button("Add", enabled = input.isNotBlank()) { submit() }
		}
		ScrollColumn(Modifier.fillMaxWidth().heightIn(max = 120.dp)) {
			if (entries.isEmpty()) {
				Text(
					emptyText,
					color = colors.onSurfaceVariant,
					modifier = Modifier.padding(vertical = 2.dp)
				)
			} else {
				entries.forEach { (uuid, name) ->
					Row(
						verticalAlignment = Centered.VERTICALLY,
						horizontalArrangement = Arrangement.spacedBy(4.dp),
						modifier = Modifier
							.fillMaxWidth()
							.heightIn(min = Look.rowHeight)
							.padding(vertical = 1.dp)
					) {
						Text(name, Modifier.weight(1f), maxLines = 1)
						Button("Remove") { onRemove(uuid, name) }
					}
				}
			}
		}
	}
}
