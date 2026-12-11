/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.module.modules.world.SupplyContainerId
import com.lambda.module.modules.world.SupplyContainerSelection
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for Supply Container selection at its headless seam: toggling
 * membership, the persisted string encoding, and robustness against
 * malformed entries and broken/missing blocks. The in-world click and
 * highlight behaviour is verified by the manual checklist, not here.
 */
class SupplyContainerSelectionTest {

    private fun id(dimension: String, x: Int, y: Int, z: Int) =
        SupplyContainerId(dimension, x, y, z)

    @Test
    fun `toggling selects a container and clicking again deselects it`() {
        val selected = mutableListOf<String>()
        val chest = id("minecraft:overworld", 1, 64, 2)

        assertTrue(SupplyContainerSelection.toggle(selected, chest))
        assertEquals(listOf("minecraft:overworld|1,64,2"), selected)
        assertTrue(SupplyContainerSelection.isSelected(selected, chest))

        assertFalse(SupplyContainerSelection.toggle(selected, chest))
        assertTrue(selected.isEmpty())
        assertFalse(SupplyContainerSelection.isSelected(selected, chest))
    }

    @Test
    fun `the same position in different dimensions is a different container`() {
        val selected = mutableListOf<String>()
        val overworld = id("minecraft:overworld", 1, 64, 2)
        val nether = id("minecraft:the_nether", 1, 64, 2)

        SupplyContainerSelection.toggle(selected, overworld)
        SupplyContainerSelection.toggle(selected, nether)

        assertEquals(2, selected.size)
        assertTrue(SupplyContainerSelection.isSelected(selected, overworld))
        assertTrue(SupplyContainerSelection.isSelected(selected, nether))
    }

    @Test
    fun `encoding is dimension then coordinates and decoding round-trips`() {
        val chest = id("minecraft:overworld", 1, 64, 2)
        val netherShulker = id("minecraft:the_nether", -10, 70, 33)

        assertEquals("minecraft:overworld|1,64,2", SupplyContainerSelection.encode(chest))
        assertEquals("minecraft:the_nether|-10,70,33", SupplyContainerSelection.encode(netherShulker))
        assertEquals(chest, SupplyContainerSelection.decode("minecraft:overworld|1,64,2"))
        assertEquals(netherShulker, SupplyContainerSelection.decode(SupplyContainerSelection.encode(netherShulker)))
        assertEquals(BlockPos(1, 64, 2), chest.pos)
    }

    @Test
    fun `decoding rejects malformed persisted entries instead of crashing`() {
        val malformed = listOf(
            "",
            "garbage",
            "minecraft:overworld|1,64",
            "minecraft:overworld|1,64,2,3",
            "minecraft:overworld|a,b,c",
            "|1,2,3",
            "minecraft:overworld|1|2,3,4",
            "minecraft:overworld|"
        )

        malformed.forEach { value ->
            assertNull(SupplyContainerSelection.decode(value), "expected null for '$value'")
        }
    }

    @Test
    fun `listing selections skips malformed entries and duplicates`() {
        val selected = mutableListOf(
            "minecraft:overworld|1,64,2",
            "garbage",
            "minecraft:the_nether|-10,70,33",
            "minecraft:overworld|1,64,2"
        )

        assertEquals(
            listOf(
                id("minecraft:overworld", 1, 64, 2),
                id("minecraft:the_nether", -10, 70, 33)
            ),
            SupplyContainerSelection.all(selected)
        )
    }

    @Test
    fun `pruning invalid entries removes only the malformed ones`() {
        val selected = mutableListOf(
            "minecraft:overworld|1,64,2",
            "garbage",
            "|1,2,3",
            "minecraft:the_nether|-10,70,33"
        )

        assertEquals(2, SupplyContainerSelection.pruneInvalid(selected))
        assertEquals(
            listOf("minecraft:overworld|1,64,2", "minecraft:the_nether|-10,70,33"),
            selected
        )
        assertEquals(0, SupplyContainerSelection.pruneInvalid(selected))
    }

    @Test
    fun `selections can be listed per dimension`() {
        val selected = mutableListOf<String>()
        SupplyContainerSelection.toggle(selected, id("minecraft:overworld", 1, 64, 2))
        SupplyContainerSelection.toggle(selected, id("minecraft:the_nether", -10, 70, 33))
        SupplyContainerSelection.toggle(selected, id("minecraft:overworld", 3, 64, 4))

        assertEquals(
            listOf(id("minecraft:overworld", 1, 64, 2), id("minecraft:overworld", 3, 64, 4)),
            SupplyContainerSelection.inDimension(selected, "minecraft:overworld")
        )
        assertEquals(
            listOf(id("minecraft:the_nether", -10, 70, 33)),
            SupplyContainerSelection.inDimension(selected, "minecraft:the_nether")
        )
        assertTrue(SupplyContainerSelection.inDimension(selected, "minecraft:the_end").isEmpty())
    }

    @Test
    fun `broken or missing blocks are filtered out of the active selections`() {
        val selected = mutableListOf<String>()
        val intact = id("minecraft:overworld", 1, 64, 2)
        val broken = id("minecraft:overworld", 5, 64, 5)
        SupplyContainerSelection.toggle(selected, intact)
        SupplyContainerSelection.toggle(selected, broken)
        SupplyContainerSelection.toggle(selected, id("minecraft:the_nether", 1, 64, 2))

        // The broken chest no longer holds a Supply Container block, and the
        // nether entry is in another dimension: neither is active here, and
        // neither crashes the lookup.
        val active = SupplyContainerSelection.existing(selected, "minecraft:overworld") { it != broken }

        assertEquals(listOf(intact), active)
    }
}
