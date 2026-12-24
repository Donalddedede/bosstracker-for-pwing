package dev.bosstracker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Holds all state: respawn timers, drop statistics, ruble buff. Reads text, writes only to
 * .minecraft/config/bosstracker/. Contains no network, process or reflection code.
 *
 * Bosses are identified by a "key" (lower-case letters and digits only), so the chat name "HydraKing",
 * the wiki name "Hydra King" and a typed "hydra king" are all the same boss.
 */
public final class Tracker {
    public static final Path DIR = FabricLoader.getInstance().getConfigDir().resolve("bosstracker");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern QTY = Pattern.compile("^(?<name>.*?)\\s*\u00d7\\s*(?<qty>\\d+)$");
    private static final long PENDING_MAX_AGE_MS = 15_000L;

    public static final class BossStats {
        public int kills;
        public int sinceGem;                 // kills since the last plain "gemstone" drop (wiki: pity after 5)
        public double rubles;
        public Map<String, Integer> drops = new TreeMap<>();       // item -> total quantity
        public Map<String, Integer> categories = new TreeMap<>();  // gemstone / rune ... -> count
        public Map<String, Integer> categoryItems = new TreeMap<>(); // "gemstone: Sunfire Ruby" -> count
    }

    public static final class Data {
        public Map<String, BossStats> bosses = new TreeMap<>();     // key -> stats
        public Map<String, String> names = new HashMap<>();         // key -> display name
        public Map<String, Long> timers = new LinkedHashMap<>();    // key -> epoch ms when it respawns
        public Map<String, Long> learnedRespawn = new LinkedHashMap<>(); // key -> full interval in seconds
        public long buffEndsAt;
        public String buffLabel;                                    // e.g. "+100%"
        public int buffPct;                                         // bonus of the current/last buff, e.g. 100
        public long buffSeconds;                                    // its length
        public long buffStartedAt;                                  // epoch ms, 0 = no unreported buff
        public long buffCost;                                       // rubles paid for it, 0 = unknown
        public int buffsCounted;                                    // buffs with a known cost, all time
        public double buffNetTotal;                                 // their summed profit, all time
        public String lastBuffReport;
        public double buffBalanceStart = -1;                        // scoreboard balance just after the buff began, -1 = unknown
        public long buffBalanceStartAt;
        public double buffBalanceRes;                               // how coarse that reading was (the sidebar rounds)
        // farming session (stats counted only between start and end)
        public boolean sessionActive;
        public long sessionStart;
        public long sessionEnd;                                     // planned end, epoch ms
        public long sessionEndedAt;                                 // actual end, 0 while running
        public double sessionRubles;                                // every "You loot N Rubles" line during it
        public Map<String, BossStats> sessionBosses = new TreeMap<>();
        public String lastBoss;                                     // key of your latest own kill
        public long lastBossAt;
    }

    public static final int KIND_TIMER = 0;
    public static final int KIND_READY = 1;
    public static final int KIND_BUFF = 2;
    public static final int KIND_SESSION = 3;

    /** One line of the timer HUD. kind is KIND_TIMER, KIND_READY or KIND_BUFF. */
    public record HudLine(String text, int kind, long remainingMs) {}

    /** One loot line waiting to be credited to a boss. */
    private static final class Ev {
        long time;
        String cat;     // null for a plain rare drop or rubles
        String item;    // item name, null for rubles
        int qty = 1;
        double rubles;
        boolean claimed;
    }

    private Config cfg;
    private Data data;
    private boolean dirty;
    private String playerName = "";

    private Pattern death, rareDrop, rubles, buffStart, buffEnd, screenResp, royalGem;
    private final Map<String, Pattern> categories = new LinkedHashMap<>();
    private final Deque<String> recentChat = new ArrayDeque<>();
    private final List<Ev> pending = new ArrayList<>();
    private final Map<String, Long> lastKillSeen = new HashMap<>();
    private final Set<String> notified = new HashSet<>();
    private final Set<String> ignored = new HashSet<>();
    private final Set<String> noTimer = new HashSet<>();
    private final Deque<double[]> rubleLog = new ArrayDeque<>();   // {time ms, amount} of EVERY "You loot N Rubles" line
    private final long logStartedAt = System.currentTimeMillis();
    private final Deque<String> outbox = new ArrayDeque<>();       // chat notes waiting to be shown
    private Pattern buffCost;
    private Pattern balance;
    private final List<Pattern> broadcast = new ArrayList<>();
    private final Deque<String> unmatchedKills = new ArrayDeque<>();
    private static final Pattern KILLISH = Pattern.compile("(?i)\\b(killed|slain|defeated|banished|has fallen)\\b");
    private double lastBalance = -1;
    private double lastBalanceRes;
    private long lastBalanceAt;
    private String lastBalanceText = "";
    private boolean awaitingStart;
    private long awaitStartAt;
    private long finishAt;
    private long pendingEndMs;
    private final Map<String, List<String>> links = new HashMap<>();   // killed boss key -> bosses that also get a timer
    private boolean sessionFinished;
    private int pendingCostPct;
    private long pendingCost;
    private long pendingCostAt;
    private List<String> lastScreen = new ArrayList<>();
    private volatile List<HudLine> hudCache = List.of();
    private final Map<String, Integer> builtinSeconds = new HashMap<>();   // key -> seconds
    private final Map<String, String> builtinNames = new HashMap<>();      // key -> nice display name

    public Tracker(Config cfg) {
        this.cfg = cfg;
        this.data = loadData();
        BuiltInTimes.SECONDS.forEach((name, secs) -> {
            builtinSeconds.put(key(name), secs);
            builtinNames.put(key(name), name);
        });
        BuiltInTimes.ALIASES.forEach((name, secs) -> builtinSeconds.put(key(name), secs));
        compile();
    }

    // ------------------------------------------------------------------ setup

    public void reload(Config newCfg) {
        this.cfg = newCfg;
        compile();
    }

    /** Called by the client once the player exists. A name set in config.json takes priority. */
    public void setPlayerName(String name) {
        this.playerName = name == null ? "" : name;
    }

    private void compile() {
        death = pat(cfg.bossDeathPattern);
        rareDrop = pat(cfg.rareDropPattern);
        rubles = pat(cfg.rublesPattern);
        buffStart = pat(cfg.buffStartPattern);
        buffEnd = pat(cfg.buffEndPattern);
        screenResp = pat(cfg.screenRespawnPattern);
        royalGem = pat(cfg.royalGemPattern);
        buffCost = pat(cfg.buffCostPattern);
        balance = pat(cfg.balancePattern);
        broadcast.clear();
        if (cfg.broadcastKillPatterns != null) {
            for (String rx : cfg.broadcastKillPatterns) {
                Pattern p = pat(rx);
                if (p != null) broadcast.add(p);
            }
        }
        rebuildLinks();
        noTimer.clear();
        if (cfg.noTimerBosses != null) for (String n : cfg.noTimerBosses) noTimer.add(key(n));
        ignored.clear();
        if (cfg.ignoreBosses != null) for (String n : cfg.ignoreBosses) ignored.add(key(n));
        categories.clear();
        cfg.categoryPatterns.forEach((name, rx) -> {
            Pattern p = pat(rx);
            if (p != null) categories.put(name, p);
        });
    }

