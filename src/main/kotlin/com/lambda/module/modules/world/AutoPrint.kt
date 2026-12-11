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

import com.lambda.Lambda.mc
import com.lambda.config.SupplyContainerConfig
import com.lambda.config.automation.setDefaultAutomationConfig
import com.lambda.config.entries.onValueChange
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.config.settings.numeric.intSetting
import com.lambda.context.SafeContext
import com.lambda.event.events.ButtonEvent
import com.lambda.event.events.PlayerEvent
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.graphics.mc.builder.box
import com.lambda.graphics.mc.renderer.TickedRenderer.Companion.tickedRenderer
import com.lambda.interaction.construction.blueprint.TickingBlueprint.Companion.tickingBlueprint
import com.lambda.interaction.construction.verify.TargetState
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.task.Task
import com.lambda.task.start
import com.lambda.task.tasks.build
import com.lambda.util.BlockUtils.blockPos
import com.lambda.util.BlockUtils.blockState
import com.lambda.util.BlockUtils.matches
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.CommunicationUtils.logError
import com.lambda.util.EntityUtils.getClosestPointTo
import com.lambda.util.PlayerBuildLayerUtils.inSchematic
import com.lambda.util.math.distSq
import com.lambda.util.math.setAlpha
import com.lambda.util.world.raycast.RayCastUtils.blockResult
import fi.dy.masa.litematica.data.DataManager
import fi.dy.masa.litematica.world.SchematicWorldHandler
import fi.dy.masa.litematica.world.WorldSchematic
import java.awt.Color
import kotlin.math.pow
import net.minecraft.block.BlockState
import net.minecraft.block.ChestBlock
import net.minecraft.block.ShulkerBoxBlock
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Box
import org.lwjgl.glfw.GLFW

/**
 * Auto Print: builds the already-loaded Litematica Schematic without the
 * player placing blocks by hand. It reuses Printer's internals — the same
 * ticking blueprint fed into the same build task simulation, so breaking,
 * placing, interacting, and temporary scaffolding behave exactly as in
 * Printer — and adds what Printer does not do: strict bottom-up layering
 * (only the lowest incomplete layer is ever handed to the build task),
 * nearest-first targeting within the layer, travel between placements
 * through the Pathfinding Backend interface only, and safety stops.
 *
 * Loading or changing the Schematic stays Litematica's UI; Auto Print
 * only ever builds the Schematic that was loaded when it was enabled.
 *
 * Supply Container selection is this module's selection mode: while it is
 * on, a left click on a world chest or shulker box toggles that block as
 * a Supply Container. The click is cancelled before it can open or break
 * anything, the selection is highlighted client-only while Auto Print is
 * enabled, and it persists in its own configuration
 * ([SupplyContainerConfig]). Supply Container fetching and elytra travel
 * are later tickets and hook into the travel decision in
 * [travelToTarget]; they are not implemented here.
 */
