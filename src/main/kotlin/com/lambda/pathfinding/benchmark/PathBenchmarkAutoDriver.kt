/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.pathfinding.benchmark

import com.lambda.Lambda.mc
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
import com.lambda.event.listener.UnsafeListener.Companion.listenUnsafe
import com.lambda.pathfinding.PathfindingBackend
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.CommunicationUtils.logError
import net.minecraft.block.Blocks
import net.minecraft.client.gui.screen.DeathScreen
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen
import net.minecraft.client.network.ServerAddress
import net.minecraft.client.network.ServerInfo
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket
import org.apache.logging.log4j.LogManager

/**
 * Headless auto-run mode for the benchmark harness: drives the queued
 * scenarios through [PathBenchmarkRunner] without a human typing
 * `;pathbench`, so a candidate's numbers can be measured by a scripted
 * client against a local test server (see [PathBenchmarkAutoPlan] for the
 * configuration properties).
 *
 * The driver is the keyboard, not a second harness: it teleports the
 * player to the origin, sends the scenario's documented setup commands,
 * verifies the setup landed (the stone floor below the player), starts the
 * session through the same entry point the command uses, teleports the
 * player back to the start position between repeats, and respawns on
 * death. Hunger is refilled between attempts (a saturation effect applied
 * outside the measured attempt) so repeats measure pathfinding, not
 * starvation. All measured numbers still come from the one
 * [BenchmarkSession] engine; with no configuration the driver registers no
 * listener and changes nothing.
 */
object PathBenchmarkAutoDriver {

    /** Mirrors the chat messages into the client log so scripted runs stay observable headlessly. */
    private val LOG = LogManager.getLogger("PathbenchAuto")

    private enum class Phase {
        TELEPORT_TO_ORIGIN,
        WAIT_GROUNDED,
        SEND_SETUP,
        SETTLE_SETUP,
        RUNNING,
        DONE
    }

    /** Commands between measured attempts are spaced out so the server applies them in order. */
    private const val COMMAND_SPACING_TICKS = 2

    /** Ticks to let the server apply the setup commands before verifying them. */
    private const val SETUP_SETTLE_TICKS = 30

    /** Consecutive grounded ticks before the setup is sent from the origin. */
    private const val GROUNDED_TICKS_REQUIRED = 15

    /** How often a failed setup verification is retried before the scenario is skipped. */
    private const val MAX_SETUP_ATTEMPTS = 3

    /** Upper bound for the setup phases; a stuck setup skips its scenario instead of hanging. */
    private const val MAX_SETUP_PHASE_TICKS = 1200

    /** Refills hunger outside a measured attempt (applied between attempts only). */
    private const val REFILL_COMMAND = "effect give @s minecraft:saturation 1 0 true"

    private val runner get() = PathBenchmarkRunner

    private var initialized = false
    private var repeats = 1
    private var grimFileConfigured = false
    private var connectAttempted = false

    private val queue = ArrayDeque<BenchmarkScenario>()
    private var phase = Phase.TELEPORT_TO_ORIGIN
    private var currentScenario: BenchmarkScenario? = null
    private var setupCommands: List<String> = emptyList()
    private var setupIndex = 0
    private var setupAttempts = 0
    private var phaseTicks = 0
    private var groundedTicks = 0
    private var commandCooldownTicks = 0
    private var resetSentForCurrentAwait = false

