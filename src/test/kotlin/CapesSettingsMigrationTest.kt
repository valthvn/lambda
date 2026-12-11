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

class CapesSettingsMigrationTest {

    private val mapper = JsonMapper.builder().build()

    private fun root(json: String) = mapper.readTree(json) as ObjectNode

    private fun settings(root: ObjectNode, module: String) =
        root.get(module).get("Settings") as ObjectNode

    private val modulesJson = """
        {
          "Capes": {
            "Settings": {
              "Enabled": true,
              "Show In Click GUI": true
            },
            "Properties": {}
          },
          "NoRender": {"Settings": {"Enabled": true}}
        }
    """.trimIndent()

    @Test
    fun `removal step drops the Capes node and leaves other modules untouched`() {
        val root = root(modulesJson)

        assertEquals(1, MigrationUtils.removeCapesSettings(root))

        assertFalse(root.has("Capes"))
        assertTrue(settings(root, "NoRender").get("Enabled").asBoolean())
    }

    @Test
    fun `removal step does nothing without a Capes node`() {
        val root = root("""{"NoRender": {"Settings": {"Enabled": true}}}""")

        assertEquals(0, MigrationUtils.removeCapesSettings(root))

        assertFalse(root.has("Capes"))
        assertTrue(settings(root, "NoRender").get("Enabled").asBoolean())
    }
}
