/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.module.modules.world.AutoPrintSession
import com.lambda.module.modules.world.AutoPrintStopReason
import com.lambda.module.modules.world.MaterialNeed
import com.lambda.module.modules.world.SupplyContainerId
import com.lambda.module.modules.world.SupplyContainerSnapshot
import com.lambda.module.modules.world.SupplyFetchDecision
import com.lambda.module.modules.world.SupplyFetchPlanner
import net.minecraft.util.math.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests for Auto Print supply fetching at its headless seam: the planner
 * decides, from the materials the current layer still needs, the items
 * already carried, and the direct contents of the selected Supply
 * Containers, whether building can continue, which nearest container to
 * fetch from, or that a material is missing everywhere. Item keys are
 * plain tags here; the module instantiates the planner with real items.
 * Walking to the container, opening it, and the manual in-world
 * stop/resume behaviour are verified by the manual checklist, not here.
 */
class SupplyFetchTest {

    private val playerPos = BlockPos(0, 64, 0)

    private fun container(x: Int, y: Int, z: Int, contents: Map<String, Int>) =
        SupplyContainerSnapshot(SupplyContainerId("minecraft:overworld", x, y, z), contents)

    private fun plan(
        needs: List<MaterialNeed<String>>,
        containers: List<SupplyContainerSnapshot<String>>
    ) = SupplyFetchPlanner.plan(needs, containers, playerPos)

    @Test
    fun `no fetch when the carried items cover every needed material`() {
        val decision = plan(
            needs = listOf(MaterialNeed("stone", 5, available = 5), MaterialNeed("dirt", 2, available = 9)),
            containers = listOf(container(3, 64, 0, mapOf("stone" to 64)))
        )

        assertEquals(SupplyFetchDecision.Satisfied, decision)
    }

    @Test
    fun `the nearest container containing the material is chosen`() {
        val nearEmpty = container(2, 64, 0, mapOf("dirt" to 7))
        val farWithStone = container(30, 64, 0, mapOf("stone" to 64))
        val nearWithStone = container(4, 64, 0, mapOf("stone" to 3))

        val decision = plan(
            needs = listOf(MaterialNeed("stone", 5, available = 0)),
            containers = listOf(farWithStone, nearEmpty, nearWithStone)
        )

        assertEquals(SupplyFetchDecision.Fetch(nearWithStone, "stone", 3), decision)
    }

    @Test
    fun `the fetched quantity is the shortfall capped by what the container holds`() {
        val stocked = container(4, 64, 0, mapOf("stone" to 64))

        // Only the three still missing are needed, not a whole stack.
        assertEquals(
            SupplyFetchDecision.Fetch(stocked, "stone", 3),
            plan(listOf(MaterialNeed("stone", 5, available = 2)), listOf(stocked))
        )
        // Less in the container than missing: take everything it has; the
        // next evaluation fetches the rest (or stops if nowhere has it).
        val sparse = container(4, 64, 0, mapOf("stone" to 5))
        assertEquals(
            SupplyFetchDecision.Fetch(sparse, "stone", 5),
            plan(listOf(MaterialNeed("stone", 9, available = 0)), listOf(sparse))
        )
    }

    @Test
    fun `the first shortfall in need order is fetched first`() {
        val stoneNear = container(2, 64, 0, mapOf("stone" to 10))
        val dirtNear = container(1, 64, 0, mapOf("dirt" to 10))

        // Dirt is listed first (its placement is the one being built), so
        // dirt is fetched even though the stone container is only far in
        // list order — container choice is by distance, need choice by order.
        val decision = plan(
            needs = listOf(MaterialNeed("dirt", 4, available = 0), MaterialNeed("stone", 4, available = 0)),
            containers = listOf(stoneNear, dirtNear)
        )

        assertEquals(SupplyFetchDecision.Fetch(dirtNear, "dirt", 4), decision)
    }

    @Test
    fun `equidistant containers break ties deterministically by position`() {
        val east = container(3, 64, 0, mapOf("stone" to 10))
        val west = container(-3, 64, 0, mapOf("stone" to 10))

        val first = plan(listOf(MaterialNeed("stone", 1, available = 0)), listOf(east, west))
        val reversed = plan(listOf(MaterialNeed("stone", 1, available = 0)), listOf(west, east))

        // By coordinates, not by list order: the western container wins
        // either way (-3 before 3), so runs are reproducible.
        assertEquals(SupplyFetchDecision.Fetch(west, "stone", 1), first)
        assertEquals(first, reversed)
    }

