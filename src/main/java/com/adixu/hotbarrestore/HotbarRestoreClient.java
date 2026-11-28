package com.adixu.hotbarrestore;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;

import java.util.*;

public final class HotbarRestoreClient implements ClientModInitializer {
    private static final int SIZE = 9;
    private static final int SLOT_BASE = 36;
    private static final int REQUIRED_SWAPS = 4;
    private static final long WINDOW_NANOS = 1_000_000_000L;
    private static final int ACK_TIMEOUT_TICKS = 40;

    private static HotbarRestoreClient instance;

    private List<ItemStack> previous = List.of();
    private List<ItemStack> baseline = List.of();
    private final Deque<Event> events = new ArrayDeque<>();

    private final Deque<Swap> restorePlan = new ArrayDeque<>();
    private boolean restoring;
    private boolean awaitingAck;
    private boolean ackReceived;
    private int activeSyncId = -1;
    private int pendingRevision = -1;
    private int pendingTargetSlot = -1;
    private int pendingSourceSlot = -1;
    private int sentAtTick;
    private int tickCounter;
    private Set<Integer> acknowledgedSlots = new HashSet<>();
    private List<ItemStack> expectedAfterSwap = List.of();

    @Override
    public void onInitializeClient() {
        instance = this;
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient client) {
        tickCounter++;
        if (client.player == null || client.world == null) {
            reset();
            return;
        }

        if (restoring) {
            tickRestore(client);
            return;
        }

        List<ItemStack> now = snapshot(client.player);
        if (previous.isEmpty()) {
            previous = copy(now);
            baseline = copy(now);
            return;
        }

        long time = System.nanoTime();
        while (!events.isEmpty() && time - events.peekFirst().time > WINDOW_NANOS) {
            events.removeFirst();
        }

        // Slot packets are observed individually in onServerSlotUpdatePacket.
        // Tick polling is used only to rebase after a non-permutation change
        // (for example, moving an item between inventory and hotbar).
        if (!same(previous, now) && !permutation(previous, now)) {
            previous = copy(now);
            baseline = copy(now);
            events.clear();
        } else if (events.isEmpty() && same(previous, now)) {
            baseline = copy(now);
        }
    }

    private void beginRestore(MinecraftClient client, List<ItemStack> wanted, List<ItemStack> current) {
        PlayerEntity player = client.player;
        if (player == null || client.interactionManager == null
                || player.currentScreenHandler != player.playerScreenHandler
                || !(player.currentScreenHandler instanceof PlayerScreenHandler handler)
                || !permutation(wanted, current)) {
            events.clear();
            if (player != null) baseline = snapshot(player);
            return;
        }

        restorePlan.clear();
        List<ItemStack> working = copy(current);
        for (int target = 0; target < SIZE; target++) {
            if (ItemStack.areEqual(working.get(target), wanted.get(target))) continue;
            int source = -1;
            for (int j = target + 1; j < SIZE; j++) {
                if (ItemStack.areEqual(working.get(j), wanted.get(target))) {
                    source = j;
                    break;
                }
            }
            if (source < 0) {
                events.clear();
                baseline = copy(current);
                return;
            }
            restorePlan.addLast(new Swap(target, source));
            Collections.swap(working, target, source);
        }

        restoring = true;
        activeSyncId = handler.syncId;
        awaitingAck = false;
        ackReceived = false;
        acknowledgedSlots.clear();
        events.clear();
    }

