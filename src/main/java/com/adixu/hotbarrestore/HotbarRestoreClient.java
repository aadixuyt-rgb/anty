package com.adixu.hotbarrestore;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public final class HotbarRestoreClient implements ClientModInitializer {
    private static final int HOTBAR_START_SLOT_ID = 36;
    private static final int HOTBAR_SIZE = 9;
    private static final long WINDOW_MS = 1_000L;
    private static final int TRIGGER_SWAPS = 4;

    private static HotbarRestoreClient instance;

    private boolean restoring;
    private List<ItemStack> baseline = List.of();
    private final Deque<ChangeEvent> changes = new ArrayDeque<>();

    @Override
    public void onInitializeClient() {
        instance = this;
        // Always active: no GUI and no ON/OFF keybind.
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient client) {
        if (client.player == null || client.world == null) {
            reset();
            return;
        }

        pruneExpired(System.currentTimeMillis());
        if (changes.isEmpty()) {
            baseline = snapshot(client.player);
        } else {
            baseline = copy(changes.peekFirst().before);
        }
    }

    private void reset() {
        baseline = List.of();
        changes.clear();
    }

    private void pruneExpired(long now) {
        while (!changes.isEmpty() && now - changes.peekFirst().timestamp > WINDOW_MS) {
            changes.removeFirst();
        }
    }

    /**
     * Called by the mixin immediately before every client inventory slot action.
     * Snapshotting here avoids missing multiple changes between render ticks.
     */
    public static List<ItemStack> beforeSlotClick(PlayerEntity player) {
        HotbarRestoreClient mod = instance;
        if (mod == null || mod.restoring || player == null
                || MinecraftClient.getInstance().player != player) {
            return List.of();
        }
        return snapshot(player);
    }

    /**
     * Called by the mixin immediately after the client applies the slot action.
     * Only pure permutations of the nine hotbar stacks count. Moving an item
     * between inventory and hotbar, pickup/drop, stack splitting, etc. resets
     * the sequence instead of being mistaken for a hotbar rearrangement.
     */
    public static void afterSlotClick(PlayerEntity player, List<ItemStack> before) {
        HotbarRestoreClient mod = instance;
        if (mod == null || mod.restoring || player == null
                || MinecraftClient.getInstance().player != player || before == null || before.isEmpty()) {
            return;
        }

        List<ItemStack> after = snapshot(player);
        if (sameLayout(before, after)) return;

        long now = System.currentTimeMillis();
        mod.pruneExpired(now);

        if (!isPurePermutation(before, after)) {
            mod.changes.clear();
            mod.baseline = copy(after);
            return;
        }

        int swaps = minimumSwapCount(before, after);
        if (swaps <= 0) return;

        if (mod.changes.isEmpty()) {
            mod.baseline = copy(before);
        }
        mod.changes.addLast(new ChangeEvent(now, copy(before), swaps));

        if (mod.countSwaps() >= TRIGGER_SWAPS) {
            List<ItemStack> target = copy(mod.baseline);
            mod.restore(player, target);
            mod.changes.clear();
            mod.baseline = snapshot(player);
        }
    }

    private int countSwaps() {
        int count = 0;
        for (ChangeEvent event : changes) count += event.swaps;
        return count;
    }

    private void restore(PlayerEntity player, List<ItemStack> wanted) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (restoring || client.interactionManager == null
                || client.player == null || client.player != player) return;

        if (player.currentScreenHandler != player.playerScreenHandler
                || !(player.currentScreenHandler instanceof PlayerScreenHandler handler)) {
            player.sendMessage(
                    Text.literal("Hotbar Restore: close the container; restore cancelled.")
                            .formatted(Formatting.YELLOW),
                    true
            );
            return;
        }

        List<ItemStack> current = snapshot(player);
        if (!isPurePermutation(wanted, current)) {
            player.sendMessage(
                    Text.literal("Hotbar Restore: hotbar changed; restore cancelled.")
                            .formatted(Formatting.YELLOW),
                    true
            );
            return;
        }

        restoring = true;
        try {
            // Deliberately process every hotbar index (0..8), including Lunar
            // Lock Slots such as 1, 8 and 9. We call the interaction manager
            // directly rather than simulating a click on the inventory screen;
            // this avoids the normal GUI input path. No lock-state lookup is
            // needed, so the same code path is used whether Lunar locking is on
            // or off. The server can still reject an action if another mod or
            // server-side rule blocks the underlying inventory operation.
            // SWAP actions never use cursor pickup/drop.
            for (int target = 0; target < HOTBAR_SIZE; target++) {
                if (ItemStack.areEqual(current.get(target), wanted.get(target))) continue;

                int source = -1;
                for (int candidate = target + 1; candidate < HOTBAR_SIZE; candidate++) {
                    if (ItemStack.areEqual(current.get(candidate), wanted.get(target))) {
                        source = candidate;
                        break;
                    }
                }
                if (source < 0) {
                    player.sendMessage(
                            Text.literal("Hotbar Restore: could not safely match items.")
                                    .formatted(Formatting.RED),
                            true
                    );
                    return;
                }

                client.interactionManager.clickSlot(
                        handler.syncId,
                        HOTBAR_START_SLOT_ID + target,
                        source,
                        SlotActionType.SWAP,
                        player
                );

                ItemStack tmp = current.get(target);
                current.set(target, current.get(source));
                current.set(source, tmp);
            }
        } finally {
            restoring = false;
        }
    }

    private static List<ItemStack> snapshot(PlayerEntity player) {
        List<ItemStack> result = new ArrayList<>(HOTBAR_SIZE);
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            result.add(player.getInventory().getStack(i).copy());
        }
        return result;
    }

    private static List<ItemStack> copy(List<ItemStack> source) {
        List<ItemStack> result = new ArrayList<>(source.size());
        for (ItemStack stack : source) result.add(stack.copy());
        return result;
    }

    private static boolean sameLayout(List<ItemStack> a, List<ItemStack> b) {
        if (a.size() != HOTBAR_SIZE || b.size() != HOTBAR_SIZE) return false;
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            if (!ItemStack.areEqual(a.get(i), b.get(i))) return false;
        }
        return true;
    }

    private static boolean isPurePermutation(List<ItemStack> before, List<ItemStack> after) {
        if (before.size() != HOTBAR_SIZE || after.size() != HOTBAR_SIZE) return false;
        boolean[] used = new boolean[HOTBAR_SIZE];

        for (ItemStack target : after) {
            boolean found = false;
            for (int i = 0; i < HOTBAR_SIZE; i++) {
                if (!used[i] && ItemStack.areEqual(before.get(i), target)) {
                    used[i] = true;
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    private static int minimumSwapCount(List<ItemStack> before, List<ItemStack> after) {
        int[] destination = new int[HOTBAR_SIZE];
        boolean[] used = new boolean[HOTBAR_SIZE];

        for (int oldSlot = 0; oldSlot < HOTBAR_SIZE; oldSlot++) {
            int newSlot = -1;
            for (int candidate = 0; candidate < HOTBAR_SIZE; candidate++) {
                if (!used[candidate] && ItemStack.areEqual(before.get(oldSlot), after.get(candidate))) {
                    used[candidate] = true;
                    newSlot = candidate;
                    break;
                }
            }
            if (newSlot < 0) return 0;
            destination[oldSlot] = newSlot;
        }

        boolean[] visited = new boolean[HOTBAR_SIZE];
        int cycles = 0;
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            if (visited[i]) continue;
            cycles++;
            int slot = i;
            while (!visited[slot]) {
                visited[slot] = true;
                slot = destination[slot];
            }
        }
        return HOTBAR_SIZE - cycles;
    }

    private static final class ChangeEvent {
        private final long timestamp;
        @SuppressWarnings("unused")
        private final List<ItemStack> before;
        private final int swaps;

        private ChangeEvent(long timestamp, List<ItemStack> before, int swaps) {
            this.timestamp = timestamp;
            this.before = before;
            this.swaps = swaps;
        }
    }
}
