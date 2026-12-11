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

package com.lambda.module.modules.combat

/**
 * Why KillAura is paused for a tick, in the priority order
 * [KillAuraPauseGates.pauseReason] reports when several gates apply at
 * once. The order only picks the reported reason; any single gate
 * pauses the aura on its own.
 */
enum class KillAuraPauseReason {
    CursorItem,
    UsingItem,
    BreakingBlock,
    Lag
}

/**
 * The live player state the KillAura pause gates are evaluated against,
 * described without Minecraft types so the rules can be tested
 * headlessly.
 *
 * [screenOpen] records that a chest, shulker, inventory, or other
 * screen is open. It is deliberately not a pause gate: with every other
 * field clear the aura fights on and issues its attack packets while
 * the screen stays open, and the screen is never force-closed. The
 * field exists so that contract is stated (and regression-tested) at
 * this seam instead of being implicit in the wiring.
 *
 * [cursorHasItem] is the one deliberate deviation from that openness:
 * while the cursor carries a stack the aura always pauses, whatever
 * the configurable gates below say, so combat can never corrupt an
 * item drag in progress. It resumes as soon as the cursor is empty;
 * the evaluation is per tick and latches nothing.
 *
 * [pingMs] is the server latency sample in milliseconds (0 when no
 * sample is known yet, which never counts as lag). The configurable
 * gates [pauseOnUsingItem], [pauseOnBreakingBlock], and [pauseOnLag]
 * each enable their own state; [lagThresholdMs] is the latency a
 * sample must exceed for the lag gate to pause.
 */
data class KillAuraPauseInput(
    val cursorHasItem: Boolean = false,
    val usingItem: Boolean = false,
    val breakingBlock: Boolean = false,
    val pingMs: Long = 0L,
    val pauseOnUsingItem: Boolean = true,
    val pauseOnBreakingBlock: Boolean = true,
    val pauseOnLag: Boolean = true,
    val lagThresholdMs: Int = KillAuraPauseGates.DEFAULT_LAG_THRESHOLD_MS,
    val screenOpen: Boolean = false
)

/**
 * The KillAura pause gates (ticket 06), adopting the Meteor-style
 * pause-on-use and pause-on-lag gates Lambda lacked, plus
 * pause-on-breaking-block, with the cursor-carries-an-item deviation
 * retained unconditionally. No screen-open state ever pauses attacks.
 */
object KillAuraPauseGates {

    /**
     * Default latency above which the lag gate pauses, in
     * milliseconds: severe lag only, so ordinary intercontinental
     * latency on 2b2t is unaffected. Users tune it with the Lag Pause
     * Threshold setting.
     */
    const val DEFAULT_LAG_THRESHOLD_MS = 500

    /** Whether a latency sample counts as lag: strictly above the threshold. */
    fun isLagging(pingMs: Long, thresholdMs: Int): Boolean = pingMs > thresholdMs

    /**
     * The reason the aura pauses for [input], or null when it may
     * attack. [KillAuraPauseInput.screenOpen] never produces a reason.
     */
    fun pauseReason(input: KillAuraPauseInput): KillAuraPauseReason? = when {
        input.cursorHasItem -> KillAuraPauseReason.CursorItem
        input.pauseOnUsingItem && input.usingItem -> KillAuraPauseReason.UsingItem
        input.pauseOnBreakingBlock && input.breakingBlock -> KillAuraPauseReason.BreakingBlock
        input.pauseOnLag && isLagging(input.pingMs, input.lagThresholdMs) -> KillAuraPauseReason.Lag
        else -> null
    }

    /** Whether the aura must not attack for [input]. */
    fun shouldPause(input: KillAuraPauseInput): Boolean = pauseReason(input) != null

    /**
     * Whether Deep Swap staging must be deferred this tick instead of
     * queueing a container SWAP click: while a non-player container
     * menu (chest, shulker, ...) is the current screen handler, a
     * staging click could land in that menu's slot space, and while
     * the cursor carries an item a click could corrupt the user's
     * drag. Deferring is safe because KillAura then fights on with the
     * hotbar-baseline weapon through Hidden Swap (held-slot packets,
     * which work identically with a screen open), and staging resumes
     * on the first tick neither condition holds. The player inventory
     * screen itself is the player screen handler, so it does not
     * defer by the first condition.
     */
    fun shouldDeferDeepSwapStaging(
        nonPlayerContainerOpen: Boolean,
        cursorHasItem: Boolean
    ): Boolean = nonPlayerContainerOpen || cursorHasItem
}