    private void tickRestore(MinecraftClient client) {
        PlayerEntity player = client.player;
        if (player == null || client.interactionManager == null
                || player.currentScreenHandler != player.playerScreenHandler
                || !(player.currentScreenHandler instanceof PlayerScreenHandler handler)
                || handler.syncId != activeSyncId) {
            abortRestore(player);
            return;
        }

        if (awaitingAck) {
            if (ackReceived) {
                List<ItemStack> actual = snapshot(player);
                if (!same(actual, expectedAfterSwap)) {
                    abortRestore(player);
                    return;
                }
                awaitingAck = false;
                ackReceived = false;
                acknowledgedSlots.clear();
                pendingRevision = -1;
            } else if (tickCounter - sentAtTick > ACK_TIMEOUT_TICKS) {
                abortRestore(player);
                return;
            } else {
                return;
            }
        }

        if (restorePlan.isEmpty()) {
            finishRestore(player);
            return;
        }

        Swap next = restorePlan.removeFirst();
        List<ItemStack> before = snapshot(player);
        if (!same(before, previousExpectedState())) {
            // The state changed outside the restore transaction.
            abortRestore(player);
            return;
        }

        pendingTargetSlot = SLOT_BASE + next.target;
        pendingSourceSlot = SLOT_BASE + next.source;
        expectedAfterSwap = copy(before);
        Collections.swap(expectedAfterSwap, next.target, next.source);
        pendingRevision = -1;
        acknowledgedSlots.clear();
        ackReceived = false;
        sentAtTick = tickCounter;
        awaitingAck = true;

        // Send one SWAP only. Do not send the next one until both server slot
        // updates for this operation arrive with the same server revision.
        client.interactionManager.clickSlot(handler.syncId, pendingTargetSlot,
                next.source, SlotActionType.SWAP, player);

        if (!same(snapshot(player), expectedAfterSwap)) {
            abortRestore(player);
        }
    }

    // The local client prediction after the last acknowledged operation is
    // the state from which the next operation must begin.
    private List<ItemStack> previousExpectedState() {
        if (!expectedAfterSwap.isEmpty()) return expectedAfterSwap;
        return previous;
    }

    private void onServerSlotUpdate(int syncId, int revision, int slot) {
        MinecraftClient client = MinecraftClient.getInstance();
        PlayerEntity player = client.player;
        if (player == null || player.currentScreenHandler != player.playerScreenHandler
                || syncId != player.playerScreenHandler.syncId) return;

        if (restoring) {
            if (!awaitingAck || syncId != activeSyncId) return;
            if (slot != pendingTargetSlot && slot != pendingSourceSlot) return;

            if (pendingRevision != revision) {
                pendingRevision = revision;
                acknowledgedSlots.clear();
            }
            acknowledgedSlots.add(slot);
            if (acknowledgedSlots.contains(pendingTargetSlot)
                    && acknowledgedSlots.contains(pendingSourceSlot)) {
                ackReceived = true;
            }
            return;
        }

        // Observe every server slot packet, not just one snapshot per game tick.
        // A SWAP may arrive as two slot updates; wait until the hotbar becomes
        // a complete permutation of its last stable state before counting it.
        if (slot < SLOT_BASE || slot >= SLOT_BASE + SIZE) return;
        List<ItemStack> now = snapshot(player);
        if (previous.isEmpty()) {
            previous = copy(now);
            baseline = copy(now);
            return;
        }
        if (same(previous, now) || !permutation(previous, now)) return;

        int swaps = minSwaps(previous, now);
        if (swaps <= 0) return;
        long time = System.nanoTime();
        while (!events.isEmpty() && time - events.peekFirst().time > WINDOW_NANOS) {
            events.removeFirst();
        }
        if (events.isEmpty()) baseline = copy(previous);
        events.addLast(new Event(time, swaps));
        previous = copy(now);

        int total = events.stream().mapToInt(e -> e.swaps).sum();
        if (total >= REQUIRED_SWAPS) {
            beginRestore(client, copy(baseline), now);
        }
    }

    public static void onServerSlotUpdatePacket(int syncId, int revision, int slot) {
        if (instance != null) instance.onServerSlotUpdate(syncId, revision, slot);
    }

