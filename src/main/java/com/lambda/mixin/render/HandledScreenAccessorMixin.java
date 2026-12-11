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

package com.lambda.mixin.render;

import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Set;

/**
 * Accessors used by the native MouseTweaks module to find the slot under the
 * mouse, perform clicks through the screen's own vanilla slot-click path,
 * and suppress the vanilla quick-craft drag (cancelNextRelease plus
 * cursorDragging) while a tweak handles an RMB drag. Adapted from
 * MouseTweaks' AbstractContainerScreenAccessor (BSD-3-Clause; see
 * MouseTweaksDragLogic.kt for the full notice).
 */
@Mixin(HandledScreen.class)
public interface HandledScreenAccessorMixin {
    @Invoker("getSlotAt")
    Slot invokeGetSlotAt(double x, double y);

    @Invoker("onMouseClick")
    void invokeOnMouseClick(Slot slot, int slotId, int button, SlotActionType actionType);

    @Accessor("cursorDragging")
    void setCursorDragging(boolean value);

    @Accessor("cancelNextRelease")
    void setCancelNextRelease(boolean value);

    @Accessor("cursorDragSlots")
    Set<Slot> getCursorDragSlots();
}
