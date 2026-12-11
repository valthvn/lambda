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

package com.lambda.config.migration

import com.lambda.config.Config
import com.lambda.config.ConfigBlock
import com.lambda.config.ConfigCategory
import com.lambda.config.EntryLayer
import com.lambda.config.blocks.ScreenLineSettings
import com.lambda.config.blocks.WorldLineSettings
import com.lambda.config.entries.Setting
import com.lambda.util.CommunicationUtils.logError
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import kotlin.reflect.KClass

object MigrationUtils {
	fun locateAndMoveMisplacedSettings(category: ConfigCategory, rootNode: ObjectNode): Int {
		var settingsMoved = 0
		category.configs.forEach { config ->
			val configNode = rootNode.get(config.name) ?: return@forEach
			if (!configNode.isObject) return@forEach
			val objNode = configNode.asObject()
			moveContentsIntoSettings(objNode)
			settingsMoved += locateAndMoveMisplacedSettings(config, objNode.get("Settings") as? ObjectNode ?: return@forEach)
		}
		return settingsMoved
	}

	fun convertLineWidthsToDp(category: ConfigCategory, rootNode: ObjectNode) =
		scaleBlockSetting(category, rootNode, WorldLineSettings::class, "Screen Width", 0.025f) +
			scaleBlockSetting(category, rootNode, ScreenLineSettings::class, "Width", 0.025f)

	fun mergeLineColors(category: ConfigCategory, rootNode: ObjectNode) =
		listOf(WorldLineSettings::class, ScreenLineSettings::class).sumOf { blockClass ->
			var colorsMerged = 0
			forEachBlockSetting(category, rootNode, blockClass, "Color") { parentNode ->
				val group = (parentNode.get("Color") as? ObjectNode)?.takeIf { it.has("Start Color") || it.has("End Color") } ?: return@forEachBlockSetting
				val startColor = group.get("Start Color")
				if (startColor != null) parentNode.set("Color", startColor) else parentNode.remove("Color")
				colorsMerged++
			}
			colorsMerged
		}

	private fun scaleBlockSetting(
		category: ConfigCategory,
		rootNode: ObjectNode,
		blockClass: KClass<out ConfigBlock>,
		settingName: String,
		factor: Float
	): Int {
		var settingsScaled = 0
		forEachBlockSetting(category, rootNode, blockClass, settingName) { parentNode ->
			val value = parentNode.get(settingName)?.takeIf { it.isNumber } ?: return@forEachBlockSetting
			parentNode.put(settingName, value.asInt() * factor)
			settingsScaled++
		}
		return settingsScaled
	}

	private fun forEachBlockSetting(
		category: ConfigCategory,
		rootNode: ObjectNode,
		blockClass: KClass<out ConfigBlock>,
		settingName: String,
		action: (ObjectNode) -> Unit
	) {
		category.configs.forEach { config ->
			val settingsNode = rootNode.get(config.name)?.get("Settings") ?: return@forEach
			config.configBlockLayers.forEachConfigBlock(onBlock = { _, block ->
				if (!blockClass.isInstance(block.blockWrapper?.configBlock)) return@forEachConfigBlock
				val single = block.settingLayers.firstOrNull { it.name == settingName } ?: return@forEachConfigBlock
				val path = generateSequence(single.parent) { it.parent }.toList().asReversed().drop(1)
				val parentNode = path.fold<EntryLayer.Multiple<Setting<*>>, JsonNode?>(settingsNode) { node, layer -> node?.get(layer.name) } as? ObjectNode
					?: return@forEachConfigBlock
				action(parentNode)
			})
		}
	}

