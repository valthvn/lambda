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
import com.lambda.interaction.container.ContainerSerializer
import com.lambda.interaction.container.selection.ContainerSelection
import com.lambda.interaction.container.selection.select
import com.lambda.interaction.construction.blueprint.TickingBlueprint.Companion.tickingBlueprint
import com.lambda.interaction.construction.verify.TargetState
import com.lambda.interaction.handler.handlers.ContainerHandler.accessedPlacedContainer
import com.lambda.interaction.handler.handlers.GlideHandler
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.module.modules.movement.elytrafly.ElytraFly
import com.lambda.network.OutboundPacketCounter
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.task.Task
import com.lambda.task.start
import com.lambda.task.tasks.build
import com.lambda.task.tasks.openContainer
import com.lambda.task.tasks.transfer
import com.lambda.threading.withSafeAutomated
import com.lambda.util.BlockUtils.blockPos
import com.lambda.util.BlockUtils.blockState
import com.lambda.util.BlockUtils.isEmpty
import com.lambda.util.BlockUtils.matches
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.CommunicationUtils.logError
import com.lambda.util.EntityUtils.getClosestPointTo
import com.lambda.util.PlayerBuildLayerUtils.inSchematic
import com.lambda.util.math.distSq
import com.lambda.util.math.setAlpha
import com.lambda.util.player.PlayerUtils.canGlideWithChestPiece
import com.lambda.util.player.PlayerUtils.canStartGliding
import com.lambda.util.player.PlayerUtils.hasFirework
import com.lambda.util.world.Dimension
import com.lambda.util.world.raycast.RayCastUtils.blockResult
import fi.dy.masa.litematica.data.DataManager
import fi.dy.masa.litematica.world.SchematicWorldHandler
import fi.dy.masa.litematica.world.WorldSchematic
import java.awt.Color
import kotlin.math.pow
import net.minecraft.block.BlockState
import net.minecraft.block.ChestBlock
import net.minecraft.block.ShulkerBoxBlock
import net.minecraft.item.Item
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Box
import net.minecraft.util.math.Vec3d
import net.minecraft.world.LightType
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
 * ([SupplyContainerConfig]).
 *
 * When a material the current layer needs is missing from the carried
 * inventory and no reachable placement can progress without it, Auto
 * Print fetches it (ticket 26): it walks through the Pathfinding Backend
 * to the nearest selected Supply Container holding the material, opens
 * it in place — placed shulker boxes included, their direct contents
 * withdrawable; a shulker box item is taken only when the Schematic
 * needs shulker boxes as material — withdraws the shortfall, and
 * resumes building. A material held by no selected container stops the
 * run with a chat notification naming it; resuming is manual, through
 * re-enabling the module. Container contents are the direct stacks
 * Lambda already knows (the saved placed containers, refreshed every
 * time one is opened). Fetch travel and container clicks are counted
 * in this module's Packet Budget reporting.
 *
 * Travel mode is decided per destination by [AutoPrintTravelPlanner]
 * (ticket 27): GrimControl elytra flight from the existing ElytraFly
 * machinery, ending in a precise stationary hover at the placement, is
 * preferred when the destination is open-air reachable and fireworks
 * are available from inventory plus selected Supply Containers. Running
 * out of fireworks mid-build replenishes them through the same fetch
 * loop and flight resumes afterwards when conditions hold again. Supply
 * fetching by air always lands beside the container and holds still
 * before opening it — no container is ever opened while gliding.
 * Underground, enclosed, firework-less, or timed-out elytra travel
 * falls back to walking through the Pathfinding Backend automatically,
 * and every mode decision and fallback is logged in chat. Elytra travel
 * packets are attributed to this module's Packet Budget reporting like
 * fetch packets. This ticket claims no backend elytra reach (ADR-0001):
 * flight is GrimControl steering, and the backend is walked only.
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
    private val elytraTravel by boolSetting(
        "Elytra Travel", true,
        "Fly between placements with ElytraFly's GrimControl mode (precise stationary hover) when the destination is open-air reachable and fireworks are available in inventory or selected Supply Containers. Auto Print lands before opening any container and falls back to walking automatically when elytra conditions are unmet or elytra travel fails; every mode decision is logged."
    )

    private const val TRAVEL_TIMEOUT_TICKS = 1200
    private const val ELYTRA_TRAVEL_TIMEOUT_TICKS = 600
    private const val TAKEOFF_TIMEOUT_TICKS = 100
    private const val LANDING_TIMEOUT_TICKS = 600
    private const val FIREWORKS_FETCH_QUANTITY = 16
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

    private var fetchPlan: SupplyFetchDecision.Fetch<Item>? = null
    private var fetchPhase = FetchPhase.TRAVEL
    private var fetchTask: Task<*>? = null
    private var fetchItemCountBefore = 0
    private var fetchPacketStartTotal = 0L

    private val elytraFailedTargets = mutableSetOf<BlockPos>()
    private var elytraTravelTarget: BlockPos? = null
    private var elytraTravelTicks = 0
    private var takeoffTicks = 0
    private var takeoffJumped = false
    private var elytraOwnedModule = false
    private var elytraModeChanged = false
    private var elytraPreviousMode: ElytraFly.FlyMode? = null
    private var travelPacketStartTotal = 0L
    private var travelPacketAttributionActive = false
    private var lastTravelDecisionLog: String? = null

    private var pendingLanding: LandingResume? = null
    private var pendingLandingTicks = 0

    private var completionNotified = false

    private enum class FetchPhase {
        TRAVEL, OPENING, WITHDRAWING
    }

    /** What runs once a landing beside a container or on the way completes. */
    private enum class LandingResume {
        OPEN_FETCH_CONTAINER, WALK_TO_PLACEMENT, WALK_TO_CONTAINER
    }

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
            fetchTask?.cancel()
            fetchTask = null
            attributeFetchPackets()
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
                stopFetching()
                resetTracking()
                if (fingerprint != null && !completionNotified) {
                    completionNotified = true
                    info("Auto Print: the loaded Schematic is fully built.")
                }
                return@listen
            }
            completionNotified = false

            // A landing in progress owns the tick until the player is
            // down and still: nothing opens a container or starts
            // walking while gliding.
            if (pendingLanding != null) {
                handleLandingTick()
                return@listen
            }

            // A fetch in progress owns the tick until it completes or
            // stops the run: travel to the container, open it, withdraw,
            // then normal building (including travelling back) resumes.
            if (fetchPlan != null) {
                handleFetchTick()
                return@listen
            }

            val targets = AutoPrintPlanner.currentLayerTargets(scan.incomplete.keys, player.blockPos)
            val target = targets.firstOrNull() ?: return@listen

            when (val decision = evaluateSupplyFetch(scan, targets)) {
                is SupplyFetchDecision.Fetch -> {
                    startFetch(decision)
                    return@listen
                }

                is SupplyFetchDecision.Missing -> {
                    session.onMaterialNotFound()?.let { reason ->
                        safetyStop(reason, materialName = decision.item.name.string)
                    }
                    return@listen
                }

                else -> Unit
            }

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

            // Elytra travel ends in a stationary GrimControl hover at
            // the placement point while the build task works in reach.
            if (elytraTravelTarget != null) {
                ElytraFly.grimControlMode.autopilotTarget =
                    AutoPrintTravelPlanner.hoverPoint(target)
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
     * Travels to [target], choosing the mode through
     * [AutoPrintTravelPlanner]: GrimControl elytra flight ending in a
     * stationary hover when the destination is open-air reachable and
     * fireworks are available, walking through the Pathfinding Backend
     * otherwise. Running out of carried fireworks first replenishes
     * them through the ticket 26 fetch loop; elytra travel that times
     * out for this target blacklists it, lands, and walks — every
     * decision and fallback is logged exactly once per target and
     * reason. Walking gives up on a target that cannot be reached
     * within [TRAVEL_TIMEOUT_TICKS] as a failed placement attempt.
     */
    private fun SafeContext.travelToTarget(target: BlockPos) {
        when (val decision = decideTravel(target)) {
            is WalkTravel -> {
                logTravelDecisionOnce(
                    "walk:$target:${decision.reason}",
                    "Auto Print: walking to (${target.x}, ${target.y}, ${target.z}) — ${decision.reason.description}"
                )
                if (elytraEngaged()) {
                    // Baritone cannot walk a gliding player: land first.
                    beginLanding(
                        LandingResume.WALK_TO_PLACEMENT,
                        landingVec(target),
                        landingToWalkPlacementMessage(target)
                    )
                } else {
                    walkToPlacement(target)
                }
            }

            is ElytraTravel -> {
                if (!fireworksCarriedOrBoosting()) {
                    if (startFireworksFetch()) return
                    // No container holds fireworks either: walk this
                    // target instead of flying on empty.
                    logTravelDecisionOnce(
                        "walk:$target:${WalkFallbackReason.NO_FIREWORKS}",
                        "Auto Print: walking to (${target.x}, ${target.y}, ${target.z}) — ${WalkFallbackReason.NO_FIREWORKS.description}"
                    )
                    walkToPlacement(target)
                    return
                }
                logTravelDecisionOnce(
                    "elytra:$target",
                    "Auto Print: elytra travel to (${target.x}, ${target.y}, ${target.z}) — open-air destination, fireworks available"
                )
                elytraTravelTowards(target, AutoPrintTravelPlanner.hoverPoint(target)) {
                    elytraFailedTargets += target
                    info("Auto Print: elytra travel to (${target.x}, ${target.y}, ${target.z}) timed out; falling back to walking")
                    beginLanding(
                        LandingResume.WALK_TO_PLACEMENT,
                        landingVec(target),
                        landingToWalkPlacementMessage(target)
                    )
                }
            }
        }
    }

    /**
     * Walks to [target] through the Pathfinding Backend, counting a
     * travel timeout as one failed placement attempt.
     */
    private fun SafeContext.walkToPlacement(target: BlockPos) {
        val session = activeSession()
        travelTowards(target) {
            session.recordFailure(target)?.let { reason ->
                safetyStop(reason, target)
                true
            } ?: false
        }
    }

    /** The travel decision for [target] under current world and gear facts. */
    private fun SafeContext.decideTravel(target: BlockPos): TravelDecision =
        AutoPrintTravelPlanner.decide(
            elytraTravelEnabled = elytraTravel,
            openAir = isOpenAir(target) && isOpenAir(player.blockPos),
            canGlide = canGlideNow(),
            fireworks = fireworkAvailability(),
            target = target,
            elytraFailedTargets = elytraFailedTargets
        )

    /**
     * Whether the destination column and the player's own column are
     * open to the sky: sky light reaches the feet and no opaque block
     * roofs the column within the clearance height. Underground and
     * enclosed destinations are never open-air.
     */
    private fun SafeContext.isOpenAir(pos: BlockPos): Boolean {
        if (world.getLightLevel(LightType.SKY, pos) <= 0) return false
        for (y in pos.y + 1..pos.y + AutoPrintTravelPlanner.OPEN_AIR_CLEARANCE_BLOCKS) {
            if (blockState(BlockPos(pos.x, y, pos.z)).isOpaque) return false
        }
        return true
    }

    /**
     * Whether flight can start or continue now: an elytra is worn or
     * carried (GlideHandler's swap machinery applies on takeoff when
     * AutoElytraSwap is on) and ElytraFly is not in its fake-fly
     * chestplate-swap mode, which cannot fly for real.
     */
    private fun SafeContext.canGlideNow(): Boolean =
        !ElytraFly.fakeFly &&
            (player.canGlideWithChestPiece() || inventoryCount(Items.ELYTRA) > 0)

    /** Fireworks carried now plus those in the selected Supply Containers. */
    private fun SafeContext.fireworkAvailability(): FireworkAvailability {
        val inContainers = supplySnapshots().sumOf { it.contents[Items.FIREWORK_ROCKET] ?: 0 }
        return FireworkAvailability(inventoryCount(Items.FIREWORK_ROCKET), inContainers)
    }

    /** Carried fireworks remain, or a launched firework is still boosting. */
    private fun SafeContext.fireworksCarriedOrBoosting(): Boolean =
        inventoryCount(Items.FIREWORK_ROCKET) > 0 || player.hasFirework

    /**
     * Replenishes fireworks through the ordinary supply fetch loop:
     * plans a fireworks fetch against the selected containers and, when
     * one holds them, starts that fetch episode. Returns false when no
     * selected container holds fireworks. Flight resumes on its own
     * afterwards: the next travel decision sees carried fireworks and
     * the elytra conditions holding again.
     */
    private fun SafeContext.startFireworksFetch(): Boolean {
        val plan = SupplyFetchPlanner.plan(
            needs = listOf(
                MaterialNeed(
                    Items.FIREWORK_ROCKET,
                    FIREWORKS_FETCH_QUANTITY,
                    inventoryCount(Items.FIREWORK_ROCKET)
                )
            ),
            containers = supplySnapshots(),
            playerPos = player.blockPos
        )
        if (plan !is SupplyFetchDecision.Fetch) return false
        info("Auto Print: out of carried fireworks; fetching more before flying on")
        startFetch(plan)
        return true
    }

    /**
     * Flies toward [aim] for [target] with GrimControl steering: arms
     * ElytraFly if Auto Print does not already own it, takes off when
     * not gliding yet, and counts ticks against the elytra travel
     * timeout. [onFailure] runs once when takeoff or travel times out;
     * the caller turns that into the walking fallback.
     */
    private fun SafeContext.elytraTravelTowards(
        target: BlockPos,
        aim: Vec3d,
        onFailure: () -> Unit
    ) {
        stopBuildTask()

        if (elytraTravelTarget != target) {
            elytraTravelTarget = target
            elytraTravelTicks = 0
            takeoffTicks = 0
            takeoffJumped = false
        }

        armElytraFly()

        if (!player.isGliding) {
            takeoffTicks++
            if (takeoffTicks >= TAKEOFF_TIMEOUT_TICKS) {
                elytraTravelTarget = null
                elytraTravelTicks = 0
                takeoffTicks = 0
                onFailure()
                return
            }
            if (player.isOnGround) {
                if (!takeoffJumped) {
                    player.jump()
                    takeoffJumped = true
                }
            } else if (player.canStartGliding) {
                GlideHandler.onGlide()
                takeoffJumped = false
            }
            return
        }

        takeoffTicks = 0
        takeoffJumped = false
        ElytraFly.grimControlMode.autopilotTarget = aim
        elytraTravelTicks++
        if (elytraTravelTicks >= ELYTRA_TRAVEL_TIMEOUT_TICKS) {
            elytraTravelTarget = null
            elytraTravelTicks = 0
            onFailure()
        }
    }

    /**
     * Arms ElytraFly in GrimControl mode for Auto Print flight,
     * remembering the module and mode the player had before so
     * [disarmElytra] can restore both. Idempotent while armed by us.
     * Marks the outbound packet total so the flight's movement and
     * firework packets can be attributed to this module's Packet Budget
     * reporting when it disarms, unless a fetch episode already owns
     * the attribution span.
     */
    private fun armElytraFly() {
        if (!travelPacketAttributionActive && fetchPlan == null) {
            travelPacketStartTotal =
                OutboundPacketCounter.shared.snapshot(OutboundPacketCounter.GLOBAL_MODULE).totalCount
            travelPacketAttributionActive = true
        }
        if (ElytraFly.mode != ElytraFly.FlyMode.GrimControl) {
            if (!elytraModeChanged) {
                elytraPreviousMode = ElytraFly.mode
                elytraModeChanged = true
            }
            ElytraFly.mode = ElytraFly.FlyMode.GrimControl
        }
        if (ElytraFly.isDisabled) {
            ElytraFly.enable()
            elytraOwnedModule = true
        }
    }

    /**
     * Hands ElytraFly back: clears the autopilot target, restores the
     * mode and enabled state the player had before Auto Print armed it
     * (only what Auto Print changed), and attributes the flight's
     * packets. Safe to call when nothing is armed.
     */
    private fun disarmElytra() {
        ElytraFly.grimControlMode.autopilotTarget = null
        if (elytraModeChanged) {
            elytraPreviousMode?.let { ElytraFly.mode = it }
            elytraModeChanged = false
            elytraPreviousMode = null
        }
        if (elytraOwnedModule) {
            ElytraFly.disable()
            elytraOwnedModule = false
        }
        attributeTravelPackets()
        elytraTravelTarget = null
        elytraTravelTicks = 0
        takeoffTicks = 0
        takeoffJumped = false
    }

    private fun elytraEngaged(): Boolean =
        elytraTravelTarget != null || ElytraFly.grimControlMode.autopilotTarget != null

    /**
     * Closes the travel packet span: attributes the outbound packets
     * emitted since arming (movement, firework use, takeoff) to this
     * module's Packet Budget bucket, unless a fetch episode owns the
     * span or a measurement for this module already counted them.
     */
    private fun attributeTravelPackets() {
        if (!travelPacketAttributionActive) return
        travelPacketAttributionActive = false
        if (fetchPlan != null) return
        val counter = OutboundPacketCounter.shared
        if (counter.activeModule != name) {
            val delta = (counter.snapshot(OutboundPacketCounter.GLOBAL_MODULE).totalCount - travelPacketStartTotal)
                .coerceAtLeast(0)
            repeat(delta.toInt()) { counter.record(name) }
        }
    }

    /** Logs [message] once per decision [key]; resets with the session. */
    private fun logTravelDecisionOnce(key: String, message: String) {
        if (lastTravelDecisionLog == key) return
        lastTravelDecisionLog = key
        info(message)
    }

    /** The ground point beside [pos] Auto Print lands on, as a flight aim. */
    private fun SafeContext.landingVec(pos: BlockPos): Vec3d {
        val spot = AutoPrintTravelPlanner.landingPoint(pos, player.blockPos)
        return Vec3d(spot.x + 0.5, spot.y + 1.0, spot.z + 0.5)
    }

    private fun landingToOpenMessage(containerPos: BlockPos) =
        "Auto Print: landing beside the Supply Container at (${containerPos.x}, ${containerPos.y}, ${containerPos.z}) to open it still — never while gliding"

    private fun landingToWalkContainerMessage(containerPos: BlockPos) =
        "Auto Print: landing before walking to the Supply Container at (${containerPos.x}, ${containerPos.y}, ${containerPos.z})"

    private fun landingToWalkPlacementMessage(target: BlockPos) =
        "Auto Print: landing before walking to (${target.x}, ${target.y}, ${target.z})"

    /**
     * Begins a landing: GrimControl steers to [spot] until the player
     * is down and still, then [handleLandingTick] runs [resume]. The
     * player is never walking or opening a container before that.
     */
    private fun SafeContext.beginLanding(resume: LandingResume, spot: Vec3d, logMessage: String) {
        pendingLanding = resume
        pendingLandingTicks = 0
        ElytraFly.grimControlMode.autopilotTarget = spot
        info(logMessage)
    }

    /**
     * One tick of a landing. Touchdown (on the ground, no longer
     * gliding) disarms flight and hand control back: to the fetch
     * opening phase, or to the next tick's ordinary decisions, which
     * walk because the elytra destination is blacklisted or conditions
     * no longer hold. A landing that never touches down within the
     * timeout proceeds the same way, except that opening a container
     * still refuses while gliding and stops the run instead.
     */
    private fun SafeContext.handleLandingTick() {
        val resume = pendingLanding ?: return
        pendingLandingTicks++

        val landed = player.isOnGround && !player.isGliding
        if (!landed && pendingLandingTicks < LANDING_TIMEOUT_TICKS) return

        pendingLanding = null
        pendingLandingTicks = 0
        disarmElytra()

        when (resume) {
            LandingResume.OPEN_FETCH_CONTAINER -> {
                val containerPos = fetchPlan?.container?.id?.pos
                if (player.isGliding) {
                    activeSession().onSupplyContainerUnreachable()?.let { reason ->
                        safetyStop(reason, containerPos)
                    }
                } else {
                    fetchPhase = FetchPhase.OPENING
                    if (containerPos != null) {
                        info("Auto Print: landed and holding still at the Supply Container (${containerPos.x}, ${containerPos.y}, ${containerPos.z}); opening it now")
                    }
                }
            }

            LandingResume.WALK_TO_PLACEMENT, LandingResume.WALK_TO_CONTAINER -> {
                // The next tick's travel decision walks from here.
            }
        }
    }

    /**
     * Walks towards [target] through the Pathfinding Backend interface
     * only, issuing the goal once and re-issuing it, throttled, only
     * when the backend has gone inactive without reaching it. Returns
     * after [onTimeout] when the travel budget runs out; the callback
     * returns true when it stopped the run and the caller must not
     * issue a fresh goal.
     */
    private fun SafeContext.travelTowards(target: BlockPos, onTimeout: SafeContext.() -> Boolean) {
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
            if (onTimeout()) return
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
     * Decides whether a supply fetch is due before building continues.
     * Returns null while any reachable placement can progress with what
     * is carried (a break, or a material already held), so local work
     * always finishes first. Otherwise the layer's materials are counted
     * against the carried inventory and [SupplyFetchPlanner] decides:
     * satisfied (travel or building proceeds without fetching), fetch
     * from the nearest selected container holding the shortfall, or
     * missing everywhere. A null needed item is a breaking-only target
     * and never triggers a fetch.
     */
    private fun SafeContext.evaluateSupplyFetch(
        scan: LayerScan,
        targets: List<BlockPos>
    ): SupplyFetchDecision<Item>? {
        val inReach = targets.filter { isInReach(it) }
        if (inReach.isNotEmpty()) {
            val localProgress = inReach.any { pos ->
                val item = neededItemFor(pos, scan.incomplete.getValue(pos))
                item == null || inventoryCount(item) > 0
            }
            if (localProgress) return null
        } else {
            // Nothing reachable yet: travel normally, unless even the
            // nearest placement's material is not carried at all — then
            // fetching first beats walking to the site empty-handed.
            // This also keeps the full count and the container snapshot
            // reads off the per-tick path while travelling.
            val nearestItem = neededItemFor(targets.first(), scan.incomplete.getValue(targets.first()))
            if (nearestItem == null || inventoryCount(nearestItem) > 0) return SupplyFetchDecision.Satisfied
        }

        val neededCounts = linkedMapOf<Item, Int>()
        for (pos in targets) {
            val item = neededItemFor(pos, scan.incomplete.getValue(pos)) ?: continue
            neededCounts[item] = (neededCounts[item] ?: 0) + 1
        }
        if (neededCounts.isEmpty()) return SupplyFetchDecision.Satisfied

        val carried = carriedCounts()
        val needs = neededCounts.map { (item, needed) ->
            MaterialNeed(item, needed, carried[item] ?: 0)
        }
        return SupplyFetchPlanner.plan(needs, supplySnapshots(), player.blockPos)
    }

    /**
     * The item placing [target] at [pos] consumes, or null when the
     * placement is breaking-only (air or empty in the Schematic, or a
     * block with no pick-up stack). This is the same pick stack
     * Printer's simulation places from, so what is fetched is exactly
     * what building would use — never a substitute.
     */
    private fun SafeContext.neededItemFor(pos: BlockPos, target: TargetState): Item? {
        val state = (target as? TargetState.State)?.blockState ?: return null
        if (state.isEmpty) return null
        val pick = state.block.getPickStack(world, pos, state, true)
        if (pick.isEmpty || pick.item == Items.AIR) return null
        return pick.item
    }

    private fun SafeContext.carriedCounts(): Map<Item, Int> {
        val counts = hashMapOf<Item, Int>()
        for (stack in player.inventory.mainStacks) {
            if (!stack.isEmpty) counts[stack.item] = (counts[stack.item] ?: 0) + stack.count
        }
        return counts
    }

    private fun SafeContext.inventoryCount(item: Item): Int =
        player.inventory.mainStacks.sumOf { if (it.item == item) it.count else 0 }

    /**
     * Snapshots of every selected Supply Container still standing in
     * this dimension, with their direct contents: the stacks of the
     * currently accessed container when it is the selected one, else
     * the saved placed-container stacks Lambda maintains (refreshed
     * whenever a container is opened). Stacks packed inside shulker
     * box items are never counted — only direct stacks are supplies.
     */
    private fun SafeContext.supplySnapshots(): List<SupplyContainerSnapshot<Item>> {
        val dimension = world.registryKey.value.toString()
        val selected = SupplyContainerConfig.existing(dimension) { id ->
            isSupplyContainerBlock(blockState(id.pos))
        }
        if (selected.isEmpty()) return emptyList()

        val savedByPosition = hashMapOf<Pair<Dimension, BlockPos>, List<ItemStack>>()
        ContainerSerializer.serializedContainers.forEach { placed ->
            placed.positions.forEach { pos ->
                savedByPosition.putIfAbsent(placed.dimension to pos, placed.stacks)
            }
        }

        return selected.map { id ->
            val contents = accessedPlacedContainer
                ?.takeIf { id.pos in it.positions }
                ?.stacks
                ?.takeIf { stacks -> stacks.any { !it.isEmpty } }
                ?: savedByPosition[dimensionOf(id) to id.pos]
                ?: emptyList()
            SupplyContainerSnapshot(id, countDirect(contents))
        }
    }

    private fun dimensionOf(id: SupplyContainerId): Dimension = when {
        id.dimension.endsWith("the_nether") -> Dimension.Nether
        id.dimension.endsWith("the_end") -> Dimension.End
        id.dimension.endsWith("overworld") -> Dimension.Overworld
        else -> Dimension.Unknown
    }

    private fun countDirect(stacks: List<ItemStack>): Map<Item, Int> {
        val counts = hashMapOf<Item, Int>()
        for (stack in stacks) {
            if (!stack.isEmpty) counts[stack.item] = (counts[stack.item] ?: 0) + stack.count
        }
        return counts
    }

    /**
     * Begins a fetch episode: building stops, the global outbound total
     * is marked so the episode's travel and container packets can be
     * attributed to this module's Packet Budget reporting when it ends,
     * and the walk to the container starts through the Pathfinding
     * Backend interface (see [handleFetchTick]).
     */
    private fun SafeContext.startFetch(plan: SupplyFetchDecision.Fetch<Item>) {
        stopBuildTask()
        // Close any elytra-travel packet span first: the fetch episode
        // marks its own span below, so flight packets before this point
        // are attributed once, here, and never double-counted.
        attributeTravelPackets()
        PathfindingBackend.active.cancel(this@AutoPrint)
        travelTarget = null
        travelTicks = 0
        goalIssued = false

        fetchPlan = plan
        fetchPhase = FetchPhase.TRAVEL
        fetchTask = null
        fetchItemCountBefore = inventoryCount(plan.item)
        fetchPacketStartTotal =
            OutboundPacketCounter.shared.snapshot(OutboundPacketCounter.GLOBAL_MODULE).totalCount

        val pos = plan.container.id.pos
        info("Auto Print: fetching ${plan.quantity} x ${plan.item.name.string} from the Supply Container at (${pos.x}, ${pos.y}, ${pos.z})")
    }

    /**
     * One tick of the fetch episode. Travel chooses its mode like
     * placement travel: elytra flight to a hover over the container
     * when conditions hold and fireworks are carried (a fetch that is
     * itself fetching fireworks glides in to land when already airborne,
     * and walks when on the ground), otherwise walking through the
     * Pathfinding Backend interface only. Arriving by air always lands
     * beside the container and holds still before opening — no container
     * is ever opened while gliding. Opening the container in place —
     * placed shulker boxes open like any placed container, with no
     * unpacking step — and the withdraw moves exactly the planned
     * quantity through the existing container transfer task. Failure to
     * reach or open the container is a clean safety stop; nothing
     * substitutes for the material.
     */
    private fun SafeContext.handleFetchTick() {
        val plan = fetchPlan ?: return
        val containerPos = plan.container.id.pos

        when (fetchPhase) {
            FetchPhase.TRAVEL -> {
                when {
                    isInReach(containerPos) && !player.isGliding -> {
                        PathfindingBackend.active.cancel(this@AutoPrint)
                        travelTarget = null
                        travelTicks = 0
                        goalIssued = false
                        fetchPhase = FetchPhase.OPENING
                    }

                    decideTravel(containerPos) is ElytraTravel &&
                        (fireworksCarriedOrBoosting() || player.isGliding) -> {
                        if (isInReach(containerPos) || AutoPrintTravelPlanner.isAtHover(player.pos, containerPos)) {
                            beginLanding(
                                LandingResume.OPEN_FETCH_CONTAINER,
                                landingVec(containerPos),
                                landingToOpenMessage(containerPos)
                            )
                        } else {
                            elytraTravelTowards(containerPos, AutoPrintTravelPlanner.hoverPoint(containerPos)) {
                                elytraFailedTargets += containerPos
                                info("Auto Print: elytra travel to the Supply Container at (${containerPos.x}, ${containerPos.y}, ${containerPos.z}) timed out; landing and walking the rest of the way")
                                beginLanding(
                                    LandingResume.WALK_TO_CONTAINER,
                                    landingVec(containerPos),
                                    landingToWalkContainerMessage(containerPos)
                                )
                            }
                        }
                    }

                    player.isGliding -> {
                        // Airborne but flight conditions no longer hold
                        // (for example the container is enclosed): land
                        // first, then the walk below takes over.
                        beginLanding(
                            LandingResume.WALK_TO_CONTAINER,
                            landingVec(containerPos),
                            landingToWalkContainerMessage(containerPos)
                        )
                    }

                    else -> {
                        travelTowards(containerPos) {
                            activeSession().onSupplyContainerUnreachable()?.let { reason ->
                                safetyStop(reason, containerPos)
                                true
                            } ?: false
                        }
                    }
                }
            }

            FetchPhase.OPENING -> {
                // Hard guard for the fetch contract: a container is
                // never opened while gliding, whatever arrived here.
                if (player.isGliding) {
                    beginLanding(
                        LandingResume.OPEN_FETCH_CONTAINER,
                        landingVec(containerPos),
                        landingToOpenMessage(containerPos)
                    )
                    return
                }
                val task = fetchTask ?: startOpenFetchTask(containerPos).also { fetchTask = it }
                when (task.state) {
                    Task.State.Completed -> {
                        fetchTask = null
                        fetchPhase = FetchPhase.WITHDRAWING
                    }

                    Task.State.Failed, Task.State.Cancelled -> {
                        activeSession().onSupplyContainerUnreachable()?.let { reason ->
                            safetyStop(reason, containerPos)
                        }
                    }

                    else -> Unit
                }
            }

            FetchPhase.WITHDRAWING -> {
                val task = fetchTask ?: startWithdrawFetchTask(plan)?.also { fetchTask = it } ?: return
                when (task.state) {
                    Task.State.Completed -> finishFetch(plan)
                    Task.State.Failed, Task.State.Cancelled -> {
                        // A partial withdraw still counts: the next
                        // evaluation fetches the remainder, or stops
                        // cleanly if it is nowhere to be had.
                        if (inventoryCount(plan.item) > fetchItemCountBefore) finishFetch(plan)
                        else {
                            activeSession().onSupplyContainerUnreachable()?.let { reason ->
                                safetyStop(reason, containerPos)
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun SafeContext.startOpenFetchTask(pos: BlockPos): Task<*> =
        withSafeAutomated { openContainer(pos).start() }

    /**
     * Withdraws the planned quantity from the opened container into the
     * carried inventory. Refuses, with a clean stop, when there is
     * nowhere to put the items instead of letting a transfer replace
     * what the player is carrying. The selection matches direct stacks
     * only, so contents packed inside shulker box items are never
     * withdrawn — a shulker box item moves only when it is itself the
     * planned material.
     */
    private fun SafeContext.startWithdrawFetchTask(plan: SupplyFetchDecision.Fetch<Item>): Task<*>? {
        if (!hasSpaceFor(plan.item)) {
            activeSession().onInventoryFull()?.let { reason ->
                safetyStop(reason, materialName = plan.item.name.string)
            }
            return null
        }
        return withSafeAutomated {
            plan.item.select(plan.quantity)
                .transfer(
                    fromSelection = ContainerSelection.ACCESSED,
                    toSelection = ContainerSelection.HOTBAR_AND_INVENTORY
                )
                .start()
        }
    }

    private fun SafeContext.hasSpaceFor(item: Item): Boolean =
        player.inventory.mainStacks.any { stack ->
            stack.isEmpty || (stack.item == item && stack.count < item.maxCount)
        }

    /** The fetch delivered items: close the container and resume building. */
    private fun SafeContext.finishFetch(plan: SupplyFetchDecision.Fetch<Item>) {
        val gained = (inventoryCount(plan.item) - fetchItemCountBefore).coerceAtLeast(0)
        stopFetching()
        info("Auto Print: fetched $gained x ${plan.item.name.string}; resuming building")
    }

    /**
     * Ends the fetch episode without a stop reason: cancels its task,
     * closes the container screen if the episode opened one, and
     * attributes the episode's outbound packets (travel plus container
     * clicks, counted globally as they were emitted) to this module's
     * Packet Budget bucket — unless a measurement for this module is
     * already active and counted them per packet, which would double
     * count. Idempotent: the plain-stop paths call it whether or not a
     * fetch was running.
     */
    private fun SafeContext.stopFetching() {
        val wasFetching = fetchPlan != null
        fetchTask?.cancel()
        fetchTask = null
        attributeFetchPackets()
        fetchPhase = FetchPhase.TRAVEL
        if (wasFetching && player.currentScreenHandler.syncId != 0) {
            player.closeHandledScreen()
        }
    }

    private fun attributeFetchPackets() {
        if (fetchPlan == null) return
        val counter = OutboundPacketCounter.shared
        if (counter.activeModule != name) {
            val delta = (counter.snapshot(OutboundPacketCounter.GLOBAL_MODULE).totalCount - fetchPacketStartTotal)
                .coerceAtLeast(0)
            repeat(delta.toInt()) { counter.record(name) }
        }
        fetchPlan = null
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
            // Completed by whichever mode got here: it may fly again.
            elytraFailedTargets.remove(previous)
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
        // Flight never outlives the run that armed it: hand ElytraFly
        // back and forget every travel decision and pending landing.
        disarmElytra()
        elytraFailedTargets.clear()
        lastTravelDecisionLog = null
        pendingLanding = null
        pendingLandingTicks = 0
    }

    /**
     * Safety stop: cancel building and travelling, notify in chat, and
     * disable the module. Nothing resumes on its own — the player
     * re-enables Auto Print manually to continue.
     */
    private fun SafeContext.safetyStop(
        reason: AutoPrintStopReason,
        pos: BlockPos? = null,
        materialName: String? = null
    ) {
        stopBuildTask()
        stopFetching()
        PathfindingBackend.active.cancel(this@AutoPrint)
        resetTracking()

        val detail = when {
            pos != null && reason == AutoPrintStopReason.PLACEMENT_RETRIES_EXHAUSTED ->
                " at (${pos.x}, ${pos.y}, ${pos.z}) after ${activeSession().failuresFor(pos)} failed attempts"

            reason == AutoPrintStopReason.MATERIAL_NOT_FOUND && materialName != null ->
                ": $materialName"

            reason == AutoPrintStopReason.INVENTORY_FULL && materialName != null ->
                ": $materialName"

            pos != null && reason == AutoPrintStopReason.SUPPLY_CONTAINER_UNREACHABLE ->
                " at (${pos.x}, ${pos.y}, ${pos.z})"

            else -> ""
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
