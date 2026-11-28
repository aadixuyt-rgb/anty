package pl.adixuyt.hotbarrestore;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.InventoryS2CPacket;
import net.minecraft.network.packet.s2c.play.ScreenHandlerSlotUpdateS2CPacket;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import pl.adixuyt.hotbarrestore.mixin.ScreenHandlerAccessor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.OptionalInt;

public final class HotbarRestoreController {
    private static final int HOTBAR_SIZE = 9;
    private static final int REQUIRED_SWAPS = 4;
    private static final long DETECTION_WINDOW_NANOS = 1_000_000_000L;
    private static final long SERVER_ACK_TIMEOUT_NANOS = 3_000_000_000L;

    private static final Deque<SwapEvent> awaitingUserConfirmation = new ArrayDeque<>();
    private static final Deque<SwapEvent> confirmedUserSwaps = new ArrayDeque<>();

    private static ClickContext clickContext;
    private static ScreenHandler trackedHandler;
    private static ClientPlayNetworkHandler trackedConnection;
    private static int trackedSyncId = -1;
    private static List<ItemStack> lastPredictedHotbar;

    private static RestoreState restoreState;
    private static boolean issuingRestoreClick;

    private HotbarRestoreController() {
    }

    /**
     * Called immediately before vanilla processes a slot click.
     *
     * Only SWAP actions where both slot endpoints are backed by the player's
     * hotbar are eligible. The button parameter is already the hotbar index
     * resolved by Minecraft's current key bindings; key codes are not assumed.
     */
    public static void beforeClick(
            int syncId,
            int slotId,
            int button,
            SlotActionType actionType,
            PlayerEntity player
    ) {
        clickContext = null;

        if (issuingRestoreClick) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();

        // A real user action while restoring takes priority. Stop the restore
        // before vanilla handles that action.
        if (restoreState != null) {
            abortRestore();
        }

        if (player == null || player != client.player || client.getNetworkHandler() == null) {
            clearDetection();
            return;
        }

        if (actionType != SlotActionType.SWAP || button < 0 || button >= HOTBAR_SIZE) {
            if (hasDetectionState()) {
                clearDetection();
            }
            return;
        }

        ScreenHandler handler = player.currentScreenHandler;
        if (handler == null || getSyncId(handler) != syncId) {
            clearDetection();
            return;
        }

        int clickedHotbarIndex = getHotbarIndex(handler, player, slotId);
        if (clickedHotbarIndex < 0 || clickedHotbarIndex == button) {
            // A SWAP from the main inventory to the hotbar is deliberately not
            // counted and also breaks any in-progress detection window.
            if (hasDetectionState()) {
                clearDetection();
            }
            return;
        }

        if (!handler.getCursorStack().isEmpty()) {
            clearDetection();
            return;
        }

        ClientPlayNetworkHandler connection = client.getNetworkHandler();
        if (trackedHandler != null &&
                (trackedHandler != handler ||
                        trackedConnection != connection ||
                        trackedSyncId != syncId)) {
            clearDetection();
        }

        List<ItemStack> before = copyHotbar(player);
        if (lastPredictedHotbar != null && !sameHotbar(before, lastPredictedHotbar)) {
            // A non-SWAP change was observed between counted actions.
            clearDetection();
            before = copyHotbar(player);
        }

        clickContext = new ClickContext(
                player,
                handler,
                connection,
                syncId,
                clickedHotbarIndex,
                button,
                before,
                System.nanoTime()
        );
    }

    /**
     * Called after vanilla has applied its local prediction for the click.
     */
    public static void afterClick() {
        if (issuingRestoreClick || clickContext == null) {
            clickContext = null;
            return;
        }

        ClickContext context = clickContext;
        clickContext = null;

        MinecraftClient client = MinecraftClient.getInstance();
        PlayerEntity player = client.player;

        if (player == null ||
                player != context.player ||
                player.currentScreenHandler != context.handler ||
                client.getNetworkHandler() != context.connection ||
                !context.handler.getCursorStack().isEmpty()) {
            clearDetection();
            return;
        }

        List<ItemStack> after = copyHotbar(player);
        if (!isExactlyOneSwap(context.before, after, context.first, context.second)) {
            if (!sameHotbar(context.before, after)) {
                clearDetection();
            }
            return;
        }

        if (trackedHandler != null &&
                (trackedHandler != context.handler ||
                        trackedConnection != context.connection ||
                        trackedSyncId != context.syncId)) {
            clearDetection();
        }

        if (lastPredictedHotbar != null && !sameHotbar(lastPredictedHotbar, context.before)) {
            clearDetection();
        }

        trackedHandler = context.handler;
        trackedConnection = context.connection;
        trackedSyncId = context.syncId;
        lastPredictedHotbar = copySnapshot(after);

        awaitingUserConfirmation.addLast(new SwapEvent(
                context.handler,
                context.connection,
                context.syncId,
                context.first,
                context.second,
                context.before,
                after,
                context.startedAtNanos
        ));
    }

