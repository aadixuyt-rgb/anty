package pl.adixuyt.hotbarrestore;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public final class HotbarRestoreClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        // Always enabled. There is intentionally no toggle or configuration screen.
        ClientTickEvents.END_CLIENT_TICK.register(HotbarRestoreController::tick);
    }
}
