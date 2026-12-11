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

import com.lambda.interaction.tools.PlayerDeepSwap;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Deep Swap HUD masking: inside {@code renderHotbar} only, a staged slot
 * renders the displaced stack parked in the tool's home slot instead of
 * the staged tool, so the hotbar never visibly swaps while the server
 * mines with the staged item. The client-selected slot is never masked
 * (it always shows the real stack; staging never targets it, so the
 * rendered hand stays with the player's own selection). Behavioral port
 * of the BepHax staged-slot HUD masking (dekrom, meeerkat, contributors;
 * ADR-0004 attribution) into Lambda's mixin style.
 */
@Mixin(InGameHud.class)
public class InGameHudHotbarMaskMixin {
    @Redirect(
        method = "renderHotbar",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/entity/player/PlayerInventory;getStack(I)Lnet/minecraft/item/ItemStack;"
        )
    )
    private ItemStack lambda$maskedHotbarStack(PlayerInventory inventory, int slot) {
        ItemStack masked = PlayerDeepSwap.INSTANCE.maskedStackForHud(inventory, slot);
        return masked != null ? masked : inventory.getStack(slot);
    }
}
