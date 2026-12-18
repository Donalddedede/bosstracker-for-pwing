package dev.bosstracker;

import com.google.gson.Gson;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/**
 * Remembers which item belongs in which hotbar slot and puts items back by swapping slots inside your own hotbar.
 *
 * This is the ONLY class that sends anything to the server: ordinary "swap slot" inventory clicks, exactly as if you
 * had done it with the mouse. It happens in two cases only:
 *   1. you type /bt hotbar restore, or
 *   2. you turned on /bt hotbar auto and the hotbar is found scrambled (see autoCheck for the limits).
 * Reading the hotbar to compare it with the saved layout sends nothing.
 *
 * Items are recognised by their displayed name with digits ignored, so names that contain counters or cooldowns
 * still match. Slots that were empty when you saved are not enforced.
 */
final class HotbarKeeper {
    private static final Gson GSON = new Gson();
    private static final Path FILE = Tracker.DIR.resolve("hotbar.json");
    private static final int SLOTS = 9;

    private String[] layout = new String[SLOTS];
    private final Deque<int[]> swaps = new ArrayDeque<>();   // {hotbar slot A, hotbar slot B}
    private int totalSwaps;
    private int wait;                    // ticks left before the next swap may be sent

    // automatic mode bookkeeping
    private String[] lastSnapshot;       // hotbar at the previous check
    private int attempts;                // restore attempts used for the current scramble
    private int nextAttemptTick;         // earliest tick for the next attempt
    private boolean gaveUp;

    HotbarKeeper() {
        for (int i = 0; i < SLOTS; i++) layout[i] = "";
        try {
            if (Files.exists(FILE)) {
                String[] saved = GSON.fromJson(Files.readString(FILE), String[].class);
                if (saved != null && saved.length == SLOTS) layout = saved;
            }
        } catch (Exception e) {
            BossTrackerClient.LOG.warn("Could not read hotbar.json", e);
        }
    }

    private static String sig(ItemStack stack) {
        if (stack.isEmpty()) return "";
        return Tracker.strip(stack.getHoverName().getString()).replaceAll("\\d+", "#");
    }

    private static String[] current(Minecraft mc) {
        String[] cur = new String[SLOTS];
        for (int i = 0; i < SLOTS; i++) cur[i] = sig(mc.player.getInventory().getItem(i));
        return cur;
    }

    boolean hasLayout() {
        for (String s : layout) if (!s.isEmpty()) return true;
        return false;
    }

    boolean isRestoring() {
        return !swaps.isEmpty();
    }

    /** How many saved slots currently hold a different item. Read-only: sends nothing. */
    int mismatches(Minecraft mc) {
        return mc.player == null ? 0 : countMismatch(current(mc));
    }

