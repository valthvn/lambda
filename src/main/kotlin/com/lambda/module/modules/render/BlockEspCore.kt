/*
 * Copyright 2026 Lambda
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.lambda.module.modules.render

import java.awt.Color

/**
 * Per-block color logic for Block ESP, extracted headlessly from the module
 * so the encoding, resolution, and selection contract is testable without
 * a client. The chunk-grouped rendering itself is delegated to the shared
 * chunked renderer (the same seam Search uses); this object only decides
 * which blocks are highlighted and in which colors.
 *
 * Colors are persisted as one string entry per block,
 * `<block registry id>=<r>,<g>,<b>,<a>` (for example
 * `minecraft:chest=255,0,0,128`), mirroring the string encoding
 * [Color] itself uses in configuration files. Entries that do not decode
 * are skipped everywhere instead of crashing later runs: a hand-edited or
 * damaged entry must never take highlighting down with it.
 *
 * Block identity at this seam is the registry id string, so the logic
 * stays free of registry bootstrap. A block's own color is its line
 * color; its fill reuses that color's RGB with the default fill color's
 * alpha, so a per-block color reads as one block color in both passes
 * while the default fill/line alphas keep governing translucency. Blocks
 * without an entry resolve to the default colors unchanged. When a block
 * somehow has several entries, the first one wins.
 */
object BlockEspColors {

    /** One decoded per-block color entry. */
    data class BlockColor(val blockId: String, val color: Color)

    /** The fill and line colors one highlighted block is drawn with. */
    data class ResolvedColors(val fill: Color, val line: Color)

    /** Whether [block] is one of the configured blocks to highlight. */
    fun <T> isHighlighted(block: T, configured: Collection<T>): Boolean =
        block in configured

    /**
     * Resolves the colors [blockId] is drawn with: its own entry when it
     * has one (see the object documentation for how fill is derived),
     * otherwise [defaultFill] and [defaultLine] unchanged.
     */
    fun resolve(blockId: String, entries: Collection<String>, defaultFill: Color, defaultLine: Color): ResolvedColors {
        val own = entries.firstNotNullOfOrNull { decode(it)?.takeIf { entry -> entry.blockId == blockId }?.color }
            ?: return ResolvedColors(defaultFill, defaultLine)
        return ResolvedColors(
            fill = Color(own.red, own.green, own.blue, defaultFill.alpha),
            line = own
        )
    }

    /** The persisted form of one block's own color. */
    fun encode(blockId: String, color: Color): String =
        "$blockId=${color.red},${color.green},${color.blue},${color.alpha}"

    /** Parses a persisted entry, or null when it is not a valid entry. */
    fun decode(value: String): BlockColor? {
        val parts = value.split("=", limit = 2)
        if (parts.size != 2) return null

        val blockId = parts[0]
        if (blockId.isBlank()) return null

        val channels = parts[1].split(",")
        if (channels.size != 4) return null

        val values = channels.map { it.toIntOrNull() ?: return null }
        if (values.any { it !in 0..255 }) return null

        return BlockColor(blockId, Color(values[0], values[1], values[2], values[3]))
    }

    /**
     * Adds [blockId]'s own color entry, keeping any existing entry for
     * the block: selecting a block must never silently reset a color the
     * player already picked for it. Returns [entries] unchanged when the
     * block already has an entry.
     */
    fun withBlockColor(entries: Collection<String>, blockId: String, color: Color): List<String> =
        if (entries.any { decode(it)?.blockId == blockId }) entries.toList()
        else entries + encode(blockId, color)

    /** Removes every color entry belonging to [blockId]. */
    fun withoutBlockColor(entries: Collection<String>, blockId: String): List<String> =
        entries.filter { decode(it)?.blockId != blockId }
}
