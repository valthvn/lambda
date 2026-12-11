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
import com.lambda.config.settings.comparable.enumSetting
import com.lambda.config.settings.numeric.intSetting
import com.lambda.event.events.TickEvent
import com.lambda.event.listener.SafeListener.Companion.listen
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
 * Native MouseTweaks in standard container screens, with no external mod at
 * runtime: right-drag distributes the cursor stack one per entered slot,
 * left-drag with an item merges into entered compatible slots (shift variant
 * quick-moves them), shift-left-drag without an item quick-moves each entered
 * slot, and the mouse wheel over a slot pushes items out of it into matching
 * slots or pulls matching items into it (bundles excluded, search order and
 * scroll scaling configurable as in the reference). Custom screens opt out
 * with the [MouseTweaksIgnore] / [MouseTweaksDisableWheelTweak] annotations.
 *
 * Every click goes through the vanilla slot-click path and is attributed to
 * this module in the Packet Budget counter. Deviation from upstream: clicks
 * are coalesced per tick under the module's Packet Budget ([maxClicksPerTick])
 * through [MouseTweaksClickQueue] instead of one click per entered slot,
 * without dropping the final item movement of a gesture.
 *
 * The mouse entry points are invoked from HandledScreenMixin; the drag and
 * wheel decisions live in [MouseTweaksDragLogic] / [MouseTweaksWheelLogic] so
 * they stay headlessly testable.
 */
