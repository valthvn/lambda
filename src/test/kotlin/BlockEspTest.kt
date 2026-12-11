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
import com.lambda.module.modules.render.BlockEspColors
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.awt.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for Block ESP at its headless seams: the per-block color encoding
 * and resolution, the configured-block membership test, and the migration
 * that carries the existing Search block list over to Block ESP. The
 * in-world highlighting and chunk-grouped rendering are verified by the
 * manual checklist, not here.
 */
class BlockEspTest {

    private val defaultFill = Color(100, 150, 255, 51)
    private val defaultLine = Color(100, 150, 255, 128)

    @Test
    fun `only configured blocks are highlighted`() {
        val configured = listOf("minecraft:chest", "minecraft:ender_chest")

        assertTrue(BlockEspColors.isHighlighted("minecraft:chest", configured))
        assertTrue(BlockEspColors.isHighlighted("minecraft:ender_chest", configured))
        assertFalse(BlockEspColors.isHighlighted("minecraft:stone", configured))
        assertFalse(BlockEspColors.isHighlighted("minecraft:chest", emptyList()))
    }

    @Test
    fun `a block without its own color uses the default fill and line colors`() {
        val resolved = BlockEspColors.resolve("minecraft:chest", emptyList(), defaultFill, defaultLine)

        assertEquals(defaultFill, resolved.fill)
        assertEquals(defaultLine, resolved.line)
    }

    @Test
    fun `a block with its own color uses it as the line color and fills with the default fill alpha`() {
        val entries = listOf(BlockEspColors.encode("minecraft:ender_chest", Color(255, 0, 0, 200)))
        val resolved = BlockEspColors.resolve("minecraft:ender_chest", entries, defaultFill, defaultLine)

        assertEquals(Color(255, 0, 0, 200), resolved.line)
        assertEquals(Color(255, 0, 0, 51), resolved.fill)
    }

    @Test
    fun `a block color only applies to its own block`() {
        val entries = listOf(BlockEspColors.encode("minecraft:ender_chest", Color(255, 0, 0)))
        val resolved = BlockEspColors.resolve("minecraft:chest", entries, defaultFill, defaultLine)

        assertEquals(defaultFill, resolved.fill)
        assertEquals(defaultLine, resolved.line)
    }

    @Test
    fun `the first entry for a block wins`() {
        val entries = listOf(
            BlockEspColors.encode("minecraft:chest", Color(255, 0, 0)),
            BlockEspColors.encode("minecraft:chest", Color(0, 255, 0))
        )
        val resolved = BlockEspColors.resolve("minecraft:chest", entries, defaultFill, defaultLine)

        assertEquals(Color(255, 0, 0), resolved.line)
    }

    @Test
    fun `malformed color entries are ignored instead of crashing resolution`() {
        val entries = listOf(
            "garbage",
            "minecraft:chest=not-a-color",
            BlockEspColors.encode("minecraft:chest", Color(0, 255, 0))
        )
        val resolved = BlockEspColors.resolve("minecraft:chest", entries, defaultFill, defaultLine)

        assertEquals(Color(0, 255, 0), resolved.line)
    }

    @Test
    fun `encoding a block color round-trips through decoding`() {
        val color = Color(12, 34, 56, 78)

        val decoded = BlockEspColors.decode(BlockEspColors.encode("minecraft:nether_portal", color))

        assertEquals("minecraft:nether_portal", decoded?.blockId)
        assertEquals(color, decoded?.color)
    }

    @Test
    fun `decoding rejects malformed persisted entries`() {
        val malformed = listOf(
            "",
            "garbage",
            "=255,0,0,255",
            "minecraft:chest=",
            "minecraft:chest=255,0",
            "minecraft:chest=255,0,0,255,9",
            "minecraft:chest=a,b,c,d",
            "minecraft:chest=256,0,0,255",
            "minecraft:chest=-1,0,0,255"
        )

        malformed.forEach { value ->
            assertNull(BlockEspColors.decode(value), "expected null for '$value'")
        }
    }

    @Test
    fun `selecting a block adds its own color entry without overwriting an existing one`() {
        val entries = listOf(BlockEspColors.encode("minecraft:chest", Color(255, 0, 0)))

        val added = BlockEspColors.withBlockColor(entries, "minecraft:ender_chest", Color(0, 255, 0))
        val kept = BlockEspColors.withBlockColor(added, "minecraft:chest", Color(0, 0, 255))

        assertEquals(2, added.size)
        assertEquals(Color(0, 255, 0), BlockEspColors.decode(added[1])?.color)
        assertEquals(added, kept)
        assertEquals(Color(255, 0, 0), BlockEspColors.resolve("minecraft:chest", kept, defaultFill, defaultLine).line)
    }