    @Test
    fun `a material absent from every selected container is missing, never substituted`() {
        val decision = plan(
            needs = listOf(MaterialNeed("stone", 5, available = 0)),
            containers = listOf(
                container(2, 64, 0, mapOf("dirt" to 64)),
                container(3, 64, 0, mapOf("cobblestone" to 64))
            )
        )

        assertEquals(SupplyFetchDecision.Missing("stone"), decision)
    }

    @Test
    fun `no selected containers at all means the material is missing`() {
        assertEquals(
            SupplyFetchDecision.Missing("stone"),
            plan(listOf(MaterialNeed("stone", 1, available = 0)), emptyList())
        )
    }

    @Test
    fun `contents of a placed shulker box are reachable supplies`() {
        // A placed shulker's own stacks are the snapshot's direct contents:
        // opening it in place exposes them, so they count without unpacking.
        val placedShulker = container(3, 64, 0, mapOf("stone" to 12))

        assertEquals(
            SupplyFetchDecision.Fetch(placedShulker, "stone", 4),
            plan(listOf(MaterialNeed("stone", 4, available = 0)), listOf(placedShulker))
        )
    }

    @Test
    fun `items inside a shulker box item never count as container supplies`() {
        // This container directly holds only a shulker box item. Whatever
        // is packed inside that item is not a direct stack of the
        // container, so it cannot satisfy a stone need.
        val holdingShulkerItem = container(3, 64, 0, mapOf("shulker_box" to 1))

        assertEquals(
            SupplyFetchDecision.Missing("stone"),
            plan(listOf(MaterialNeed("stone", 4, available = 0)), listOf(holdingShulkerItem))
        )
    }

    @Test
    fun `a shulker box item is taken only when the schematic needs shulker boxes`() {
        val stocked = container(3, 64, 0, mapOf("stone" to 9, "white_shulker_box" to 2))

        // Needing stone fetches stone — the shulker box item stays put.
        val stoneDecision = plan(listOf(MaterialNeed("stone", 4, available = 0)), listOf(stocked))
        assertEquals(SupplyFetchDecision.Fetch(stocked, "stone", 4), stoneDecision)

        // Needing shulker boxes as material fetches exactly that item.
        val shulkerDecision = plan(listOf(MaterialNeed("white_shulker_box", 1, available = 0)), listOf(stocked))
        assertEquals(SupplyFetchDecision.Fetch(stocked, "white_shulker_box", 1), shulkerDecision)
    }

    @Test
    fun `fireworks are fetched exactly when they are the needed material`() {
        val withFireworks = container(3, 64, 0, mapOf("firework_rocket" to 16))

        // As a needed material they fetch like anything else...
        assertEquals(
            SupplyFetchDecision.Fetch(withFireworks, "firework_rocket", 2),
            plan(listOf(MaterialNeed("firework_rocket", 2, available = 0)), listOf(withFireworks))
        )
        // ...and when nothing needs them, they are never fetched implicitly.
        assertEquals(
            SupplyFetchDecision.Satisfied,
            plan(listOf(MaterialNeed("stone", 1, available = 1)), listOf(withFireworks))
        )
    }

    @Test
    fun `a missing material stops the session with its own reason`() {
        val session = AutoPrintSession(maxRetries = 3)
        session.bindSchematic("schematic-a")

        assertEquals(AutoPrintStopReason.MATERIAL_NOT_FOUND, session.onMaterialNotFound())
        assertEquals(AutoPrintStopReason.MATERIAL_NOT_FOUND, session.stopReason)

        // The stop is final for the session: resume is manual (a fresh
        // session on re-enable), never automatic inside the same run.
        assertEquals(AutoPrintStopReason.MATERIAL_NOT_FOUND, session.onMaterialNotFound())
        val resumed = AutoPrintSession(maxRetries = 3)
        assertNull(resumed.stopReason)
    }

    @Test
    fun `an unreachable supply container stops the session`() {
        val session = AutoPrintSession(maxRetries = 3)

        assertEquals(AutoPrintStopReason.SUPPLY_CONTAINER_UNREACHABLE, session.onSupplyContainerUnreachable())
        assertEquals(AutoPrintStopReason.SUPPLY_CONTAINER_UNREACHABLE, session.stopReason)
    }

    @Test
    fun `a full inventory stops the session instead of forcing a fetch`() {
        val session = AutoPrintSession(maxRetries = 3)

        assertEquals(AutoPrintStopReason.INVENTORY_FULL, session.onInventoryFull())
    }
}
