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
 *
 * Native MouseTweaks drag handling, adapted from MouseTweaks by Ivan
 * Molodetskikh (BSD-3-Clause); see MouseTweaksDragLogic.kt for the full
 * license notice, which is retained with the ported drag logic.
 */

package com.lambda.module.modules.player

import com.lambda.Lambda.mc
import com.lambda.config.settings.comparable.boolSetting
import com.lambda.mixin.render.HandledScreenAccessorMixin
import com.lambda.module.Module
import com.lambda.module.ModuleTag
import com.lambda.network.OutboundPacketCounter
import net.minecraft.client.gui.screen.Screen
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen
import net.minecraft.client.gui.screen.ingame.HandledScreen
import net.minecraft.client.util.InputUtil
import net.minecraft.entity.player.PlayerInventory
import net.minecraft.item.BundleItem
import net.minecraft.item.ItemStack
import net.minecraft.screen.slot.CrafterOutputSlot
import net.minecraft.screen.slot.CraftingResultSlot
import net.minecraft.screen.slot.FurnaceOutputSlot
import net.minecraft.screen.slot.Slot
import net.minecraft.screen.slot.SlotActionType
import net.minecraft.screen.slot.TradeOutputSlot
import org.lwjgl.glfw.GLFW

/** Bucket drag clicks are attributed to in the Packet Budget counter; must match the module name below. */
private const val MODULE_NAME = "MouseTweaks"

/**
 * Native MouseTweaks core drags in standard container screens, with no
 * external mod at runtime: right-drag distributes the cursor stack one per
 * entered slot, left-drag with an item merges into entered compatible slots
 * (shift variant quick-moves them), and shift-left-drag without an item
 * quick-moves each entered slot. Every click goes through the vanilla
 * slot-click path and is attributed to this module in the Packet Budget
 * counter (packet coalescing within a tick is a later refinement; this port
 * emits at most the reference's one click per entered slot, two for a merge).
 *
 * The mouse entry points are invoked from HandledScreenMixin; the drag
 * decisions themselves live in [MouseTweaksDragLogic] so they stay headlessly
 * testable.
 */
