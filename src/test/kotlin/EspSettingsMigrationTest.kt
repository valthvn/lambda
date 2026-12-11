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

class EspSettingsMigrationTest {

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
    fun `copies mapped ESP tabs to Entity ESP without module-level or block settings`() {
        val root = root(espJson)

        assertEquals(3, MigrationUtils.copyEspSettingsToEntityEsp(root))

        val entityEsp = settings(root, "Entity ESP")
        // Module-level settings do not carry over: Entity ESP starts disabled with no keybind.
        assertFalse(entityEsp.has("Enabled"))
        assertFalse(entityEsp.has("Keybind"))

        val general = entityEsp.get("General") as ObjectNode
        assertEquals("Box", general.get("Mode").asString())
        assertTrue(general.get("Depth Test").asBoolean())
        assertEquals(33, general.get("Outline").get("Line Width").asInt())

        val entities = entityEsp.get("Entities") as ObjectNode
        assertTrue(entities.get("Enable Player Entities").asBoolean())
        assertFalse(entities.has("Enable Block Entities"))
        assertFalse(entities.has("Block Entities"))

        val colors = entityEsp.get("Colors") as ObjectNode
        assertTrue(colors.has("Player Color"))
        assertTrue(colors.has("Enemy Color"))
        assertFalse(colors.has("Block Color"))

        // The unified ESP module is untouched during the expand phase.
        val esp = settings(root, "ESP")
        assertTrue(esp.get("Enabled").asBoolean())
        assertTrue((esp.get("Entities") as ObjectNode).has("Block Entities"))
        assertTrue((esp.get("Colors") as ObjectNode).has("Block Color"))
    }

    @Test
    fun `does not overwrite an existing Entity ESP configuration`() {
        val root = root(
            """
            {
              "ESP": {"Settings": {"General": {"Mode": "Box"}}},
              "Entity ESP": {"Settings": {"General": {"Mode": "Shader"}}}
            }
            """.trimIndent()
        )

        assertEquals(0, MigrationUtils.copyEspSettingsToEntityEsp(root))
        assertEquals("Shader", settings(root, "Entity ESP").get("General").get("Mode").asString())
    }

    @Test
    fun `does nothing when there is no ESP configuration to copy`() {
        val root = root("{}")

        assertEquals(0, MigrationUtils.copyEspSettingsToEntityEsp(root))
        assertFalse(root.has("Entity ESP"))
    }

    @Test
    fun `contract step removes the unified ESP node and leaves successor nodes untouched`() {
        val root = root(
            """
            {
              "ESP": {"Settings": {"Enabled": true, "General": {"Mode": "Box"}}},
              "Entity ESP": {"Settings": {"Enabled": true, "General": {"Mode": "Shader"}}},
              "Storage ESP": {"Settings": {"General": {"Mode": "Box"}}},
              "Block ESP": {"Settings": {"Blocks": ["minecraft:chest"]}}
            }
            """.trimIndent()
        )

        assertEquals(1, MigrationUtils.removeUnifiedEspSettings(root))

        assertFalse(root.has("ESP"))
        assertTrue(settings(root, "Entity ESP").get("Enabled").asBoolean())
        assertEquals("Shader", settings(root, "Entity ESP").get("General").get("Mode").asString())
        assertEquals("Box", settings(root, "Storage ESP").get("General").get("Mode").asString())
        val blocks = settings(root, "Block ESP").get("Blocks")
        assertEquals("minecraft:chest", blocks.get(0).asString())
    }

    @Test
    fun `contract step does nothing without a unified ESP node`() {
        val root = root("{}")

        assertEquals(0, MigrationUtils.removeUnifiedEspSettings(root))
        assertFalse(root.has("ESP"))
        assertFalse(root.has("Entity ESP"))
    }

    @Test
    fun `full upgrade chain ends with successors configured and no unified ESP node`() {
        // A pre-split profile crossing every ESP step in chain order:
        // v8 -> v9 copies ESP into Entity ESP, v9 -> v10 copies the ESP
        // General tab into Storage ESP, v10 -> v11 copies the Search block
        // list into Block ESP, and the v11 -> v12 contract step removes the
        // unified ESP node once its settings live in the successors.
        val root = root(
            """
            {
              "ESP": {
                "Settings": {
                  "Enabled": true,
                  "Keybind": {"key": 82},
                  "General": {"Mode": "Box", "Depth Test": true},
                  "Entities": {"Enable Player Entities": true, "Enable Block Entities": true, "Block Entities": ["ChestBlockEntity"]},
                  "Colors": {"Player Color": {"r": 1}, "Block Color": {"r": 3}}
                },
                "Properties": {}
              },
              "Search": {"Settings": {"Blocks": ["minecraft:beacon"]}}
            }
            """.trimIndent()
        )

        assertEquals(3, MigrationUtils.copyEspSettingsToEntityEsp(root))
        assertEquals(1, MigrationUtils.copyEspSettingsToStorageEsp(root))
        assertEquals(1, MigrationUtils.copySearchBlocksToBlockEsp(root))
        assertEquals(1, MigrationUtils.removeUnifiedEspSettings(root))

        assertFalse(root.has("ESP"))

        val entityEsp = settings(root, "Entity ESP")
        assertFalse(entityEsp.has("Enabled"))
        assertFalse(entityEsp.has("Keybind"))
        assertEquals("Box", entityEsp.get("General").get("Mode").asString())
        assertTrue(entityEsp.get("Entities").get("Enable Player Entities").asBoolean())
        assertFalse(entityEsp.get("Entities").has("Enable Block Entities"))
        assertFalse(entityEsp.get("Entities").has("Block Entities"))
        assertTrue(entityEsp.get("Colors").has("Player Color"))
        assertFalse(entityEsp.get("Colors").has("Block Color"))

        val storageEsp = settings(root, "Storage ESP")
        assertFalse(storageEsp.has("Enabled"))
        assertFalse(storageEsp.has("Keybind"))
        assertEquals("Box", storageEsp.get("General").get("Mode").asString())
        assertFalse(storageEsp.has("Entities"))
        assertFalse(storageEsp.has("Colors"))

        val blockEsp = settings(root, "Block ESP")
        assertFalse(blockEsp.has("Enabled"))
        assertEquals("minecraft:beacon", blockEsp.get("Blocks").get(0).asString())

        // Search is not part of the ESP contract and keeps its configuration.
        assertEquals("minecraft:beacon", settings(root, "Search").get("Blocks").get(0).asString())
    }
}