    public static void tick(MinecraftClient client) {
        if (client == null || client.player == null || client.world == null ||
                client.getNetworkHandler() == null) {
            abortRestore();
            clearDetection();
            return;
        }

        if (restoreState != null) {
            tickRestore(client);
            return;
        }

        if (trackedHandler != null &&
                (client.player.currentScreenHandler != trackedHandler ||
                        client.getNetworkHandler() != trackedConnection ||
                        getSyncId(trackedHandler) != trackedSyncId)) {
            clearDetection();
            return;
        }

        if (!awaitingUserConfirmation.isEmpty()) {
            SwapEvent oldest = awaitingUserConfirmation.peekFirst();
            if (oldest == null || System.nanoTime() - oldest.startedAtNanos > SERVER_ACK_TIMEOUT_NANOS) {
                clearDetection();
            }
            return;
        }

        if (!confirmedUserSwaps.isEmpty()) {
            SwapEvent latest = confirmedUserSwaps.peekLast();
            if (latest == null ||
                    !sameHotbar(copyHotbar(client.player), latest.after) ||
                    !client.player.currentScreenHandler.getCursorStack().isEmpty()) {
                clearDetection();
            }
        }
    }

    public static void onSlotUpdate(ScreenHandlerSlotUpdateS2CPacket packet) {
        if (packet == null) {
            return;
        }
        processServerUpdates(
                packet.getSyncId(),
                List.of(new SlotUpdate(packet.getSlot(), packet.getStack()))
        );
    }

    public static void onInventoryUpdate(InventoryS2CPacket packet) {
        if (packet == null) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        PlayerEntity player = client.player;
        if (player == null) {
            clearDetection();
            abortRestore();
            return;
        }

        int syncId = packet.getSyncId();
        ScreenHandler handler = player.currentScreenHandler;
        if (handler == null || getSyncId(handler) != syncId) {
            return;
        }

        if (!packet.getCursorStack().isEmpty()) {
            if (restoreState != null) {
                abortRestore();
            } else {
                clearDetection();
            }
            return;
        }

        List<ItemStack> contents = packet.getContents();
        List<SlotUpdate> updates = new ArrayList<>(contents.size());
        for (int slotId = 0; slotId < contents.size(); slotId++) {
            updates.add(new SlotUpdate(slotId, contents.get(slotId)));
        }
        processServerUpdates(syncId, updates);
    }

