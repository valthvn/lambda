/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.config.settings.collections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.dp
import com.lambda.Lambda.typeFactory
import com.lambda.config.Config
import com.lambda.config.entries.ConfigEntryDsl
import com.lambda.config.entries.SettingEntryLayer
import com.lambda.gui.component.MenuState
import com.lambda.gui.component.Popout
import com.lambda.gui.component.Text
import com.lambda.gui.component.mouseClickable
import com.lambda.gui.core.observe
import com.lambda.gui.settings.Labeled
import com.lambda.gui.settings.Picker
import com.lambda.gui.theme.Look
import com.lambda.module.modules.render.BlockEspColors
import com.lambda.util.math.toCompose
import java.awt.Color

/**
 * Per-block colors for Block ESP: one encoded entry per block (see
 * [BlockEspColors]), persisted like every other string collection.
 *
 * The generic collection GUI can only count entries, so this setting
 * renders one row per block instead: the block's name with a color swatch
 * that opens the shared color picker. Entries appear when their block is
 * selected in the module's block list and disappear with it, so the rows
 * always match the configured blocks.
 */
@ConfigEntryDsl
fun Config.blockColorCollectionSetting(
	name: String,
	defaultValue: Collection<String>,
	description: String = "",
	visibility: () -> Boolean = { true }
) = setting(name) { layer ->
	BlockColorCollectionSetting(name, description, this, layer, visibility, defaultValue.toMutableList())
}

class BlockColorCollectionSetting(
	name: String,
	description: String,
	config: Config,
	layer: SettingEntryLayer<CollectionSetting<String>, MutableCollection<String>>,
	visibility: () -> Boolean,
	defaultValue: MutableCollection<String>,
) : CollectionSetting<String>(
	name,
	description,
	config,
	layer,
	visibility,
	defaultValue,
	defaultValue,
	typeFactory.constructCollectionType(MutableCollection::class.java, String::class.java),
	serialize = true,
) {
	@Composable
	override fun Gui() {
		val entries by observe { value.toList() }
		val colors = entries.mapNotNull { BlockEspColors.decode(it) }.sortedBy { it.blockId }

		Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
			Labeled(name) {
				Text("${colors.size} block colors", maxLines = 1)
			}
			colors.forEach { (blockId, color) ->
				BlockColorRow(blockId, color) { updated ->
					value = entries.map { entry ->
						val decoded = BlockEspColors.decode(entry)
						if (decoded != null && decoded.blockId == blockId)
							BlockEspColors.encode(blockId, updated)
						else entry
					}.toMutableList()
				}
			}
		}
	}
}

@Composable
private fun BlockColorRow(blockId: String, color: Color, onColorChange: (Color) -> Unit) {
	val picker = remember { MenuState() }
	val label = blockId.substringAfter(':').replaceFirstChar { it.uppercase() }

	Labeled(label, Modifier.mouseClickable(onClick = picker::toggle)) {
		Box(Modifier.padding(end = 2.dp)) {
			Box(
				Modifier
					.size(20.dp, 9.dp)
					.clip(RoundedCornerShape(Look.boxRounding))
					.drawBehind { drawRect(color.toCompose()) }
			)
			Popout(picker.isOpen, onDismiss = picker::dismiss) {
				Column(Modifier.width(130.dp)) {
					Picker(color, onColorChange)
				}
			}
		}
	}
}
