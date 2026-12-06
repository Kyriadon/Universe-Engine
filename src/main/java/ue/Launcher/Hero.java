package ue.Launcher;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Point2D;

import ue.Theme;

final class Hero extends Ui.Block implements Motion.Animated {

    static final int PANEL_H = 214;
    private static final int HOVER_RESERVE = 22;
    private static final double RADIUS = 24.0;

    private static final String L1 = "Stand on Earth,";
    private static final String L2 = "fly to a black hole.";

    private final Motion.Tween hover =
            new Motion.Tween(0.0);

    private final Motion.Tween titleReveal =
            new Motion.Tween(0.0);

    private final Font chipFont =
            Theme.uiSemiBold(13f);

    private final Font titleFont =
            Theme.displayBold(36f);

    private final Font subtitleFont =
            Theme.ui(15.5f);

    private int paintWidth = -1;

    private RadialGradientPaint glowLeft;
    private RadialGradientPaint glowCentre;
    private RadialGradientPaint glowRight;

    private LinearGradientPaint titlePaint;
    private LinearGradientPaint borderPaint;

    Hero() {
        addMouseListener(new MouseAdapter() {

            @Override
            public void mouseEntered(MouseEvent e) {
                setHover(true);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                setHover(false);
            }
        });
    }

    private void setHover(boolean active) {

        hover.go(
                active ? 1.0 : 0.0,
                Motion.LAY,
                false
        );

        titleReveal.go(
                active ? 1.0 : 0.0,
                Motion.SLOW,
                true
        );

        Motion.run(this);
        repaint();
    }

    @Override
    public boolean tick(double now) {

        boolean moving = hover.step(now);
        moving |= titleReveal.step(now);

        if (moving) {
            repaint();
        }

        return moving;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(
                560,
                PANEL_H + HOVER_RESERVE
        );
    }

    /**
     * Width-dependent gradient objects are rebuilt only when the
     * component's width changes, not on every animation frame.
     */
    private void ensurePaints(int w) {

        if (paintWidth == w) return;

        paintWidth = w;

        float r = Math.max(
                PANEL_H,
                w * 0.62f
        );

        glowLeft = new RadialGradientPaint(
                new Point2D.Float(w * 0.08f, 0f),
                r,
                new float[]{0f, 1f},
                new Color[]{
                        new Color(125, 200, 255, 140),
                        new Color(125, 200, 255, 0)
                }
        );

        glowCentre = new RadialGradientPaint(
                new Point2D.Float(
                        w * 0.30f,
                        PANEL_H * 0.12f
                ),
                Math.max(PANEL_H, w * 0.42f),
                new float[]{0f, 1f},
                new Color[]{
                        new Color(224, 242, 255, 50),
                        new Color(224, 242, 255, 0)
                }
        );

        glowRight = new RadialGradientPaint(
                new Point2D.Float(
                        w * 0.62f,
                        PANEL_H * 0.38f
                ),
                Math.max(PANEL_H, w * 0.65f),
                new float[]{0f, 1f},
                new Color[]{
                        new Color(59, 155, 255, 90),
                        new Color(59, 155, 255, 0)
                }
        );

        titlePaint = new LinearGradientPaint(
                new Point2D.Float(34f, 0f),
                new Point2D.Float(Math.max(35f, w - 34f), 0f),
                new float[]{
                        0f,
                        0.18f,
                        0.34f,
                        0.52f,
                        0.76f,
                        1f
                },
                Theme.G_HERO_TITLE
        );

        borderPaint = new LinearGradientPaint(
                new Point2D.Float(0f, 0f),
                new Point2D.Float(Math.max(1f, w), 0f),
                new float[]{
                        0f,
                        0.2f,
                        0.4f,
                        0.6f,
                        0.8f,
                        1f
                },
                new Color[]{
                        new Color(0x7dd3fc),
                        new Color(0xa5b4fc),
                        new Color(0xf0abfc),
                        new Color(0xfde68a),
                        new Color(0x86efac),
                        new Color(0x7dd3fc)
                }
        );
    }

