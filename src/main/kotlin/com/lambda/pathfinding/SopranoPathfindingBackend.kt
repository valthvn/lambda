/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.pathfinding

import baritone.api.BaritoneAPI
import com.lambda.util.CommunicationUtils.info
import org.apache.logging.log4j.LogManager

/**
 * The Soprano implementation of the [PathfindingBackend] interface,
 * measured against the Baritone-API adapter for ticket 20.
 *
 * Soprano is a drop-in Baritone replacement: it ships the same
 * `baritone.api` surface, so pathing, goals, state and cancellation are
 * delegated unchanged to [BaritonePathfindingBackend] over that API. The
 * adapter differences are Soprano-only settings, applied once for the
 * measurement:
 *
 * - `guiKeyEnabled=false`: Soprano ships a ClickGUI bound to right shift
 *   (and a `#gui` chat command). The key is disabled here for measurement
 *   parity with Baritone, which has no such GUI. The `#gui` command
 *   remains; removing the GUI entirely is the headless step (ticket 22)
 *   if Soprano wins ADR-0001.
 * - `elytraTermsAccepted=true`: measurement only. In Soprano 1.2.0 this
 *   setting only suppresses the `#elytra` command's gatekeep message;
 *   the API elytra path does not check it. Whether shipping elytra
 *   travel requires a terms decision is part of that headless step.
 *
 * The elytra gate outcome (`elytraProcess.isLoaded`) is logged when the
 * measurement configuration is applied, as a measured result rather
 * than a footnote. In Soprano 1.2.0 `isLoaded()` reports whether the
 * (pure-Java ported) elytra pathfinder is usable on this platform.
 */
internal object SopranoPathfindingBackend : PathfindingBackend by BaritonePathfindingBackend {

    private val LOG = LogManager.getLogger("SopranoBackend")

    private val measurementConfigured by lazy { configureForMeasurement() }

    override val isAvailable: Boolean
        get() {
            measurementConfigured
            return BaritonePathfindingBackend.isAvailable
        }

    override fun setGoalAndPath(goal: PathfindingGoal, owner: Any?) {
        measurementConfigured
        BaritonePathfindingBackend.setGoalAndPath(goal, owner)
    }

    override fun setGoalAndElytraPath(goal: PathfindingGoal) {
        measurementConfigured
        BaritonePathfindingBackend.setGoalAndElytraPath(goal)
    }

    /**
     * Applies the Soprano measurement settings and logs the elytra gate.
     * Returns true when the settings were applied.
     */
    private fun configureForMeasurement(): Boolean {
        val applied = runCatching {
            val settings = BaritoneAPI.getSettings()
            settings.guiKeyEnabled.value = false
            settings.elytraTermsAccepted.value = true
            settings.elytraTermsAccepted.value
        }.getOrDefault(false)

        val elytraLoaded = runCatching {
            BaritoneAPI.getProvider().primaryBaritone.elytraProcess.isLoaded
        }.getOrNull()

        val message =
            "Soprano measurement config: guiKeyEnabled=false (right-shift ClickGUI disabled for " +
                "measurement parity; #gui remains - headless removal is ticket 22 if Soprano wins), " +
                "elytraTermsAccepted=$applied (measurement only; API pathTo does not gate on it), " +
                "elytraProcess.isLoaded=$elytraLoaded"
        LOG.info(message)
        info(message)
        return applied
    }
}
