package dev.bosstracker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * User-editable settings, stored in  .minecraft/config/bosstracker/config.json
 *
 * All patterns are Java regular expressions matched against chat lines with colour codes removed.
 * Patterns marked VERIFIED were written from real log lines. Patterns marked GUESS were not seen yet.
 * Use /bt dump to see the real lines, edit the pattern here, then run /bt reload.
 */
public final class Config {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Your own player name. Leave empty to detect it automatically. */
    public String playerName = "";

    /**
     * VERIFIED. Needs named groups "boss" and (optionally) "killer".
     * Real lines: "HydraKing got killed by [Mod]~Name,Continue to face Ares!!" and "Kraken got killed by ..., Good job!"
     * Boss names arrive without spaces (HydraKing); the mod matches them to wiki names (Hydra King) ignoring spaces.
     */
    public String bossDeathPattern = "^(?<boss>[^\\s\\[]+) got killed by (?<killer>[^,]+)";

    /** VERIFIED. Named group "items" holds a comma-separated list, e.g. "Rare drop: Lesser Soul Dust x10, Soul Dust" */
    public String rareDropPattern = "(?i)^\\P{L}*rare drop:\\s*(?<items>.+)$";

    /**
     * Separate one-item loot lines. The first matching entry wins. Each needs a named group "item".
     * "gemstone" and "rune" are VERIFIED ("Gemstone: Sunfire Ruby", "Rune: Rune of Gallows (in your rune bag)").
     * "royal gemstone" is a GUESS (not seen in the log yet).
     */
    public Map<String, String> categoryPatterns = new LinkedHashMap<>();

    /** VERIFIED. Named group "amount". Real line: "You loot 121.0 Rubles." */
    public String rublesPattern = "(?i)^you loot (?<amount>[\\d,]+(?:\\.\\d+)?) rubles";

    /** GUESS. Named group "time". Example: "Your ruble buff has started (15 minutes)" */
    public String buffStartPattern = "(?i)ruble buff has started.*?\\((?<time>[^)]+)\\)";

    /** GUESS. Example: "Your ruble buff has expired" */
    public String buffEndPattern = "(?i)ruble buff has expired";

    /** VERIFIED (from the wiki screenshots). Applied to Boss Wiki page text, e.g. "Respawn 28m 2s". Group "time". */
    public String screenRespawnPattern = "(?i)\\brespawn\\b\\D*(?<time>\\d[\\dhms ]*)";

    /** Your own override per boss in seconds, e.g. "Loki": 1680. Beats the wiki and the built-in list. Names ignore spaces and case. */
    public Map<String, Integer> respawnSeconds = new LinkedHashMap<>();

    public int defaultRespawnSeconds = 1800;
    /** Loot lines up to this many seconds BEFORE a kill message are credited to that boss (they often arrive first). */
    public int attributionBeforeSeconds = 3;
    /** Loot lines up to this many seconds AFTER your kill message are credited to that boss. */
    public int attributionWindowSeconds = 5;
    /** Ignore a second death message for the same boss within this many seconds. */
    public int dedupeSeconds = 5;

    /** Show a warning (chat once, plus a HUD line) when your hotbar no longer matches the saved layout. Read-only. */
    public boolean hotbarAlert = true;

    /** OFF by default. When on, a scrambled hotbar is put back automatically (see /bt hotbar auto on|off). */
    public boolean autoRestoreHotbar = false;
    /** How often the hotbar is checked, in game ticks. 20 ticks = 1 second. The check itself sends nothing. */
    public int hotbarCheckTicks = 20;

    /** Restore the hotbar automatically after a scramble (off by default; /bt hotbar auto on|off). */
    public boolean hotbarAutoRestore = false;
    /** Ticks (20 per second) between two swap clicks. Higher = gentler on the server. */
    public int hotbarSwapDelayTicks = 4;
    /** Give up after this many automatic attempts for one scramble. */
    public int hotbarAutoMaxAttempts = 3;
    /** Minimum seconds between automatic attempts. */
    public int hotbarAutoCooldownSeconds = 5;

    public boolean showHud = true;
    public int hudX = 6;
    public int hudY = 6;

    public Config() {
        categoryPatterns.put("royal gemstone", "(?i)^\\P{L}*royal\\s+gemstone\\W+(?<item>.+)$");
        categoryPatterns.put("gemstone", "(?i)^\\P{L}*gemstone:\\s*\\P{L}*(?<item>.+)$");
        categoryPatterns.put("rune", "(?i)^\\P{L}*rune:\\s*\\P{L}*(?<item>.+?)(?:\\s*\\(.*\\))?$");
    }

    public static Config load() {
        Path file = Tracker.DIR.resolve("config.json");
        try {
            Files.createDirectories(Tracker.DIR);
            if (Files.exists(file)) {
                Config c = GSON.fromJson(Files.readString(file), Config.class);
                if (c != null) return c;
            }
        } catch (Exception e) {
            BossTrackerClient.LOG.warn("Could not read config, using defaults", e);
        }
        Config c = new Config();
        c.save();
        return c;
    }

    public void save() {
        try {
            Files.createDirectories(Tracker.DIR);
            Files.writeString(Tracker.DIR.resolve("config.json"), GSON.toJson(this));
        } catch (Exception e) {
            BossTrackerClient.LOG.warn("Could not write config", e);
        }
    }
}