	/**
	 * Copies the unified ESP module's per-tab settings into the Entity ESP
	 * module so an existing ESP configuration survives the ESP split.
	 * Only the tabs that map unambiguously are copied; module-level settings
	 * (Enabled, Keybind, ...) are not, so Entity ESP starts disabled with no
	 * keybind. Block-entity settings are dropped here; they belong to the
	 * later block/storage ESP modules. The source ESP node is left
	 * untouched by this step (the contract step removes it after every
	 * successor copy has run) and an existing Entity ESP node is never
	 * overwritten. Returns how many tabs were copied.
	 */
	fun copyEspSettingsToEntityEsp(rootNode: ObjectNode): Int {
		if (rootNode.has("Entity ESP")) return 0
		val sourceSettings = rootNode.get("ESP")?.get("Settings") as? ObjectNode ?: return 0

		val tabs = listOf(
			"General" to emptyList(),
			"Entities" to listOf("Enable Block Entities", "Block Entities"),
			"Colors" to listOf("Block Color")
		)
		val copiedTabs = tabs.mapNotNull { (tab, excluded) ->
			val tabNode = sourceSettings.get(tab) as? ObjectNode ?: return@mapNotNull null
			val copy = tabNode.deepCopy() as ObjectNode
			excluded.forEach { copy.remove(it) }
			tab to copy
		}
		if (copiedTabs.isEmpty()) return 0

		val settings = rootNode.putObject("Entity ESP").putObject("Settings")
		copiedTabs.forEach { (tab, copy) -> settings.set(tab, copy) }
		return copiedTabs.size
	}

	/**
	 * Copies the unified ESP module's General tab into the Storage ESP
	 * module so an existing ESP rendering configuration survives the ESP
	 * split. The General tab maps unambiguously (mode, depth test, shader
	 * outline and box settings share their names and structure); the
	 * entity selection and color tabs do not map onto storage blocks, so
	 * Storage ESP keeps its own per-type defaults there. Module-level
	 * settings are not copied, so Storage ESP starts disabled with no
	 * keybind. The source ESP node is left untouched by this step (the
	 * contract step removes it after every successor copy has run) and an
	 * existing Storage ESP node is never overwritten. Returns how many
	 * tabs were copied.
	 */
	fun copyEspSettingsToStorageEsp(rootNode: ObjectNode): Int {
		if (rootNode.has("Storage ESP")) return 0
		val sourceSettings = rootNode.get("ESP")?.get("Settings") as? ObjectNode ?: return 0
		val general = sourceSettings.get("General") as? ObjectNode ?: return 0

		val settings = rootNode.putObject("Storage ESP").putObject("Settings")
		settings.set("General", general.deepCopy())
		return 1
	}

	/**
	 * Copies the existing Search module's block list into the Block ESP
	 * module so a configured block-search selection survives the ESP
	 * split. The block list is the one Search setting that maps
	 * unambiguously: Block ESP highlights exactly those blocks, while
	 * Search's entity, natural-color, and tracer settings have no Block
	 * ESP counterpart and stay with Search. Block ESP's own fill, line,
	 * mesh, and outline defaults are new defaults equal to Search's
	 * built-in defaults, documented on the module. The source Search
	 * node is left untouched and an existing Block ESP node is never
	 * overwritten. Returns 1 when the block list was copied, otherwise 0.
	 */
	fun copySearchBlocksToBlockEsp(rootNode: ObjectNode): Int {
		if (rootNode.has("Block ESP")) return 0
		val blocks = rootNode.get("Search")?.get("Settings")?.get("Blocks") ?: return 0

		val settings = rootNode.putObject("Block ESP").putObject("Settings")
		settings.set("Blocks", blocks.deepCopy())
		return 1
	}

	/**
	 * Removes the unified ESP module's persisted node, the final step of
	 * the ESP split. By the time this runs in the migration chain, every
	 * setting that mapped unambiguously has been copied to its successor:
	 * the General, Entities, and Colors tabs (minus the block-entity
	 * settings below) live in Entity ESP, the General tab also lives in
	 * Storage ESP as its own independent rendering settings, and the
	 * Search block list lives in Block ESP. Removing the node also drops
	 * the unified module's Enabled/Keybind, so no successor inherits them.
	 *
	 * The unified settings with no successor keep these final defaults:
	 * - "Enable Block Entities" and "Block Entities": no ESP module
	 *   highlights block entities by that selection anymore. Storage ESP
	 *   covers storage block entities through its per-type toggles (all
	 *   on by default); other block entities are only highlighted when
	 *   their block is added to Block ESP's Blocks list.
	 * - "Block Color": replaced by Storage ESP's per-type colors and
	 *   Block ESP's per-block colors, each with their own defaults.
	 *
	 * Returns 1 when the unified ESP node was removed, otherwise 0.
	 */
	fun removeUnifiedEspSettings(rootNode: ObjectNode): Int =
		if (rootNode.remove("ESP") != null) 1 else 0