    private static Pattern pat(String regex) {
        try {
            return regex == null || regex.isBlank() ? null : Pattern.compile(regex);
        } catch (Exception e) {
            BossTrackerClient.LOG.warn("Bad pattern in config: {}", regex);
            return null;
        }
    }

    private static Data loadData() {
        Path file = DIR.resolve("data.json");
        try {
            Files.createDirectories(DIR);
            if (Files.exists(file)) {
                Data d = GSON.fromJson(Files.readString(file), Data.class);
                if (d != null) return d;
            }
        } catch (Exception e) {
            BossTrackerClient.LOG.warn("Could not read data.json, starting fresh", e);
        }
        return new Data();
    }

    public void save() {
        if (!dirty) return;
        try {
            Files.createDirectories(DIR);
            Files.writeString(DIR.resolve("data.json"), GSON.toJson(data));
            dirty = false;
        } catch (Exception e) {
            BossTrackerClient.LOG.warn("Could not write data.json", e);
        }
    }

    // ------------------------------------------------------------------ names

    public static String strip(String s) {
        return s.replaceAll("\u00a7.", "").replaceAll("\\s+", " ").trim();
    }

    /** "Hydra King", "HydraKing" and "hydra king" all become "hydraking". */
    static String key(String name) {
        return name.replaceAll("\\(.*?\\)", "").replaceAll("[^\\p{L}\\p{N}]", "").toLowerCase(Locale.ROOT);
    }

    private void rememberName(String key, String display, boolean overwrite) {
        if (key.isEmpty()) return;
        if (!overwrite && builtinNames.containsKey(key)) return;
        if (overwrite || !data.names.containsKey(key)) {
            data.names.put(key, display.trim());
            dirty = true;
        }
    }

    private String display(String key) {
        String nice = builtinNames.get(key);
        return nice != null ? nice : data.names.getOrDefault(key, key);
    }

    // ------------------------------------------------------------------ chat parsing

    /** Called for every chat or system message the client receives. Purely passive. */
    public void onMessage(String raw) {
        String s = strip(raw);
        if (s.isEmpty()) return;
        long now = System.currentTimeMillis();

        recentChat.addLast(LocalTime.now().format(CLOCK) + " | " + s);
        while (recentChat.size() > 400) recentChat.removeFirst();

        try {
            Matcher m;
            if (buffCost != null && (m = buffCost.matcher(s)).find()) {
                // the shop shows the price before you confirm; remember it for the buff that starts next
                String pctText = optionalGroup(m, "pct");
                pendingCostPct = pctText == null ? 0 : Integer.parseInt(pctText);
                pendingCost = Long.parseLong(m.group("cost").replace(",", ""));
                pendingCostAt = now;
            }
            if (buffEnd != null && buffEnd.matcher(s).find()) {
                if (data.buffStartedAt > 0) requestFinish(now);
                data.buffEndsAt = 0;
                dirty = true;
            }
            if (buffStart != null && (m = buffStart.matcher(s)).find()) {
                long secs = parseDuration(m.group("time"));
                if (secs > 0) {
                    if (data.buffStartedAt > 0) finishBuff(now);   // a new buff replaced one that was still running
                    data.buffEndsAt = now + secs * 1000L;
                    String pct = optionalGroup(m, "pct");
                    data.buffLabel = pct == null ? null : "+" + pct + "%";
                    data.buffPct = pct == null ? 0 : Integer.parseInt(pct);
                    data.buffSeconds = secs;
                    data.buffStartedAt = now;
                    data.buffBalanceStart = -1;       // read the balance a moment later, once the price has been taken off
                    awaitingStart = true;
                    awaitStartAt = now + 2000L;
                    finishAt = 0;
                    boolean priceFresh = pendingCost > 0 && now - pendingCostAt <= 120_000L
                            && (pendingCostPct == 0 || pendingCostPct == data.buffPct);
                    data.buffCost = priceFresh ? pendingCost : 0;
                    pendingCost = 0;
                    dirty = true;
                }
            }
            if (death != null && (m = death.matcher(s)).find()) {
                recordKill(m.group("boss"), optionalGroup(m, "killer"), now);
                return;
            }
            for (Pattern bp : broadcast) {   // "[Broadcast] ..." kill announcements, including other players' kills
                if ((m = bp.matcher(s)).find()) {
                    recordKill(m.group("boss"), optionalGroup(m, "killer"), now);
                    return;
                }
            }
            if (rareDrop != null && (m = rareDrop.matcher(s)).find()) {
                for (Ev ev : parseItems(m.group("items"))) addEvent(ev, now);
                return;
            }
            for (Map.Entry<String, Pattern> e : categories.entrySet()) {
                if ((m = e.getValue().matcher(s)).find()) {
                    // One line can hold several items: "Flawed Ruby, <gem> Scathe Spinel III (saved), ..."
                    for (String part : m.group("item").split("\\s*,\\s*\\P{L}*")) {
                        // drop trailing notes such as "(saved)" or "(in your rune bag)"
                        String item = part.replaceAll("\\s*\\([^)]*\\)\\s*$", "").trim();
                        if (item.isEmpty()) continue;
                        Ev ev = new Ev();
                        ev.cat = (e.getKey().equals("gemstone") && royalGem != null && royalGem.matcher(item).matches())
                                ? "royal gemstone" : e.getKey();
                        ev.item = item;
                        addEvent(ev, now);
                    }
                    return;
                }
            }
            if (rubles != null && (m = rubles.matcher(s)).find()) {
                Ev ev = new Ev();
                ev.rubles = Double.parseDouble(m.group("amount").replace(",", ""));
                logRubles(now, ev.rubles);
                addEvent(ev, now);
            } else if (KILLISH.matcher(s).find() && (!s.startsWith("[") || s.startsWith("[Broadcast]"))
                    && !unmatchedKills.contains(s)) {
                // sounds like a kill but matched nothing: keep it so /bt unmatched can show what the mod is missing
                unmatchedKills.addLast(LocalTime.now().format(CLOCK) + " | " + s);
                while (unmatchedKills.size() > 30) unmatchedKills.removeFirst();
            }
        } catch (Exception e) {
            // Most likely a pattern missing its named group, or a number that did not parse.
            BossTrackerClient.LOG.warn("Pattern problem on line \"{}\": {}", s, e.toString());
        }
    }

