package dev.bosstracker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    public String bossDeathPattern = DEFAULT_DEATH;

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
    public String buffStartPattern = DEFAULT_BUFF_START;

    /** GUESS. Example: "Your ruble buff has expired" */
    public String buffEndPattern = DEFAULT_BUFF_END;

    /** Real line: "Click again to buy +50% Rubles for 15 minutes for 2,500 Rubles." Needs groups "pct" and "cost". */
    public String buffCostPattern = "(?i)click again to buy \\+?(?<pct>\\d+)%\\s+rubles for [^.]*? for (?<cost>[\\d,]+) rubles";
    /** When a ruble buff ends, report in chat what it earned and whether it paid for itself. */
    public boolean buffSummary = true;

    /**
     * Kill announcements everyone on the server sees, including kills by OTHER players. Each needs groups "boss" and
     * "killer". They only start respawn timers; statistics still count only your own kills.
     */
    public List<String> broadcastKillPatterns = new ArrayList<>(List.of(
            "^\\[Broadcast\\] Looks like someone killed (?<boss>.+?), I think it was (?<killer>\\w+)",
            "^\\[Broadcast\\] Looks like (?<boss>.+?) has been slain by (?<killer>\\w+)",
            "^\\[Broadcast\\] (?<boss>[^\\[]+?) got killed by (?<killer>\\w+)",
            "^\\[Broadcast\\] It appears the almighty (?<boss>.+?) has been banished by (?<killer>\\w+)"));
    /** The sidebar line with your ruble balance, e.g. "Rubles: * 408.96k". Needs group "num"; "suf" (k, m, b) is optional. */
    public String balancePattern = "(?i)rubles[^0-9]*(?<num>\\d[\\d,]*(?:\\.\\d+)?)\\s*(?<suf>[kmbt])?";
    /** Use the balance change on the scoreboard (it includes rubles that never show in chat) in the buff report. */
    public boolean buffUseBalance = true;

    /** When the boss on the left is killed, the bosses on the right also get a timer of the same length. */
    public Map<String, List<String>> linkedTimers = new LinkedHashMap<>();
    /** Length of a farming session started with /bt session start and no number. */
    public int sessionDefaultMinutes = 60;

    /** VERIFIED (from the wiki screenshots). Applied to Boss Wiki page text, e.g. "Respawn 28m 2s". Group "time". */
    public String screenRespawnPattern = "(?i)\\brespawn\\b\\D*(?<time>\\d[\\dhms ]*)";

    /** Your own override per boss in seconds, e.g. "Loki": 1680. Beats the wiki and the built-in list. Names ignore spaces and case. */
    public Map<String, Integer> respawnSeconds = new LinkedHashMap<>();

    /** Counted in the statistics but never given a respawn timer (mass-spawn mobs). Manage with /bt notimer. */
    public List<String> noTimerBosses = new ArrayList<>(List.of("EvilElf"));
    /** Completely ignored: no timer and no statistics. Empty by default. */
    public List<String> ignoreBosses = new ArrayList<>();

    /**
     * "Gemstone:" drops whose name matches this are counted as ROYAL gemstones (everything else is a plain gemstone).
     * Default: quality + type, e.g. "Flawless Emerald", "Chipped Diamond".
     */
    public String royalGemPattern = "(?i)^(chipped|flawed|normal|flawless|perfect)\\s+(amethyst|skull|topaz|diamond|emerald|ruby|sapphire)$";

    public int defaultRespawnSeconds = 1800;
    /** Loot lines up to this many seconds BEFORE a kill message are credited to that boss (they often arrive first). */
    public int attributionBeforeSeconds = 3;
    /** Loot lines up to this many seconds AFTER your kill message are credited to that boss. */
    public int attributionWindowSeconds = 5;
    /** Ignore a second death message for the same boss within this many seconds. */
    public int dedupeSeconds = 5;

    /** Show a warning (chat once, plus a HUD line) when your hotbar no longer matches the saved layout. Read-only. */
    public boolean hotbarAlert = true;

    /** OFF by default. When on, a scrambled hotbar is put back automatically (/bt hotbar auto on|off). */
    public boolean autoRestoreHotbar = false;
    /** How often the hotbar is checked, in game ticks (20 ticks = 1 second; 10 = twice a second). Minimum 5. Checking sends nothing to the server. */
    public int hotbarCheckTicks = 10;
    /** Ticks between two swap clicks when restoring. Higher = gentler on the server. */
    public int hotbarSwapDelayTicks = 4;
    /** Automatic mode gives up after this many tries for one scramble. */
    public int hotbarAutoMaxAttempts = 3;
    /** Minimum seconds between automatic tries. */
    public int hotbarAutoCooldownSeconds = 5;

    // ---- Timer HUD look. Easiest to change with /bt hud (drag, size, colours). Colours are #RRGGBB.
    public boolean showHud = true;
    public int hudX = 6;
    public int hudY = 6;
    /** Size multiplier, 0.5 to 3.0. */
    public double hudScale = 1.0;
    public boolean hudBackground = false;
    /** Background darkness, 0 (invisible) to 255 (solid). */
    public int hudBackgroundOpacity = 110;
    public boolean hudShadow = true;
    /** Colour timers by time left: far, medium (under hudMediumSeconds), soon (under hudSoonSeconds). */
    public boolean hudColorByTime = true;
    public int hudMediumSeconds = 300;
    public int hudSoonSeconds = 60;
    public int hudMaxLines = 12;
    public boolean hudShowBuff = true;
    public boolean hudShowRespawned = true;
    /** default, colorblind, contrast or plain. Choosing one in /bt hud overwrites the colours below. */
    public String hudPreset = "default";
    public String hudColorFar = "#FFFFFF";
    public String hudColorMedium = "#FFD94A";
    public String hudColorSoon = "#FF8A3D";
    public String hudColorReady = "#55FF55";
    public String hudColorBuff = "#FFAA00";
    public String hudColorWarn = "#FF5555";

    public Config() {
        linkedTimers.put("Floating Lich King", new ArrayList<>(List.of("Skeleton King")));
        categoryPatterns.put("royal gemstone", "(?i)^\\P{L}*royal\\s+gemstone\\W+(?<item>.+)$");
        categoryPatterns.put("gemstone", "(?i)^\\P{L}*gemstone:\\s*\\P{L}*(?<item>.+)$");
        categoryPatterns.put("rune", "(?i)^\\P{L}*rune:\\s*\\P{L}*(?<item>.+?)(?:\\s*\\(.*\\))?$");
    }

    private static final String[] PRESETS = {"default", "colorblind", "contrast", "plain"};

    /** "#RRGGBB" to an opaque ARGB int, or the fallback if the text is not a valid colour. */
    public static int rgb(String hex, int fallback) {
        try {
            String h = hex.trim();
            if (h.startsWith("#")) h = h.substring(1);
            if (h.length() != 6) return fallback;
            return 0xFF000000 | Integer.parseInt(h, 16);
        } catch (Exception e) {
            return fallback;
        }
    }

    public void applyPreset(String name) {
        switch (name) {
            case "colorblind" -> setColors("#FFFFFF", "#56B4E9", "#E69F00", "#F0E442", "#CC79A7", "#D55E00");
            case "contrast" -> setColors("#FFFFFF", "#FFFF00", "#FF0000", "#00FF00", "#00FFFF", "#FF00FF");
            case "plain" -> setColors("#FFFFFF", "#FFFFFF", "#FFFFFF", "#FFFFFF", "#FFFFFF", "#FFFFFF");
            default -> {
                name = "default";
                setColors("#FFFFFF", "#FFD94A", "#FF8A3D", "#55FF55", "#FFAA00", "#FF5555");
            }
        }
        hudPreset = name;
    }

    private void setColors(String far, String medium, String soon, String ready, String buff, String warn) {
        hudColorFar = far;
        hudColorMedium = medium;
        hudColorSoon = soon;
        hudColorReady = ready;
        hudColorBuff = buff;
        hudColorWarn = warn;
    }

    /** Next colour scheme, saved. */
    public void cyclePreset() {
        int i = java.util.Arrays.asList(PRESETS).indexOf(hudPreset);
        applyPreset(PRESETS[(i + 1) % PRESETS.length]);
        save();
    }

    public void resetHud() {
        hudX = 6;
        hudY = 6;
        hudScale = 1.0;
        hudBackground = false;
        hudBackgroundOpacity = 110;
        hudShadow = true;
        hudColorByTime = true;
        applyPreset("default");
    }

    // Patterns written from real server messages. Older config files that still hold the first guesses are upgraded.
    private static final String DEFAULT_DEATH = "^(?<boss>[^\\[\\s][^\\[]{0,40}?) got killed by (?<killer>[^,]+)";
    private static final String DEFAULT_BUFF_START = "(?i)ruble shop\\W+\\+?(?<pct>\\d+)%\\s+rubles from kills for (?<time>\\d+\\s*[a-z]+)";
    private static final String DEFAULT_BUFF_END = "(?i)ruble buff has (?:expired|worn off)";
    private static final String OLD_DEATH = "^(?<boss>[^\\s\\[]+) got killed by (?<killer>[^,]+)";
    private static final String OLD_BUFF_START = "(?i)ruble buff has started.*?\\((?<time>[^)]+)\\)";
    private static final String OLD_BUFF_END = "(?i)ruble buff has expired";

    /** Replaces settings that are still the old defaults with the improved ones. Returns true if anything changed. */
    private boolean migrate() {
        boolean changed = false;
        if (OLD_DEATH.equals(bossDeathPattern)) {
            bossDeathPattern = DEFAULT_DEATH;
            changed = true;
        }
        if (OLD_BUFF_START.equals(buffStartPattern)) {
            buffStartPattern = DEFAULT_BUFF_START;
            changed = true;
        }
        if (OLD_BUFF_END.equals(buffEndPattern)) {
            buffEndPattern = DEFAULT_BUFF_END;
            changed = true;
        }
        if (hotbarCheckTicks == 20) {   // the old default; the new default is 10 (twice a second)
            hotbarCheckTicks = 10;
            changed = true;
        }
        if (noTimerBosses == null) {
            noTimerBosses = new ArrayList<>(List.of("EvilElf"));
            changed = true;
        }
        // An earlier version ignored EvilElf completely. It should be counted in statistics but not timed.
        if (ignoreBosses != null && ignoreBosses.size() == 1 && "EvilElf".equalsIgnoreCase(ignoreBosses.get(0))) {
            ignoreBosses = new ArrayList<>();
            changed = true;
        }
        return changed;
    }

    public static Config load() {
        Path file = Tracker.DIR.resolve("config.json");
        try {
            Files.createDirectories(Tracker.DIR);
            if (Files.exists(file)) {
                Config c = GSON.fromJson(Files.readString(file), Config.class);
                if (c != null) {
                    if (c.migrate()) c.save();
                    return c;
                }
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
