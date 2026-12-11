/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */

import com.lambda.module.modules.world.AutoPrintTravelPlanner
import com.lambda.module.modules.world.ElytraTravel
import com.lambda.module.modules.world.FireworkAvailability
import com.lambda.module.modules.world.WalkFallbackReason
import com.lambda.module.modules.world.WalkTravel
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Vec3d
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tests for Auto Print travel-mode decisions at their headless seam: the
 * planner chooses GrimControl elytra flight only when placements are
 * open-air reachable, a usable elytra is available, and fireworks exist in
 * the inventory or the selected Supply Containers; every other situation
 * — turned off, enclosed or underground, no elytra, no fireworks anywhere,
 * or elytra travel that already timed out for this exact destination —
 * falls back to walking with its own logged reason. The hover and landing
 * points the flight steers to are pinned here as well. In-world flight,
 * landing before opening containers, and the walk fallback itself are
 * verified by the manual checklist, not here.
 */
class AutoPrintTravelTest {

    private val target = BlockPos(10, 70, -4)

    private fun decide(
        enabled: Boolean = true,
        openAir: Boolean = true,
        canGlide: Boolean = true,
        fireworks: FireworkAvailability = FireworkAvailability(carried = 4, inSupplyContainers = 0),
        atTarget: BlockPos = target,
        failedTargets: Set<BlockPos> = emptySet()
    ) = AutoPrintTravelPlanner.decide(enabled, openAir, canGlide, fireworks, atTarget, failedTargets)

    @Test
    fun `elytra is preferred in open air with carried fireworks`() {
        assertEquals(ElytraTravel, decide())
    }

    @Test
    fun `elytra is preferred when only the Supply Containers hold fireworks`() {
        // Fireworks available in inventory plus selected Supply Containers
        // counts: running out mid-build fetches more instead of walking.
        assertEquals(ElytraTravel, decide(fireworks = FireworkAvailability(0, 16)))
    }

    @Test
    fun `walking takes over when elytra travel is turned off`() {
        assertEquals(
            WalkTravel(WalkFallbackReason.ELYTRA_TRAVEL_DISABLED),
            decide(enabled = false)
        )
    }

    @Test
    fun `enclosed or underground destinations fall back to walking`() {
        assertEquals(
            WalkTravel(WalkFallbackReason.NOT_OPEN_AIR),
            decide(openAir = false)
        )
    }

    @Test
    fun `having no usable elytra falls back to walking`() {
        assertEquals(
            WalkTravel(WalkFallbackReason.CANNOT_GLIDE),
            decide(canGlide = false)
        )
    }

    @Test
    fun `having no fireworks anywhere falls back to walking`() {
        assertEquals(
            WalkTravel(WalkFallbackReason.NO_FIREWORKS),
            decide(fireworks = FireworkAvailability(0, 0))
        )
    }

    @Test
    fun `a destination whose elytra travel timed out falls back to walking`() {
        assertEquals(
            WalkTravel(WalkFallbackReason.ELYTRA_TIMED_OUT),
            decide(failedTargets = setOf(target))
        )
        // The timeout blacklists only that destination; the next placement
        // still flies when its conditions hold.
        assertEquals(ElytraTravel, decide(atTarget = BlockPos(20, 70, -4), failedTargets = setOf(target)))
    }

    @Test
    fun `the first failing condition in order names the walk reason`() {
        // Turned off beats enclosed; enclosed beats no fireworks: the
        // logged reason is the first condition checked, so logs never
        // blame fireworks for a destination that is simply indoors.
        assertEquals(
            WalkTravel(WalkFallbackReason.ELYTRA_TRAVEL_DISABLED),
            decide(enabled = false, openAir = false, fireworks = FireworkAvailability(0, 0))
        )
        assertEquals(
            WalkTravel(WalkFallbackReason.NOT_OPEN_AIR),
            decide(openAir = false, fireworks = FireworkAvailability(0, 0))
        )
        assertEquals(
            WalkTravel(WalkFallbackReason.CANNOT_GLIDE),
            decide(canGlide = false, fireworks = FireworkAvailability(0, 0))
        )
    }

    @Test
    fun `firework availability sums inventory and Supply Containers`() {
        val availability = FireworkAvailability(carried = 3, inSupplyContainers = 5)

        assertEquals(8, availability.total)
        assertTrue(availability.availableNow)
        assertTrue(availability.availableAnywhere)
        assertFalse(FireworkAvailability(0, 9).availableNow)
        assertTrue(FireworkAvailability(0, 9).availableAnywhere)
        assertFalse(FireworkAvailability(0, 0).availableAnywhere)
    }

    @Test
    fun `the hover point sits above the placement block within build reach`() {
        // Feet two blocks above the block top: the eye stays well inside
        // block reach of the placement box without colliding with it.
        assertEquals(Vec3d(10.5, 72.0, -3.5), AutoPrintTravelPlanner.hoverPoint(target))
    }

    @Test
    fun `hover arrival is measured against the hover point`() {
        assertTrue(AutoPrintTravelPlanner.isAtHover(Vec3d(10.5, 72.0, -3.5), target))
        assertTrue(AutoPrintTravelPlanner.isAtHover(Vec3d(11.0, 72.5, -3.0), target))
        assertFalse(AutoPrintTravelPlanner.isAtHover(Vec3d(20.5, 72.0, -3.5), target))
        assertFalse(AutoPrintTravelPlanner.isAtHover(Vec3d(10.5, 80.0, -3.5), target))
    }

    @Test
    fun `the landing point is the neighbouring block toward the player`() {
        val container = BlockPos(0, 64, 0)

        // Dominant horizontal axis wins.
        assertEquals(BlockPos(1, 64, 0), AutoPrintTravelPlanner.landingPoint(container, BlockPos(9, 80, 2)))
        assertEquals(BlockPos(-1, 64, 0), AutoPrintTravelPlanner.landingPoint(container, BlockPos(-4, 64, 3)))
        assertEquals(BlockPos(0, 64, 1), AutoPrintTravelPlanner.landingPoint(container, BlockPos(1, 64, 7)))
        assertEquals(BlockPos(0, 64, -1), AutoPrintTravelPlanner.landingPoint(container, BlockPos(-1, 64, -6)))
        // Directly overhead (no dominant axis): a fixed neighbour, never
        // the container block itself.
        assertEquals(BlockPos(1, 64, 0), AutoPrintTravelPlanner.landingPoint(container, container))
    }
}