    public static void onCursorUpdate() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) {
            abortRestore();
            clearDetection();
            return;
        }

        if (!client.player.currentScreenHandler.getCursorStack().isEmpty()) {
            if (restoreState != null) {
                abortRestore();
            } else {
                clearDetection();
            }
        }
    }

    private static void processServerUpdates(int syncId, List<SlotUpdate> updates) {
        MinecraftClient client = MinecraftClient.getInstance();
        PlayerEntity player = client.player;

        if (player == null || client.getNetworkHandler() == null) {
            abortRestore();
            clearDetection();
            return;
        }

        if (restoreState != null) {
            processRestoreUpdates(client, player, syncId, updates);
            return;
        }

        if (awaitingUserConfirmation.isEmpty()) {
            return;
        }

        SwapEvent event = awaitingUserConfirmation.peekFirst();
        if (event == null || syncId != event.syncId) {
            return;
        }

        if (player.currentScreenHandler != event.handler ||
                getSyncId(event.handler) != event.syncId ||
                client.getNetworkHandler() != event.connection ||
                !event.handler.getCursorStack().isEmpty()) {
            clearDetection();
            return;
        }

        for (SlotUpdate update : updates) {
            int hotbarIndex = getHotbarIndex(event.handler, player, update.slotId);
            if (hotbarIndex < 0) {
                continue;
            }

            if (!ItemStack.areEqual(update.stack, event.after.get(hotbarIndex))) {
                clearDetection();
                return;
            }

            if (hotbarIndex == event.first) {
                event.firstConfirmed = true;
            } else if (hotbarIndex == event.second) {
                event.secondConfirmed = true;
            }
        }

        if (event.firstConfirmed && event.secondConfirmed) {
            awaitingUserConfirmation.removeFirst();
            confirmedUserSwaps.addLast(event);
            pruneConfirmedSwaps(event.startedAtNanos);

            if (awaitingUserConfirmation.isEmpty()) {
                if (!sameHotbar(copyHotbar(player), event.after) ||
                        !event.handler.getCursorStack().isEmpty()) {
                    clearDetection();
                    return;
                }
                maybeStartRestore(client, player, event);
            }
        }
    }

    private static void processRestoreUpdates(
            MinecraftClient client,
            PlayerEntity player,
            int syncId,
            List<SlotUpdate> updates
    ) {
        RestoreState state = restoreState;
        if (state == null || state.pending == null || syncId != state.syncId) {
            return;
        }

        if (!isRestoreContextValid(client, player, state) ||
                !state.handler.getCursorStack().isEmpty()) {
            abortRestore();
            return;
        }

        PendingRestoreAction pending = state.pending;
        for (SlotUpdate update : updates) {
            int hotbarIndex = getHotbarIndex(state.handler, player, update.slotId);
            if (hotbarIndex < 0) {
                continue;
            }

            if (!ItemStack.areEqual(update.stack, pending.expected.get(hotbarIndex))) {
                abortRestore();
                return;
            }

            if (hotbarIndex == pending.first) {
                pending.firstConfirmed = true;
            } else if (hotbarIndex == pending.second) {
                pending.secondConfirmed = true;
            }
        }

        if (pending.firstConfirmed && pending.secondConfirmed) {
            if (!sameHotbar(copyHotbar(player), pending.expected)) {
                abortRestore();
                return;
            }

            state.expectedCurrent = copySnapshot(pending.expected);
            state.pending = null;
            state.nextStep++;
        }
    }

    private static void maybeStartRestore(
            MinecraftClient client,
            PlayerEntity player,
            SwapEvent latest
    ) {
        pruneConfirmedSwaps(latest.startedAtNanos);
        if (confirmedUserSwaps.size() < REQUIRED_SWAPS ||
                !awaitingUserConfirmation.isEmpty()) {
            return;
        }

        SwapEvent first = confirmedUserSwaps.peekFirst();
        if (first == null ||
                latest.startedAtNanos - first.startedAtNanos > DETECTION_WINDOW_NANOS ||
                latest.handler != player.currentScreenHandler ||
                latest.connection != client.getNetworkHandler() ||
                !player.currentScreenHandler.getCursorStack().isEmpty()) {
            clearDetection();
            return;
        }

        List<ItemStack> current = copyHotbar(player);
        if (!sameHotbar(current, latest.after)) {
            clearDetection();
            return;
        }

        List<SwapStep> plan = buildSwapPlan(current, first.before);
        if (plan == null) {
            // The hotbar is not just a permutation of its starting contents.
            // This commonly means an item was moved in from another inventory.
            clearDetection();
            return;
        }

        if (plan.isEmpty()) {
            clearDetection();
            return;
        }

        restoreState = new RestoreState(
                first.before,
                current,
                plan,
                latest.handler,
                latest.connection,
                latest.syncId
        );

        clearDetection();
    }

    private static void tickRestore(MinecraftClient client) {
        RestoreState state = restoreState;
        PlayerEntity player = client.player;

        if (state == null || player == null || !isRestoreContextValid(client, player, state)) {
            abortRestore();
            return;
        }

        if (state.pending != null) {
            if (System.nanoTime() - state.pending.sentAtNanos > SERVER_ACK_TIMEOUT_NANOS ||
                    !sameHotbar(copyHotbar(player), state.pending.expected)) {
                abortRestore();
            }
            return;
        }

        if (!sameHotbar(copyHotbar(player), state.expectedCurrent) ||
                !state.handler.getCursorStack().isEmpty()) {
            abortRestore();
            return;
        }

        if (state.nextStep >= state.steps.size()) {
            if (!sameHotbar(copyHotbar(player), state.target)) {
                abortRestore();
                return;
            }
            restoreState = null;
            return;
        }

        sendNextRestoreStep(client, player, state);
    }

    private static void sendNextRestoreStep(
            MinecraftClient client,
            PlayerEntity player,
            RestoreState state
    ) {
        SwapStep step = state.steps.get(state.nextStep);
        OptionalInt slotId = state.handler.getSlotIndex(player.getInventory(), step.first);

        if (slotId.isEmpty() ||
                state.handler.getSlotIndex(player.getInventory(), step.second).isEmpty()) {
            abortRestore();
            return;
        }

        List<ItemStack> expected = copySnapshot(state.expectedCurrent);
        swap(expected, step.first, step.second);

        PendingRestoreAction pending = new PendingRestoreAction(
                step.first,
                step.second,
                expected,
                System.nanoTime()
        );
        state.pending = pending;

        issuingRestoreClick = true;
        try {
            // A vanilla SWAP packet only exchanges these two player hotbar slots.
            // It does not use the cursor and cannot target a chest/main-inventory slot.
            client.interactionManager.clickSlot(
                    state.syncId,
                    slotId.getAsInt(),
                    step.second,
                    SlotActionType.SWAP,
                    player
            );
        } catch (RuntimeException exception) {
            abortRestore();
            return;
        } finally {
            issuingRestoreClick = false;
        }

        if (restoreState != null && !sameHotbar(copyHotbar(player), pending.expected)) {
            abortRestore();
        }
    }

    private static boolean isRestoreContextValid(
            MinecraftClient client,
            PlayerEntity player,
            RestoreState state
    ) {
        return state != null &&
                player == client.player &&
                player.currentScreenHandler == state.handler &&
                getSyncId(state.handler) == state.syncId &&
                client.getNetworkHandler() == state.connection &&
                client.interactionManager != null;
    }

    private static List<SwapStep> buildSwapPlan(List<ItemStack> current, List<ItemStack> target) {
        if (current.size() != HOTBAR_SIZE || target.size() != HOTBAR_SIZE) {
            return null;
        }

        List<ItemStack> working = copySnapshot(current);
        List<SwapStep> steps = new ArrayList<>();

        for (int index = 0; index < HOTBAR_SIZE; index++) {
            if (ItemStack.areEqual(working.get(index), target.get(index))) {
                continue;
            }

            int matchingIndex = -1;
            for (int candidate = index + 1; candidate < HOTBAR_SIZE; candidate++) {
                if (ItemStack.areEqual(working.get(candidate), target.get(index))) {
                    matchingIndex = candidate;
                    break;
                }
            }

            if (matchingIndex < 0) {
                return null;
            }

            steps.add(new SwapStep(index, matchingIndex));
            swap(working, index, matchingIndex);
        }

        return sameHotbar(working, target) ? steps : null;
    }

    private static boolean isExactlyOneSwap(
            List<ItemStack> before,
            List<ItemStack> after,
            int first,
            int second
    ) {
        if (first < 0 || first >= HOTBAR_SIZE ||
                second < 0 || second >= HOTBAR_SIZE ||
                first == second ||
                ItemStack.areEqual(before.get(first), before.get(second))) {
            return false;
        }

        for (int index = 0; index < HOTBAR_SIZE; index++) {
            if (index == first) {
                if (!ItemStack.areEqual(after.get(index), before.get(second))) {
                    return false;
                }
            } else if (index == second) {
                if (!ItemStack.areEqual(after.get(index), before.get(first))) {
                    return false;
                }
            } else if (!ItemStack.areEqual(after.get(index), before.get(index))) {
                return false;
            }
        }
        return true;
    }

    private static int getSyncId(ScreenHandler handler) {
        return ((ScreenHandlerAccessor) handler).hotbarrestore$getSyncId();
    }

    private static int getHotbarIndex(ScreenHandler handler, PlayerEntity player, int menuSlotId) {
        for (int hotbarIndex = 0; hotbarIndex < HOTBAR_SIZE; hotbarIndex++) {
            OptionalInt mappedSlot = handler.getSlotIndex(player.getInventory(), hotbarIndex);
            if (mappedSlot.isPresent() && mappedSlot.getAsInt() == menuSlotId) {
                return hotbarIndex;
            }
        }
        return -1;
    }

    private static List<ItemStack> copyHotbar(PlayerEntity player) {
        List<ItemStack> result = new ArrayList<>(HOTBAR_SIZE);
        for (int index = 0; index < HOTBAR_SIZE; index++) {
            result.add(player.getInventory().getStack(index).copy());
        }
        return result;
    }

    private static List<ItemStack> copySnapshot(List<ItemStack> source) {
        List<ItemStack> copy = new ArrayList<>(source.size());
        for (ItemStack stack : source) {
            copy.add(stack.copy());
        }
        return copy;
    }

    private static boolean sameHotbar(List<ItemStack> left, List<ItemStack> right) {
        if (left == null || right == null || left.size() != HOTBAR_SIZE || right.size() != HOTBAR_SIZE) {
            return false;
        }
        for (int index = 0; index < HOTBAR_SIZE; index++) {
            if (!ItemStack.areEqual(left.get(index), right.get(index))) {
                return false;
            }
        }
        return true;
    }

    private static void swap(List<ItemStack> stacks, int first, int second) {
        ItemStack temporary = stacks.get(first);
        stacks.set(first, stacks.get(second));
        stacks.set(second, temporary);
    }

    private static void pruneConfirmedSwaps(long latestTimeNanos) {
        while (!confirmedUserSwaps.isEmpty()) {
            SwapEvent oldest = confirmedUserSwaps.peekFirst();
            if (oldest != null &&
                    latestTimeNanos - oldest.startedAtNanos > DETECTION_WINDOW_NANOS) {
                confirmedUserSwaps.removeFirst();
            } else {
                break;
            }
        }
    }

    private static boolean hasDetectionState() {
        return !awaitingUserConfirmation.isEmpty() ||
                !confirmedUserSwaps.isEmpty() ||
                trackedHandler != null ||
                lastPredictedHotbar != null;
    }

    private static void clearDetection() {
        clickContext = null;
        awaitingUserConfirmation.clear();
        confirmedUserSwaps.clear();
        trackedHandler = null;
        trackedConnection = null;
        trackedSyncId = -1;
        lastPredictedHotbar = null;
    }

    private static void abortRestore() {
        restoreState = null;
        issuingRestoreClick = false;
    }

    private record SlotUpdate(int slotId, ItemStack stack) {
    }

    private record ClickContext(
            PlayerEntity player,
            ScreenHandler handler,
            ClientPlayNetworkHandler connection,
            int syncId,
            int first,
            int second,
            List<ItemStack> before,
            long startedAtNanos
    ) {
    }

    private static final class SwapEvent {
        private final ScreenHandler handler;
        private final ClientPlayNetworkHandler connection;
        private final int syncId;
        private final int first;
        private final int second;
        private final List<ItemStack> before;
        private final List<ItemStack> after;
        private final long startedAtNanos;
        private boolean firstConfirmed;
        private boolean secondConfirmed;

        private SwapEvent(
                ScreenHandler handler,
                ClientPlayNetworkHandler connection,
                int syncId,
                int first,
                int second,
                List<ItemStack> before,
                List<ItemStack> after,
                long startedAtNanos
        ) {
            this.handler = handler;
            this.connection = connection;
            this.syncId = syncId;
            this.first = first;
            this.second = second;
            this.before = copySnapshot(before);
            this.after = copySnapshot(after);
            this.startedAtNanos = startedAtNanos;
        }
    }

    private record SwapStep(int first, int second) {
    }

    private static final class RestoreState {
        private final List<ItemStack> target;
        private final List<SwapStep> steps;
        private final ScreenHandler handler;
        private final ClientPlayNetworkHandler connection;
        private final int syncId;
        private List<ItemStack> expectedCurrent;
        private int nextStep;
        private PendingRestoreAction pending;

        private RestoreState(
                List<ItemStack> target,
                List<ItemStack> current,
                List<SwapStep> steps,
                ScreenHandler handler,
                ClientPlayNetworkHandler connection,
                int syncId
        ) {
            this.target = copySnapshot(target);
            this.expectedCurrent = copySnapshot(current);
            this.steps = List.copyOf(steps);
            this.handler = handler;
            this.connection = connection;
            this.syncId = syncId;
        }
    }

    private static final class PendingRestoreAction {
        private final int first;
        private final int second;
        private final List<ItemStack> expected;
        private final long sentAtNanos;
        private boolean firstConfirmed;
        private boolean secondConfirmed;

        private PendingRestoreAction(
                int first,
                int second,
                List<ItemStack> expected,
                long sentAtNanos
        ) {
            this.first = first;
            this.second = second;
            this.expected = copySnapshot(expected);
            this.sentAtNanos = sentAtNanos;
        }
    }
}
