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

import com.lambda.config.migration.MigrationUtils
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StorageEspMigrationTest {

	private val mapper = JsonMapper.builder().build()

	private fun root(json: String) = mapper.readTree(json) as ObjectNode

	private fun settings(root: ObjectNode, module: String) =
		root.get(module).get("Settings") as ObjectNode

	private val espJson = """
		{
		  "ESP": {
			"Settings": {
			  "Enabled": true,
			  "Keybind": {"key": 82},
			  "General": {"Mode": "Box", "Depth Test": true, "Outline": {"Line Width": 33}},
			  "Entities": {"Enable Player Entities": true, "Enable Block Entities": true, "Block Entities": ["ChestBlockEntity"]},
			  "Colors": {"Player Color": {"r": 1}, "Enemy Color": {"r": 2}, "Block Color": {"r": 3}}
			},
			"Properties": {}
		  }
		}
	""".trimIndent()

	@Test
	fun `copies the ESP General tab to Storage ESP without module-level or other tabs`() {
		val root = root(espJson)

		assertEquals(1, MigrationUtils.copyEspSettingsToStorageEsp(root))

		val storageEsp = settings(root, "Storage ESP")
		// Module-level settings do not carry over: Storage ESP starts
		// disabled with no keybind.
		assertFalse(storageEsp.has("Enabled"))
		assertFalse(storageEsp.has("Keybind"))

		// Only the General tab maps onto Storage ESP; per-type colors and
		// storage selection are new settings with their own defaults.
		assertFalse(storageEsp.has("Entities"))
		assertFalse(storageEsp.has("Colors"))

		val general = storageEsp.get("General") as ObjectNode
		assertEquals("Box", general.get("Mode").asString())
		assertTrue(general.get("Depth Test").asBoolean())
		assertEquals(33, general.get("Outline").get("Line Width").asInt())

		// The unified ESP module is untouched during the split.
		val esp = settings(root, "ESP")
		assertTrue(esp.get("Enabled").asBoolean())
		assertTrue((esp.get("Colors") as ObjectNode).has("Block Color"))
	}

	@Test
	fun `does not overwrite an existing Storage ESP configuration`() {
		val root = root(
			"""
			{
			  "ESP": {"Settings": {"General": {"Mode": "Box"}}},
			  "Storage ESP": {"Settings": {"General": {"Mode": "Shader"}}}
			}
			""".trimIndent()
		)

		assertEquals(0, MigrationUtils.copyEspSettingsToStorageEsp(root))
		assertEquals("Shader", settings(root, "Storage ESP").get("General").get("Mode").asString())
	}

	@Test
	fun `does nothing when there is no ESP configuration to copy`() {
		val root = root("{}")

		assertEquals(0, MigrationUtils.copyEspSettingsToStorageEsp(root))
		assertFalse(root.has("Storage ESP"))

		val noGeneral = root(
			"""
			{
			  "ESP": {"Settings": {"Colors": {"Block Color": {"r": 3}}}}
			}
			""".trimIndent()
		)

		assertEquals(0, MigrationUtils.copyEspSettingsToStorageEsp(noGeneral))
		assertFalse(noGeneral.has("Storage ESP"))
	}
}
