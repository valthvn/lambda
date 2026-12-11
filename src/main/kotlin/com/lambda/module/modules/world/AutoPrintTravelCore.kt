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

package com.lambda.module.modules.world

import kotlin.math.abs
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Vec3d

/**
 * Why walking took over. Every walk fallback carries one of these so the
 * module's chat log can name the exact condition that failed; the order
 * the planner checks them is the order declared here (settings first,
 * then the destination, then the gear, then the fireworks, then a
 * previous elytra failure for the same destination).
 */
enum class WalkFallbackReason(val description: String) {
    ELYTRA_TRAVEL_DISABLED("elytra travel is turned off"),
    NOT_OPEN_AIR("the destination is not reachable in open air"),
    CANNOT_GLIDE("no usable elytra is worn or carried"),
    NO_FIREWORKS("no fireworks are in the inventory or the selected Supply Containers"),
    ELYTRA_TIMED_OUT("elytra travel to it timed out earlier")
}

/**
 * Fireworks reachable for elytra travel: what the player carries now,
 * plus what the selected Supply Containers hold. [availableNow] is what
 * flight can burn this tick; [availableAnywhere] is what makes elytra
 * the preferred mode at all — with none carried, the module replenishes
 * them through the ordinary supply fetch loop first and flies after.
 */
data class FireworkAvailability(val carried: Int, val inSupplyContainers: Int) {
    val total: Int get() = carried + inSupplyContainers
    val availableNow: Boolean get() = carried > 0
    val availableAnywhere: Boolean get() = total > 0

    init {
        require(carried >= 0 && inSupplyContainers >= 0) { "firework counts must not be negative" }
    }
}

/** One travel-mode decision for one destination. */
sealed interface TravelDecision

/** Fly with GrimControl elytra flight ending in a stationary hover. */
data object ElytraTravel : TravelDecision

/** Walk through the Pathfinding Backend, for [reason]. */
data class WalkTravel(val reason: WalkFallbackReason) : TravelDecision

/**
 * Auto Print's travel-mode choice, extracted headlessly from the module
 * so the contract is testable without a client: GrimControl elytra
 * flight with precise stationary hovering is preferred when placements
 * are open-air reachable and fireworks are available from inventory plus
 * selected Supply Containers; walking pathfinding takes over
 * automatically when elytra conditions are unmet, or when elytra travel
 * to this exact destination already timed out once.
 *
 * This planner never claims backend elytra reach (ADR-0001 discounts the
 * elytra-goal measurement as unresolved): elytra travel here is the
 * existing ElytraFly GrimControl machinery steered by the module, and
 * the Pathfinding Backend is consumed only for walking, through its
 * interface.
 */
object AutoPrintTravelPlanner {

    /** Blocks above a destination that must be free of opaque blocks. */
    const val OPEN_AIR_CLEARANCE_BLOCKS = 24

    /** Radius around the hover point that still counts as arrived. */
    const val HOVER_RADIUS = 1.5

    /**
     * Decides how to travel to [target]. [openAir] and [canGlide] are
     * facts about the world and gear computed by the module; [fireworks]
     * is the availability over inventory plus selected Supply Containers;
     * [elytraFailedTargets] blacklists destinations whose elytra travel
     * already timed out this run.
     */
    fun decide(
        elytraTravelEnabled: Boolean,
        openAir: Boolean,
        canGlide: Boolean,
        fireworks: FireworkAvailability,
        target: BlockPos,
        elytraFailedTargets: Set<BlockPos>
    ): TravelDecision = when {
        !elytraTravelEnabled -> WalkTravel(WalkFallbackReason.ELYTRA_TRAVEL_DISABLED)
        !openAir -> WalkTravel(WalkFallbackReason.NOT_OPEN_AIR)
        !canGlide -> WalkTravel(WalkFallbackReason.CANNOT_GLIDE)
        !fireworks.availableAnywhere -> WalkTravel(WalkFallbackReason.NO_FIREWORKS)
        target in elytraFailedTargets -> WalkTravel(WalkFallbackReason.ELYTRA_TIMED_OUT)
        else -> ElytraTravel
    }

    /**
     * The stationary-hover point for a placement at [target]: feet two
     * blocks above the block's top. The player's eye then stays well
     * inside build reach of the placement box while the feet never
     * collide with the block being placed or broken.
     */
    fun hoverPoint(target: BlockPos): Vec3d =
        Vec3d(target.x + 0.5, target.y + 2.0, target.z + 0.5)

    /** Whether [playerPos] has arrived at [target]'s hover point. */
    fun isAtHover(playerPos: Vec3d, target: BlockPos): Boolean {
        val hover = hoverPoint(target)
        val dx = playerPos.x - hover.x
        val dy = playerPos.y - hover.y
        val dz = playerPos.z - hover.z
        return dx * dx + dy * dy + dz * dz <= HOVER_RADIUS * HOVER_RADIUS
    }

    /**
     * The block beside [container] on the side the player approaches
     * from (dominant horizontal axis), where Auto Print lands — feet on
     * the ground next to the container — before opening it in place.
     * A player directly overhead lands on the fixed eastern neighbour;
     * the container block itself is never the landing point.
     */
    fun landingPoint(container: BlockPos, playerPos: BlockPos): BlockPos {
        val dx = playerPos.x - container.x
        val dz = playerPos.z - container.z
        return when {
            dx == 0 && dz == 0 -> BlockPos(container.x + 1, container.y, container.z)
            abs(dx) >= abs(dz) -> BlockPos(container.x + dx.coerceIn(-1, 1), container.y, container.z)
            else -> BlockPos(container.x, container.y, container.z + dz.coerceIn(-1, 1))
        }
    }
}
