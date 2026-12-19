package dev.bosstracker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Lets you place and style the timer HUD: drag it with the mouse (or nudge with the arrow keys), change its size,
 * colour scheme, background and shadow. Changes are saved to config.json as you make them.
 */
public final class HudEditScreen extends Screen {
    private static final List<Tracker.HudLine> SAMPLE = List.of(
            new Tracker.HudLine("Wrath of Athens: 12:30", Tracker.KIND_TIMER, 750_000L),
            new Tracker.HudLine("Hydra King: 2:41", Tracker.KIND_TIMER, 161_000L),
            new Tracker.HudLine("Medusa: 0:45", Tracker.KIND_TIMER, 45_000L),
            new Tracker.HudLine("Loki: RESPAWNED", Tracker.KIND_READY, 0L),
            new Tracker.HudLine("Ruble buff: 12:03", Tracker.KIND_BUFF, 723_000L));

    private final Config cfg;
    private final Tracker tracker;
    private HudRenderer.Rect rect;
    private boolean dragging;
    private double grabX, grabY;
    private boolean wasDown;
    private Button sizeLabel, colours, byTime, background, shadow;

    HudEditScreen(Config cfg, Tracker tracker) {
        super(Component.literal("Edit timer HUD"));
        this.cfg = cfg;
        this.tracker = tracker;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        int bw = 104, bh = 18, gap = 4;
        int left = (this.width - (3 * bw + 2 * gap)) / 2;
        int y1 = this.height - 70, y2 = this.height - 48, y3 = this.height - 26;
        int c2 = left + bw + gap, c3 = left + 2 * (bw + gap);

        addRenderableWidget(Button.builder(Component.literal("Size -"), b -> changeScale(-0.1))
                .bounds(left, y1, bw, bh).build());
        sizeLabel = Button.builder(Component.literal(sizeText()), b -> { }).bounds(c2, y1, bw, bh).build();
        sizeLabel.active = false;
        addRenderableWidget(sizeLabel);
        addRenderableWidget(Button.builder(Component.literal("Size +"), b -> changeScale(0.1))
                .bounds(c3, y1, bw, bh).build());

        colours = Button.builder(Component.literal(""), b -> {
            cfg.cyclePreset();
            refresh();
        }).bounds(left, y2, bw, bh).build();
        byTime = Button.builder(Component.literal(""), b -> {
            cfg.hudColorByTime = !cfg.hudColorByTime;
            cfg.save();
            refresh();
        }).bounds(c2, y2, bw, bh).build();
        background = Button.builder(Component.literal(""), b -> {
            cfg.hudBackground = !cfg.hudBackground;
            cfg.save();
            refresh();
        }).bounds(c3, y2, bw, bh).build();
        shadow = Button.builder(Component.literal(""), b -> {
            cfg.hudShadow = !cfg.hudShadow;
            cfg.save();
            refresh();
        }).bounds(left, y3, bw, bh).build();
        addRenderableWidget(colours);
        addRenderableWidget(byTime);
        addRenderableWidget(background);
        addRenderableWidget(shadow);

        addRenderableWidget(Button.builder(Component.literal("Reset position"), b -> {
            cfg.hudX = 6;
            cfg.hudY = 6;
            cfg.save();
        }).bounds(c2, y3, bw, bh).build());
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(c3, y3, bw, bh).build());
        refresh();
    }

    private void refresh() {
        sizeLabel.setMessage(Component.literal(sizeText()));
        colours.setMessage(Component.literal("Colours: " + cfg.hudPreset));
        byTime.setMessage(Component.literal("Colour by time: " + (cfg.hudColorByTime ? "ON" : "OFF")));
        background.setMessage(Component.literal("Background: " + (cfg.hudBackground ? "ON" : "OFF")));
        shadow.setMessage(Component.literal("Text shadow: " + (cfg.hudShadow ? "ON" : "OFF")));
    }

    private String sizeText() {
        return "Size " + Math.round(cfg.hudScale * 100) + "%";
    }

    private void changeScale(double delta) {
        cfg.hudScale = Math.max(0.5, Math.min(3.0, Math.round((cfg.hudScale + delta) * 10) / 10.0));
        cfg.save();
        refresh();
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        super.extractRenderState(g, mouseX, mouseY, delta);   // background and buttons
        g.centeredText(this.font, "Click and drag the timers to move them (arrow keys fine-tune). Esc or Done to finish.",
                this.width / 2, 12, 0xFFFFFFFF);
        // Dragging is driven by polling the mouse every frame, so it does not depend on drag events being delivered.
        boolean down = Minecraft.getInstance().mouseHandler.isLeftPressed();
        if (down && !wasDown && !dragging && rect != null
                && new HudRenderer.Rect(rect.x() - 4, rect.y() - 4, rect.w() + 8, rect.h() + 8).contains(mouseX, mouseY)
                && !overWidget(mouseX, mouseY)) {
            dragging = true;
            grabX = mouseX - rect.x();
            grabY = mouseY - rect.y();
        }
        if (dragging) {
            if (down && rect != null) {
                cfg.hudX = clamp((int) Math.round(mouseX - grabX), 0, Math.max(0, this.width - rect.w()));
                cfg.hudY = clamp((int) Math.round(mouseY - grabY), 0, Math.max(0, this.height - rect.h()));
            } else {
                dragging = false;
                cfg.save();
            }
        }
        wasDown = down;

        List<Tracker.HudLine> lines = tracker.hudLines();
        if (lines.isEmpty()) lines = SAMPLE;   // nothing active right now: show an example so you can style it
        rect = HudRenderer.draw(g, Minecraft.getInstance(), cfg, lines, "Hotbar out of order: /bt hotbar restore",
                cfg.hudX, cfg.hudY);
        if (rect != null) {
            boolean hover = rect.contains(mouseX, mouseY);
            g.outline(rect.x() - 2, rect.y() - 2, rect.w() + 4, rect.h() + 4,
                    dragging ? 0xFFFFFF55 : hover ? 0xFF88FF88 : 0xFF8899AA);
        }
    }

    // ------------------------------------------------------------------ dragging

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        if (event.button() == 0 && rect != null && rect.contains(event.x(), event.y())) {
            dragging = true;
            grabX = event.x() - rect.x();
            grabY = event.y() - rect.y();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragging && rect != null) {
            cfg.hudX = clamp((int) Math.round(event.x() - grabX), 0, Math.max(0, this.width - rect.w()));
            cfg.hudY = clamp((int) Math.round(event.y() - grabY), 0, Math.max(0, this.height - rect.h()));
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging) {
            dragging = false;
            cfg.save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int step = (event.modifiers() & 1) != 0 ? 10 : 1;   // Shift = bigger steps
        int dx = 0, dy = 0;
        switch (event.key()) {
            case 262 -> dx = step;    // right arrow
            case 263 -> dx = -step;   // left arrow
            case 264 -> dy = step;    // down arrow
            case 265 -> dy = -step;   // up arrow
            default -> {
                return super.keyPressed(event);
            }
        }
        int w = rect != null ? rect.w() : 0;
        int h = rect != null ? rect.h() : 0;
        cfg.hudX = clamp(cfg.hudX + dx, 0, Math.max(0, this.width - w));
        cfg.hudY = clamp(cfg.hudY + dy, 0, Math.max(0, this.height - h));
        cfg.save();
        return true;
    }

    @Override
    public void removed() {
        cfg.save();
    }

    private boolean overWidget(double x, double y) {
        for (GuiEventListener child : this.children()) {
            if (child.isMouseOver(x, y)) return true;
        }
        return false;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
