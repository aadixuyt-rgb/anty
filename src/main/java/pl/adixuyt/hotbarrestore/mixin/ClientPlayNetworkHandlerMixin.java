package pl.adixuyt.hotbarrestore.mixin;

import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.InventoryS2CPacket;
import net.minecraft.network.packet.s2c.play.ScreenHandlerSlotUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.SetCursorItemS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pl.adixuyt.hotbarrestore.HotbarRestoreController;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class ClientPlayNetworkHandlerMixin {
    @Inject(method = "onScreenHandlerSlotUpdate", at = @At("TAIL"))
    private void hotbarrestore$onSlotUpdate(ScreenHandlerSlotUpdateS2CPacket packet, CallbackInfo ci) {
        HotbarRestoreController.onSlotUpdate(packet);
    }

    @Inject(method = "onInventory", at = @At("TAIL"))
    private void hotbarrestore$onInventory(InventoryS2CPacket packet, CallbackInfo ci) {
        HotbarRestoreController.onInventoryUpdate(packet);
    }

    @Inject(method = "onSetCursorItem", at = @At("TAIL"))
    private void hotbarrestore$onCursorUpdate(SetCursorItemS2CPacket packet, CallbackInfo ci) {
        HotbarRestoreController.onCursorUpdate();
    }
}