@Suppress("unused")
object MouseTweaks : Module(
	name = MODULE_NAME,
	description = "MouseTweaks drags and wheel push/pull, coalesced per tick within a Packet Budget.",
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
	private val wheelTweak by boolSetting(
		"Wheel Tweak",
		true,
		description = "Scroll over a slot to push its items out or pull matching items in.",
	)
	private val wheelSearchOrder by enumSetting(
		"Wheel Search Order",
		MouseTweaksWheelSearchOrder.LAST_TO_FIRST,
		description = "Order matching pull slots are searched in.",
	)
	private val scrollScaling by enumSetting(
		"Scroll Scaling",
		MouseTweaksScrollScaling.PROPORTIONAL,
		description = "Proportional moves one item per wheel notch; Always One moves one item per scroll event.",
	)
	private val maxClicksPerTick by intSetting(
		"Max Clicks Per Tick",
		5,
		1..20,
		1,
		description = "Packet Budget for drag and wheel clicks: excess clicks are queued and sent on following ticks, never dropped while the screen stays open.",
	)

	private val dragLogic = MouseTweaksDragLogic()
	private val wheelLogic = MouseTweaksWheelLogic()
	private val clickQueue = MouseTweaksClickQueue()
	private var trackedScreen: Screen? = null

	init {
		onEnable {
			clickQueue.clear()
			clickQueue.advanceTick(maxClicksPerTick)
		}

		onDisable {
			resetDrag()
		}

		// Refill the Packet Budget allowance once per tick and send queued
		// clicks, so a long drag or a burst of wheel events cannot emit more
		// than the allowance in a single tick.
		listen<TickEvent.Pre> {
			clickQueue.advanceTick(maxClicksPerTick)
			drainQueue()
		}
	}

	/** Mouse press inside a container screen; runs before vanilla handles it. */
	fun handleMouseClicked(screen: Screen, x: Double, y: Double, buttonId: Int) {
		if (!isEnabled) return resetDrag()
		val handled = screen as? HandledScreen<*> ?: return
		if (isScreenIgnored(screen)) return resetDrag()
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
		if (isScreenIgnored(screen)) return resetDrag()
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
		if (isScreenIgnored(screen)) return resetDrag()
		val button = MouseTweaksButton.entries.firstOrNull { it.value == buttonId } ?: return

		syncScreen(screen)
		dragLogic.onMouseReleased(button)
		// Queued clicks keep draining on the following ticks after the
		// release, so the gesture's final item movement is not dropped.
		drainQueue()
	}

	/**
	 * Mouse wheel inside a container screen; runs before vanilla handles it.
	 * Returns whether the scroll was handled (and vanilla scrolling, such as
	 * bundle highlighting, should be cancelled).
	 */
	fun handleMouseScrolled(screen: Screen, x: Double, y: Double, verticalAmount: Double): Boolean {
		if (!isEnabled) {
			resetDrag()
			return false
		}
		val handled = screen as? HandledScreen<*> ?: return false
		if (isScreenIgnored(screen)) {
			resetDrag()
			return false
		}
		if (isWheelDisabled(screen) || !wheelTweak) return false
		val accessor = handled as? HandledScreenAccessorMixin ?: return false

		syncScreen(screen)
		val hovered = accessor.invokeGetSlotAt(x, y) ?: return false
		val cursorStack = handled.screenHandler.cursorStack
		val selectedStack = hovered.stack

		// Equality kinds group slots whose stacks are item-and-components equal.
		val representatives = mutableListOf<ItemStack>()
		fun kindOf(stack: ItemStack): Int {
			if (stack.isEmpty) return -1
			val existing = representatives.indexOfFirst { ItemStack.areEqual(it, stack) }
			if (existing >= 0) return existing
			representatives.add(stack)
			return representatives.lastIndex
		}

		val wheelSlots = handled.screenHandler.slots.map { slot ->
			val stack = slot.stack
			MouseTweaksWheelSlot(
				slotId = slot.id,
				stackCount = stack.count,
				stackMaxCount = if (stack.isEmpty) {
					slot.getMaxItemCount(selectedStack)
				} else {
					slot.getMaxItemCount(stack)
				},
				kind = kindOf(stack),
				isCraftingOutput = isCraftingOutputSlot(slot),
				ignored = isIgnored(screen, slot),
				inPlayerInventory = slot.inventory is PlayerInventory,
				isBundle = stack.item is BundleItem,
				acceptsSelectedStack = selectedStack.isEmpty || slot.canInsert(selectedStack),
				acceptsCursorStack = cursorStack.isEmpty || slot.canInsert(cursorStack),
			)
		}

		val result = wheelLogic.onMouseScrolled(
			slots = wheelSlots,
			hoveredSlotId = hovered.id,
			cursor = cursorSnapshot(cursorStack),
			cursorKind = kindOf(cursorStack),
			cursorCompatibleWithSelected = cursorStack.isEmpty
				|| selectedStack.isEmpty
				|| ItemStack.areEqual(selectedStack, cursorStack),
			scrollDelta = verticalAmount,
			settings = currentWheelSettings(),
		)
		if (result.clicks.isNotEmpty()) {
			clickQueue.enqueue(result.clicks)
			drainQueue()
		}
		return result.handled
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

		// Coalesce within the per-tick Packet Budget instead of emitting every
		// click now; the remainder drains on following ticks (see drainQueue).
		clickQueue.enqueue(result.clicks)
		drainQueue()
	}

	/**
	 * Sends queued clicks up to the current tick's remaining allowance through
	 * the vanilla slot-click path. Clicks whose screen is gone are dropped
	 * with the queue; right-click distribute clicks are re-checked against
	 * the live cursor so a click queued while the cursor still held items
	 * cannot pick up half a stack once the cursor has emptied.
	 */
	private fun drainQueue() {
		val handled = trackedScreen as? HandledScreen<*> ?: run {
			clickQueue.clear()
			return
		}
		if (mc.currentScreen !== handled) return resetDrag()
		val accessor = handled as? HandledScreenAccessorMixin ?: run {
			clickQueue.clear()
			return
		}

		val clicks = clickQueue.drain()
		if (clicks.isEmpty()) return

		val slots = handled.screenHandler.slots
		for (click in clicks) {
			val slot = slots.getOrNull(click.slotId)?.takeIf { it.id == click.slotId } ?: continue
			if (click.button == MouseTweaksButton.RIGHT && !click.quickMove) {
				if (handled.screenHandler.cursorStack.isEmpty) continue
				if (isCraftingOutputSlot(slot)) continue
			}
			val action = if (click.quickMove) SlotActionType.QUICK_MOVE else SlotActionType.PICKUP
			accessor.invokeOnMouseClick(slot, slot.id, click.button.value, action)
			recordDragPacket()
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

	private fun currentWheelSettings() = MouseTweaksWheelSettings(
		wheelEnabled = wheelTweak,
		searchOrder = wheelSearchOrder,
		scrollScaling = scrollScaling,
	)

	/** Custom screens opt out of all tweaks via the ignore annotation (see [MouseTweaksScreenPolicy]). */
	private fun isScreenIgnored(screen: Screen): Boolean =
		MouseTweaksScreenPolicy.isMouseTweaksDisabled(annotationNames(screen))

	/** Custom screens opt out of the wheel tweak alone via its annotation. */
	private fun isWheelDisabled(screen: Screen): Boolean =
		MouseTweaksScreenPolicy.isWheelTweakDisabled(annotationNames(screen))

	private fun annotationNames(screen: Screen): List<String> =
		screen.javaClass.annotations.mapNotNull { annotation ->
			runCatching { annotation.annotationClass.qualifiedName }.getOrNull()
		}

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
			isCraftingOutput = isCraftingOutputSlot(slot),
			stacksCompatibleWithCursor = stack.isEmpty
				|| cursorStack.isEmpty
				|| ItemStack.areEqual(stack, cursorStack),
			ignored = isIgnored(screen, slot),
		)
	}

	/** Creative palette slots are ignored, as in the reference creative handler. */
	private fun isIgnored(screen: Screen, slot: Slot): Boolean =
		screen is CreativeInventoryScreen && slot.inventory !is PlayerInventory

	// The reference's crafting outputs, plus the crafter output slot in 1.21.11.
	private fun isCraftingOutputSlot(slot: Slot): Boolean =
		slot is CraftingResultSlot
			|| slot is FurnaceOutputSlot
			|| slot is TradeOutputSlot
			|| slot is CrafterOutputSlot

	private fun isShiftDown(): Boolean =
		InputUtil.isKeyPressed(mc.window, GLFW.GLFW_KEY_LEFT_SHIFT)
			|| InputUtil.isKeyPressed(mc.window, GLFW.GLFW_KEY_RIGHT_SHIFT)

	private fun syncScreen(screen: Screen) {
		if (screen !== trackedScreen) {
			trackedScreen = screen
			dragLogic.reset()
			wheelLogic.reset()
			clickQueue.clear()
		}
	}

	private fun resetDrag() {
		trackedScreen = null
		dragLogic.reset()
		wheelLogic.reset()
		clickQueue.clear()
	}
}
