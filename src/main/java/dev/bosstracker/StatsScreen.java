package dev.bosstracker;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Read-only statistics window. Left: list of bosses (click one). Right: totals for the selected boss, or for all
 * bosses, with item icons. Mouse wheel or the arrow buttons change the page of the boss list. Esc closes it.
 */
public final class StatsScreen extends Screen {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GREY = 0xFFAAAAAA;
    private static final int GOLD = 0xFFFFAA00;

    private final ItemStack iconKills = new ItemStack(Items.IRON_SWORD);
    private final ItemStack iconRubles = new ItemStack(Items.GOLD_INGOT);
    private final ItemStack iconGem = new ItemStack(Items.EMERALD);
    private final ItemStack iconRoyal = new ItemStack(Items.AMETHYST_SHARD);
    private final ItemStack iconRune = new ItemStack(Items.ENCHANTED_BOOK);
    private final ItemStack iconPity = new ItemStack(Items.CLOCK);

    private final List<Tracker.BossRow> rows;
    private final String heading;
    private final String subtitle;      // optional line of totals, null for none
    private final boolean showPity;     // the gemstone pity counter only makes sense for all-time stats
    private String selected;   // boss name, or null for "All bosses"
    private int page;
    private boolean includeMass;   // include no-timer mobs (like EvilElf) in the All-bosses totals?
    private Button massToggle;
    private int panelX, panelY, panelW, panelH, perPage;

    public StatsScreen(List<Tracker.BossRow> rows) {
        this(rows, "Boss Tracker - Statistics", null, true);
    }