    private static String optionalGroup(Matcher m, String name) {
        try {
            return m.group(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** "A, B x10, C (saved)" -> events. Also copes with items glued together after a quantity. */
    private static List<Ev> parseItems(String list) {
        List<Ev> out = new ArrayList<>();
        for (String part : list.split(",\\s*")) {
            for (String piece : part.split("(?<=\u00d7\\d{1,4})\\s+(?=\\S)")) {
                String sub = piece.trim().replaceAll("\\s*\\(saved\\)\\s*$", "");
                int qty = 1;
                Matcher q = QTY.matcher(sub);
                if (q.find()) {
                    sub = q.group("name");
                    qty = Integer.parseInt(q.group("qty"));
                }
                sub = sub.replaceAll("^[^\\p{L}\\p{N}\\[]+|[^\\p{L}\\p{N}\\])!.']+$", "").trim();
                if (sub.isEmpty()) continue;
                Ev ev = new Ev();
                ev.item = sub;
                ev.qty = qty;
                out.add(ev);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ kills and loot

    private void recordKill(String bossRaw, String killer, long now) {
        String key = key(bossRaw);
        if (key.isEmpty() || ignored.contains(key)) return;
        Long seen = lastKillSeen.get(key);
        if (seen != null && now - seen < cfg.dedupeSeconds * 1000L) return;
        lastKillSeen.put(key, now);

        rememberName(key, bossRaw, false);
        boolean noTimerBoss = noTimer.contains(key);
        if (!noTimerBoss) startTimerKey(key, respawnFor(key) * 1000L);   // any kill of this boss restarts its timer
        List<String> linked = links.get(key);
        if (linked != null && !noTimerBoss) {
            for (String other : linked) {   // e.g. Floating Lich King -> Skeleton King, for the same length of time
                String otherKey = key(other);
                if (otherKey.isEmpty() || otherKey.equals(key)) continue;
                rememberName(otherKey, other, false);
                startTimerKey(otherKey, respawnFor(key) * 1000L);
            }
        }

        String me = !cfg.playerName.isBlank() ? cfg.playerName : playerName;
        boolean mine = me.isBlank() || killer == null || killer.toLowerCase(Locale.ROOT).contains(me.toLowerCase(Locale.ROOT));
        if (!mine) return;

        BossStats bs = stats(key);
        bs.kills++;
        bs.sinceGem++;
        if (sessionOn(now)) {
            BossStats ss = sessionStats(key);
            ss.kills++;
            ss.sinceGem++;
        }
        // A mass-spawn mob killed while a real boss's loot is still arriving must not steal that boss's loot.
        boolean keepCurrent = noTimerBoss && data.lastBoss != null && !noTimer.contains(data.lastBoss)
                && now - data.lastBossAt <= cfg.attributionWindowSeconds * 1000L;
        if (!keepCurrent) {
            data.lastBoss = key;
            data.lastBossAt = now;
            // Loot lines often arrive a moment BEFORE the kill message, so claim recent unclaimed ones.
            for (Ev ev : pending) {
                if (!ev.claimed && now - ev.time <= cfg.attributionBeforeSeconds * 1000L) apply(key, ev, now);
            }
        }
        dirty = true;
    }

    private void addEvent(Ev ev, long now) {
        ev.time = now;
        if (data.lastBoss != null && now - data.lastBossAt <= cfg.attributionWindowSeconds * 1000L) {
            apply(data.lastBoss, ev, now);
            return;
        }
        pending.add(ev);
        pending.removeIf(p -> now - p.time > PENDING_MAX_AGE_MS || p.claimed);
    }

    /** Credits a loot line to a boss, in the all-time statistics and, if one is running, in the session. */
    private void apply(String key, Ev ev, long now) {
        applyTo(stats(key), ev);
        if (sessionOn(now)) applyTo(sessionStats(key), ev);
    }

    private void applyTo(BossStats bs, Ev ev) {
        ev.claimed = true;
        if (ev.cat != null) {
            bs.categories.merge(ev.cat, 1, Integer::sum);
            bs.categoryItems.merge(ev.cat + ": " + ev.item, 1, Integer::sum);
            if (ev.cat.equals("gemstone")) bs.sinceGem = 0;
        } else if (ev.item != null) {
            bs.drops.merge(ev.item, ev.qty, Integer::sum);
        } else {
            bs.rubles += ev.rubles;
        }
        dirty = true;
    }

    private BossStats stats(String key) {
        BossStats bs = data.bosses.get(key);
        if (bs == null) {
            bs = new BossStats();
            data.bosses.put(key, bs);
            dirty = true;
        }
        return bs;
    }

    // ------------------------------------------------------------------ timers

    public void startTimer(String boss, long durationMs) {
        String key = key(boss);
        rememberName(key, boss, false);
        startTimerKey(key, durationMs);
    }

    private void startTimerKey(String key, long durationMs) {
        data.timers.put(key, System.currentTimeMillis() + durationMs);
        notified.remove(key);
        dirty = true;
    }

    public void clearTimers() {
        data.timers.clear();
        dirty = true;
    }

    public boolean clearTimer(String boss) {
        boolean removed = data.timers.remove(key(boss)) != null;
        if (removed) dirty = true;
        return removed;
    }

    private long respawnFor(String key) {
        for (Map.Entry<String, Integer> e : cfg.respawnSeconds.entrySet()) {
            if (key(e.getKey()).equals(key)) return e.getValue();
        }
        Long learned = data.learnedRespawn.get(key);
        if (learned != null) return learned;
        Integer builtin = builtinSeconds.get(key);
        return builtin != null ? builtin : cfg.defaultRespawnSeconds;
    }

    /** Called about once a second. Returns messages to show the player (timers that just finished). */
    public List<String> tickSecond() {
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<>();
        Iterator<Map.Entry<String, Long>> it = data.timers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (now >= e.getValue() && notified.add(e.getKey())) out.add(display(e.getKey()) + " should have respawned.");
            if (now > e.getValue() + 60_000L) {
                it.remove();
                notified.remove(e.getKey());
                dirty = true;
            }
        }
        if (data.buffEndsAt > 0 && now > data.buffEndsAt + 5_000L) {
            if (data.buffStartedAt > 0) requestFinish(data.buffEndsAt);   // no end message seen: use the scheduled end
            data.buffEndsAt = 0;
            dirty = true;
        }
        if (finishAt > 0 && now >= finishAt) {   // the scoreboard has had a moment to catch up
            long endMs = pendingEndMs;
            finishAt = 0;
            finishBuff(endMs);
        }
        if (data.buffStartedAt > 0 && data.buffEndsAt == 0 && finishAt == 0) data.buffStartedAt = 0;   // leftover from a closed game
        if (data.sessionActive && now >= data.sessionEnd) finishSession(data.sessionEnd);
        while (!outbox.isEmpty()) out.add(outbox.poll());
        return out;
    }

    /** Rebuild the on-screen lines (call a few times per second, not every frame). */
    public void refreshHud() {
        hudCache = buildHudLines();
    }

    public List<HudLine> hudLines() {
        return hudCache;
    }

    private List<HudLine> buildHudLines() {
        long now = System.currentTimeMillis();
        List<HudLine> out = new ArrayList<>();
        if (sessionOn(now)) out.add(new HudLine("Farm session: " + fmt(data.sessionEnd - now), KIND_SESSION, data.sessionEnd - now));
        if (data.buffEndsAt > now) out.add(new HudLine("Ruble buff" + (data.buffLabel != null ? " " + data.buffLabel : "") + ": " + fmt(data.buffEndsAt - now), KIND_BUFF, data.buffEndsAt - now));
        data.timers.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> {
            long rem = e.getValue() - now;
            String name = display(e.getKey());
            if (rem > 0) out.add(new HudLine(name + ": " + fmt(rem), KIND_TIMER, rem));
            else out.add(new HudLine(name + ": RESPAWNED", KIND_READY, 0L));
        });
        return out;
    }

    // ------------------------------------------------------------------ wiki screens

    /**
     * Called when a server "dialog" screen (the Boss Wiki) is opened. The page text is searched for a
     * respawn countdown such as "Respawn 28m 2s". The wiki shows the time left right now, so the
     * page title (the boss name) gets a timer that ends exactly then.
     */
    public void onWikiScreen(String title, List<String> texts, List<String> debug) {
        List<String> all = new ArrayList<>(debug);
        all.add("---- TEXT FOUND ON SCREEN ----");
        all.addAll(texts);
        lastScreen = all;
        String key = key(title);
        if (screenResp == null || key.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (String block : texts) {
            for (String line : block.split("\\R")) {
                Matcher m = screenResp.matcher(line);
                if (!m.find()) continue;
                long secs;
                try {
                    secs = parseDuration(m.group("time"));
                } catch (Exception e) {
                    continue; // pattern has no "time" group
                }
                if (secs <= 0) continue;
                rememberName(key, title, true);   // the wiki spelling ("Hydra King") is the nicest
                if (!noTimer.contains(key)) startTimerKey(key, secs * 1000L);
                // If this page was opened right after your kill, the countdown is nearly the full interval.
                if (key.equals(data.lastBoss) && now - data.lastBossAt < 120_000L) {
                    data.learnedRespawn.put(key, secs + (now - data.lastBossAt) / 1000L);
                }
                return;
            }
        }
    }

    // ------------------------------------------------------------------ reports

    public List<String> statsLines(String bossFilter) {
        List<String> out = new ArrayList<>();
        if (data.bosses.isEmpty()) {
            out.add("No data yet. Kill a boss, or check /bt dump to confirm the patterns match.");
            return out;
        }
        if (bossFilter == null) {
            Map<String, Integer> catTotals = new TreeMap<>();
            int totalKills = 0;
            for (Map.Entry<String, BossStats> e : data.bosses.entrySet()) {
                BossStats bs = e.getValue();
                if (!noTimer.contains(e.getKey())) {   // totals leave out mass-spawn mobs
                    totalKills += bs.kills;
                    bs.categories.forEach((k, v) -> catTotals.merge(k, v, Integer::sum));
                }
                int items = bs.drops.values().stream().mapToInt(Integer::intValue).sum();
                out.add(display(e.getKey()) + ": " + bs.kills + " kills, " + items + " rare items, "
                        + String.format(Locale.ROOT, "%.0f", bs.kills > 0 ? bs.rubles / bs.kills : 0) + " rubles/kill");
            }
            final int kills = totalKills;
            catTotals.forEach((k, v) -> out.add("Bosses only (no-timer mobs left out), " + k + ": " + v + " in " + kills + " kills ("
                    + String.format(Locale.ROOT, "%.3f", kills > 0 ? (double) v / kills : 0) + " per kill)"));
            return out;
        }
        String f = key(bossFilter);
        for (Map.Entry<String, BossStats> e : data.bosses.entrySet()) {
            if (!e.getKey().contains(f)) continue;
            BossStats bs = e.getValue();
            out.add(display(e.getKey()) + ": " + bs.kills + " kills, "
                    + String.format(Locale.ROOT, "%.0f", bs.rubles) + " rubles total ("
                    + String.format(Locale.ROOT, "%.0f", bs.kills > 0 ? bs.rubles / bs.kills : 0) + " per kill)");
            bs.drops.forEach((item, n) -> out.add("  " + item + ": " + n + " total"));
            bs.categories.forEach((cat, n) -> out.add("  [" + cat + "] " + n + " ("
                    + String.format(Locale.ROOT, "%.1f", bs.kills > 0 ? 100.0 * n / bs.kills : 0) + "% of kills)"));
            bs.categoryItems.forEach((item, n) -> out.add("    " + item + " x" + n));
            out.add("  kills since last gemstone: " + bs.sinceGem + " (wiki: pity bonus starts after 5)");
        }
        if (out.isEmpty()) out.add("No boss matching \"" + bossFilter + "\".");
        return out;
    }

    /** One row of the statistics window. */
    public record BossRow(String name, int kills, double rubles, int gems, int royal, int runes, int sinceGem,
                          Map<String, Integer> drops, Map<String, Integer> categoryItems, boolean massMob) {}

    /** Snapshot for the statistics window, most-killed boss first. */
    public List<BossRow> bossRows() {
        return rowsFrom(data.bosses);
    }

    /** Rows for the farming-session report. */
    public List<BossRow> sessionRows() {
        return rowsFrom(data.sessionBosses);
    }

    private List<BossRow> rowsFrom(Map<String, BossStats> source) {
        List<BossRow> out = new ArrayList<>();
        for (Map.Entry<String, BossStats> e : source.entrySet()) {
            BossStats bs = e.getValue();
            if (bs.kills == 0 && bs.drops.isEmpty() && bs.categories.isEmpty() && bs.rubles == 0) continue;
            out.add(new BossRow(display(e.getKey()), bs.kills, bs.rubles,
                    bs.categories.getOrDefault("gemstone", 0),
                    bs.categories.getOrDefault("royal gemstone", 0),
                    bs.categories.getOrDefault("rune", 0),
                    bs.sinceGem, new TreeMap<>(bs.drops), new TreeMap<>(bs.categoryItems),
                    noTimer.contains(e.getKey())));
        }
        out.sort((a, b) -> a.kills() != b.kills() ? b.kills() - a.kills() : a.name().compareToIgnoreCase(b.name()));
        return out;
    }

    public List<String> statusLines() {
        List<String> out = new ArrayList<>();
        for (HudLine l : buildHudLines()) out.add(l.text());
        if (out.isEmpty()) out.add("No active timers.");
        return out;
    }

    /** One line per known boss: the respawn time the mod would use, and where that number came from. */
    public List<String> intervalLines() {
        Map<String, String> shown = new TreeMap<>();
        for (String n : cfg.respawnSeconds.keySet()) shown.put(key(n), n);
        builtinNames.forEach(shown::putIfAbsent);
        shown.putAll(data.names);
        builtinNames.forEach(shown::put);
        for (String k : data.learnedRespawn.keySet()) shown.putIfAbsent(k, k);
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : shown.entrySet()) {
            String k = e.getKey();
            Integer fromConfig = null;
            for (Map.Entry<String, Integer> c : cfg.respawnSeconds.entrySet()) {
                if (key(c.getKey()).equals(k)) fromConfig = c.getValue();
            }
            long secs;
            String source;
            if (fromConfig != null) {
                secs = fromConfig;
                source = "from config.json";
            } else if (data.learnedRespawn.containsKey(k)) {
                secs = data.learnedRespawn.get(k);
                source = "learned from the wiki";
            } else if (builtinSeconds.containsKey(k)) {
                secs = builtinSeconds.get(k);
                source = "built-in list";
            } else {
                secs = cfg.defaultRespawnSeconds;
                source = "default, not known yet";
            }
            out.add(e.getValue() + ": " + fmt(secs * 1000L) + " (" + source + ")");
        }
        if (out.isEmpty()) out.add("No bosses seen yet. Default respawn: " + fmt(cfg.defaultRespawnSeconds * 1000L) + ".");
        return out;
    }

    // ------------------------------------------------------------------ ruble buff report

    private void logRubles(long now, double amount) {
        rubleLog.addLast(new double[] {now, amount});
        if (sessionOn(now)) data.sessionRubles += amount;
        long keep = Math.max(70L * 60_000L, data.buffSeconds * 1000L + 600_000L);
        while (!rubleLog.isEmpty() && now - (long) rubleLog.peekFirst()[0] > keep) rubleLog.removeFirst();
    }

    private static String n0(double v) {
        return String.format(Locale.ROOT, "%,.0f", v);
    }

    /**
     * Called when a ruble buff ends. Adds up every "You loot N Rubles" line in the buff's length counted back from
     * the end, works out how much of it the bonus was, compares that with the price, and queues a chat report.
     * The loot lines already include the bonus (checked in a real log: Loki pays 600, and 1,200 with a +100% buff),
     * so the buff's share of a total T at +P% is T * P / (100 + P).
     */
    /** Called a few times a second with the sidebar line that holds the ruble balance (null if there is none). */
    public void sampleBalance(String sidebarLine, long now) {
        if (balance == null || sidebarLine == null) return;
        Matcher m = balance.matcher(strip(sidebarLine));
        if (!m.find()) return;
        try {
            String num = m.group("num").replace(",", "");
            String suf = optionalGroup(m, "suf");
            double mult = 1;
            if (suf != null && !suf.isEmpty()) {
                switch (Character.toLowerCase(suf.charAt(0))) {
                    case 'k' -> mult = 1e3;
                    case 'm' -> mult = 1e6;
                    case 'b' -> mult = 1e9;
                    case 't' -> mult = 1e12;
                    default -> mult = 1;
                }
            }
            int dot = num.indexOf('.');
            int decimals = dot < 0 ? 0 : num.length() - dot - 1;
            lastBalance = Double.parseDouble(num) * mult;
            lastBalanceRes = mult / Math.pow(10, decimals);   // the sidebar rounds, e.g. 408.96k is exact to 10 rubles
            lastBalanceAt = now;
            lastBalanceText = m.group().trim();
            if (awaitingStart && now >= awaitStartAt) {
                data.buffBalanceStart = lastBalance;
                data.buffBalanceStartAt = now;
                data.buffBalanceRes = lastBalanceRes;
                awaitingStart = false;
                dirty = true;
            }
        } catch (RuntimeException e) {
            // an odd-looking line: ignore it
        }
    }

    /** For /bt buff: what the mod currently reads from the scoreboard. */
    public String balanceLine() {
        if (lastBalance < 0 || System.currentTimeMillis() - lastBalanceAt > 10_000L) {
            return "Scoreboard balance: not found (is there a \"Rubles:\" line on the sidebar?).";
        }
        return "Scoreboard balance: " + n0(lastBalance) + " (shown as \"" + lastBalanceText + "\", accurate to about "
                + n0(lastBalanceRes) + ").";
    }

    private double chatSum(long afterMs, long uptoMs) {
        double s = 0;
        for (double[] r : rubleLog) if (r[0] > afterMs && r[0] <= uptoMs) s += r[1];
        return s;
    }

    /** The buff ended at endMs. If a start balance exists, wait a moment so the scoreboard shows the final amount. */
    private void requestFinish(long endMs) {
        if (finishAt > 0) return;
        if (cfg.buffUseBalance && data.buffBalanceStart >= 0) {
            pendingEndMs = endMs;
            finishAt = System.currentTimeMillis() + 2500L;
        } else {
            finishBuff(endMs);
        }
    }

    private void finishBuff(long endMs) {
        long startedAt = data.buffStartedAt;
        data.buffStartedAt = 0;
        dirty = true;
        double balStart = data.buffBalanceStart;
        long balStartAt = data.buffBalanceStartAt;
        double balStartRes = data.buffBalanceRes;
        data.buffBalanceStart = -1;
        awaitingStart = false;
        finishAt = 0;
        if (!cfg.buffSummary || data.buffSeconds <= 0) return;

        long from = Math.max(startedAt, endMs - data.buffSeconds * 1000L);
        double total = 0;
        int pickups = 0;
        for (double[] r : rubleLog) {
            if (r[0] >= from && r[0] <= endMs) {
                total += r[1];
                pickups++;
            }
        }
        boolean partial = logStartedAt > from;   // the game was started after the buff began
        int p = data.buffPct;

        // The scoreboard balance also counts rubles that never show up in chat.
        double income = total;
        boolean balanceUsed = false;
        boolean balanceMissing = false;
        String balanceLine = null;
        if (cfg.buffUseBalance) {
            boolean haveEnd = lastBalance >= 0 && System.currentTimeMillis() - lastBalanceAt <= 4_000L;
            if (balStart >= 0 && haveEnd) {
                // chat income that is already inside the start reading, or only inside the end reading, is corrected for
                double gained = (lastBalance - balStart) + chatSum(startedAt, balStartAt) - chatSum(endMs, lastBalanceAt);
                double res = Math.max(lastBalanceRes, balStartRes);
                double hidden = gained - total;
                String range = n0(balStart) + " -> " + n0(lastBalance);
                if (hidden > res) {
                    income = gained;
                    balanceUsed = true;
                    balanceLine = "Your rubles went " + range + ". Chat showed " + n0(total) + " of the income, and "
                            + n0(hidden) + " more arrived without a chat message; that is counted too.";
                } else if (hidden < -(2 * res + 1)) {
                    balanceLine = "Your rubles went " + range + ", less than the chat lines add up to, so you probably spent about "
                            + n0(-hidden) + " during the buff. Only the chat total is counted.";
                } else {
                    balanceLine = "Your rubles went " + range + ", which matches the chat lines.";
                }
                if (res >= 100) {
                    balanceLine += " (The sidebar rounds your balance to about " + n0(res) + ", so small differences are noise.)";
                }
            } else {
                balanceMissing = true;
            }
        }

        double bonus = p > 0 ? income * p / (100.0 + p) : 0;
        List<String> report = new ArrayList<>();
        report.add("Ruble buff +" + p + "% (" + data.buffSeconds / 60 + " min) ended. Income during it: " + n0(income) + " rubles"
                + (balanceUsed ? " (" + n0(total) + " in chat + " + n0(income - total) + " that never showed in chat)"
                : " (" + pickups + " pickups)")
                + "; about " + n0(bonus) + " of that came from the buff."
                + (partial ? " The game was started mid-buff, so this may be incomplete." : ""));
        if (balanceLine != null) {
            report.add(balanceLine);
        } else if (balanceMissing) {
            report.add("I could not read your balance from the scoreboard, so only chat lines were counted.");
        }
        if (data.buffCost > 0) {
            double net = bonus - data.buffCost;
            report.add("It cost " + n0(data.buffCost) + " rubles, so it " + (net >= 0 ? "paid off" : "did not pay off")
                    + ": " + String.format(Locale.ROOT, "%+,.0f", net) + " rubles net.");
            if (!partial) {
                data.buffsCounted++;
                data.buffNetTotal += net;
                report.add("All buffs so far: " + data.buffsCounted + " bought, "
                        + String.format(Locale.ROOT, "%+,.0f", data.buffNetTotal) + " rubles net.");
            }
        } else {
            report.add("The price was not seen (it shows in the shop before you confirm), so I cannot say if it paid off.");
        }
        data.lastBuffReport = String.join(" ", report);
        outbox.addAll(report);
    }

    /** For /bt buff: the current buff and the last report. */
    public List<String> buffLines() {
        List<String> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        if (data.buffEndsAt > now) {
            out.add("Ruble buff " + (data.buffLabel != null ? data.buffLabel : "") + ": " + fmt(data.buffEndsAt - now) + " left"
                    + (data.buffCost > 0 ? " (cost " + n0(data.buffCost) + ")" : "") + ".");
        } else {
            out.add("No ruble buff is active.");
        }
        out.add(balanceLine());
        if (data.lastBuffReport != null) out.add("Last buff: " + data.lastBuffReport);
        if (data.buffsCounted > 0) {
            out.add("All buffs with a known price: " + data.buffsCounted + ", "
                    + String.format(Locale.ROOT, "%+,.0f", data.buffNetTotal) + " rubles net.");
        }
        return out;
    }

    // ------------------------------------------------------------------ farming session

    private boolean sessionOn(long now) {
        return data.sessionActive && now < data.sessionEnd;
    }

    private BossStats sessionStats(String key) {
        return data.sessionBosses.computeIfAbsent(key, k -> new BossStats());
    }

    public String startSession(int minutes) {
        long now = System.currentTimeMillis();
        if (sessionOn(now)) {
            return "A farming session is already running (" + fmt(data.sessionEnd - now) + " left). Use /bt session stop first.";
        }
        data.sessionActive = true;
        data.sessionStart = now;
        data.sessionEnd = now + minutes * 60_000L;
        data.sessionEndedAt = 0;
        data.sessionRubles = 0;
        data.sessionBosses = new TreeMap<>();
        sessionFinished = false;
        dirty = true;
        return "Farming session started for " + minutes + " min (until " + LocalTime.now().plusMinutes(minutes).format(CLOCK)
                + "). Kills and drops are counted separately from now on. /bt session stop ends it early.";
    }

    public String stopSession() {
        long now = System.currentTimeMillis();
        if (!sessionOn(now)) return "No farming session is running.";
        finishSession(now);
        return "Farming session stopped.";
    }

    private void finishSession(long endMs) {
        data.sessionActive = false;
        data.sessionEndedAt = endMs;
        sessionFinished = true;
        dirty = true;
        int kills = 0;
        for (BossStats b : data.sessionBosses.values()) kills += b.kills;
        outbox.add("Farming session over after " + fmt(endMs - data.sessionStart) + ": " + kills + " kills, "
                + n0(data.sessionRubles) + " rubles looted.");
    }

    /** True once after a session has ended; the client then shows the clickable "see your stats" message. */
    public boolean consumeSessionFinished() {
        boolean f = sessionFinished;
        sessionFinished = false;
        return f;
    }

    public List<String> sessionStatusLines() {
        List<String> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        if (sessionOn(now)) {
            int kills = 0;
            for (BossStats b : data.sessionBosses.values()) kills += b.kills;
            out.add("Farming session: " + fmt(data.sessionEnd - now) + " left. So far " + kills + " kills, "
                    + n0(data.sessionRubles) + " rubles looted.");
            out.add("/bt session report shows the breakdown, /bt session stop ends it.");
        } else if (data.sessionStart > 0) {
            out.add("No session is running. Last one: " + sessionSubtitle() + ". /bt session report shows its stats.");
        } else {
            out.add("No session yet. /bt session start [minutes] begins one (default " + cfg.sessionDefaultMinutes + ").");
        }
        return out;
    }

    /** One line of totals under the session report heading, or null if there has been no session. */
    public String sessionSubtitle() {
        if (data.sessionStart <= 0) return null;
        long end = data.sessionActive ? System.currentTimeMillis() : data.sessionEndedAt;
        long elapsed = Math.max(0, end - data.sessionStart);
        String s = "Session " + fmt(elapsed) + (data.sessionActive ? " so far" : "") + " | looted " + n0(data.sessionRubles) + " rubles";
        if (elapsed >= 60_000L) s += " (" + n0(data.sessionRubles * 3_600_000.0 / elapsed) + " per hour)";
        return s;
    }

    // ------------------------------------------------------------------ linked timers

    private void rebuildLinks() {
        links.clear();
        if (cfg.linkedTimers == null) return;
        cfg.linkedTimers.forEach((from, tos) -> {
            if (tos != null && !key(from).isEmpty()) links.put(key(from), new ArrayList<>(tos));
        });
    }

    public String addLink(String spec) {
        String[] parts = spec.split(">", 2);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return "Use: /bt link add <boss that was killed> > <boss that should also get a timer>";
        }
        String from = parts[0].trim(), to = parts[1].trim();
        String existing = from;
        for (String k : cfg.linkedTimers.keySet()) if (key(k).equals(key(from))) existing = k;
        List<String> list = cfg.linkedTimers.computeIfAbsent(existing, x -> new ArrayList<>());
        for (String t : list) if (key(t).equals(key(to))) return to + " is already linked to " + from + ".";
        list.add(to);
        rebuildLinks();
        return "When " + from + " is killed, " + to + " now gets a timer of the same length.";
    }

    public String removeLink(String spec) {
        String[] parts = spec.split(">", 2);
        if (parts.length != 2) return "Use: /bt link remove <boss that was killed> > <linked boss>";
        String f = key(parts[0]), t = key(parts[1]);
        boolean[] removed = {false};
        cfg.linkedTimers.forEach((from, tos) -> {
            if (key(from).equals(f) && tos.removeIf(x -> key(x).equals(t))) removed[0] = true;
        });
        cfg.linkedTimers.values().removeIf(List::isEmpty);
        rebuildLinks();
        return removed[0] ? "Link removed." : "No such link.";
    }

    public List<String> linkLines() {
        List<String> out = new ArrayList<>();
        cfg.linkedTimers.forEach((from, tos) -> out.add(from + "  >  " + String.join(", ", tos)));
        if (out.isEmpty()) out.add("No linked timers. /bt link add <boss killed> > <boss that also gets a timer>");
        else out.add(0, "When the boss on the left is killed, the ones on the right get a timer of the same length:");
        return out;
    }

    // ------------------------------------------------------------------ manual respawn times (/bt timers)

    /** Result of looking a typed name up among the known bosses. */
    public record BossMatch(List<String> names, boolean exact) {}

    /** Every boss the mod knows about, by key: the built-in list, bosses seen in chat or the wiki, and your own entries. */
    private Map<String, String> knownBosses() {
        Map<String, String> all = new TreeMap<>(builtinNames);
        for (String k : data.bosses.keySet()) all.putIfAbsent(k, display(k));
        for (String k : data.names.keySet()) all.putIfAbsent(k, display(k));
        for (String n : cfg.respawnSeconds.keySet()) all.putIfAbsent(key(n), n);
        if (cfg.noTimerBosses != null) for (String n : cfg.noTimerBosses) all.putIfAbsent(key(n), n);
        return all;
    }

    /** Names for tab completion, sorted. */
    public List<String> knownBossNames() {
        List<String> names = new ArrayList<>(knownBosses().values());
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /** Exact match first, then names that start with or contain what was typed, then near-misses (typos). */
    public BossMatch findBoss(String typed) {
        String k = key(typed);
        if (k.isEmpty()) return new BossMatch(List.of(), false);
        Map<String, String> all = knownBosses();
        if (all.containsKey(k)) return new BossMatch(List.of(all.get(k)), true);
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, String> e : all.entrySet()) {
            if (e.getKey().startsWith(k) || (k.length() >= 3 && e.getKey().contains(k))) hits.add(e.getValue());
        }
        if (!hits.isEmpty()) return new BossMatch(hits, false);
        int limit = Math.max(1, k.length() / 4);
        int best = Integer.MAX_VALUE;
        List<String> near = new ArrayList<>();
        for (Map.Entry<String, String> e : all.entrySet()) {
            int d = distance(k, e.getKey());
            if (d > limit) continue;
            if (d < best) {
                best = d;
                near.clear();
            }
            if (d == best) near.add(e.getValue());
        }
        return new BossMatch(near, false);
    }

    private static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    /** "20m", "1h30m", "90s", "14:32" or just "20" (minutes). Returns seconds, or -1. */
    static long parseUserTime(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.matches("\\d{1,4}")) return Long.parseLong(t) * 60;
        return parseDuration(t.replaceAll("(?<=[a-z])(?=\\d)", " "));
    }

    /**
     * Sets a boss's respawn time from text such as "Hydra King 3m" or "3m Hydra King". The boss name is matched
     * loosely (typos, partial names). With mustExist (edit) an unknown boss is refused; otherwise (add) it is created.
     */
    public String setRespawnFromText(String spec, boolean mustExist) {
        String usage = "Use: /bt timers " + (mustExist ? "edit" : "add")
                + " <boss name> <time>   (time like 20m, 5m 30s, 1h30m, 5:30, or just 20 for minutes)";
        TimeAndName tn = splitTimeAndName(spec, true);
        if (tn == null || tn.name().isBlank()) return "I could not find a time in that. " + usage;
        long secs = tn.seconds();
        String name = tn.name();
        if (secs < 10 || secs > 7 * 86_400L) return "Pick a time between 10 seconds and 7 days.";

        BossMatch m = findBoss(name);
        if (m.names().size() > 1) return "Which one? " + String.join(", ", m.names()) + ". Type more of the name.";
        String shown;
        String note = "";
        if (m.names().isEmpty()) {
            if (mustExist) return "No boss like \"" + name + "\" is known yet. Use /bt timers add to create it.";
            shown = name.trim();
            note = " (new boss)";
        } else {
            shown = m.names().get(0);
            if (!m.exact()) note = " (matched \"" + name.trim() + "\")";
        }
        String k = key(shown);
        long before = respawnFor(k);
        cfg.respawnSeconds.keySet().removeIf(n -> key(n).equals(k));
        cfg.respawnSeconds.put(shown, (int) secs);
        rememberName(k, shown, false);
        dirty = true;
        return shown + ": respawn time " + fmt(before * 1000L) + " -> " + fmt(secs * 1000L) + note
                + ". It applies from the next kill; /bt start can set a running timer by hand.";
    }

    /** A time and a boss name taken out of one piece of text. */
    public record TimeAndName(long seconds, String name) {}

    private static boolean isUnitTime(String t) {
        return t.matches("(?i)(\\d+[hms])+|\\d+:\\d{2}(:\\d{2})?");
    }

    private static long unitSeconds(String t) {
        if (t.contains(":")) {
            String[] p = t.split(":");
            return p.length == 2 ? Long.parseLong(p[0]) * 60 + Long.parseLong(p[1])
                    : Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Long.parseLong(p[2]);
        }
        long total = 0;
        Matcher m = Pattern.compile("(?i)(\\d+)([hms])").matcher(t);
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            char u = Character.toLowerCase(m.group(2).charAt(0));
            total += u == 'h' ? n * 3600 : u == 'm' ? n * 60 : n;
        }
        return total;
    }

    /**
     * Splits "Hydra King 5m 30s", "5m 30s Hydra King", "Hydra King 5:30" or "Hydra King 90s" into a time and a name.
     * Several time pieces add up (5m 30s = 330 s). A lone plain number counts as minutes or seconds depending on
     * plainIsMinutes. Returns null if the text holds no time.
     */
    static TimeAndName splitTimeAndName(String spec, boolean plainIsMinutes) {
        String[] tok = spec.trim().split("\\s+");
        if (tok.length == 0 || tok[0].isEmpty()) return null;
        long plainUnit = plainIsMinutes ? 60 : 1;
        long secs = 0;
        int i = tok.length - 1;
        int n = 0;
        while (i >= 1 && isUnitTime(tok[i])) {   // time pieces at the end
            secs += unitSeconds(tok[i]);
            i--;
            n++;
        }
        if (n > 0) return new TimeAndName(secs, String.join(" ", Arrays.copyOfRange(tok, 0, i + 1)));
        String last = tok[tok.length - 1];
        if (tok.length >= 2 && last.matches("\\d{1,5}")) {
            return new TimeAndName(Long.parseLong(last) * plainUnit, String.join(" ", Arrays.copyOfRange(tok, 0, tok.length - 1)));
        }
        i = 0;
        secs = 0;
        n = 0;
        while (i < tok.length - 1 && isUnitTime(tok[i])) {   // time pieces at the start
            secs += unitSeconds(tok[i]);
            i++;
            n++;
        }
        if (n > 0) return new TimeAndName(secs, String.join(" ", Arrays.copyOfRange(tok, i, tok.length)));
        if (tok.length >= 2 && tok[0].matches("\\d{1,5}")) {
            return new TimeAndName(Long.parseLong(tok[0]) * plainUnit, String.join(" ", Arrays.copyOfRange(tok, 1, tok.length)));
        }
        return null;
    }

    /**
     * /bt start: "Hydra King 5m 30s", "5m 30s Hydra King", "Hydra King 90s" (a lone number is seconds), or just
     * "Hydra King" to use that boss's respawn time. The name is matched loosely, like /bt timers.
     */
    public String startTimerFromText(String spec) {
        TimeAndName tn = splitTimeAndName(spec, false);
        String name = tn != null ? tn.name() : spec.trim();
        if (name.isBlank()) {
            return "Use: /bt start <boss name> [time]   (time like 5m 30s, 90s, 5:30 or 1h; leave it out to use the boss's respawn time)";
        }
        BossMatch m = findBoss(name);
        if (m.names().size() > 1) return "Which one? " + String.join(", ", m.names()) + ". Type more of the name.";
        String shown;
        String note = "";
        if (m.names().isEmpty()) {
            shown = name.trim();
            note = " (new name)";
        } else {
            shown = m.names().get(0);
            if (!m.exact()) note = " (matched \"" + name.trim() + "\")";
        }
        String k = key(shown);
        long secs = tn != null ? tn.seconds() : respawnFor(k);
        if (secs < 1 || secs > 7 * 86_400L) return "Pick a time between 1 second and 7 days.";
        rememberName(k, shown, false);
        startTimerKey(k, secs * 1000L);
        return "Timer started for " + shown + ": " + fmt(secs * 1000L) + note + (tn == null ? " (its respawn time)." : ".");
    }

    /** Recent lines that sound like a kill but matched no pattern, for /bt unmatched. */
    public List<String> unmatchedKillLines() {
        List<String> out = new ArrayList<>(unmatchedKills);
        if (out.isEmpty()) out.add("No unrecognised kill-like messages so far.");
        else out.add(0, "Messages that sound like a boss kill but were not recognised (newest last). If one is a boss death, send it to me:");
        return out;
    }

    /** Removes your manual time for a boss so it goes back to the wiki / built-in / default time. */
    public String removeRespawn(String name) {
        BossMatch m = findBoss(name);
        if (m.names().isEmpty()) return "No boss like \"" + name.trim() + "\" found.";
        if (m.names().size() > 1) return "Which one? " + String.join(", ", m.names()) + ". Type more of the name.";
        String shown = m.names().get(0);
        String k = key(shown);
        boolean removed = cfg.respawnSeconds.keySet().removeIf(n -> key(n).equals(k));
        long now = respawnFor(k);
        return removed ? shown + ": manual time removed, it uses " + fmt(now * 1000L) + " again."
                : shown + " has no manual time; it already uses " + fmt(now * 1000L) + ".";
    }

    // ------------------------------------------------------------------ no-timer list (counted, never timed)

    /** Adds a boss to the list of mobs that are counted in statistics but get no respawn timer. */
    public boolean addNoTimer(String boss) {
        String k = key(boss);
        if (k.isEmpty() || noTimer.contains(k)) return false;
        cfg.noTimerBosses.add(boss.trim());
        noTimer.add(k);
        data.timers.remove(k);   // drop any timer it already has
        dirty = true;
        return true;
    }

    public boolean removeNoTimer(String boss) {
        String k = key(boss);
        boolean removed = cfg.noTimerBosses.removeIf(n -> key(n).equals(k));
        noTimer.remove(k);
        return removed;
    }

    public List<String> noTimerList() {
        return new ArrayList<>(cfg.noTimerBosses);
    }

    public void resetStats() {
        data.bosses.clear();
        dirty = true;
    }

    // ------------------------------------------------------------------ diagnostics (local files only)

    public Path dumpChat() throws IOException {
        Files.createDirectories(DIR);
        Path p = DIR.resolve("chat-dump.txt");
        Files.write(p, new ArrayList<>(recentChat));
        return p;
    }

    public Path dumpScreen() throws IOException {
        Files.createDirectories(DIR);
        Path p = DIR.resolve("screen-dump.txt");
        Files.write(p, lastScreen);
        return p;
    }

    // ------------------------------------------------------------------ helpers

    /** Understands "15 minutes", "1h 30m", "28m 2s", "14:32", "90s". Returns -1 if nothing recognisable. */
    public static long parseDuration(String text) {
        if (text == null) return -1;
        String t = text.trim().toLowerCase(Locale.ROOT);
        Matcher clock = Pattern.compile("(\\d+):(\\d{2})(?::(\\d{2}))?").matcher(t);
        if (clock.find()) {
            long a = Long.parseLong(clock.group(1));
            long b = Long.parseLong(clock.group(2));
            return clock.group(3) == null ? a * 60 + b : a * 3600 + b * 60 + Long.parseLong(clock.group(3));
        }
        Matcher m = Pattern.compile("(\\d+)\\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\b").matcher(t);
        long total = 0;
        boolean any = false;
        while (m.find()) {
            any = true;
            long n = Long.parseLong(m.group(1));
            char unit = m.group(2).charAt(0);
            total += unit == 'h' ? n * 3600 : unit == 'm' ? n * 60 : n;
        }
        return any ? total : -1;
    }

    public static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, sec) : String.format("%d:%02d", m, sec);
    }
}
