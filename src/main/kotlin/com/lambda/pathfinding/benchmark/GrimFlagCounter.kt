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

/**
 * Counts Grim flags in local test-server log lines.
 *
 * A line counts as a flag when it mentions Grim (including GrimAC) and a
 * failure word, matching the alert lines a GrimAC test server writes to its
 * console, e.g. `[GrimAC] Steve failed Simulation x1.2`.
 */
object GrimFlagCounter {

    private val failureWords = listOf("fail", "violation", "alert", "flagged")

    /** Whether [line] reports a Grim check failure. */
    fun isFlagLine(line: String): Boolean {
        val lower = line.lowercase()
        return "grim" in lower && failureWords.any { it in lower }
    }

    /** How many of [lines] report a Grim check failure. */
    fun countFlags(lines: Iterable<String>): Int = lines.count { isFlagLine(it) }
}
