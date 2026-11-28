package com.adixu.hotbarrestore;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.screen.slot.SlotActionType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class HotbarClickMixin {
    @Unique
    private List<ItemStack> hotbarRestore$before = List.of();

    @Inject(method = "clickSlot", at = @At("HEAD"))
    private void hotbarRestore$captureBefore(int syncId, int slotId, int button,
                                             SlotActionType actionType, PlayerEntity player,
                                             CallbackInfo ci) {
        hotbarRestore$before = HotbarRestoreClient.beforeSlotClick(player);
    }

    @Inject(method = "clickSlot", at = @At("TAIL"))
    private void hotbarRestore$detectAfter(int syncId, int slotId, int button,
                                           SlotActionType actionType, PlayerEntity player,
                                           CallbackInfo ci) {
        HotbarRestoreClient.afterSlotClick(player, hotbarRestore$before);
        hotbarRestore$before = List.of();
    }
}