    @Test
    fun `deselecting a block removes only its own color entry`() {
        val entries = listOf(
            BlockEspColors.encode("minecraft:chest", Color(255, 0, 0)),
            BlockEspColors.encode("minecraft:ender_chest", Color(0, 255, 0)),
            "garbage"
        )

        val remaining = BlockEspColors.withoutBlockColor(entries, "minecraft:chest")

        assertEquals(listOf(BlockEspColors.encode("minecraft:ender_chest", Color(0, 255, 0)), "garbage"), remaining)
        assertEquals(entries, BlockEspColors.withoutBlockColor(entries, "minecraft:stone"))
    }
}

class BlockEspMigrationTest {

    private val mapper = JsonMapper.builder().build()

    private fun root(json: String) = mapper.readTree(json) as ObjectNode

    private fun settings(root: ObjectNode, module: String) =
        root.get(module).get("Settings") as ObjectNode

    private fun blockList(root: ObjectNode, module: String): List<String> {
        val blocks = settings(root, module).get("Blocks")
        return (0 until blocks.size()).map { blocks.get(it).asString() }
    }

    private val searchJson = """
        {
          "Search": {
            "Settings": {
              "Enabled": true,
              "Blocks": ["minecraft:chest", "minecraft:beacon"],
              "Mesh": false
            },
            "Properties": {}
          }
        }
    """.trimIndent()

    @Test
    fun `copies the Search block list to Block ESP without touching Search`() {
        val root = root(searchJson)

        assertEquals(1, MigrationUtils.copySearchBlocksToBlockEsp(root))

        val blockEsp = settings(root, "Block ESP")
        // Only the block list carries over: Block ESP starts disabled with
        // no other Search settings (entities, natural colors, tracers).
        assertFalse(blockEsp.has("Enabled"))
        assertFalse(blockEsp.has("Mesh"))
        assertEquals(listOf("minecraft:chest", "minecraft:beacon"), blockList(root, "Block ESP"))

        // The existing Search module and its configuration are untouched.
        val search = settings(root, "Search")
        assertTrue(search.get("Enabled").asBoolean())
        assertEquals(listOf("minecraft:chest", "minecraft:beacon"), blockList(root, "Search"))
    }

    @Test
    fun `does not overwrite an existing Block ESP configuration`() {
        val root = root(
            """
            {
              "Search": {"Settings": {"Blocks": ["minecraft:chest"]}},
              "Block ESP": {"Settings": {"Blocks": ["minecraft:beacon"]}}
            }
            """.trimIndent()
        )

        assertEquals(0, MigrationUtils.copySearchBlocksToBlockEsp(root))
        assertEquals(listOf("minecraft:beacon"), blockList(root, "Block ESP"))
    }

    @Test
    fun `chained with the Storage ESP step both ESP split copies run for an upgrader`() {
        // Schema chain order since the Storage ESP merge: v9 -> v10 copies
        // ESP General into Storage ESP, then v10 -> v11 copies the Search
        // block list into Block ESP. An upgrader crossing both steps must
        // end up with both modules configured, neither copy dropped.
        val root = root(
            """
            {
              "ESP": {"Settings": {"General": {"Mode": "Box"}}},
              "Search": {"Settings": {"Blocks": ["minecraft:chest", "minecraft:beacon"]}}
            }
            """.trimIndent()
        )

        assertEquals(1, MigrationUtils.copyEspSettingsToStorageEsp(root))
        assertEquals(1, MigrationUtils.copySearchBlocksToBlockEsp(root))

        assertEquals("Box", settings(root, "Storage ESP").get("General").get("Mode").asString())
        assertEquals(listOf("minecraft:chest", "minecraft:beacon"), blockList(root, "Block ESP"))
    }

    @Test
    fun `does nothing when there is no Search block list to copy`() {
        assertEquals(0, MigrationUtils.copySearchBlocksToBlockEsp(root("{}")))
        assertEquals(0, MigrationUtils.copySearchBlocksToBlockEsp(root("""{"Search": {"Settings": {"Mesh": true}}}""")))

        val root = root("{}")
        MigrationUtils.copySearchBlocksToBlockEsp(root)
        assertFalse(root.has("Block ESP"))
    }
}
