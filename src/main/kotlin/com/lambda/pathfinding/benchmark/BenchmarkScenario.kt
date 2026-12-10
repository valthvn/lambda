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

package com.lambda.pathfinding.benchmark

import com.lambda.pathfinding.PathfindingBackend
import com.lambda.pathfinding.PathfindingGoal
import net.minecraft.util.math.BlockPos

/** How a scenario reaches its goal through the Pathfinding Backend. */
enum class BenchmarkMode {
    /** Walking pathing via `setGoalAndPath`. */
    WALK,

    /** Elytra pathing via `setGoalAndElytraPath`. */
    ELYTRA
}

/**
 * One goal of a [BenchmarkScenario], expressed as an offset from the
 * position the player starts the attempt at. Resolving a spec goes through
 * the [PathfindingBackend] goal factories, so the same scenario definition
 * runs unchanged against any Pathfinding Backend candidate.
 */
sealed interface BenchmarkGoalSpec {
    fun resolve(backend: PathfindingBackend, start: BlockPos): PathfindingGoal
}

/** A goal at one exact block, [dx]/[dy]/[dz] from the start position. */
data class BlockOffsetGoalSpec(val dx: Int, val dy: Int, val dz: Int) : BenchmarkGoalSpec {
    override fun resolve(backend: PathfindingBackend, start: BlockPos): PathfindingGoal =
        backend.goalBlock(BlockPos(start.x + dx, start.y + dy, start.z + dz))
}

/** A goal reached beside a block, [dx]/[dy]/[dz] from the start position. */
data class GetToBlockOffsetGoalSpec(val dx: Int, val dy: Int, val dz: Int) : BenchmarkGoalSpec {
    override fun resolve(backend: PathfindingBackend, start: BlockPos): PathfindingGoal =
        backend.goalGetToBlock(BlockPos(start.x + dx, start.y + dy, start.z + dz))
}

/** An elytra-style goal at an x/z offset from the start, reached at any height. */
data class XZOffsetGoalSpec(val dx: Int, val dz: Int) : BenchmarkGoalSpec {
    override fun resolve(backend: PathfindingBackend, start: BlockPos): PathfindingGoal =
        backend.goalXZ(start.x + dx, start.z + dz)
}

/**
 * A benchmark scenario: one of the ADR-0001 measurement criteria, defined
 * once and executed against any Pathfinding Backend candidate through the
 * backend interface without scenario edits.
 *
 * Goals are relative to where the player stands when an attempt starts, and
 * [setupSteps] build the scenario world at that position: every step is
 * either a server command for an operator (starting with `/`) or a plain
 * instruction. The last step switches the player to survival for the run.
 *
 * @property timeoutTicks maximum client ticks (20 per second) an attempt
 * may take before it counts as failed.
 * @property repathIntervalTicks when above zero, the current goal is
 * reissued every this many ticks without reaching it (frequent repathing);
 * zero means goals are only issued on reaching the previous one.
 */
data class BenchmarkScenario(
    val id: String,
    val title: String,
    val description: String,
    val mode: BenchmarkMode,
    val timeoutTicks: Int,
    val repathIntervalTicks: Int = 0,
    val goalSpecs: List<BenchmarkGoalSpec>,
    val setupSteps: List<String>
) {
    init {
        require(id.isNotBlank()) { "Scenario id must not be blank" }
        require(timeoutTicks > 0) { "Scenario $id must have a positive timeout" }
        require(goalSpecs.isNotEmpty()) { "Scenario $id must have at least one goal" }
        require(setupSteps.isNotEmpty()) { "Scenario $id must document its setup" }
    }
}

/** The fixed set of benchmark scenarios (ADR-0001 criteria). */
object BenchmarkScenarios {

    private const val PREPARATION =
        "Preparation (all scenarios): on a local test server (e.g. Paper with GrimAC) in a fresh superflat world, as an operator standing at the origin (your feet position). Run every setup command from there, then start the benchmark from the same spot."

    /**
     * `/fill` commands covering the relative cuboid (x1,y1,z1)..(x2,y2,z2) with
     * [block], tiled along z so no single command exceeds the server's
     * 32768-block fill limit (an oversized fill fails atomically).
     */
    private fun tiledFills(x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int, block: String): List<String> {
        val dx = x2 - x1 + 1
        val dy = y2 - y1 + 1
        val bandZ = maxOf(1, 32768 / (dx * dy))
        val commands = mutableListOf<String>()
        var z = z1
        while (z <= z2) {
            val zEnd = minOf(z + bandZ - 1, z2)
            commands += "/fill ~$x1 ~$y1 ~$z ~$x2 ~$y2 ~$zEnd minecraft:$block"
            z = zEnd + 1
        }
        return commands
    }

