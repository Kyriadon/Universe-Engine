package ue;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * HUD painter. Rows are {label, value}; a row with a null label is a plain muted line.
 * Labels use the website's UI font (Outfit), values use its mono font (JetBrains Mono).
 * The canvas is BW x BH HUD units; one unit is one pixel at 1080p and 100% HUD size.
 */
public final class Hud {
    public static final int BW = 780, BH = 250;
    public static final String[] HELP = {
        "WASD move  Space/Ctrl up-down  mouse look  Q/E roll  Shift x5  wheel speed",
        "G go to target  L land/lift  V warp/relativistic  B Sgr A*  H help",
        ",/. time slower/faster  R reverse  P pause  N now   [ ] exposure  F10 dyn-res  F11  Esc quit"
    };
    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);

    private Hud() { }

    /** HUD scale for a framebuffer height: follows the screen height and the user's HUD size setting. */
    public static double scaleFor(Settings s, int fbH) {
        double k = (s.hudScale / 100.0) * Math.max(0.67, fbH / 1080.0);
        k = Math.max(0.5, Math.min(3.0, k));
        return Math.round(k * 4.0) / 4.0;
    }

    private static float width(Font f, String t) {
        return (float) f.getStringBounds(t, FRC).getWidth();
    }

    private static void text(Graphics2D g, Font f, Color c, String t, float x, float y, boolean shadow) {
        g.setFont(f);
        if (shadow) {
            g.setColor(new Color(0, 0, 0, 215));
            g.drawString(t, x + 1f, y + 1f);
        }
        g.setColor(c);
        g.drawString(t, x, y);
    }

    /** Clears the canvas (w x h pixels) and paints the rows at scale k, anchored to the chosen corner. */
    public static void paint(Graphics2D g, int w, int h, double k, Settings s, List<String[]> rows) {
        Theme.init();
        g.setComposite(AlphaComposite.Clear);
        g.fillRect(0, 0, w, h);
        g.setComposite(AlphaComposite.SrcOver);
        if (rows.isEmpty()) return;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        AffineTransform old = g.getTransform();
        g.scale(k, k);
        float bw = (float) (w / k), bh = (float) (h / k);

        Font fLabel = Theme.uiBold(15f), fPlain = Theme.ui(14.5f), fVal = Theme.mono(13.5f);
        float gap = 12f, pad = 13f, lineH = 22f;
        float labelW = 0f;
        for (String[] r : rows) if (r[0] != null) labelW = Math.max(labelW, width(fLabel, r[0]));
        float maxW = 0f;
        for (String[] r : rows) {
            float rw = r[0] == null ? width(fPlain, r[1]) : labelW + gap + width(fVal, r[1]);
            maxW = Math.max(maxW, rw);
        }
        float boxW = Math.min(bw, maxW + 2f * pad);
        float boxH = rows.size() * lineH + 2f * pad - 6f;
        boolean right = "tr".equals(s.hudCorner) || "br".equals(s.hudCorner);
        boolean bottom = "bl".equals(s.hudCorner) || "br".equals(s.hudCorner);
        float x0 = right ? bw - boxW : 0f;
        float y0 = bottom ? bh - boxH : 0f;

        if (s.hudPanel) {
            RoundRectangle2D box = new RoundRectangle2D.Float(x0 + 0.5f, y0 + 0.5f, boxW - 1f, boxH - 1f, 16f, 16f);
            g.setColor(new Color(6, 9, 18, 205));
            g.fill(box);
            g.setColor(new Color(255, 255, 255, 28));
            g.setStroke(new BasicStroke(1f));
            g.draw(box);
        }
        Color accent = Theme.hudAccent(s.hudColor);
        boolean shadow = !s.hudPanel;
        float tx = x0 + pad;
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            float by = y0 + pad + i * lineH + 12.5f;
            if (r[0] == null) {
                text(g, fPlain, Theme.MUTED, r[1], tx, by, shadow);
            } else {
                text(g, fLabel, accent, r[0], tx, by, shadow);
                text(g, fVal, Color.WHITE, r[1], tx + labelW + gap, by, shadow);
            }
        }
        g.setTransform(old);
    }

    /** Renders the HUD canvas to a new image (used by the launcher preview). */
    public static BufferedImage render(Settings s, List<String[]> rows, double k) {
        int w = Math.max(1, (int) Math.round(BW * k)), h = Math.max(1, (int) Math.round(BH * k));
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        paint(g, w, h, k, s, rows);
        g.dispose();
        return img;
    }

    /** Example rows that follow the user's line toggles. */
    public static List<String[]> sample(Settings s) {
        List<String[]> L = new ArrayList<>();
        if (s.hudFps) L.add(new String[]{"FPS", "62   render " + s.renderScale + "%   dynamic res " + (s.dynRes ? "on" : "off") + " (F10)"});
        if (s.hudTime) L.add(new String[]{"Time", "2026-12-04 12:38:00 UTC   time x1"});
        if (s.hudLocation) L.add(new String[]{"Location", "Standing on Earth   lat 19.82  lon -155.47   eye height 1.7 m"});
        if (s.hudSpeed) L.add(new String[]{"Speed", "1.40 m/s   WARP (auto speed)"});
        if (s.hudPhysics) L.add(new String[]{"Physics", "g 9.807 m/s^2   dtau/dt = 1 - 6.960e-10   beta 0.000000   gamma 1.0000"});
        if (s.hudTarget) L.add(new String[]{"Target", "Moon   (Tab / 0-9 / M / B, then G)"});
        if (s.hudControls) for (String h : HELP) L.add(new String[]{null, h});
        return L;
    }
}
