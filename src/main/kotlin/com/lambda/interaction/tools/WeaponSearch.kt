/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.interaction.tools

/**
 * One player-inventory stack considered as a weapon by KillAura's side of
 * the shared Tool Search, described without any Minecraft types so the
 * ranking rules can be tested headlessly.
 *
 * [slotIndex] is the player inventory index: 0..8 for the hotbar and
 * 9..35 for the main inventory. Only these 36 slots are ever candidates;
 * the offhand, ender chest contents, and the contents of shulker boxes
 * are never searched (see `PlayerToolSearch`, which builds candidates
 * from the 36 main stacks only).
 *
 * [score] is the stack's weapon quality under the caller's damage mode
 * (damage per second, or hit damage), computed by the consumer-side
 * adapter from the stack itself.
 */
data class WeaponCandidate(
	val slotIndex: Int,
	val score: Double,
	val inHotbar: Boolean = slotIndex in 0..8,
	val serverHeld: Boolean = false
)

/**
 * The weapon ranking of the shared Tool Search: damage score first, then
 * a hotbar candidate over a main-inventory one, then the server-held
 * slot, then the lowest slot index. A main-inventory weapon therefore
 * only wins when it is strictly better than every hotbar weapon, which
 * is exactly when Deep Swap staging it is worth its packet — the same
 * hotbar-baseline rule [ToolSearch] applies to mining tools.
 */
object WeaponSearch {

	fun compare(a: WeaponCandidate, b: WeaponCandidate): Int =
		compareValuesBy(a, b, { -it.score }, { !it.inHotbar }, { !it.serverHeld }, { it.slotIndex })

	fun ranked(candidates: Iterable<WeaponCandidate>): List<WeaponCandidate> =
		candidates.sortedWith(::compare)

	fun findBest(candidates: Iterable<WeaponCandidate>): WeaponCandidate? =
		ranked(candidates).firstOrNull()

	/** Whether using [candidate] requires Deep Swap staging into the hotbar first. */
	fun needsTransfer(candidate: WeaponCandidate?): Boolean =
		candidate != null && !candidate.inHotbar

	/**
	 * Whether the main-inventory [candidate] beats the hotbar [baseline]
	 * under the shared ranking, which is the Deep Swap staging condition
	 * for weapons: damage score first, so at equal score the hotbar
	 * baseline wins and no staging click is spent. With no hotbar
	 * baseline at all, any main-inventory candidate beats it.
	 */
	fun beatsHotbarBaseline(candidate: WeaponCandidate, baseline: WeaponCandidate?): Boolean {
		if (candidate.inHotbar) return false
		if (baseline == null) return true
		return compare(candidate, baseline) < 0
	}
}

/**
 * Maps a weapon candidate onto the mining [ToolCandidate] ranking key a
 * Deep Swap session carries, so a staged weapon can be staged and evicted
 * through the shared [PlayerDeepSwap] service: a weapon fight has no
 * block task, so the harvest and silk-touch constraints are neutral
 * (always satisfied) and the damage score takes the speed slot, making
 * session eviction displace the weakest staged weapon first.
 */
fun WeaponCandidate.toDeepSwapCandidate(): ToolCandidate = ToolCandidate(
	slotIndex = slotIndex,
	harvestCapable = true,
	silkTouchSatisfied = true,
	speed = score.toFloat(),
	inHotbar = inHotbar,
	serverHeld = serverHeld
)