    public StatsScreen(List<Tracker.BossRow> rows, String heading, String subtitle, boolean showPity) {
        super(Component.literal("Boss Tracker"));
        this.rows = rows;
        this.heading = heading;
        this.subtitle = subtitle;
        this.showPity = showPity;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ layout

    private String massText() {
        return includeMass ? "Totals: everything" : "Totals: bosses only";
    }

    private int pages() {
        return Math.max(1, (rows.size() + perPage - 1) / perPage);
    }

    @Override
    protected void init() {
        panelW = Math.min(this.width - 20, 440);
        panelH = Math.min(this.height - 20, 280);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        int listW = 124;
        int listTop = panelY + 44;
        perPage = Math.max(3, (panelH - 44 - 30) / 20);
        page = Math.max(0, Math.min(page, pages() - 1));

        addRenderableWidget(Button.builder(Component.literal("All bosses"), b -> {
            selected = null;
        }).bounds(panelX + 6, panelY + 22, listW, 18).build());

        int start = page * perPage;
        for (int i = 0; i < perPage && start + i < rows.size(); i++) {
            Tracker.BossRow r = rows.get(start + i);
            String label = r.name() + " (" + r.kills() + ")";
            if (label.length() > 20) label = label.substring(0, 17) + "...";
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                selected = r.name();
            }).bounds(panelX + 6, listTop + i * 20, listW, 18).build());
        }

        Button prev = Button.builder(Component.literal("<"), b -> {
            page = Math.max(0, page - 1);
            rebuildWidgets();
        }).bounds(panelX + 6, panelY + panelH - 24, 58, 18).build();
        prev.active = page > 0;
        Button next = Button.builder(Component.literal(">"), b -> {
            page = Math.min(pages() - 1, page + 1);
            rebuildWidgets();
        }).bounds(panelX + 6 + listW - 58, panelY + panelH - 24, 58, 18).build();
        next.active = page < pages() - 1;
        addRenderableWidget(prev);
        addRenderableWidget(next);

        addRenderableWidget(Button.builder(Component.literal("Close"), b -> onClose())
                .bounds(panelX + panelW - 66, panelY + panelH - 24, 60, 18).build());
        massToggle = Button.builder(Component.literal(massText()), b -> {
            includeMass = !includeMass;
            massToggle.setMessage(Component.literal(massText()));
        }).bounds(panelX + panelW - 66 - 4 - 150, panelY + panelH - 24, 150, 18).build();
        addRenderableWidget(massToggle);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int old = page;
        if (scrollY > 0) page = Math.max(0, page - 1);
        else if (scrollY < 0) page = Math.min(pages() - 1, page + 1);
        if (page != old) rebuildWidgets();
        return true;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        super.extractBackground(g, mouseX, mouseY, delta);
        g.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xD0101010);
        g.outline(panelX, panelY, panelW, panelH, 0xFF808080);
        g.fill(panelX + 132, panelY + 20, panelX + 133, panelY + panelH - 6, 0xFF404040);   // divider
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        super.extractRenderState(g, mouseX, mouseY, delta);   // background and buttons
        g.centeredText(this.font, heading, panelX + panelW / 2, panelY + 7, WHITE);
        if (subtitle != null) g.text(this.font, subtitle, panelX + 140, panelY + panelH - 38, GREY, true);
        g.text(this.font, "Page " + (page + 1) + "/" + pages(), panelX + 46, panelY + panelH - 19, GREY, true);

        if (rows.isEmpty()) {
            g.text(this.font, "No kills recorded yet.", panelX + 140, panelY + 28, GREY, true);
            g.text(this.font, "Kill a boss and it will appear here.", panelX + 140, panelY + 42, GREY, true);
            return;
        }

        Agg a = aggregate();
        int x = panelX + 140;
        int y = panelY + 24;
        g.text(this.font, a.name, x, y - 2, GOLD, true);
        y += 12;

        y = statRow(g, iconKills, x, y, "Kills: " + a.kills);
        y = statRow(g, iconRubles, x, y, "Rubles: " + fmt0(a.rubles) + "  (avg " + fmt0(a.kills > 0 ? a.rubles / a.kills : 0) + " per kill)");
        y = statRow(g, iconGem, x, y, "Gemstones: " + a.gems + pct(a.gems, a.kills));
        y = statRow(g, iconRoyal, x, y, "Royal gemstones: " + a.royal + pct(a.royal, a.kills));
        y = statRow(g, iconRune, x, y, "Runes: " + a.runes + pct(a.runes, a.kills));
        if (selected != null && showPity) {
            y = statRow(g, iconPity, x, y, "Kills since last gemstone: " + a.sinceGem + (a.sinceGem >= 5 ? "  (pity bonus active)" : ""));
        }

        int avail = (panelY + panelH - (subtitle != null ? 44 : 30) - y) / 10;
        if (avail < 3) return;
        int gemLines = Math.min(a.items.size(), Math.max(0, (avail - 2) / 2));
        int dropLines = Math.min(a.drops.size(), Math.max(0, avail - 2 - gemLines));

        if (!a.items.isEmpty()) {
            g.text(this.font, "Gems and runes found", x, y, GOLD, true);
            y += 10;
            for (Map.Entry<String, Integer> e : top(a.items, gemLines)) {
                g.text(this.font, e.getKey() + "  x" + e.getValue(), x + 6, y, WHITE, true);
                y += 10;
            }
        }
        if (!a.drops.isEmpty()) {
            g.text(this.font, "Top rare items", x, y, GOLD, true);
            y += 10;
            for (Map.Entry<String, Integer> e : top(a.drops, dropLines)) {
                g.text(this.font, e.getKey() + "  x" + e.getValue(), x + 6, y, WHITE, true);
                y += 10;
            }
        }
    }

    private int statRow(GuiGraphicsExtractor g, ItemStack icon, int x, int y, String text) {
        g.item(icon, x, y);
        g.text(this.font, text, x + 22, y + 4, WHITE, true);
        return y + 18;
    }

    // ------------------------------------------------------------------ data helpers

    private record Agg(String name, int kills, double rubles, int gems, int royal, int runes, int sinceGem,
                       Map<String, Integer> drops, Map<String, Integer> items) {}

    private Agg aggregate() {
        if (selected != null) {
            for (Tracker.BossRow r : rows) {
                if (r.name().equals(selected)) {
                    return new Agg(r.name(), r.kills(), r.rubles(), r.gems(), r.royal(), r.runes(), r.sinceGem(),
                            r.drops(), r.categoryItems());
                }
            }
        }
        int kills = 0, gems = 0, royal = 0, runes = 0;
        double rubles = 0;
        Map<String, Integer> drops = new TreeMap<>();
        Map<String, Integer> items = new TreeMap<>();
        int counted = 0;
        for (Tracker.BossRow r : rows) {
            if (r.massMob() && !includeMass) continue;   // mass-spawn mobs would swamp the totals
            counted++;
            kills += r.kills();
            rubles += r.rubles();
            gems += r.gems();
            royal += r.royal();
            runes += r.runes();
            r.drops().forEach((k, v) -> drops.merge(k, v, Integer::sum));
            r.categoryItems().forEach((k, v) -> items.merge(k, v, Integer::sum));
        }
        return new Agg("All bosses (" + counted + ")", kills, rubles, gems, royal, runes, 0, drops, items);
    }

    private static List<Map.Entry<String, Integer>> top(Map<String, Integer> map, int n) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(map.entrySet());
        list.sort((p, q) -> q.getValue() - p.getValue());
        return list.subList(0, Math.min(n, list.size()));
    }

    private static String pct(int n, int kills) {
        return kills > 0 ? String.format(Locale.ROOT, "  (%.1f%% of kills)", 100.0 * n / kills) : "";
    }

    private static String fmt0(double v) {
        return String.format(Locale.ROOT, "%,.0f", v);
    }
}