    @Override
    protected void paintComponent(Graphics g0) {

        int w = getWidth();

        if (w < 80) return;

        Graphics2D g = (Graphics2D) g0.create();

        Ui.aa(g);
        ensurePaints(w);

        float h = (float) hover.value;
        float reveal = (float) titleReveal.value;

        Shape panel = Ui.rr(
                0.5,
                0.5,
                w - 1,
                PANEL_H - 1,
                RADIUS
        );

        Shape oldClip = g.getClip();

        // Stable shadow and panel geometry.
        g.setColor(new Color(0, 0, 0, 25));
        g.fill(Ui.rr(
                0.5,
                3,
                w - 1,
                PANEL_H - 1,
                RADIUS
        ));

        g.clip(panel);

        // Main surface.
        g.setPaint(new GradientPaint(
                0f,
                0f,
                Theme.BG_RAISED,
                0f,
                PANEL_H,
                Theme.BG
        ));

        g.fill(panel);

        // Layered website-inspired holographic lighting.
        g.setPaint(glowLeft);
        g.fillRect(0, 0, w, PANEL_H);

        g.setPaint(glowCentre);
        g.fillRect(0, 0, w, PANEL_H);

        g.setPaint(glowRight);
        g.fillRect(0, 0, w, PANEL_H);

        // Small brand chip.
        String chip = "Universe Engine";

        float chipW = Ui.textW(
                g,
                chipFont,
                chip
        ) + 26f;

        g.setColor(new Color(255, 255, 255, 24));

        g.fill(Ui.rr(
                34,
                28,
                chipW,
                28,
                14
        ));

        Ui.text(
                g,
                chip,
                chipFont,
                Theme.TEXT,
                47,
                Ui.baseline(g, chipFont, 28, 28)
        );

        // White at rest; website's blue-to-pink gradient on hover.
        drawTitle(g, reveal);

        Ui.text(
                g,
                "Real planets, 18,543 real stars, special relativity and Sgr A*.",
                subtitleFont,
                Theme.MUTED,
                34,
                184
        );

        // Dark bottom fade appears during hover.
        if (h > 0.001f) {

            Composite old = g.getComposite();

            g.setComposite(
                    AlphaComposite.SrcOver.derive(
                            0.85f * h
                    )
            );

            g.setPaint(new GradientPaint(
                    0f,
                    PANEL_H * 0.35f,
                    new Color(4, 5, 7, 0),
                    0f,
                    PANEL_H,
                    new Color(4, 5, 7, 205)
            ));

            g.fillRect(0, 0, w, PANEL_H);

            g.setComposite(old);
        }

        g.setClip(oldClip);

        // Resting panel border.
        g.setColor(Theme.BORDER_HI);
        g.setStroke(new BasicStroke(1f));
        g.draw(panel);

        // Restrained holographic hover border.
        if (h > 0.001f) {

            Composite old = g.getComposite();

            g.setComposite(
                    AlphaComposite.SrcOver.derive(
                            0.48f * h
                    )
            );

            g.setPaint(borderPaint);
            g.setStroke(new BasicStroke(1.25f));
            g.draw(panel);

            g.setComposite(old);
        }

        // Fine top inset highlight.
        g.setColor(new Color(255, 255, 255, 14));

        g.drawLine(
                (int) RADIUS,
                1,
                w - (int) RADIUS,
                1
        );

        g.dispose();
    }

    private void drawTitle(Graphics2D g, float reveal) {

        g.setFont(titleFont);
        g.setColor(Theme.TEXT);

        g.drawString(L1, 34f, 108f);
        g.drawString(L2, 34f, 150f);

        if (reveal <= 0.001f) return;

        Composite old = g.getComposite();

        g.setComposite(
                AlphaComposite.SrcOver.derive(
                        Math.min(1f, reveal)
                )
        );

        g.setPaint(titlePaint);

        g.drawString(L1, 34f, 108f);
        g.drawString(L2, 34f, 150f);

        g.setComposite(old);
    }
}

