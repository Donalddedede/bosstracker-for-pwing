package dev.bosstracker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;

/** Draws the timer block. Used by the in-game HUD and by the HUD editor, so both always look the same. */
final class HudRenderer {
    private HudRenderer() {}

    private static final int PAD = 3;

    /** Where the block was drawn: x, y, width and height in GUI pixels (after scaling). */
    record Rect(int x, int y, int w, int h) {
        boolean contains(double px, double py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    static int colorFor(Config c, Tracker.HudLine line) {
        switch (line.kind()) {
            case Tracker.KIND_BUFF:
                return Config.rgb(c.hudColorBuff, 0xFFFFAA00);
            case Tracker.KIND_READY:
                return Config.rgb(c.hudColorReady, 0xFF55FF55);
            case Tracker.KIND_SESSION:
                return Config.rgb(c.hudColorFar, 0xFFFFFFFF);
            default:
                if (!c.hudColorByTime) return Config.rgb(c.hudColorFar, 0xFFFFFFFF);
                long seconds = line.remainingMs() / 1000;
                if (seconds <= c.hudSoonSeconds) return Config.rgb(c.hudColorSoon, 0xFFFF8A3D);
                if (seconds <= c.hudMediumSeconds) return Config.rgb(c.hudColorMedium, 0xFFFFD94A);
                return Config.rgb(c.hudColorFar, 0xFFFFFFFF);
        }
    }

    /** Draws the block with its top-left corner at (x, y), kept on screen. Returns where it ended up, or null if empty. */
    static Rect draw(GuiGraphicsExtractor g, Minecraft mc, Config c, List<Tracker.HudLine> all, String warning, int x, int y) {
        List<Tracker.HudLine> lines = new ArrayList<>();
        int hidden = 0;
        for (Tracker.HudLine l : all) {
            if (l.kind() == Tracker.KIND_BUFF && !c.hudShowBuff) continue;
            if (l.kind() == Tracker.KIND_READY && !c.hudShowRespawned) continue;
            if (lines.size() >= Math.max(1, c.hudMaxLines)) {
                hidden++;
                continue;
            }
            lines.add(l);
        }
        if (hidden > 0) lines.add(new Tracker.HudLine("+" + hidden + " more (/bt status)", Tracker.KIND_SESSION, 0L));
        if (lines.isEmpty() && warning == null) return null;

        int lineH = mc.font.lineHeight + 1;
        int textW = 0;
        for (Tracker.HudLine l : lines) textW = Math.max(textW, mc.font.width(l.text()));
        if (warning != null) textW = Math.max(textW, mc.font.width(warning));
        int rows = lines.size() + (warning != null ? 1 : 0);
        int pad = c.hudBackground ? PAD : 0;
        int w = textW + 2 * pad;
        int h = rows * lineH - 1 + 2 * pad;

        float scale = (float) Math.max(0.5, Math.min(3.0, c.hudScale));
        int sw = Math.round(w * scale);
        int sh = Math.round(h * scale);
        int px = Math.max(0, Math.min(x, Math.max(0, g.guiWidth() - sw)));
        int py = Math.max(0, Math.min(y, Math.max(0, g.guiHeight() - sh)));

        g.pose().pushMatrix();
        g.pose().translate(px, py);
        g.pose().scale(scale, scale);
        if (c.hudBackground) {
            int alpha = Math.max(0, Math.min(255, c.hudBackgroundOpacity));
            g.fill(0, 0, w, h, alpha << 24);
        }
        int ty = pad;
        for (Tracker.HudLine l : lines) {
            g.text(mc.font, l.text(), pad, ty, colorFor(c, l), c.hudShadow);
            ty += lineH;
        }
        if (warning != null) {
            g.text(mc.font, warning, pad, ty, Config.rgb(c.hudColorWarn, 0xFFFF5555), c.hudShadow);
        }
        g.pose().popMatrix();
        return new Rect(px, py, sw, sh);
    }
}