	/**
	 * Removes the Capes module's persisted node. The Capes module no
	 * longer ships with the client, so its settings (including Enabled
	 * and Show In Click GUI) have no successor; dropping the node keeps
	 * existing module configurations launching cleanly instead of
	 * carrying an orphaned entry for a module that no longer exists.
	 *
	 * Returns 1 when the Capes node was removed, otherwise 0.
	 */
	fun removeCapesSettings(rootNode: ObjectNode): Int =
		if (rootNode.remove("Capes") != null) 1 else 0

	fun moveContentsIntoSettings(configNode: ObjectNode) {
		val settingsNode = configNode.objectNode()
		configNode.propertyStream().forEach { (key, value) ->
			settingsNode.set(key, value)
		}

		configNode.removeAll()
		configNode.set("Settings", settingsNode)
	}

	private fun locateAndMoveMisplacedSettings(config: Config, rootNode: ObjectNode): Int {
		var settingsMoved = 0
		fun walk(multiple: EntryLayer.Multiple<Setting<*>>, obj: ObjectNode) {
			multiple.forEachEntry(
				false,
				{ _, childMultiple ->
					val existing = obj.get(childMultiple.name)
					val nestedObj: ObjectNode = when {
						existing != null && existing.isObject -> existing.asObject()
						existing == null || existing.isNull -> obj.putObject(childMultiple.name)
						else -> return@forEachEntry
					}
					try {
						walk(childMultiple, nestedObj)
					} catch (e: Throwable) {
						logError("Failed to relocate settings in ${childMultiple.multipleType.toString().lowercase()} '${childMultiple.name}' in '${config.name}'", e)
					}
				}
			) { path, single ->
				if (obj.has(single.name)) return@forEachEntry

				val fallbackValue = locateAndRemove(single.name, path, rootNode) ?: return@forEachEntry
				try {
					obj.set(single.name, fallbackValue)
					settingsMoved++
				} catch (e: Throwable) {
					logError("Failed to relocate setting '${single.name}' in '${config.name}'", e)
				}
			}
		}

		walk(config.settingLayers, rootNode)
		return settingsMoved
	}

	private fun locateAndRemove(
		settingName: String,
		parentLayers: List<EntryLayer.Multiple<Setting<*>>>,
		rootObj: ObjectNode
	): JsonNode? {
		var bestMatch: JsonNode? = null
		var bestMatchKey: String? = null
		var bestMatchParent: ObjectNode? = null
		var bestMatchScore = 0

		fun search(currentObj: ObjectNode, jsonPath: List<String>) {
			currentObj.propertyStream().forEach { (key, element) ->
				if (key.endsWith(settingName, ignoreCase = true)) {
					var score = 0
					if (key.equals(settingName, ignoreCase = true)) {
						score += 10
					}

					val fullPathString = (jsonPath + key).joinToString("")
					parentLayers.forEach { layer ->
						if (fullPathString.contains(layer.name, ignoreCase = true)) {
							score += 5
						}
					}

					if (score > bestMatchScore) {
						bestMatchScore = score
						bestMatch = element
						bestMatchKey = key
						bestMatchParent = currentObj
					}
				}

				if (element.isObject) {
					search(element.asObject(), jsonPath + key)
				}
			}
		}

		search(rootObj, emptyList())

		if (bestMatch != null && bestMatchParent != null && bestMatchKey != null) {
			bestMatchParent.remove(bestMatchKey)
		}

		return bestMatch
	}
}