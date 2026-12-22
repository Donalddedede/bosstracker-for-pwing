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
 * Lets you place and style the timer HUD.
 *
 * Moving it, three ways that all work at the same time:
 *   - CLICK AND DROP: click the timers (they stick to the mouse), move, click again to drop them.
 *   - HOLD AND DRAG: press on the timers, move while holding, let go to drop them.
 *   - BUTTONS / ARROW KEYS: the < > ^ v buttons (step size selectable) or the arrow keys for fine tuning.
 *
 * Presses are noticed both from the game's mouse events and by checking the mouse button every frame, so the
 * editor still works if either source is not delivered. The grey line at the bottom shows what it is receiving.
 */
public final class HudEditScreen extends Screen {
    private static final List<Tracker.HudLine> SAMPLE = List.of(
            new Tracker.HudLine("Wrath of Athens: 12:30", Tracker.KIND_TIMER, 750_000L),
            new Tracker.HudLine("Hydra King: 2:41", Tracker.KIND_TIMER, 161_000L),
            new Tracker.HudLine("Medusa: 0:45", Tracker.KIND_TIMER, 45_000L),
            new Tracker.HudLine("Loki: RESPAWNED", Tracker.KIND_READY, 0L),
            new Tracker.HudLine("Ruble buff: 12:03", Tracker.KIND_BUFF, 723_000L));
    private static final int[] STEPS = {1, 5, 20};

    private final Config cfg;
    private final Tracker tracker;
    private HudRenderer.Rect rect;

    // carrying: the timers are stuck to the mouse. pressedStart: they were picked up with a press that is still held.
    private boolean carrying, pressedStart, moved, wasDown;
    private double grabX, grabY, pressX, pressY;
    private int stepIndex = 1;

    // diagnostics
    private int clicks, drags, releases, keys, lastKey = -1;
    private boolean downNow;
    private int lastMouseX, lastMouseY;

    private Button sizeLabel, colours, byTime, background, shadow, stepButton;

