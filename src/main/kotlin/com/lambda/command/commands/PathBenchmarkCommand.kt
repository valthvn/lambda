/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program. If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.command.commands

import com.lambda.brigadier.argument.integer
import com.lambda.brigadier.argument.literal
import com.lambda.brigadier.argument.string
import com.lambda.brigadier.argument.value
import com.lambda.brigadier.execute
import com.lambda.brigadier.optional
import com.lambda.brigadier.required
import com.lambda.command.LambdaCommand
import com.lambda.pathfinding.benchmark.BenchmarkScenarios
import com.lambda.pathfinding.benchmark.PathBenchmarkRunner
import com.lambda.util.CommunicationUtils.info
import com.lambda.util.extension.CommandBuilder
import net.minecraft.command.CommandSource.suggestMatching

/**
 * `;pathbench` — the repeatable Pathfinding Backend benchmark harness.
 *
 * Each scenario is defined once in [BenchmarkScenarios] and runs against
 * whichever Pathfinding Backend is active, unchanged; naming a backend
 * makes the run fail loudly when a different candidate is active instead
 * of measuring the wrong one. Reports (success rate, path validity,
 * packet rates from the outbound packet seam, CPU per tick, Grim flags)
 * are printed in chat and written to `lambda/path-bench/`.
 */
object PathBenchmarkCommand : LambdaCommand(
    name = "pathbench",
    usage = "pathbench <run <scenario> [repeats] [backend]|run-all [repeats] [backend]|next|stop|status|report|scenarios|scenario <id>|grim add <count>|grimfile <path|none>>",
    description = "Run repeatable Pathfinding Backend benchmark scenarios",
    examples = listOf(
        "pathbench scenarios",
        "pathbench run long-flat 3 baritone",
        "pathbench run elytra-goal",
        "pathbench stop"
    )
) {
    private val runner get() = PathBenchmarkRunner

    override fun CommandBuilder.create() {
        execute {
            this@PathBenchmarkCommand.info(runner.statusText())
        }

        required(literal("run")) {
            required(string("scenario")) { scenario ->
                suggests { _, builder ->
                    suggestMatching(BenchmarkScenarios.all.map { it.id }, builder)
                }
                execute {
                    startRun(scenario().value(), repeats = 1, backend = null)
                }

                optional(integer("repeats", 1, 100)) { repeats ->
                    execute {
                        startRun(scenario().value(), repeats?.invoke(this)?.value() ?: 1, backend = null)
                    }

                    optional(string("backend")) { backend ->
                        execute {
                            startRun(
                                scenario().value(),
                                repeats?.invoke(this)?.value() ?: 1,
                                backend?.invoke(this)?.value()
                            )
                        }
                    }
                }
            }
        }

        required(literal("run-all")) {
            execute {
                runner.startAll(repeats = 1, expectedBackendId = null)
            }

            optional(integer("repeats", 1, 100)) { repeats ->
                execute {
                    runner.startAll(repeats?.invoke(this)?.value() ?: 1, expectedBackendId = null)
                }

                optional(string("backend")) { backend ->
                    execute {
                        runner.startAll(
                            repeats?.invoke(this)?.value() ?: 1,
                            backend?.invoke(this)?.value()
                        )
                    }
                }
            }
        }

        required(literal("next")) {
            execute {
                runner.startNext()
            }
        }

        required(literal("stop")) {
            execute {
                runner.stop()
            }
        }

        required(literal("status")) {
            execute {
                this@PathBenchmarkCommand.info(runner.statusText())
            }
        }

        required(literal("report")) {
            execute {
                val report = runner.lastReport
                if (report == null) {
                    this@PathBenchmarkCommand.info("No benchmark report yet; finish a run first")
                } else {
                    this@PathBenchmarkCommand.info(report)
                }
            }
        }

        required(literal("scenarios")) {
            execute {
                this@PathBenchmarkCommand.info(
                    BenchmarkScenarios.all.joinToString("\n") { scenario ->
                        "${scenario.id} (${scenario.title}): mode=${scenario.mode} " +
                            "timeout=${scenario.timeoutTicks}t goals=${scenario.goalSpecs.size} " +
                            "repathInterval=${scenario.repathIntervalTicks}t"
                    }
                )
            }
        }

        required(literal("scenario")) {
            required(string("id")) { id ->
                suggests { _, builder ->
                    suggestMatching(BenchmarkScenarios.all.map { it.id }, builder)
                }
                execute {
                    val scenario = BenchmarkScenarios.byId(id().value())
                    if (scenario == null) {
                        this@PathBenchmarkCommand.info(
                            "Unknown scenario '${id().value()}'. Known: " +
                                BenchmarkScenarios.all.joinToString(", ") { it.id }
                        )
                    } else {
                        this@PathBenchmarkCommand.info(
                            "${scenario.id} (${scenario.title})\n${scenario.description}\n" +
                                "Setup (run from the origin, see pathbench run):\n" +
                                scenario.setupSteps.joinToString("\n")
                        )
                    }
                }
            }
        }

        required(literal("grim")) {
            required(literal("add")) {
                required(integer("count", 1, 100_000)) { count ->
                    execute {
                        runner.addGrimFlags(count().value())
                    }
                }
            }
        }

        required(literal("grimfile")) {
            required(string("path")) { path ->
                execute {
                    val value = path().value()
                    runner.setGrimFile(if (value == "none") null else value)
                }
            }
        }
    }

    private fun startRun(scenarioId: String, repeats: Int, backend: String?) {
        val scenario = BenchmarkScenarios.byId(scenarioId)
        if (scenario == null) {
            info(
                "Unknown scenario '$scenarioId'. Known: " +
                    BenchmarkScenarios.all.joinToString(", ") { it.id }
            )
            return
        }
        runner.startScenario(scenario, repeats, backend)
    }
}
