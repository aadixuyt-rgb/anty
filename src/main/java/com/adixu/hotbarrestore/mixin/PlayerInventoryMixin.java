package com.adixu.hotbarrestore.mixin;

import com.adixu.hotbarrestore.HotbarRestoreClient;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerInventory.class)
public abstract class PlayerInventoryMixin {
    @Inject(method = "setStack", at = @At("TAIL"))
    private void hotbarRestore$afterLocalStackChange(int slot, ItemStack stack, CallbackInfo ci) {
        HotbarRestoreClient.onLocalInventoryStackUpdate(slot);
    }
}
