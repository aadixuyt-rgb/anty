# Hotbar Restore

Client-side Fabric mod for Minecraft 1.21.4 / Java 21.

## Behavior
- Tracks all 9 hotbar slots.
- Hooks actual client inventory slot-click actions, instead of relying only on once-per-tick polling.
- Counts the minimum number of pairwise swaps represented by a hotbar-only permutation.
- Triggers at 4 or more swaps within a rolling 1-second window.
- Restores the hotbar arrangement from immediately before the first qualifying change.
- Uses inventory `SWAP` actions; it does not use cursor pickup/drop to reorder the hotbar.
- Processes all nine hotbar slots, including Lunar-locked slots 1, 8 and 9.
- Uses the interaction manager directly instead of the inventory-screen mouse input path, and does not depend on whether Lunar Lock Slots is enabled.
- Compatibility limitation: this avoids the ordinary GUI input path, but cannot override a Lunar patch, another client mod, or a server rule that explicitly rejects the underlying inventory action.
- Does not count ordinary transfers between main inventory and hotbar as a pure hotbar rearrangement.
- Always ON automatically when the player is in a world.
- No GUI, no ON/OFF toggle, and no keybinds.

## Build locally
Open this folder as a Gradle project in IntelliJ IDEA, or run `gradle build` with Java 21 installed. The resulting mod JAR is in `build/libs/`.

## Limitations and testing
The project still needs to be compiled and tested in Minecraft before treating it as a release. The detector sees client-side slot-click changes; server plugins may reject or correct inventory actions. Identical stacks are indistinguishable by item-stack comparison. If a click changes stack contents rather than only rearranging the same nine stacks, the current sequence is reset. Restoration is cancelled if the player is not using the normal player inventory handler or the hotbar no longer matches the expected arrangement.

Author: Adixu_YT