    // Also observe direct client-side PlayerInventory mutations. Some server events
    // update the local inventory through this path rather than a normal slot packet.
    public static void onLocalInventoryStackUpdate(int inventorySlot) {
        if (instance == null || instance.restoring || inventorySlot < 0 || inventorySlot >= SIZE) return;
        MinecraftClient client = MinecraftClient.getInstance();
        PlayerEntity player = client.player;
        if (player == null || player.currentScreenHandler != player.playerScreenHandler) return;
        instance.onServerSlotUpdate(player.playerScreenHandler.syncId, -1, SLOT_BASE + inventorySlot);
    }

    private void abortRestore(PlayerEntity player) {
        restorePlan.clear();
        events.clear();
        restoring = false;
        awaitingAck = false;
        ackReceived = false;
        acknowledgedSlots.clear();
        activeSyncId = -1;
        expectedAfterSwap = List.of();
        if (player != null) {
            previous = snapshot(player);
            baseline = copy(previous);
        } else {
            previous = List.of();
            baseline = List.of();
        }
    }

    private void finishRestore(PlayerEntity player) {
        List<ItemStack> actual = snapshot(player);
        previous = copy(actual);
        baseline = copy(actual);
        events.clear();
        restoring = false;
        awaitingAck = false;
        ackReceived = false;
        activeSyncId = -1;
        expectedAfterSwap = List.of();
    }

    private void reset() {
        previous = List.of();
        baseline = List.of();
        events.clear();
        restorePlan.clear();
        restoring = false;
        awaitingAck = false;
        ackReceived = false;
        activeSyncId = -1;
        expectedAfterSwap = List.of();
        acknowledgedSlots.clear();
    }

    private static List<ItemStack> snapshot(PlayerEntity player) {
        List<ItemStack> result = new ArrayList<>(SIZE);
        for (int i = 0; i < SIZE; i++) result.add(player.getInventory().getStack(i).copy());
        return result;
    }

    private static List<ItemStack> copy(List<ItemStack> source) {
        List<ItemStack> result = new ArrayList<>(source.size());
        for (ItemStack stack : source) result.add(stack.copy());
        return result;
    }

    private static boolean same(List<ItemStack> first, List<ItemStack> second) {
        if (first.size() != SIZE || second.size() != SIZE) return false;
        for (int i = 0; i < SIZE; i++) {
            if (!ItemStack.areEqual(first.get(i), second.get(i))) return false;
        }
        return true;
    }

    private static boolean permutation(List<ItemStack> first, List<ItemStack> second) {
        if (first.size() != SIZE || second.size() != SIZE) return false;
        boolean[] used = new boolean[SIZE];
        for (ItemStack stack : second) {
            boolean found = false;
            for (int i = 0; i < SIZE; i++) {
                if (!used[i] && ItemStack.areEqual(first.get(i), stack)) {
                    used[i] = true;
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    private static int minSwaps(List<ItemStack> first, List<ItemStack> second) {
        int[] destination = new int[SIZE];
        boolean[] used = new boolean[SIZE];
        for (int i = 0; i < SIZE; i++) {
            int found = -1;
            for (int j = 0; j < SIZE; j++) {
                if (!used[j] && ItemStack.areEqual(first.get(i), second.get(j))) {
                    found = j;
                    used[j] = true;
                    break;
                }
            }
            if (found < 0) return 0;
            destination[i] = found;
        }

        boolean[] visited = new boolean[SIZE];
        int cycles = 0;
        for (int i = 0; i < SIZE; i++) {
            if (visited[i]) continue;
            cycles++;
            int j = i;
            while (!visited[j]) {
                visited[j] = true;
                j = destination[j];
            }
        }
        return SIZE - cycles;
    }

    private static final class Event {
        final long time;
        final int swaps;
        Event(long time, int swaps) { this.time = time; this.swaps = swaps; }
    }

    private static final class Swap {
        final int target;
        final int source;
        Swap(int target, int source) { this.target = target; this.source = source; }
    }
}