    /**
     * Counts saved slots that hold the wrong item AND whose right item is somewhere else in the hotbar, i.e. what a
     * swap can fix. A saved item that is gone altogether (used up, dropped) is not a scramble and is not counted.
     */
    private int countMismatch(String[] cur) {
        int n = 0;
        for (int i = 0; i < SLOTS; i++) {
            if (layout[i].isEmpty() || cur[i].equals(layout[i])) continue;
            for (int j = 0; j < SLOTS; j++) {
                if (j != i && cur[j].equals(layout[i]) && !cur[j].equals(layout[j])) {
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ automatic mode (opt-in)

    /**
     * Called once per check interval (config hotbarCheckTicks, default 10 ticks = half a second) ONLY when the player
     * turned automatic mode on. Looking at the hotbar costs the server nothing. It sends swaps only when ALL of these
     * hold: the hotbar differs from the saved layout; it has not changed since the previous check (so a scramble that
     * is still happening is left alone); no screen is open; the cooldown since the last attempt has passed.
     * Then it queues the fewest swaps possible, which tick() sends hotbarSwapDelayTicks apart. It makes at most
     * hotbarAutoMaxAttempts tries per scramble, hotbarAutoCooldownSeconds apart, then stops and tells the player.
     */
    void autoCheck(Minecraft mc, int tickNo, Config cfg) {
        if (mc.player == null || mc.gameMode == null || mc.gui.screen() != null || !hasLayout() || isRestoring()) return;
        String[] cur = current(mc);
        boolean stable = lastSnapshot != null && Arrays.equals(lastSnapshot, cur);
        lastSnapshot = cur;
        if (countMismatch(cur) == 0) {
            attempts = 0;
            gaveUp = false;
            return;
        }
        if (gaveUp || !stable || tickNo < nextAttemptTick) return;
        if (attempts >= cfg.hotbarAutoMaxAttempts) {
            gaveUp = true;
            mc.player.sendSystemMessage(Component.literal("[BossTracker] Auto-restore stopped after " + attempts
                    + " tries. Use /bt hotbar restore, or /bt hotbar save to keep this layout."));
            return;
        }
        attempts++;
        nextAttemptTick = tickNo + Math.max(1, cfg.hotbarAutoCooldownSeconds) * 20;
        restore(mc);
        if (swaps.isEmpty()) {
            gaveUp = true;   // nothing movable: a saved item is not in the hotbar
            mc.player.sendSystemMessage(Component.literal(
                    "[BossTracker] Auto-restore cannot fix the hotbar (a saved item is not in it). See /bt hotbar show."));
        }
    }

    // ------------------------------------------------------------------ commands

    String save(Minecraft mc) {
        if (mc.player == null) return "Not in a world.";
        layout = current(mc);
        int n = 0;
        for (String s : layout) if (!s.isEmpty()) n++;
        try {
            Files.createDirectories(Tracker.DIR);
            Files.writeString(FILE, GSON.toJson(layout));
        } catch (Exception e) {
            return "Saved for this session, but could not write hotbar.json: " + e.getMessage();
        }
        return "Hotbar saved (" + n + " items). Use /bt hotbar restore to put them back.";
    }

    String show() {
        StringBuilder sb = new StringBuilder("Saved hotbar:");
        boolean any = false;
        for (int i = 0; i < SLOTS; i++) {
            if (layout[i].isEmpty()) continue;
            any = true;
            sb.append("  [").append(i + 1).append("] ").append(layout[i]);
        }
        return any ? sb.toString() : "No hotbar saved yet. Use /bt hotbar save.";
    }

    String clear() {
        for (int i = 0; i < SLOTS; i++) layout[i] = "";
        swaps.clear();
        try {
            Files.deleteIfExists(FILE);
        } catch (Exception ignored) {
            // nothing to do
        }
        return "Saved hotbar cleared.";
    }

    /** Works out the fewest swaps needed and queues them. tick() sends them, spaced out. */
    String restore(Minecraft mc) {
        if (mc.player == null || mc.gameMode == null) return "Not in a world.";
        if (mc.gui.screen() != null) return "Close the open screen first.";
        if (!hasLayout()) return "No hotbar saved yet. Use /bt hotbar save.";

        String[] cur = current(mc);
        swaps.clear();
        wait = 0;
        int missing = 0;
        for (int i = 0; i < SLOTS; i++) {
            if (layout[i].isEmpty() || cur[i].equals(layout[i])) continue;
            int from = -1;
            for (int j = 0; j < SLOTS; j++) {
                // take it from a slot where it is NOT already in its own saved place
                if (j != i && cur[j].equals(layout[i]) && !cur[j].equals(layout[j])) {
                    from = j;
                    break;
                }
            }
            if (from < 0) {
                missing++;
                continue;
            }
            swaps.add(new int[] {i, from});
            String t = cur[i];
            cur[i] = cur[from];
            cur[from] = t;
        }
        totalSwaps = swaps.size();
        if (totalSwaps == 0) {
            return missing == 0 ? "Hotbar already matches the saved layout."
                    : "Nothing to move. " + missing + " saved item(s) are not in your hotbar.";
        }
        return "Restoring hotbar: " + totalSwaps + " swap(s)" + (missing > 0 ? ", " + missing + " item(s) not found" : "") + ".";
    }

    /** Sends at most one queued swap, then waits delayTicks (20 ticks = 1 second) before the next one. */
    void tick(Minecraft mc, int delayTicks) {
        if (swaps.isEmpty()) return;
        if (mc.player == null || mc.gameMode == null || mc.gui.screen() != null) {
            swaps.clear();   // something changed (screen opened, left the world): stop safely
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        int[] s = swaps.poll();
        wait = Math.max(1, delayTicks) - 1;
        // "Swap" click: exchanges the stack in menu slot (36 + A) with hotbar slot B.
        mc.gameMode.handleContainerInput(InventoryMenu.CONTAINER_ID, InventoryMenu.USE_ROW_SLOT_START + s[0], s[1],
                ContainerInput.SWAP, mc.player);
        if (swaps.isEmpty()) {
            mc.player.sendSystemMessage(Component.literal("[BossTracker] Hotbar restored (" + totalSwaps + " swap(s))."));
        }
    }
}
