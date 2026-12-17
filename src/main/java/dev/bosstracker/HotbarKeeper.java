package dev.bosstracker;

import com.google.gson.Gson;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Remembers which item belongs in which hotbar slot and, ONLY when you type /bt hotbar restore, puts the items
 * back by swapping slots inside your own hotbar. This is the one place the mod sends anything to the server:
 * ordinary "swap slot" inventory clicks, exactly as if you had done it with the mouse. Nothing runs on its own.
 *
 * Items are recognised by their displayed name with digits ignored, so names that contain counters or cooldowns
 * still match. Slots that were empty when you saved are not enforced.
 */
final class HotbarKeeper {
    private static final Gson GSON = new Gson();
    private static final Path FILE = Tracker.DIR.resolve("hotbar.json");
    private static final int SLOTS = 9;
    /** Ticks between two swap clicks (20 ticks = 1 second), so the server never sees a burst. */
    private static final int SWAP_SPACING_TICKS = 4;
    /** Automatic mode: at most this many restore attempts per scramble, this many ticks apart. */
    private static final int MAX_ATTEMPTS = 3;
    private static final int ATTEMPT_GAP_TICKS = 100;

    private String[] layout = new String[SLOTS];
    private final Deque<int[]> swaps = new ArrayDeque<>();   // {hotbar slot A, hotbar slot B}
    private int totalSwaps;
    private int cooldown;
    private String[] lastSnapshot;
    private int attempts;
    private int nextAttemptTick;
    private boolean gaveUp;
    private int delayTicks = 4;
    private int wait;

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

    void setDelay(int ticks) {
        delayTicks = Math.max(1, ticks);
    }

    /** A fingerprint of the current hotbar, used to see whether it has stopped changing. */
    String currentKey(Minecraft mc) {
        return mc.player == null ? "" : String.join("\u0001", current(mc));
    }

    boolean hasLayout() {
        for (String s : layout) if (!s.isEmpty()) return true;
        return false;
    }

    boolean isRestoring() {
        return !swaps.isEmpty();
    }

    /** How many saved slots currently hold a different item. Read-only: changes nothing. */
    int mismatches(Minecraft mc) {
        if (mc.player == null) return 0;
        return countMismatch(current(mc));
    }

    private int countMismatch(String[] cur) {
        int n = 0;
        for (int i = 0; i < SLOTS; i++) if (!layout[i].isEmpty() && !cur[i].equals(layout[i])) n++;
        return n;
    }

    /**
     * Automatic mode, called once per check interval (default once a second) ONLY when the player turned it on.
     * Reading the hotbar is free. It acts only when (1) the hotbar differs from the saved layout, (2) it has not
     * changed since the previous check (so a scramble that is still happening is left alone), (3) no screen is open.
     * Then it queues the minimum number of swaps, which tick() sends 4 ticks apart. At most 3 attempts per scramble,
     * 5 seconds apart. If items are missing or it keeps getting scrambled, it stops and tells the player.
     */
    void autoCheck(Minecraft mc, int tickNo) {
        if (mc.player == null || mc.gameMode == null || mc.gui.screen() != null || !hasLayout() || isRestoring()) return;
        String[] cur = current(mc);
        boolean stable = lastSnapshot != null && java.util.Arrays.equals(lastSnapshot, cur);
        lastSnapshot = cur;
        if (countMismatch(cur) == 0) {
            attempts = 0;
            gaveUp = false;
            return;
        }
        if (gaveUp || !stable || tickNo < nextAttemptTick) return;
        if (attempts >= MAX_ATTEMPTS) {
            gaveUp = true;
            mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "[BossTracker] Auto-restore stopped after " + MAX_ATTEMPTS + " tries. Fix it by hand or use /bt hotbar restore."));
            return;
        }
        attempts++;
        nextAttemptTick = tickNo + ATTEMPT_GAP_TICKS;
        restore(mc);
        if (swaps.isEmpty()) {
            gaveUp = true;
            mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "[BossTracker] Auto-restore cannot fix the hotbar (a saved item is not in it). Use /bt hotbar show to see the saved layout."));
        }
    }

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

    /** Works out the swaps needed and queues them. They are carried out one per tick by tick(). */
    String restore(Minecraft mc) {
        if (mc.player == null || mc.gameMode == null) return "Not in a world.";
        if (mc.gui.screen() != null) return "Close the open screen first.";
        boolean any = false;
        for (String s : layout) if (!s.isEmpty()) any = true;
        if (!any) return "No hotbar saved yet. Use /bt hotbar save.";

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

    /** Carry out at most one queued swap per tick. */
    void tick(Minecraft mc) {
        if (swaps.isEmpty()) return;
        if (mc.player == null || mc.gameMode == null || mc.gui.screen() != null) {
            swaps.clear();   // something changed (screen opened, left the world): stop safely
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        int[] s = swaps.poll();
        cooldown = SWAP_SPACING_TICKS - 1;
        wait = delayTicks - 1;
        // "Swap" click: exchanges the stack in menu slot (36 + A) with hotbar slot B.
        mc.gameMode.handleContainerInput(InventoryMenu.CONTAINER_ID, InventoryMenu.USE_ROW_SLOT_START + s[0], s[1],
                ContainerInput.SWAP, mc.player);
        if (swaps.isEmpty()) {
            mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "[BossTracker] Hotbar restored (" + totalSwaps + " swap(s))."));
        }
    }
}
