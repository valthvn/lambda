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

package com.lambda.config.migration.migrations

import com.lambda.Lambda.LOG
import com.lambda.config.categories.ModuleCategory
import com.lambda.config.migration.MigrationUtils
import com.lambda.config.migration.StepConfigMigration
import tools.jackson.databind.node.ObjectNode

@Suppress("unused")
object ModuleConfigMigration : StepConfigMigration() {
	override val category = ModuleCategory
	override val latestVersion = 13

	init {
		step(1, 2) { root ->
			val count = MigrationUtils.locateAndMoveMisplacedSettings(category, root)
			LOG.info("Migrated Module config category schema v1 -> v2: $count settings moved")
		}

		step(2, 3) { root ->
			val autoUpdater = root.get("AutoUpdater") ?: return@step
			if (!autoUpdater.isObject) return@step
			val settings = autoUpdater.get("Settings") ?: return@step
			val loaderPromptHandled = settings.get("Loader Prompt Handled")
			if (loaderPromptHandled != null && loaderPromptHandled.isBoolean) {
				val properties = autoUpdater.asObject().objectOrCreate("Properties")
				properties.put("loaderPromptHandled", loaderPromptHandled.asString())
			}
			val loaderBranch = settings.get("Loader Branch")
			if (settings.isObject && loaderBranch != null && loaderBranch.isString && loaderBranch.asString() == "Snapshot") {
				settings.asObject().put("Loader Branch", "Dev")
			}
			LOG.info("Module config category schema v2 -> v3")
		}

		step(3, 4) { root ->
			var count = 0
			root.propertyStream().forEach { (_, module) ->
				val settings = module.get("Settings") as? ObjectNode ?: return@forEach
				val shown = settings.remove("Show In ClickGui") ?: return@forEach
				if (!settings.has("Show In Click GUI")) settings.set("Show In Click GUI", shown)
				count++
			}
			LOG.info("Migrated Module config category schema v3 -> v4: $count settings renamed")
		}

		step(4, 5) { root ->
			root.remove("TaskFlowHud")?.let { taskFlow ->
				if (!root.has("TaskFlow")) root.set("TaskFlow", taskFlow)
			}
			val nametags = root.get("Nametags")?.get("Settings")?.get("General") as? ObjectNode
			nametags?.remove("Text Size")
			LOG.info("Migrated Module config category schema v4 -> v5: TaskFlowHud renamed to TaskFlow, Nametags Text Size reset")
		}

		step(5, 6) { root ->
			val count = MigrationUtils.convertLineWidthsToDp(category, root)
			LOG.info("Migrated Module config category schema v5 -> v6: $count line widths converted")
		}

		step(6, 7) { root ->
			val count = MigrationUtils.mergeLineColors(category, root)
			LOG.info("Migrated Module config category schema v6 -> v7: $count line colors merged")
		}

		step(7, 8) { root ->
			val coordinates = root.get("Coordinates")?.get("Settings") as? ObjectNode
			coordinates?.remove("Current Dimension")?.let { format ->
				if (!coordinates.has("Number Format")) coordinates.set("Number Format", format)
			}
			LOG.info("Migrated Module config category schema v7 -> v8: Coordinates Current Dimension tab renamed to the Number Format group")
		}

		step(8, 9) { root ->
			val copiedTabs = MigrationUtils.copyEspSettingsToEntityEsp(root)
			LOG.info("Migrated Module config category schema v8 -> v9: ESP settings copied to Entity ESP in $copiedTabs tabs (unified ESP settings unchanged)")
		}

		step(9, 10) { root ->
			val copiedTabs = MigrationUtils.copyEspSettingsToStorageEsp(root)
			LOG.info("Migrated Module config category schema v9 -> v10: ESP General settings copied to Storage ESP in $copiedTabs tabs (unified ESP settings unchanged)")
		}

		step(10, 11) { root ->
			val copied = MigrationUtils.copySearchBlocksToBlockEsp(root)
			LOG.info("Migrated Module config category schema v10 -> v11: Search block list copied to Block ESP ($copied block list, Search settings unchanged)")
		}

		step(11, 12) { root ->
			// Contract step of the ESP split: the unified ESP module is
			// removed, so its persisted node (including its Enabled and
			// Keybind) goes too. Its mapped settings already live in
			// Entity ESP and Storage ESP from the v8 -> v9 and v9 -> v10
			// steps; the non-mapping settings keep the final defaults
			// documented on MigrationUtils.removeUnifiedEspSettings.
			val removed = MigrationUtils.removeUnifiedEspSettings(root)
			LOG.info("Migrated Module config category schema v11 -> v12: unified ESP settings removed ($removed node, successors unchanged)")
		}

		step(12, 13) { root ->
			// The Capes module is removed, so its persisted node (including
			// its Enabled and Show In Click GUI entries) goes too. There is
			// no successor module; other module nodes are unchanged.
			val removed = MigrationUtils.removeCapesSettings(root)
			LOG.info("Migrated Module config category schema v12 -> v13: Capes settings removed ($removed node)")
		}
	}
}