    /**
     * Registers the driver listener when `vendetta.pathbench.auto` (or its
     * environment equivalent) names scenarios. Called once from
     * [PathBenchmarkRunner]'s initialization; inert when unconfigured.
     */
    fun initialize() {
        if (initialized) return
        initialized = true

        val scenarios = PathBenchmarkAutoPlan.scenarioIds(
            PathBenchmarkAutoPlan.configuredValue(
                PathBenchmarkAutoPlan.PROPERTY_AUTO,
                PathBenchmarkAutoPlan.ENV_AUTO
            )
        )
        if (scenarios.isEmpty()) return

        repeats = PathBenchmarkAutoPlan.repeatCount(
            PathBenchmarkAutoPlan.configuredValue(
                PathBenchmarkAutoPlan.PROPERTY_REPEATS,
                PathBenchmarkAutoPlan.ENV_REPEATS
            )
        )
        queue.addAll(scenarios)

        listen<TickEvent.Pre>(alwaysListen = true) { onTick() }
        // Safe listeners only fire in a world; the connect attempt needs a
        // tick callback on the title screen too, before any world exists.
        listenUnsafe<TickEvent.Pre>(alwaysListen = true) {
            if (mc.player == null || mc.world == null) connectToTestServerOnce()
        }
        LOG.info(
            "Pathbench auto-run enabled: scenarios=${scenarios.map { it.id }} repeats=$repeats; " +
                "waiting to enter a world"
        )
        info(
            "Pathbench auto-run enabled: scenarios=${scenarios.map { it.id }} repeats=$repeats; " +
                "waiting to enter a world"
        )
    }

    private fun onTick() {
        val player = mc.player
        val world = mc.world
        if (player == null || world == null) {
            connectToTestServerOnce()
            return
        }

        if (mc.currentScreen is DeathScreen) {
            mc.networkHandler?.sendPacket(
                ClientStatusC2SPacket(ClientStatusC2SPacket.Mode.PERFORM_RESPAWN)
            )
            mc.setScreen(null)
            return
        }

        configureGrimFileOnce()

        phaseTicks++
        when (phase) {
            Phase.TELEPORT_TO_ORIGIN -> {
                if (currentScenario == null && !advanceToNextScenario()) {
                    phase = Phase.DONE
                    return
                }
                sendCommand("tp @s 0 ~ 0")
                groundedTicks = 0
                enterPhase(Phase.WAIT_GROUNDED)
            }

            Phase.WAIT_GROUNDED -> {
                groundedTicks = if (player.isOnGround) groundedTicks + 1 else 0
                if (groundedTicks >= GROUNDED_TICKS_REQUIRED) {
                    beginSetup()
                } else if (phaseTicks > MAX_SETUP_PHASE_TICKS) {
                    skipScenario("player never settled at the origin")
                }
            }

            Phase.SEND_SETUP -> {
                if (commandCooldownTicks > 0) {
                    commandCooldownTicks--
                    return
                }
                if (setupIndex >= setupCommands.size) {
                    enterPhase(Phase.SETTLE_SETUP)
                    return
                }
                sendCommand(setupCommands[setupIndex])
                setupIndex++
                commandCooldownTicks = COMMAND_SPACING_TICKS
            }

            Phase.SETTLE_SETUP -> {
                if (phaseTicks < SETUP_SETTLE_TICKS) return
                val below = player.blockPos.down()
                if (world.getBlockState(below).isOf(Blocks.STONE)) {
                    startCurrentScenario()
                } else if (setupAttempts < MAX_SETUP_ATTEMPTS) {
                    setupAttempts++
                    LOG.error(
                        "Auto-run setup for '${currentScenario?.id}' did not land " +
                            "(no stone below the player); retry $setupAttempts/$MAX_SETUP_ATTEMPTS"
                    )
                    logError(
                        "Auto-run setup for '${currentScenario?.id}' did not land " +
                            "(no stone below the player); retry $setupAttempts/$MAX_SETUP_ATTEMPTS"
                    )
                    beginSetup()
                } else {
                    skipScenario("setup verification failed after $MAX_SETUP_ATTEMPTS attempts")
                }
            }

            Phase.RUNNING -> stepRunning()
            Phase.DONE -> Unit
        }
    }

    private fun stepRunning() {
        val scenario = currentScenario ?: return
        val state = runner.activeSessionState

        if (state == null) {
            LOG.info("Auto-run scenario '${scenario.id}' finished; moving on")
            info("Auto-run scenario '${scenario.id}' finished; moving on")
            currentScenario = null
            enterPhase(Phase.TELEPORT_TO_ORIGIN)
            return
        }

        // Safety bound: a session always ends by its own timeouts, but never
        // let the driver wait on one forever.
        val budgetTicks = scenario.timeoutTicks * repeats + MAX_SETUP_PHASE_TICKS
        if (phaseTicks > budgetTicks) {
            logError("Auto-run scenario '${scenario.id}' exceeded its tick budget; stopping it")
            runner.stop()
            return
        }

        if (state == BenchmarkSessionState.AWAITING_RESET) {
            val anchor = runner.activeStartPosition ?: return
            val player = mc.player ?: return
            if (!resetSentForCurrentAwait && player.blockPos != anchor) {
                resetSentForCurrentAwait = true
                sendCommand(REFILL_COMMAND)
                sendCommand("tp @s ${anchor.x} ${anchor.y} ${anchor.z}")
            }
        } else {
            resetSentForCurrentAwait = false
        }
    }