@Suppress("unused")
object AutoPrint : Module(
    name = "Auto Print",
    description = "Automatically builds the loaded Schematic layer by layer, travelling between placements",
    tag = ModuleTag.WORLD
) {
    private val air by boolSetting(
        "Air", false,
        "Consider breaking blocks in the world that are air in the schematic.\nNote: Breaking can also be disabled in the Automation Config."
    )
    private val maxRetries by intSetting(
        "Placement Retries", 3, 1..10, 1,
        "Failed attempts per placement before Auto Print stops safely. Resuming is manual: re-enable the module."
    )
    private val attemptTimeout by intSetting(
        "Attempt Timeout", 200, 20..1200, 10,
        "Ticks without progress on the current placement before it counts as a failed attempt", " ticks"
    )
    private val async by boolSetting(
        "Async", true,
        "Allows the simulation the 50 milliseconds between ticks where nothing changes to avoid lag. This causes a 1 tick wait between starting the module, and it performing actions"
    ).onValueChange { _, _ -> if (buildTask != null) startBuildTask() }
    private val supplyContainerSelection by boolSetting(
        "Supply Container Selection", false,
        "While on, left-clicking a world chest or shulker box toggles it as a Supply Container for Auto Print. The click never opens or breaks the block. Clicking again deselects it. The selection is remembered between sessions and highlighted while Auto Print is enabled."
    )

    private const val TRAVEL_TIMEOUT_TICKS = 1200
    private const val REISSUE_GOAL_INTERVAL_TICKS = 20

    private var buildTask: Task<*>? = null
    private var session: AutoPrintSession? = null

    private var tickCount = 0L
    private var cachedScanTick = -1L
    private var cachedScan: LayerScan? = null

    private var monitoredPos: BlockPos? = null
    private var lastIncompleteCount = 0
    private var stallTicks = 0

    private var travelTarget: BlockPos? = null
    private var travelTicks = 0
    private var goalIssued = false
    private var lastGoalIssueTick = 0L

    private var completionNotified = false

    private val litematicaAvailable by lazy {
        runCatching {
            Class.forName("fi.dy.masa.litematica.Litematica")
            true
        }.getOrDefault(false)
    }

    init {
        setDefaultAutomationConfig()

        onEnable {
            session = AutoPrintSession(maxRetries)
            resetTracking()
            if (!litematicaAvailable) {
                logError("Litematica is not installed! Auto Print requires Litematica to build the loaded Schematic.")
                disable()
            }
        }

        onDisable {
            stopBuildTask()
            PathfindingBackend.active.cancel(this@AutoPrint)
            resetTracking()
        }

        listen<TickEvent.Pre> {
            tickCount++

            // Printer's runtime guard: without Litematica there is nothing
            // to build, so refuse activation instead of failing silently.
            if (!litematicaAvailable) {
                logError("Litematica is not installed! Auto Print requires Litematica to build the loaded Schematic.")
                disable()
                return@listen
            }

            val session = activeSession()

            if (player.isDead) {
                session.onPlayerDeath()?.let { safetyStop(it) }
                return@listen
            }

            val fingerprint = currentSchematicFingerprint()
            session.bindSchematic(fingerprint)?.let { reason ->
                safetyStop(reason)
                return@listen
            }

            val schematicWorld = SchematicWorldHandler.getSchematicWorld() ?: return@listen
            val scan = scanCurrentLayer(schematicWorld)

            if (scan.layerY == null) {
                stopBuildTask()
                resetTracking()
                if (fingerprint != null && !completionNotified) {
                    completionNotified = true
                    info("Auto Print: the loaded Schematic is fully built.")
                }
                return@listen
            }
            completionNotified = false

            val targets = AutoPrintPlanner.currentLayerTargets(scan.incomplete.keys, player.blockPos)
            val target = targets.firstOrNull() ?: return@listen

            if (!isInReach(target)) {
                travelToTarget(target)
                return@listen
            }

            if (travelTarget != null) {
                PathfindingBackend.active.cancel(this@AutoPrint)
                travelTarget = null
                travelTicks = 0
                goalIssued = false
            }

            ensureBuildTask()
            monitorProgress(session, scan, target)
        }

        // Supply Container selection: the mouse click is the selection
        // gesture. Cancelling the press keeps the vanilla attack key from
        // ever engaging, so the click can neither break the block nor be
        // reinterpreted as an interaction. Clicks on anything that is not
        // a chest or shulker box pass through untouched, as do all clicks
        // while selection mode is off.
        listen<ButtonEvent.Mouse.Click> { event ->
            if (!supplyContainerSelection) return@listen
            if (event.action != GLFW.GLFW_PRESS || event.button != 0 || mc.currentScreen != null) return@listen

            val pos = mc.crosshairTarget?.blockResult?.blockPos?.toImmutable() ?: return@listen
            if (!isSupplyContainerBlock(blockState(pos))) return@listen

            event.cancel()
            val id = SupplyContainerId.of(world.registryKey.value.toString(), pos)
            val nowSelected = SupplyContainerConfig.toggle(id)
            val verb = if (nowSelected) "selected as Supply Container" else "deselected as Supply Container"
            info("Auto Print: $verb at (${pos.x}, ${pos.y}, ${pos.z})")
        }

        // Safety nets for attack paths that bypass the mouse handler (for
        // example an attack key bound to a keyboard key, or breaking that
        // was already in progress when selection mode was turned on):
        // while selection mode is on, a chest or shulker box must never
        // start or continue breaking. These never toggle; the mouse click
        // above owns selection, exactly once per physical click.
        listen<PlayerEvent.Attack.Block> { event ->
            if (!supplyContainerSelection) return@listen
            if (isSupplyContainerBlock(blockState(event.pos))) event.cancel()
        }

        listen<PlayerEvent.Breaking.Update> { event ->
            if (!supplyContainerSelection) return@listen
            if (isSupplyContainerBlock(blockState(event.pos))) event.cancel()
        }

        // Client-only highlight of the persisted selection. Drawn while
        // Auto Print is enabled so the setup can be verified after
        // relogging without entering selection mode; entries whose block
        // was broken or removed draw nothing.
        tickedRenderer("Auto Print Supply Container Renderer") {
            val world = mc.world ?: return@tickedRenderer
            val dimension = world.registryKey.value.toString()
            SupplyContainerConfig.existing(dimension) { id ->
                isSupplyContainerBlock(world.getBlockState(id.pos))
            }.forEach { id ->
                box(id.pos) {
                    colors(Color.GREEN.setAlpha(0.15), Color.GREEN)
                }
            }
        }
    }

    private fun activeSession(): AutoPrintSession =
        session ?: AutoPrintSession(maxRetries).also { session = it }

    /**
     * Whether [state] is a block that can be selected as a Supply
     * Container: any chest (trapped chests included, as they are chests)
     * or any shulker box, coloured ones included.
     */
    private fun isSupplyContainerBlock(state: BlockState): Boolean =
        state.block is ChestBlock || state.block is ShulkerBoxBlock

    /**
     * Travels to [target] through the Pathfinding Backend interface only.
     * Supply Container fetching (tickets 25/26) and elytra travel
     * (ticket 27) will hook into this decision point later; v1 always
     * walks, and gives up on a target that cannot be reached within
     * [TRAVEL_TIMEOUT_TICKS] as a failed placement attempt.
     */
    private fun SafeContext.travelToTarget(target: BlockPos) {
        val session = activeSession()
        stopBuildTask()

        if (travelTarget != target) {
            travelTarget = target
            travelTicks = 0
            goalIssued = false
        } else {
            travelTicks++
        }

        if (travelTicks >= TRAVEL_TIMEOUT_TICKS) {
            travelTicks = 0
            goalIssued = false
            PathfindingBackend.active.cancel(this@AutoPrint)
            session.recordFailure(target)?.let { reason ->
                safetyStop(reason, target)
                return
            }
        }

        if (!PathfindingBackend.active.isAvailable) return

        // Issue the goal once per target; only re-issue when the backend
        // has gone inactive without reaching the target (failed or
        // finished calculation), throttled so it cannot spam restarts.
        val backendLostGoal = !PathfindingBackend.active.isActive &&
            tickCount - lastGoalIssueTick >= REISSUE_GOAL_INTERVAL_TICKS
        if (!goalIssued || backendLostGoal) {
            PathfindingBackend.active.setGoalAndPath(
                PathfindingBackend.active.goalGetToBlock(target),
                this@AutoPrint
            )
            goalIssued = true
            lastGoalIssueTick = tickCount
        }
    }

    /**
     * The stall half of placement retries: while the build task works on
     * the current layer, a placement that stays wrong with no progress
     * anywhere in the layer for [attemptTimeout] ticks counts as one
     * failed attempt. Progress (or the target completing) resets the
     * stall, and completing a placement clears its failure count.
     */
    private fun SafeContext.monitorProgress(
        session: AutoPrintSession,
        scan: LayerScan,
        target: BlockPos
    ) {
        val previous = monitoredPos
        if (previous != null && previous !in scan.incomplete) {
            session.recordSuccess(previous)
        }
        if (scan.incomplete.size < lastIncompleteCount) {
            stallTicks = 0
        }

        if (target != previous) {
            monitoredPos = target
            stallTicks = 0
        } else if (previous != null && previous in scan.incomplete &&
            scan.incomplete.size == lastIncompleteCount
        ) {
            stallTicks++
            if (stallTicks >= attemptTimeout) {
                stallTicks = 0
                session.recordFailure(previous)?.let { reason ->
                    safetyStop(reason, previous)
                    return
                }
            }
        }

        lastIncompleteCount = scan.incomplete.size
    }

    private fun ensureBuildTask() {
        if (buildTask?.isActive == true) return
        startBuildTask()
    }

    private fun startBuildTask() {
        buildTask?.cancel()
        buildTask = tickingBlueprint {
            val schematicWorld = SchematicWorldHandler.getSchematicWorld() ?: return@tickingBlueprint emptyMap()
            // Only the current (lowest incomplete) layer, and only what is
            // already in reach: travel is the module's job above, the
            // simulation's break/place/scaffold behaviour is Printer's.
            scanCurrentLayer(schematicWorld).incomplete.filterKeys { isInReach(it) }
        }.build(finishOnDone = false, async = async)
            .start()
    }

    private fun stopBuildTask() {
        buildTask?.cancel()
        buildTask = null
    }

    private fun resetTracking() {
        monitoredPos = null
        lastIncompleteCount = 0
        stallTicks = 0
        travelTarget = null
        travelTicks = 0
        goalIssued = false
        cachedScanTick = -1L
        cachedScan = null
    }

    /**
     * Safety stop: cancel building and travelling, notify in chat, and
     * disable the module. Nothing resumes on its own — the player
     * re-enables Auto Print manually to continue.
     */
    private fun SafeContext.safetyStop(reason: AutoPrintStopReason, pos: BlockPos? = null) {
        stopBuildTask()
        PathfindingBackend.active.cancel(this@AutoPrint)
        resetTracking()

        val detail = if (pos != null && reason == AutoPrintStopReason.PLACEMENT_RETRIES_EXHAUSTED) {
            " at (${pos.x}, ${pos.y}, ${pos.z}) after ${activeSession().failuresFor(pos)} failed attempts"
        } else {
            ""
        }
        logError("Auto Print stopped: ${reason.description}$detail. Re-enable Auto Print to resume manually.")
        disable()
    }

    private fun SafeContext.isInReach(pos: BlockPos): Boolean {
        val pov = player.eyePos
        return Box(pos).getClosestPointTo(pov) distSq pov <= buildConfig.blockReach.pow(2)
    }

    /**
     * The incomplete positions of the lowest layer that still has any,
     * scanning the schematic from the bottom up. A null layer means every
     * in-range layer already matches the Schematic (or nothing is
     * loaded). Results are cached per tick; the build task and this
     * module's targeting share one scan.
     */
    private fun SafeContext.scanCurrentLayer(schematicWorld: WorldSchematic): LayerScan {
        if (cachedScanTick == tickCount) cachedScan?.let { return it }

        val bounds = schematicBounds() ?: return cache(
            LayerScan(null, emptyMap())
        )

        for (y in bounds.minY..bounds.maxY) {
            val incomplete = scanLayer(y, bounds, schematicWorld)
            if (incomplete.isNotEmpty()) {
                return cache(LayerScan(y, incomplete))
            }
        }
        return cache(LayerScan(null, emptyMap()))
    }

    private fun cache(scan: LayerScan): LayerScan {
        cachedScanTick = tickCount
        cachedScan = scan
        return scan
    }

    private fun SafeContext.scanLayer(
        y: Int,
        bounds: Bounds,
        schematicWorld: WorldSchematic
    ): Map<BlockPos, TargetState> {
        val incomplete = linkedMapOf<BlockPos, TargetState>()
        for (x in bounds.minX..bounds.maxX) {
            for (z in bounds.minZ..bounds.maxZ) {
                val pos = BlockPos(x, y, z)
                if (!inSchematic(pos)) continue
                if (!DataManager.getRenderLayerRange().isPositionWithinRange(pos)) continue

                val target = schematicWorld.getBlockState(pos)
                if (!air && target.isAir) continue
                if (!blockState(pos).matches(target)) {
                    incomplete[pos] = TargetState.State(target)
                }
            }
        }
        return incomplete
    }

    /**
     * Identity of the currently loaded Schematic: the schematic world plus
     * every enabled placement's id, name, origin, rotation, mirror, and
     * enclosing box. Null while nothing is placed, so an Auto Print run
     * only binds (and can only be safety-stopped by an unload or change)
     * once a Schematic actually exists.
     */
    private fun currentSchematicFingerprint(): String? {
        val schematicWorld = SchematicWorldHandler.getSchematicWorld() ?: return null
        val placements = DataManager.getSchematicPlacementManager()
            ?.getAllSchematicsPlacements()
            ?.filter { it.isEnabled() }
            ?: return null
        if (placements.isEmpty()) return null

        val parts = placements
            .sortedBy { it.getHashId().toString() }
            .joinToString(";") { placement ->
                val box = placement.getEclosingBox()
                "${placement.getHashId()}|${placement.getName()}|${placement.getOrigin()}|" +
                    "${placement.getRotation()}|${placement.getMirror()}|${box?.getPos1()}|${box?.getPos2()}"
            }
        return "${System.identityHashCode(schematicWorld)}|$parts"
    }

    /** Union of the enclosing boxes of all enabled placements. */
    private fun schematicBounds(): Bounds? {
        val placements = DataManager.getSchematicPlacementManager()
            ?.getAllSchematicsPlacements()
            ?.filter { it.isEnabled() }
            ?: return null
        if (placements.isEmpty()) return null

        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        var maxZ = Int.MIN_VALUE

        for (placement in placements) {
            val box = placement.getEclosingBox() ?: continue
            val a = box.getPos1() ?: continue
            val b = box.getPos2() ?: continue
            minX = minOf(minX, a.x, b.x)
            minY = minOf(minY, a.y, b.y)
            minZ = minOf(minZ, a.z, b.z)
            maxX = maxOf(maxX, a.x, b.x)
            maxY = maxOf(maxY, a.y, b.y)
            maxZ = maxOf(maxZ, a.z, b.z)
        }
        return Bounds(minX, minY, minZ, maxX, maxY, maxZ)
    }

    private data class Bounds(
        val minX: Int,
        val minY: Int,
        val minZ: Int,
        val maxX: Int,
        val maxY: Int,
        val maxZ: Int
    )

    private data class LayerScan(
        val layerY: Int?,
        val incomplete: Map<BlockPos, TargetState>
    )
}
