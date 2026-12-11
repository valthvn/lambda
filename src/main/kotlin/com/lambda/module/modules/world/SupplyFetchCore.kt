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

import net.minecraft.util.math.BlockPos

/**
 * One material the current layer still needs placed, and how much of it
 * the player already carries. [shortfall] is what fetching must supply.
 *
 * @param item the material, as whatever key the caller counts by (the
 * module uses real items; headless tests use plain tags).
 * @param needed placements in the current layer requiring one of [item].
 * @param available copies already in the player's inventory.
 */
data class MaterialNeed<T>(val item: T, val needed: Int, val available: Int) {
    val shortfall: Int get() = (needed - available).coerceAtLeast(0)
}

/**
 * The direct contents of one selected Supply Container: the stacks
 * physically in the container, counted by item.
 *
 * Direct means direct. The contents of a placed shulker box are its
 * direct stacks, so they are reachable supplies; the contents packed
 * inside a shulker box *item* sitting in a container are not direct
 * stacks of that container and are never counted here. A shulker box
 * item therefore leaves storage only when it is itself the material a
 * placement needs, exactly like any other item.
 */
data class SupplyContainerSnapshot<T>(val id: SupplyContainerId, val contents: Map<T, Int>)

/**
 * What Auto Print should do about the materials of the current layer:
 * nothing (the player carries enough), fetch from one container, or
 * stop because no selected container holds a needed material. There is
 * deliberately no substitution outcome: a missing material is fetched
 * as itself or the run stops naming it.
 */
sealed interface SupplyFetchDecision<out T> {

    /** Every needed material is already carried; building continues. */
    data object Satisfied : SupplyFetchDecision<Nothing>

    /**
     * Travel to [container], open it in place, and withdraw [quantity]
     * of [item]: the shortfall, capped by what the container holds.
     */
    data class Fetch<T>(
        val container: SupplyContainerSnapshot<T>,
        val item: T,
        val quantity: Int
    ) : SupplyFetchDecision<T>

    /** No selected Supply Container holds [item]; the run stops on it. */
    data class Missing<T>(val item: T) : SupplyFetchDecision<T>
}

/**
 * Supply fetching decisions, extracted headlessly from the module so the
 * fetch contract is testable without a client: the nearest selected
 * container holding a shortfall material wins, fetching is one material
 * per trip in the caller's need order (nearest placement first), and a
 * material found nowhere is reported missing instead of substituted.
 *
 * Fireworks are ordinary materials here: they are fetched only when one
 * is the needed material — never implicitly for any other purpose.
 * Travel mode selection (walking versus elytra) is a later ticket and
 * does not change this decision; the module walks in this ticket.
 */
object SupplyFetchPlanner {

    /**
     * Decides the next fetch for [needs] against the selected containers
     * in [containers], from [playerPos]. The first need with a shortfall,
     * in list order, is the one fetched; its container is the nearest one
     * whose direct contents hold the item, ties broken by dimension and
     * then coordinates so the choice never depends on list order.
     */
    fun <T> plan(
        needs: List<MaterialNeed<T>>,
        containers: List<SupplyContainerSnapshot<T>>,
        playerPos: BlockPos
    ): SupplyFetchDecision<T> {
        val need = needs.firstOrNull { it.shortfall > 0 } ?: return SupplyFetchDecision.Satisfied

        val target = containers
            .map { container -> container to (container.contents[need.item] ?: 0) }
            .filter { (_, count) -> count > 0 }
            .minWithOrNull { a, b ->
                compareValuesBy(
                    a, b,
                    { distSq(it.first.id.pos, playerPos) },
                    { it.first.id.dimension },
                    { it.first.id.x },
                    { it.first.id.y },
                    { it.first.id.z }
                )
            } ?: return SupplyFetchDecision.Missing(need.item)

        val (container, count) = target
        return SupplyFetchDecision.Fetch(container, need.item, minOf(need.shortfall, count))
    }

    private fun distSq(a: BlockPos, b: BlockPos): Long {
        val dx = (a.x - b.x).toLong()
        val dy = (a.y - b.y).toLong()
        val dz = (a.z - b.z).toLong()
        return dx * dx + dy * dy + dz * dz
    }
}