@Suppress("unused")
object MouseTweaks : Module(
	name = MODULE_NAME,
	description = "MouseTweaks drags: right-drag distribute, left-drag merge, shift-drag quick-move.",
	tag = ModuleTag.PLAYER,
	enabledByDefault = true,
) {
	private val rmbTweak by boolSetting(
		"RMB Tweak",
		true,
		description = "Right-drag distributes the cursor stack one per entered slot.",
	)
	private val lmbTweakWithItem by boolSetting(
		"LMB Tweak With Item",
		true,
		description = "Left-drag with an item merges into entered compatible slots; with shift it quick-moves them.",
	)
	private val lmbTweakWithoutItem by boolSetting(
		"LMB Tweak Without Item",
		true,
		description = "Shift-left-drag without an item quick-moves each entered slot.",
	)

	private val dragLogic = MouseTweaksDragLogic()
	private var trackedScreen: Screen? = null

	init {
		onDisable {
			resetDrag()
		}
	}

	/** Mouse press inside a container screen; runs before vanilla handles it. */
	fun handleMouseClicked(screen: Screen, x: Double, y: Double, buttonId: Int) {
		if (!isEnabled) return resetDrag()
		val handled = screen as? HandledScreen<*> ?: return
		val accessor = handled as? HandledScreenAccessorMixin ?: return
		val button = MouseTweaksButton.entries.firstOrNull { it.value == buttonId } ?: return
		val cursorStack = handled.screenHandler.cursorStack

		syncScreen(screen)
		val slot = accessor.invokeGetSlotAt(x, y)
		dragLogic.onMouseClicked(
			button = button,
			slot = slot?.let { snapshot(screen, it, cursorStack) },
			cursor = cursorSnapshot(cursorStack),
			settings = currentSettings(),
		)
	}

	/** Mouse drag inside a container screen; runs before vanilla collects its quick-craft slots. */
	fun handleMouseDragged(screen: Screen, x: Double, y: Double, buttonId: Int) {
		if (!isEnabled) return resetDrag()
		val handled = screen as? HandledScreen<*> ?: return
		val accessor = handled as? HandledScreenAccessorMixin ?: return
		val button = MouseTweaksButton.entries.firstOrNull { it.value == buttonId } ?: return
		val cursorStack = handled.screenHandler.cursorStack

		syncScreen(screen)
		val entered = accessor.invokeGetSlotAt(x, y)
		val result = dragLogic.onMouseDragged(
			button = button,
			enteredSlot = entered?.let { snapshot(screen, it, cursorStack) },
			cursor = cursorSnapshot(cursorStack),
			shiftDown = isShiftDown(),
			settings = currentSettings(),
		)
		executeClicks(handled, accessor, result)
	}

	/** Mouse release inside a container screen. */
	fun handleMouseReleased(screen: Screen, buttonId: Int) {
		if (!isEnabled) return resetDrag()
		val button = MouseTweaksButton.entries.firstOrNull { it.value == buttonId } ?: return

		syncScreen(screen)
		dragLogic.onMouseReleased(button)
	}

	private fun executeClicks(
		handled: HandledScreen<*>,
		accessor: HandledScreenAccessorMixin,
		result: MouseTweaksDragResult,
	) {
		// Suppress the vanilla quick-craft drag before clicking, exactly like
		// the reference: cancel the release and drop the collected drag slots
		// so the release cannot re-send the distributed items a second time.
		if (result.suppressVanillaDrag) {
			accessor.setCancelNextRelease(true)
			accessor.setCursorDragging(false)
			accessor.cursorDragSlots.clear()
		}
		if (result.clicks.isEmpty()) return

		val slots = handled.screenHandler.slots
		for (click in result.clicks) {
			val slot = slots.getOrNull(click.slotId)?.takeIf { it.id == click.slotId } ?: continue
			repeat(click.times) {
				val action = if (click.quickMove) SlotActionType.QUICK_MOVE else SlotActionType.PICKUP
				accessor.invokeOnMouseClick(slot, slot.id, click.button.value, action)
				recordDragPacket()
			}
		}
	}

	/**
	 * Attributes one issued drag click to this module. The click travels the
	 * vanilla packet flow, which already counts it globally (and under the
	 * module of an active Packet Budget measurement); recording it here too
	 * reports it per module, except when that measurement already is this
	 * module, so a click is never counted twice in the MouseTweaks bucket.
	 */
	private fun recordDragPacket() {
		val counter = OutboundPacketCounter.shared
		if (counter.activeModule != MODULE_NAME) counter.record(MODULE_NAME)
	}

	private fun currentSettings() = MouseTweaksSettings(
		rmbEnabled = rmbTweak,
		lmbWithItemEnabled = lmbTweakWithItem,
		lmbWithoutItemEnabled = lmbTweakWithoutItem,
	)

	private fun cursorSnapshot(stack: ItemStack) = MouseTweaksCursor(
		isEmpty = stack.isEmpty,
		count = stack.count,
		maxCount = stack.maxCount,
		isBundle = stack.item is BundleItem,
	)

	private fun snapshot(screen: Screen, slot: Slot, cursorStack: ItemStack): MouseTweaksSlot {
		val stack = slot.stack
		return MouseTweaksSlot(
			slotId = slot.id,
			stackEmpty = stack.isEmpty,
			stackCount = stack.count,
			stackMaxCount = slot.getMaxItemCount(stack),
			// The reference's crafting outputs, plus the crafter output slot in 1.21.11.
			isCraftingOutput = slot is CraftingResultSlot
				|| slot is FurnaceOutputSlot
				|| slot is TradeOutputSlot
				|| slot is CrafterOutputSlot,
			stacksCompatibleWithCursor = stack.isEmpty
				|| cursorStack.isEmpty
				|| ItemStack.areEqual(stack, cursorStack),
			ignored = isIgnored(screen, slot),
		)
	}

	/** Creative palette slots are ignored, as in the reference creative handler. */
	private fun isIgnored(screen: Screen, slot: Slot): Boolean =
		screen is CreativeInventoryScreen && slot.inventory !is PlayerInventory

	private fun isShiftDown(): Boolean =
		InputUtil.isKeyPressed(mc.window, GLFW.GLFW_KEY_LEFT_SHIFT)
			|| InputUtil.isKeyPressed(mc.window, GLFW.GLFW_KEY_RIGHT_SHIFT)

	private fun syncScreen(screen: Screen) {
		if (screen !== trackedScreen) {
			trackedScreen = screen
			dragLogic.reset()
		}
	}

	private fun resetDrag() {
		trackedScreen = null
		dragLogic.reset()
	}
}
