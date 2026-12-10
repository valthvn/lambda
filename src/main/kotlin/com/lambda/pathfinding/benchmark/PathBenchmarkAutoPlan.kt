/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.pathfinding.benchmark

/**
 * The pure planning half of the harness's headless auto-run mode: parsing
 * the scenario queue and repeats the auto driver was configured with, and
 * expanding a scenario's documented setup into the server commands to send
 * when nobody is at the keyboard to run `;pathbench` by hand.
 *
 * Configuration comes from the `vendetta.pathbench.auto` system property
 * (or the `VENDETTA_PATHBENCH_AUTO` environment variable) naming the
 * scenarios to run in order, `vendetta.pathbench.repeats` for the attempt
 * count, and `vendetta.pathbench.grimfile` for the test-server log the
 * Grim tail reads. Without `vendetta.pathbench.auto` the harness behaves
 * exactly as before: manual `;pathbench` runs only.
 */
object PathBenchmarkAutoPlan {

    /** System property enabling headless auto-runs (comma separated scenario ids). */
    const val PROPERTY_AUTO = "vendetta.pathbench.auto"

    /** Environment variable enabling headless auto-runs. */
    const val ENV_AUTO = "VENDETTA_PATHBENCH_AUTO"

    /** System property / environment variable for the attempt repeats per scenario. */
    const val PROPERTY_REPEATS = "vendetta.pathbench.repeats"
    const val ENV_REPEATS = "VENDETTA_PATHBENCH_REPEATS"

    /** System property / environment variable for the Grim test-server log path. */
    const val PROPERTY_GRIMFILE = "vendetta.pathbench.grimfile"
    const val ENV_GRIMFILE = "VENDETTA_PATHBENCH_GRIMFILE"

    /** System property / environment variable for the test-server address to connect to. */
    const val PROPERTY_SERVER = "vendetta.pathbench.server"
    const val ENV_SERVER = "VENDETTA_PATHBENCH_SERVER"

    /**
     * The scenario queue named by [value]: comma separated scenario ids in
     * order, unknown and duplicate ids dropped. Empty when [value] names
     * nothing usable.
     */
    fun scenarioIds(value: String?): List<BenchmarkScenario> {
        if (value.isNullOrBlank()) return emptyList()
        val seen = mutableSetOf<String>()
        return value.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() && seen.add(it) }
            .mapNotNull { BenchmarkScenarios.byId(it) }
    }

    /** The repeat count named by [value], or [default] when unusable. */
    fun repeatCount(value: String?, default: Int = 1): Int {
        val parsed = value?.trim()?.toIntOrNull() ?: return default
        return if (parsed >= 1) parsed else default
    }

    /**
     * The server commands that build [scenario]'s setup when sent by the
     * player standing at the origin: the scenario's slash steps without the
     * slash, plus wearing the elytra the elytra scenario's setup hands out
     * (the documented setup says to equip it by hand).
     */
    fun setupCommands(scenario: BenchmarkScenario): List<String> {
        val commands = scenario.setupSteps
            .filter { it.startsWith("/") }
            .map { it.removePrefix("/") }
            .toMutableList()
        if (scenario.mode == BenchmarkMode.ELYTRA) {
            commands += "item replace entity @s armor.chest with minecraft:elytra 1"
        }
        return commands
    }

    /** The configured value of a property/environment pair, property first. */
    fun configuredValue(property: String, environment: String): String? =
        System.getProperty(property) ?: System.getenv(environment)
}
