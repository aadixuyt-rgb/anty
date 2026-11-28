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
import java.util.*;

public final class HotbarRestoreClient implements ClientModInitializer {
    private static final int SIZE = 9, SLOT_BASE = 36, REQUIRED_SWAPS = 4;
    private static final long WINDOW = 1_000_000_000L;
    private List<ItemStack> previous = List.of(), baseline = List.of();
    private final Deque<Event> events = new ArrayDeque<>();
    private boolean restoring;

    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient client) {
        if (client.player == null || client.world == null) {
            previous = List.of(); baseline = List.of(); events.clear(); return;
        }
        List<ItemStack> nowStacks = snapshot(client.player);
        if (previous.isEmpty()) {
            previous = copy(nowStacks); baseline = copy(nowStacks); return;
        }
        long now = System.nanoTime();
        while (!events.isEmpty() && now - events.peekFirst().time > WINDOW) events.removeFirst();
        if (!same(previous, nowStacks)) {
            if (permutation(previous, nowStacks)) {
                int swaps = minSwaps(previous, nowStacks);
                if (swaps > 0) {
                    if (events.isEmpty()) baseline = copy(previous);
                    events.addLast(new Event(now, swaps));
                }
            } else {
                // A transfer, pickup, stack count change or any non-permutation
                // invalidates the snapshot. Never try to undo it.
                events.clear(); baseline = copy(nowStacks);
            }
            previous = copy(nowStacks);
            int total = events.stream().mapToInt(e -> e.swaps).sum();
            if (!restoring && total >= REQUIRED_SWAPS) restore(client, copy(baseline));
        } else if (events.isEmpty()) {
            baseline = copy(nowStacks);
        }
    }

    private void restore(MinecraftClient client, List<ItemStack> wanted) {
        PlayerEntity player = client.player;
        if (player == null || client.interactionManager == null || restoring) return;
        if (player.currentScreenHandler != player.playerScreenHandler
                || !(player.currentScreenHandler instanceof PlayerScreenHandler handler)) {
            events.clear(); baseline = snapshot(player);
            player.sendMessage(Text.literal("Hotbar Restore: zamknij otwarty kontener; anulowano.")
                    .formatted(Formatting.YELLOW), true);
            return;
        }
        List<ItemStack> current = snapshot(player);
        if (!permutation(wanted, current)) {
            events.clear(); baseline = copy(current); return;
        }
        restoring = true;
        try {
            for (int target = 0; target < SIZE; target++) {
                if (ItemStack.areEqual(current.get(target), wanted.get(target))) continue;
                int source = -1;
                for (int j = target + 1; j < SIZE; j++) {
                    if (ItemStack.areEqual(current.get(j), wanted.get(target))) { source = j; break; }
                }
                if (source < 0) return;
                // SWAP is an inventory exchange, never cursor pickup/drop.
                client.interactionManager.clickSlot(handler.syncId, SLOT_BASE + target,
                        source, SlotActionType.SWAP, player);
                ItemStack tmp = current.get(target);
                current.set(target, current.get(source)); current.set(source, tmp);
            }
        } finally {
            restoring = false; events.clear();
            previous = snapshot(player); baseline = copy(previous);
        }
    }

    private static List<ItemStack> snapshot(PlayerEntity p) {
        List<ItemStack> out = new ArrayList<>(SIZE);
        for (int i = 0; i < SIZE; i++) out.add(p.getInventory().getStack(i).copy());
        return out;
    }
    private static List<ItemStack> copy(List<ItemStack> in) {
        List<ItemStack> out = new ArrayList<>(in.size());
        for (ItemStack s : in) out.add(s.copy());
        return out;
    }
    private static boolean same(List<ItemStack> a, List<ItemStack> b) {
        if (a.size() != SIZE || b.size() != SIZE) return false;
        for (int i = 0; i < SIZE; i++) if (!ItemStack.areEqual(a.get(i), b.get(i))) return false;
        return true;
    }
    private static boolean permutation(List<ItemStack> a, List<ItemStack> b) {
        if (a.size() != SIZE || b.size() != SIZE) return false;
        boolean[] used = new boolean[SIZE];
        for (ItemStack s : b) {
            boolean found = false;
            for (int i = 0; i < SIZE; i++) if (!used[i] && ItemStack.areEqual(a.get(i), s)) {
                used[i] = true; found = true; break;
            }
            if (!found) return false;
        }
        return true;
    }
    private static int minSwaps(List<ItemStack> a, List<ItemStack> b) {
        int[] dest = new int[SIZE]; boolean[] used = new boolean[SIZE];
        for (int i = 0; i < SIZE; i++) {
            int found = -1;
            for (int j = 0; j < SIZE; j++) if (!used[j] && ItemStack.areEqual(a.get(i), b.get(j))) {
                found = j; used[j] = true; break;
            }
            if (found < 0) return 0;
            dest[i] = found;
        }
        boolean[] seen = new boolean[SIZE]; int cycles = 0;
        for (int i = 0; i < SIZE; i++) if (!seen[i]) {
            cycles++; int j = i;
            while (!seen[j]) { seen[j] = true; j = dest[j]; }
        }
        return SIZE - cycles;
    }
    private static final class Event {
        final long time; final int swaps;
        Event(long time, int swaps) { this.time = time; this.swaps = swaps; }
    }
}