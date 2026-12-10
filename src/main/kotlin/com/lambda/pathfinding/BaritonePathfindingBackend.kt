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

package com.lambda.pathfinding

import baritone.api.BaritoneAPI
import baritone.api.IBaritone
import baritone.api.Settings
import baritone.api.command.ICommand
import baritone.api.command.argument.IArgConsumer
import baritone.api.pathing.goals.Goal
import baritone.api.pathing.goals.GoalBlock
import baritone.api.pathing.goals.GoalGetToBlock
import baritone.api.pathing.goals.GoalInverted
import baritone.api.pathing.goals.GoalNear
import baritone.api.pathing.goals.GoalXZ
import baritone.api.utils.input.Input
import com.lambda.Lambda.mc
import com.lambda.module.modules.render.Freecam
import com.lambda.util.BlockUtils.blockPos
import net.minecraft.util.math.BlockPos
import java.util.stream.Stream

/**
 * The Baritone implementation of the [PathfindingBackend] interface.
 *
 * This is the only place Baritone goals are constructed from the
 * backend-neutral [PathfindingGoal]s consumers resolve, and the only
 * place Baritone's own goals are translated back. Pathing state, goal
 * ownership, and cancel semantics are exactly what consumers had when
 * they called Baritone directly.
 */
internal object BaritonePathfindingBackend : PathfindingBackend {

    private val isLoaded by lazy {
        runCatching {
            Class.forName("baritone.api.BaritoneAPI")
            true
        }.getOrDefault(false)
    }

    private val provider by lazy {
        if (isAvailable) BaritoneAPI.getProvider() else null
    }

    private val primary: IBaritone? by lazy {
        provider?.primaryBaritone
    }

    /** Baritone's own settings, for the configuration that edits them. */
    internal val baritoneSettings: Settings? by lazy {
        if (isAvailable) BaritoneAPI.getSettings() else null
    }

    private val goalOwnerTracker = GoalOwnerTracker<Goal>()

    override val isAvailable: Boolean
        get() = isLoaded

    override val isPathing: Boolean
        get() = isAvailable && primary?.pathingBehavior?.isPathing == true

    override val isBreaking: Boolean
        get() = isAvailable && primary?.inputOverrideHandler?.isInputForcedDown(Input.CLICK_LEFT) == true

    override val isActive: Boolean
        get() = isAvailable &&
                (primary?.customGoalProcess?.isActive == true ||
                        primary?.pathingBehavior?.isPathing == true ||
                        primary?.pathingControlManager?.mostRecentInControl()?.orElse(null)?.isActive == true ||
                        primary?.elytraProcess?.isActive == true)

    override val currentGoal: PathfindingGoal?
        get() = primary?.customGoalProcess?.goal?.let { toPathfindingGoal(it) }

    override val commandPrefix: String?
        get() = baritoneSettings?.prefix?.value

    override fun setGoalAndPath(goal: PathfindingGoal, owner: Any?) {
        if (!isAvailable) return
        val baritoneGoal = toBaritoneGoal(goal)
        primary?.customGoalProcess?.setGoalAndPath(baritoneGoal)
        goalOwnerTracker.track(baritoneGoal, owner)
    }

    override fun setGoal(goal: PathfindingGoal) {
        if (!isAvailable) return
        val primary = primary ?: return
        if (primary.elytraProcess?.isLoaded != true) return
        primary.customGoalProcess?.goal = toBaritoneGoal(goal)
    }

    override fun setGoalAndElytraPath(goal: PathfindingGoal) {
        if (!isAvailable) return
        val primary = primary ?: return
        if (primary.elytraProcess?.isLoaded != true) return
        primary.elytraProcess?.pathTo(toBaritoneGoal(goal))
    }

    override fun cancel() {
        if (!isAvailable) return
        primary?.pathingBehavior?.cancelEverything()
        primary?.elytraProcess?.resetState()
        goalOwnerTracker.clear()
    }

    override fun cancel(owner: Any) {
        if (!goalOwnerTracker.isCurrentGoalOf(primary?.customGoalProcess?.goal, owner)) return
        cancel()
    }

    override fun isInSelection(pos: BlockPos): Boolean =
        primary?.selectionManager?.selections?.any {
            val min = it.min()
            val max = it.max()
            pos.x >= min.x && pos.x <= max.x &&
                    pos.y >= min.y && pos.y <= max.y &&
                    pos.z >= min.z && pos.z <= max.z
        } ?: false

    /**
     * Replaces Baritone's own #come command so that, while Freecam is on,
     * coming heads to the Freecam camera instead.
     */
    internal fun registerFreecamComeCommand() {
        val commands = primary?.commandManager ?: return
        commands.getCommand("come")?.let { come ->
            commands.registry.unregister(come)
            commands.registry.register(FreecamComeCommand(come))
        }
    }

    private fun toBaritoneGoal(goal: PathfindingGoal): Goal = when (goal) {
        is BlockGoal -> GoalBlock(goal.x, goal.y, goal.z)
        is NearGoal -> GoalNear(BlockPos(goal.x, goal.y, goal.z), goal.range)
        is XZGoal -> GoalXZ(goal.x, goal.z)
        is GetToBlockGoal -> GoalGetToBlock(BlockPos(goal.x, goal.y, goal.z))
        is InvertedGoal -> GoalInverted(toBaritoneGoal(goal.origin))
        else -> DelegatingGoal(goal)
    }

    private fun toPathfindingGoal(goal: Goal): PathfindingGoal = when (goal) {
        is DelegatingGoal -> goal.delegate
        is GoalBlock -> BlockGoal(goal.x, goal.y, goal.z)
        is GoalGetToBlock -> GetToBlockGoal(goal.x, goal.y, goal.z)
        is GoalXZ -> XZGoal(goal.x, goal.z)
        is GoalInverted -> InvertedGoal(toPathfindingGoal(goal.origin))
        else -> BaritoneGoalAdapter(goal)
    }

    /** A Baritone goal that delegates to a consumer's custom [PathfindingGoal]. */
    private class DelegatingGoal(val delegate: PathfindingGoal) : Goal {
        override fun isInGoal(x: Int, y: Int, z: Int): Boolean = delegate.isInGoal(x, y, z)

        override fun heuristic(x: Int, y: Int, z: Int): Double = delegate.heuristic(x, y, z)

        override fun toString(): String = delegate.toString()
    }

    /** A backend goal with no neutral equivalent, exposed by delegation. */
    private class BaritoneGoalAdapter(private val goal: Goal) : PathfindingGoal {
        override fun isInGoal(x: Int, y: Int, z: Int): Boolean = goal.isInGoal(x, y, z)

        override fun heuristic(x: Int, y: Int, z: Int): Double = goal.heuristic(x, y, z)

        override fun toString(): String = goal.toString()
    }

    /**
     * Baritone's own #come, heading to the Freecam camera instead while Freecam is on
     */
    private class FreecamComeCommand(private val come: ICommand) : ICommand {
        override fun execute(label: String, args: IArgConsumer) {
            if (Freecam.isEnabled) {
                args.requireMax(0)
                BaritonePathfindingBackend.setGoalAndPath(
                    BaritonePathfindingBackend.goalBlock(mc.gameRenderer.camera.blockPos)
                )
                logDirect("Coming")
            } else {
                come.execute(label, args)
            }
        }

        override fun tabComplete(label: String, args: IArgConsumer): Stream<String> = come.tabComplete(label, args)

        override fun getShortDesc(): String = come.shortDesc

        override fun getLongDesc(): List<String> = come.longDesc

        override fun getNames(): List<String> = come.names
    }
}