    val all: List<BenchmarkScenario> = listOf(
        BenchmarkScenario(
            id = "long-flat",
            title = "Long flat/highway travel",
            description = "Sprint 512 blocks east on a flat stone strip, the highway-travel shape.",
            mode = BenchmarkMode.WALK,
            timeoutTicks = 6_000,
            goalSpecs = listOf(BlockOffsetGoalSpec(512, 0, 0)),
            setupSteps = listOf(
                PREPARATION,
                "/forceload add ~-16 ~-16 ~528 ~16",
                "/fill ~ ~-1 ~-1 ~511 ~-1 ~1 minecraft:stone",
                "/fill ~ ~ ~-1 ~511 ~3 ~1 minecraft:air",
                "/setblock ~512 ~ ~2 minecraft:gold_block",
                "/gamemode survival"
            )
        ),
        BenchmarkScenario(
            id = "degraded-terrain",
            title = "Degraded 2b2t-style terrain",
            description = "Cross deterministic ridges, plateaus, a trench and pillars to a goal 96 east and 48 south.",
            mode = BenchmarkMode.WALK,
            timeoutTicks = 3_600,
            goalSpecs = listOf(BlockOffsetGoalSpec(96, 0, 48)),
            setupSteps = listOf(
                PREPARATION,
                "/forceload add ~-16 ~-16 ~112 ~64",
                "/fill ~ ~-1 ~ ~96 ~-1 ~48 minecraft:stone",
                "/fill ~8 ~ ~ ~15 ~ ~48 minecraft:dirt",
                "/fill ~24 ~ ~ ~31 ~1 ~48 minecraft:stone",
                "/fill ~40 ~ ~ ~47 ~2 ~48 minecraft:dirt",
                "/fill ~56 ~-3 ~ ~63 ~-1 ~48 minecraft:air",
                "/fill ~56 ~-3 ~ ~63 ~-3 ~48 minecraft:stone",
                "/setblock ~72 ~ ~10 minecraft:stone",
                "/setblock ~72 ~1 ~10 minecraft:stone",
                "/setblock ~72 ~2 ~10 minecraft:stone",
                "/setblock ~80 ~ ~30 minecraft:stone",
                "/setblock ~80 ~1 ~30 minecraft:stone",
                "/setblock ~96 ~ ~50 minecraft:gold_block",
                "/give @s cobblestone 64",
                "/gamemode survival"
            )
        ),
        BenchmarkScenario(
            id = "elytra-goal",
            title = "Elytra goal",
            description = "Fly to the x/z column 200 east and 200 south; reaching the column at any height counts.",
            mode = BenchmarkMode.ELYTRA,
            timeoutTicks = 3_600,
            goalSpecs = listOf(XZOffsetGoalSpec(200, 200)),
            setupSteps = listOf(
                PREPARATION,
                "Equip an elytra in the chest slot and carry firework rockets; the harness refuses to start without a worn elytra.",
                "/forceload add ~-8 ~-18 ~216 ~216"
            ) + tiledFills(0, -1, -10, 210, -1, 210, "stone") +
                tiledFills(0, 0, -10, 210, 30, 210, "air") +
                listOf(
                    "/setblock ~200 ~ ~212 minecraft:gold_block",
                    "/give @s elytra",
                    "/give @s firework_rocket 64",
                    "/gamemode survival"
                )
        ),
        BenchmarkScenario(
            id = "short-mining",
            title = "Short mining goal",
            description = "Get beside a point 24 blocks east, behind a one-block-thick stone wall that must be mined through.",
            mode = BenchmarkMode.WALK,
            timeoutTicks = 1_200,
            goalSpecs = listOf(GetToBlockOffsetGoalSpec(24, 0, 0)),
            setupSteps = listOf(
                PREPARATION,
                "/fill ~ ~-1 ~-3 ~30 ~-1 ~3 minecraft:stone",
                "/fill ~10 ~ ~-3 ~10 ~3 ~3 minecraft:stone",
                "/setblock ~24 ~ ~5 minecraft:gold_block",
                "/give @s iron_pickaxe",
                "/gamemode survival"
            )
        ),
        BenchmarkScenario(
            id = "frequent-repathing",
            title = "Frequent repathing",
            description = "Visit three corner goals in turn while the current goal is reissued every 5 seconds.",
            mode = BenchmarkMode.WALK,
            timeoutTicks = 3_600,
            repathIntervalTicks = 100,
            goalSpecs = listOf(
                BlockOffsetGoalSpec(40, 0, 0),
                BlockOffsetGoalSpec(40, 0, 40),
                BlockOffsetGoalSpec(0, 0, 40)
            ),
            setupSteps = listOf(
                PREPARATION,
                "/fill ~ ~-1 ~ ~45 ~-1 ~45 minecraft:stone",
                "/fill ~ ~ ~-2 ~45 ~3 ~45 minecraft:air",
                "/setblock ~42 ~ ~ minecraft:gold_block",
                "/setblock ~42 ~ ~42 minecraft:gold_block",
                "/setblock ~-2 ~ ~42 minecraft:gold_block",
                "/gamemode survival"
            )
        )
    )

    /** The scenario with [id], or null when no scenario has that id. */
    fun byId(id: String): BenchmarkScenario? = all.firstOrNull { it.id == id }
}