    HudEditScreen(Config cfg, Tracker tracker) {
        super(Component.literal("Edit timer HUD"));
        this.cfg = cfg;
        this.tracker = tracker;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ layout

    @Override
    protected void init() {
        int bw = 104, bh = 18, gap = 4;
        int left = (this.width - (3 * bw + 2 * gap)) / 2;
        int y0 = this.height - 92, y1 = this.height - 70, y2 = this.height - 48, y3 = this.height - 26;
        int c2 = left + bw + gap, c3 = left + 2 * (bw + gap);

        // position row: < > ^ v and the step size
        int px = (this.width - 194) / 2;
        addRenderableWidget(Button.builder(Component.literal("<"), b -> nudge(-STEPS[stepIndex], 0)).bounds(px, y0, 22, bh).build());
        addRenderableWidget(Button.builder(Component.literal(">"), b -> nudge(STEPS[stepIndex], 0)).bounds(px + 26, y0, 22, bh).build());
        addRenderableWidget(Button.builder(Component.literal("^"), b -> nudge(0, -STEPS[stepIndex])).bounds(px + 52, y0, 22, bh).build());
        addRenderableWidget(Button.builder(Component.literal("v"), b -> nudge(0, STEPS[stepIndex])).bounds(px + 78, y0, 22, bh).build());
        stepButton = Button.builder(Component.literal(""), b -> {
            stepIndex = (stepIndex + 1) % STEPS.length;
            refresh();
        }).bounds(px + 108, y0, 86, bh).build();
        addRenderableWidget(stepButton);

        addRenderableWidget(Button.builder(Component.literal("Size -"), b -> changeScale(-0.1))
                .bounds(left, y1, bw, bh).build());
        sizeLabel = Button.builder(Component.literal(""), b -> { }).bounds(c2, y1, bw, bh).build();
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
        stepButton.setMessage(Component.literal("Step: " + STEPS[stepIndex] + " px"));
        sizeLabel.setMessage(Component.literal("Size " + Math.round(cfg.hudScale * 100) + "%"));
        colours.setMessage(Component.literal("Colours: " + cfg.hudPreset));
        byTime.setMessage(Component.literal("Colour by time: " + (cfg.hudColorByTime ? "ON" : "OFF")));
        background.setMessage(Component.literal("Background: " + (cfg.hudBackground ? "ON" : "OFF")));
        shadow.setMessage(Component.literal("Text shadow: " + (cfg.hudShadow ? "ON" : "OFF")));
    }

    private void changeScale(double delta) {
        cfg.hudScale = Math.max(0.5, Math.min(3.0, Math.round((cfg.hudScale + delta) * 10) / 10.0));
        cfg.save();
        refresh();
    }

    private void nudge(int dx, int dy) {
        int w = rect != null ? rect.w() : 0;
        int h = rect != null ? rect.h() : 0;
        cfg.hudX = clamp(cfg.hudX + dx, 0, Math.max(0, this.width - w));
        cfg.hudY = clamp(cfg.hudY + dy, 0, Math.max(0, this.height - h));
        cfg.save();
    }

    // ------------------------------------------------------------------ pick up and drop

    private HudRenderer.Rect grabArea() {
        return new HudRenderer.Rect(rect.x() - 4, rect.y() - 4, rect.w() + 8, rect.h() + 8);
    }

    /** The left button went down at (x, y). */
    private void press(double x, double y) {
        if (carrying) {   // click and drop: this click puts them down
            drop();
            return;
        }
        if (rect != null && grabArea().contains(x, y) && !overWidget(x, y)) {
            carrying = true;
            pressedStart = true;
            moved = false;
            grabX = x - rect.x();
            grabY = y - rect.y();
            pressX = x;
            pressY = y;
        }
    }

    /** The left button was let go. */
    private void release() {
        if (carrying && pressedStart) {
            if (moved) drop();             // hold and drag: letting go drops them
            else pressedStart = false;     // a plain click: they stay stuck to the mouse until the next click
        }
    }

    private void drop() {
        carrying = false;
        pressedStart = false;
        cfg.save();
    }

    private void follow(double x, double y) {
        if (rect == null) return;
        cfg.hudX = clamp((int) Math.round(x - grabX), 0, Math.max(0, this.width - rect.w()));
        cfg.hudY = clamp((int) Math.round(y - grabY), 0, Math.max(0, this.height - rect.h()));
        if (pressedStart && Math.hypot(x - pressX, y - pressY) > 4) moved = true;
    }

    private boolean overWidget(double x, double y) {
        for (GuiEventListener child : this.children()) {
            if (child.isMouseOver(x, y)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        super.extractRenderState(g, mouseX, mouseY, delta);   // background and buttons
        Minecraft mc = Minecraft.getInstance();
        lastMouseX = mouseX;
        lastMouseY = mouseY;

        // Second source of presses: look at the mouse button every frame (the event handlers below are the first).
        boolean down = mc.mouseHandler.isLeftPressed();
        downNow = down;
        if (down && !wasDown) press(mouseX, mouseY);
        else if (!down && wasDown) release();
        wasDown = down;
        if (carrying) follow(mouseX, mouseY);

        g.centeredText(this.font, "Click the timers, move the mouse, click again to drop them (or hold and drag). "
                + "The buttons below also move them.", this.width / 2, 12, 0xFFFFFFFF);
        List<Tracker.HudLine> lines = tracker.hudLines();
        if (lines.isEmpty()) lines = SAMPLE;   // nothing active right now: show an example so you can style it
        rect = HudRenderer.draw(g, mc, cfg, lines, "Hotbar out of order: /bt hotbar restore", cfg.hudX, cfg.hudY);
        if (rect != null) {
            boolean hover = grabArea().contains(mouseX, mouseY);
            g.outline(rect.x() - 2, rect.y() - 2, rect.w() + 4, rect.h() + 4,
                    carrying ? 0xFFFFFF55 : hover ? 0xFF88FF88 : 0xFF8899AA);
        }
        g.text(this.font, "debug: mouse " + mouseX + "," + mouseY + "  left " + (down ? "DOWN" : "up")
                        + "  box " + (rect != null ? rect.x() + "," + rect.y() + " " + rect.w() + "x" + rect.h() : "none")
                        + "  carrying " + (carrying ? "yes" : "no") + "  events: click " + clicks + " drag " + drags
                        + " release " + releases + " key " + keys + " (last " + lastKey + ")",
                6, this.height - 106, 0xFF808080, false);
    }

    // ------------------------------------------------------------------ input events

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        clicks++;
        if (event.button() == 0) {
            if (!wasDown) press(event.x(), event.y());
            wasDown = true;   // so the per-frame check does not count this press a second time
        }
        if (carrying && !overWidget(event.x(), event.y())) return true;
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        drags++;
        if (carrying) {
            follow(event.x(), event.y());
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        releases++;
        if (event.button() == 0 && wasDown) {
            wasDown = false;
            release();
        }
        return carrying || super.mouseReleased(event);
    }

    /** The game itself identifies arrow keys with shortcutKey(); accept the other readings too. */
    private static boolean is(KeyEvent e, int code) {
        return e.shortcutKey() == code || e.key() == code || e.input() == code;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        keys++;
        lastKey = event.shortcutKey();
        if (carrying && (is(event, 257) || is(event, 335) || is(event, 32))) {   // Enter, keypad Enter, Space
            drop();
            return true;
        }
        int step = (event.modifiers() & 1) != 0 ? 10 : 1;   // Shift = bigger steps
        if (is(event, 262)) nudge(step, 0);        // right arrow
        else if (is(event, 263)) nudge(-step, 0);  // left arrow
        else if (is(event, 264)) nudge(0, step);   // down arrow
        else if (is(event, 265)) nudge(0, -step);  // up arrow
        else return super.keyPressed(event);
        return true;
    }

    @Override
    public void removed() {
        cfg.save();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