    private fun beginSetup() {
        val scenario = currentScenario ?: return
        setupCommands = PathBenchmarkAutoPlan.setupCommands(scenario)
        setupIndex = 0
        commandCooldownTicks = 0
        enterPhase(Phase.SEND_SETUP)
    }

    private fun startCurrentScenario() {
        val scenario = currentScenario ?: return
        sendCommand(REFILL_COMMAND)
        // The expected candidate is derived from the active adapter, so
        // the same driver measures whichever backend is active and
        // labels its reports truthfully.
        val started = runner.startScenario(
            scenario,
            repeats,
            expectedBackendId = benchmarkCandidateId(PathfindingBackend.active)
        )
        if (!started) {
            skipScenario("the runner refused to start it (see the error above)")
            return
        }
        resetSentForCurrentAwait = false
        LOG.info("Auto-run started scenario '${scenario.id}' repeats=$repeats")
        enterPhase(Phase.RUNNING)
    }

    private fun skipScenario(reason: String) {
        LOG.error("Auto-run skipping scenario '${currentScenario?.id}': $reason (no results recorded)")
        logError("Auto-run skipping scenario '${currentScenario?.id}': $reason (no results recorded)")
        currentScenario = null
        enterPhase(Phase.TELEPORT_TO_ORIGIN)
    }

    /** Moves the queue head into [currentScenario]; false when no scenario remains. */
    private fun advanceToNextScenario(): Boolean {
        val next = queue.removeFirstOrNull() ?: run {
            LOG.info("Pathbench auto-run finished: every queued scenario was processed")
            info("Pathbench auto-run finished: every queued scenario was processed")
            return false
        }
        currentScenario = next
        setupAttempts = 0
        LOG.info("Auto-run next scenario: ${next.id} (${next.title}) repeats=$repeats")
        info("Auto-run next scenario: ${next.id} (${next.title}) repeats=$repeats")
        return true
    }

    private fun enterPhase(next: Phase) {
        phase = next
        phaseTicks = 0
    }

    /**
     * Connects to the configured test server once from the title screen, so
     * a scripted client needs no GUI interaction to reach its world.
     */
    private fun connectToTestServerOnce() {
        if (connectAttempted) return
        if (mc.currentScreen is ConnectScreen) return
        val server = PathBenchmarkAutoPlan.configuredValue(
            PathBenchmarkAutoPlan.PROPERTY_SERVER,
            PathBenchmarkAutoPlan.ENV_SERVER
        ) ?: return
        val address = ServerAddress.parse(server) ?: run {
            logError("Auto-run server address '$server' does not parse; not connecting")
            connectAttempted = true
            return
        }
        connectAttempted = true
        val info = ServerInfo("Vendetta pathbench", server, ServerInfo.ServerType.OTHER)
        LOG.info("Auto-run connecting to test server $server")
        info("Auto-run connecting to test server $server")
        ConnectScreen.connect(mc.currentScreen, mc, address, info, false, null)
    }

    private fun configureGrimFileOnce() {
        if (grimFileConfigured) return
        grimFileConfigured = true
        val path = PathBenchmarkAutoPlan.configuredValue(
            PathBenchmarkAutoPlan.PROPERTY_GRIMFILE,
            PathBenchmarkAutoPlan.ENV_GRIMFILE
        )
        if (!path.isNullOrBlank()) {
            runner.setGrimFile(path)
        }
    }

    private fun sendCommand(command: String) {
        mc.networkHandler?.sendChatCommand(command)
    }
}
