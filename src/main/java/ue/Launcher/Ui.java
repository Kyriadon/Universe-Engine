package ue.Launcher;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Composite;
import java.awt.LinearGradientPaint;
import java.awt.MultipleGradientPaint;
import java.awt.geom.Point2D;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.BorderLayout;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.Random;
import java.util.function.Consumer;
import java.awt.event.HierarchyEvent;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import javax.imageio.ImageIO;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.Scrollable;
import javax.swing.ScrollPaneConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;

import ue.Hud;
import ue.Settings;
import ue.Theme;

/** Small custom Swing toolkit for the launcher. Every control is painted by hand so it matches the Kyriadon website. */
final class Ui {
    private Ui() { }

    // ------------------------------------------------------------------ helpers
    static void aa(Graphics2D g) {
        g.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
        );

        g.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON
        );

        g.setRenderingHint(
                RenderingHints.KEY_FRACTIONALMETRICS,
                RenderingHints.VALUE_FRACTIONALMETRICS_ON
        );

        g.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_DEFAULT
        );

        g.setRenderingHint(
                RenderingHints.KEY_STROKE_CONTROL,
                RenderingHints.VALUE_STROKE_PURE
        );

        g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR
        );

        g.setRenderingHint(
                RenderingHints.KEY_RESOLUTION_VARIANT,
                RenderingHints.VALUE_RESOLUTION_VARIANT_DPI_FIT
        );
    }

    static RoundRectangle2D rr(double x, double y, double w, double h, double r) {
        return new RoundRectangle2D.Double(x, y, w, h, r, r);
    }

    static float textW(Graphics2D g, Font f, String s) {
        return (float) f.getStringBounds(s, g.getFontRenderContext()).getWidth();
    }

    /** Baseline that vertically centres text of font f in a box starting at y0 with height h. */
    static float baseline(Graphics2D g, Font f, float y0, float h) {
        FontMetrics fm = g.getFontMetrics(f);
        return y0 + (h - (fm.getAscent() + fm.getDescent())) / 2f + fm.getAscent();
    }

    static void text(Graphics2D g, String s, Font f, Color c, float x, float y) {
        g.setFont(f);
        g.setColor(c);
        g.drawString(s, x, y);
    }

    static JLabel label(String s, Font f, Color c) {
        JLabel l = new JLabel(s);
        l.setFont(f);
        l.setForeground(c);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    static Cursor hand() { return Cursor.getPredefinedCursor(Cursor.HAND_CURSOR); }

    // ------------------------------------------------------------------ layout blocks
    /** A component that stretches to the full width of a vertical BoxLayout. */
    static class Block extends JComponent {
        Block() {
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setOpaque(false);
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    /** Scrollable page that always matches the width of the scroll pane. */
    static class Page extends JPanel implements Scrollable {
        Page() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(new EmptyBorder(6, 24, 26, 18));
        }

        void setSidePadding(int pad) {
            setBorder(new EmptyBorder(6, pad, 26, Math.max(12, pad - 6)));
            revalidate();
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 28; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(40, r.height - 60); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Rounded surface panel with a title. Children are stacked vertically. */
    static class Card extends JPanel {
        Card() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(new EmptyBorder(18, 22, 14, 22));
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        Card head(String title, String sub) {
            return head(title, sub, Theme.G_AZURE);
        }

        Card head(String title, String sub, Color[] grad) {
            add(new GradTitle(title, grad, 19f));
            if (sub != null) {
                add(javax.swing.Box.createVerticalStrut(3));
                add(label(sub, Theme.ui(13.5f), Theme.MUTED));
            }
            add(javax.swing.Box.createVerticalStrut(8));
            return this;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);

            int w = getWidth();
            int h = getHeight();

            // Subtle shadow beneath the card.
            g.setColor(new Color(0, 0, 0, 24));
            g.fill(rr(0.5, 2, w - 1, h - 1, 16));

            // Translucent website-style card surface.
            Shape card = rr(0.5, 0.5, w - 1, h - 1, 16);
            g.setColor(Theme.CARD);
            g.fill(card);

            // Thin border and fine inset highlight.
            g.setColor(Theme.BORDER);
            g.setStroke(new BasicStroke(1f));
            g.draw(card);
            g.setColor(new Color(255, 255, 255, 10));
            g.drawLine(16, 1, w - 16, 1);

            g.dispose();
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    /** One setting: title and description on the left, the control on the right. */
    static class Row extends JPanel {
        Row(String title, String desc, JComponent control) {
            setOpaque(false);
            setLayout(new BorderLayout(18, 0));
            setBorder(new EmptyBorder(9, 0, 9, 0));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            JPanel text = new JPanel();
            text.setOpaque(false);
            text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
            text.add(label(title, Theme.uiBold(15f), Theme.TEXT));
            if (desc != null) {
                text.add(javax.swing.Box.createVerticalStrut(2));
                text.add(label(desc, Theme.ui(13f), Theme.MUTED));
            }
            JPanel east = new JPanel(new GridBagLayout());
            east.setOpaque(false);
            east.add(control);
            add(text, BorderLayout.CENTER);
            add(east, BorderLayout.EAST);
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    /** Horizontal strip of buttons. */
    static class Strip extends JPanel {
        Strip() {
            setOpaque(false);
            setLayout(new FlowLayout(FlowLayout.LEFT, 0, 0));
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    // ------------------------------------------------------------------ scrolling
    static class ThinScrollBarUI extends BasicScrollBarUI {
        private JButton zero() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }

        @Override protected void configureScrollBarColors() { }
        @Override protected JButton createDecreaseButton(int orientation) { return zero(); }
        @Override protected JButton createIncreaseButton(int orientation) { return zero(); }
        @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) { }

        @Override protected void paintThumb(Graphics g0, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) return;
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            g.setColor(isThumbRollover() ? new Color(0x3a4a70) : new Color(0x26324e));
            g.fill(rr(r.x + 3, r.y + 2, r.width - 6, r.height - 4, r.width - 6));
            g.dispose();
        }

        @Override public Dimension getPreferredSize(JComponent c) { return new Dimension(12, 12); }
    }

    
private static final class EdgeFadeScrollPane
        extends JScrollPane implements Motion.Animated {

    private static final int EDGE_HEIGHT = 96;
    private static final int SCROLL_THRESHOLD = 4;
    private static final int IDLE_MS = 900;

    private static final Color FADE_BLACK =
            new Color(4, 5, 7, 255);

    private static final Color FADE_CLEAR =
            new Color(4, 5, 7, 0);

    private final javax.swing.Timer frameTimer;
    private final javax.swing.Timer idleTimer;

    private int lastY;

    private double topOpacity;
    private double bottomOpacity;

    private double topFrom;
    private double bottomFrom;

    private double topTarget;
    private double bottomTarget;

    private double topStart;
    private double bottomStart;

    EdgeFadeScrollPane(JComponent content) {
        super(
                content,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        );

        frameTimer = new javax.swing.Timer(
                16,
                e -> updateScrollFade()
        );
        frameTimer.setRepeats(false);

        idleTimer = new javax.swing.Timer(
                IDLE_MS,
                e -> setFadeTargets(false, false)
        );
        idleTimer.setRepeats(false);

        lastY = getVerticalScrollBar().getValue();

        // One update per animation frame, matching the website's RAF throttle.
        getVerticalScrollBar().addAdjustmentListener(e -> {
            if (!frameTimer.isRunning()) {
                frameTimer.start();
            }
        });
    }

    private void updateScrollFade() {
        int y = getVerticalScrollBar().getValue();

        int maxY = Math.max(
                0,
                getVerticalScrollBar().getMaximum()
                        - getVerticalScrollBar().getVisibleAmount()
        );

        int delta = y - lastY;

        if (Math.abs(delta) < SCROLL_THRESHOLD) {
            return;
        }

        lastY = y;

        // Scroll down = top fade.
        // Scroll up = bottom fade.
        setFadeTargets(
                delta > 0 && y > 8,
                delta < 0 && y < maxY - 8
        );

        // The fade disappears after 900 ms without significant scrolling.
        idleTimer.restart();
    }

    private boolean retargetTop(double target, double now) {
        if (topTarget == target) {
            return false;
        }

        topFrom = topOpacity;
        topTarget = target;
        topStart = now;

        return true;
    }

    private boolean retargetBottom(double target, double now) {
        if (bottomTarget == target) {
            return false;
        }

        bottomFrom = bottomOpacity;
        bottomTarget = target;
        bottomStart = now;

        return true;
    }

    private void setFadeTargets(
            boolean showTop,
            boolean showBottom
    ) {
        double now = Motion.now();

        boolean changed = retargetTop(
                showTop ? 1.0 : 0.0,
                now
        );

        changed |= retargetBottom(
                showBottom ? 1.0 : 0.0,
                now
        );

        if (Motion.reduced) {
            topOpacity = topTarget;
            bottomOpacity = bottomTarget;
            repaint();
            return;
        }

        if (changed) {
            Motion.run(this);
        }

        repaint();
    }

    private static double sample(
            double from,
            double target,
            double start,
            double now
    ) {
        double progress = (now - start) / Motion.SLOW;

        if (progress >= 1.0) {
            return target;
        }

        progress = Math.max(0.0, progress);

        // Exact website ease-in-out curve.
        double eased = Motion.easeInOut(progress);

        return from + (target - from) * eased;
    }

    @Override
    public boolean tick(double now) {
        boolean moving =
                topOpacity != topTarget
                || bottomOpacity != bottomTarget;

        if (!moving) {
            return false;
        }

        if (Motion.reduced) {
            topOpacity = topTarget;
            bottomOpacity = bottomTarget;
            repaint();
            return false;
        }

        if (topOpacity != topTarget) {
            topOpacity = sample(
                    topFrom,
                    topTarget,
                    topStart,
                    now
            );
        }

        if (bottomOpacity != bottomTarget) {
            bottomOpacity = sample(
                    bottomFrom,
                    bottomTarget,
                    bottomStart,
                    now
            );
        }

        repaint();

        return topOpacity != topTarget
                || bottomOpacity != bottomTarget;
    }

    @Override
    protected void paintChildren(Graphics g0) {
        super.paintChildren(g0);

        if (topOpacity <= 0.001
                && bottomOpacity <= 0.001) {
            return;
        }

        Graphics2D g = (Graphics2D) g0.create();

        paintEdgeFade(g, true, topOpacity);
        paintEdgeFade(g, false, bottomOpacity);

        g.dispose();
    }

    private void paintEdgeFade(
            Graphics2D parent,
            boolean top,
            double opacity
    ) {
        if (opacity <= 0.001 || getHeight() <= 0) {
            return;
        }

        Graphics2D g =
                (Graphics2D) parent.create();

        g.setComposite(
                AlphaComposite.SrcOver.derive(
                        (float) Math.max(0.0, Math.min(1.0, opacity))
                )
        );

        int width = getWidth();
        int height = getHeight();
        int drawHeight = Math.min(EDGE_HEIGHT, height);

        if (top) {
            g.setPaint(new LinearGradientPaint(
                    new Point2D.Float(0f, 0f),
                    new Point2D.Float(0f, EDGE_HEIGHT),
                    new float[]{0f, 1f},
                    new Color[]{
                            FADE_BLACK,
                            FADE_CLEAR
                    }
            ));

            g.fillRect(
                    0,
                    0,
                    width,
                    drawHeight
            );

        } else {
            float startY = height - EDGE_HEIGHT;

            g.setPaint(new LinearGradientPaint(
                    new Point2D.Float(0f, startY),
                    new Point2D.Float(0f, height),
                    new float[]{0f, 1f},
                    new Color[]{
                            FADE_CLEAR,
                            FADE_BLACK
                    }
            ));

            g.fillRect(
                    0,
                    height - drawHeight,
                    width,
                    drawHeight
            );
        }

        g.dispose();
    }
}

static JScrollPane scroll(JComponent content) {
    EdgeFadeScrollPane sp =
            new EdgeFadeScrollPane(content);

    sp.setBorder(null);
    sp.setOpaque(false);

    sp.getViewport().setOpaque(false);
    sp.getViewport().setScrollMode(
            JViewport.SIMPLE_SCROLL_MODE
    );

    sp.getVerticalScrollBar().setUI(
            new ThinScrollBarUI()
    );

    sp.getVerticalScrollBar().setOpaque(false);
    sp.getVerticalScrollBar().setUnitIncrement(28);

    return sp;
}


    // ------------------------------------------------------------------ controls
    static class GradTitle extends JComponent {

        final String text;
        final Color[] cols;
        final float[] fractions;
        final Font font;

        private int gradientWidth = -1;
        private LinearGradientPaint gradient;

        GradTitle(String text, Color[] cols, float size) {
            this.text = text;
            this.cols = cols.clone();
            this.font = Theme.displayBold(size);

            this.fractions = new float[this.cols.length];

            for (int i = 0; i < fractions.length; i++) {
                fractions[i] = fractions.length <= 1
                        ? 0f
                        : i / (float) (fractions.length - 1);
            }

            setAlignmentX(Component.LEFT_ALIGNMENT);
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(font);

            return new Dimension(
                    fm.stringWidth(text) + 8,
                    fm.getHeight() + 4
            );
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        private void ensureGradient(Graphics2D g) {

            int width = Math.max(1, getWidth());

            if (gradientWidth == width) return;

            gradientWidth = width;

            float span = Math.max(
                    1f,
                    textW(g, font, text)
            );

            if (cols.length < 2) {
                gradient = null;
                return;
            }

            gradient = new LinearGradientPaint(
                    0f,
                    0f,
                    span,
                    0f,
                    fractions,
                    cols,
                    MultipleGradientPaint.CycleMethod.NO_CYCLE
            );
        }

        @Override
        protected void paintComponent(Graphics g0) {

            Graphics2D g = (Graphics2D) g0.create();

            aa(g);
            ensureGradient(g);

            g.setFont(font);

            if (gradient != null) {
                g.setPaint(gradient);
            } else {
                g.setColor(cols.length > 0 ? cols[0] : Theme.TEXT);
            }

            g.drawString(
                    text,
                    1f,
                    baseline(g, font, 0, getHeight())
            );

            g.dispose();
        }
    }

    static class Toggle extends JComponent implements Motion.Animated {
        boolean on, hover;
        final Consumer<Boolean> cb;
        final Motion.Tween knob;

        Toggle(boolean on, Consumer<Boolean> cb) {
            this.on = on;
            this.cb = cb;
            this.knob = new Motion.Tween(on ? 1.0 : 0.0);
            setPreferredSize(new Dimension(52, 30));
            setCursor(hand());
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    Toggle.this.on = !Toggle.this.on;
                    animate();
                    Toggle.this.cb.accept(Toggle.this.on);
                }
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        /** Changes the state without calling the callback (used to keep two controls in sync). */
        void setOn(boolean v) {
            on = v;
            animate();
        }

        private void animate() {
            knob.go(on ? 1.0 : 0.0, Motion.BASE, false);
            Motion.run(this);
            repaint();
        }

        @Override public boolean tick(double now) {
            boolean a = knob.step(now);
            repaint();
            return a;
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            double k = knob.value;
            float tw = 46f, th = 26f;
            float x = (getWidth() - tw) / 2f, y = (getHeight() - th) / 2f;
            g.setColor(hover ? new Color(0x1f2a42) : new Color(0x182033));
            g.fill(rr(x, y, tw, th, th));
            g.setColor(Theme.BORDER_HI);
            g.setStroke(new BasicStroke(1f));
            g.draw(rr(x + 0.5, y + 0.5, tw - 1, th - 1, th));
            if (k > 0.001) {
                Composite old = g.getComposite();
                g.setComposite(AlphaComposite.SrcOver.derive((float) Math.min(1.0, k)));
                g.setPaint(new GradientPaint(x, y, Theme.ACCENT_HI, x + tw, y + th, Theme.ACCENT_DARK));
                g.fill(rr(x, y, tw, th, th));
                g.setComposite(old);
            }
            g.setColor(Theme.mix(new Color(0xaab6cf), Color.WHITE, k));
            g.fill(new Ellipse2D.Double(x + 3 + k * (tw - 26), y + 3, 20, 20));
            g.dispose();
        }
    }

    
static class Segmented extends JComponent
        implements Motion.Animated {

    final String[] labels;

    int sel;
    int hover = -1;

    final IntConsumer cb;

    final Motion.Tween indicatorX;
    final Motion.Tween indicatorWidth;

    final Motion.Tween[] activeWeight;

    Segmented(
            String[] labels,
            int sel,
            IntConsumer cb
    ) {
        if (labels == null || labels.length == 0) {
            throw new IllegalArgumentException(
                    "Segmented requires at least one label."
            );
        }

        this.labels = labels.clone();
        this.sel = Math.max(
                0,
                Math.min(labels.length - 1, sel)
        );

        this.cb = cb;

        int[] initialWidths = widths();

        indicatorX = new Motion.Tween(
                segmentStart(this.sel, initialWidths)
        );

        indicatorWidth = new Motion.Tween(
                initialWidths[this.sel]
        );

        activeWeight = new Motion.Tween[labels.length];

        for (int i = 0; i < activeWeight.length; i++) {
            activeWeight[i] = new Motion.Tween(
                    i == this.sel ? 1.0 : 0.0
            );
        }

        setCursor(hand());

        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int index = indexAt(e.getX());

                if (index >= 0) {
                    select(index);
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                hover = indexAt(e.getX());
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hover = -1;
                repaint();
            }
        };

        addMouseListener(m);
        addMouseMotionListener(m);
    }

    private int[] widths() {
        Font regular = Theme.ui(14f);
        Font bold = Theme.uiBold(14f);

        FontMetrics regularMetrics =
                getFontMetrics(regular);

        FontMetrics boldMetrics =
                getFontMetrics(bold);

        int[] result = new int[labels.length];

        for (int i = 0; i < result.length; i++) {
            int regularWidth =
                    regularMetrics.stringWidth(labels[i]);

            int boldWidth =
                    boldMetrics.stringWidth(labels[i]);

            // Reserve enough space for either font weight.
            int textWidth = Math.max(
                    regularWidth,
                    boldWidth
            );

            result[i] = Math.max(
                    58,
                    textWidth + 30
            );
        }

        return result;
    }

    private int segmentStart(int index, int[] widths) {
        int x = 4;

        for (int i = 0; i < index; i++) {
            x += widths[i];
        }

        return x;
    }

    private int indexAt(int mx) {
        int[] ws = widths();

        int x = 4;

        for (int i = 0; i < ws.length; i++) {
            if (mx >= x && mx < x + ws[i]) {
                return i;
            }

            x += ws[i];
        }

        return -1;
    }

    private void select(int index) {
        if (index < 0 || index >= labels.length) {
            return;
        }

        if (index == sel) {
            cb.accept(index);
            return;
        }

        sel = index;

        int[] ws = widths();

        indicatorX.go(
                segmentStart(index, ws),
                Motion.BASE,
                false
        );

        indicatorWidth.go(
                ws[index],
                Motion.BASE,
                false
        );

        for (int i = 0; i < activeWeight.length; i++) {
            activeWeight[i].go(
                    i == index ? 1.0 : 0.0,
                    Motion.BASE,
                    false
            );
        }

        boolean moving =
                indicatorX.running()
                || indicatorWidth.running();

        for (Motion.Tween tween : activeWeight) {
            moving |= tween.running();
        }

        if (moving) {
            Motion.run(this);
        }

        repaint();

        cb.accept(index);
    }

    @Override
    public Dimension getPreferredSize() {
        int total = 8;

        for (int width : widths()) {
            total += width;
        }

        return new Dimension(total, 38);
    }

    @Override
    public boolean tick(double now) {
        boolean needsPaint =
                indicatorX.running()
                || indicatorWidth.running();

        for (Motion.Tween tween : activeWeight) {
            needsPaint |= tween.running();
        }

        boolean moving = indicatorX.step(now);
        moving |= indicatorWidth.step(now);

        for (Motion.Tween tween : activeWeight) {
            moving |= tween.step(now);
        }

        if (needsPaint) {
            repaint();
        }

        return moving;
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        aa(g);

        int h = getHeight();
        int[] ws = widths();

        int total = 8;

        for (int width : ws) {
            total += width;
        }

        float y = (h - 38) / 2f;

        // Outer segmented control.
        g.setColor(new Color(0x0a0f1a));

        g.fill(rr(
                0.5,
                y + 0.5,
                total - 1,
                37,
                38
        ));

        g.setColor(Theme.BORDER);
        g.setStroke(new BasicStroke(1f));

        g.draw(rr(
                0.5,
                y + 0.5,
                total - 1,
                37,
                38
        ));

        // Animated selection pill.
        float px = (float) indicatorX.value;
        float pw = (float) indicatorWidth.value;

        Shape pill = rr(
                px,
                y + 4,
                pw,
                30,
                30
        );

        g.setPaint(new GradientPaint(
                px,
                y + 4,
                Theme.ACCENT_HI,
                px,
                y + 34,
                Theme.ACCENT_DARK
        ));

        g.fill(pill);

        g.setColor(new Color(255, 255, 255, 32));
        g.setStroke(new BasicStroke(1f));
        g.draw(pill);

        Font regularFont = Theme.ui(14f);
        Font boldFont = Theme.uiBold(14f);

        int x = 4;

        for (int i = 0; i < ws.length; i++) {
            double weight = Math.max(
                    0.0,
                    Math.min(1.0, activeWeight[i].value)
            );

            double brightness = Math.max(
                    weight,
                    hover == i ? 0.55 : 0.0
            );

            Color textColor = Theme.mix(
                    Theme.MUTED,
                    Theme.TEXT,
                    brightness
            );

            float center = x + ws[i] / 2f;

            float baseline = baseline(
                    g,
                    regularFont,
                    y + 4,
                    30
            );

            float regularWidth = textW(
                    g,
                    regularFont,
                    labels[i]
            );

            float boldWidth = textW(
                    g,
                    boldFont,
                    labels[i]
            );

            Composite old = g.getComposite();

            // Smoothly blend regular into bold.
            if (weight < 0.999) {
                g.setComposite(
                        AlphaComposite.SrcOver.derive(
                                (float) (1.0 - weight)
                        )
                );

                text(
                        g,
                        labels[i],
                        regularFont,
                        textColor,
                        center - regularWidth / 2f,
                        baseline
                );
            }

            if (weight > 0.001) {
                g.setComposite(
                        AlphaComposite.SrcOver.derive(
                                (float) weight
                        )
                );

                text(
                        g,
                        labels[i],
                        boldFont,
                        textColor,
                        center - boldWidth / 2f,
                        baseline
                );
            }

            g.setComposite(old);

            x += ws[i];
        }

        g.dispose();
    }
}


    static class Slider extends JComponent {
        final int min, max, step;
        int value;
        boolean drag, hover;
        final IntFunction<String> fmt;
        final IntConsumer cb;

        Slider(int min, int max, int step, int value, IntFunction<String> fmt, IntConsumer cb) {
            this.min = min;
            this.max = max;
            this.step = step;
            this.value = Math.max(min, Math.min(max, value));
            this.fmt = fmt;
            this.cb = cb;
            setPreferredSize(new Dimension(320, 34));
            setCursor(hand());
            MouseAdapter m = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { drag = true; setFrom(e.getX()); }
                @Override public void mouseDragged(MouseEvent e) { if (drag) setFrom(e.getX()); }
                @Override public void mouseReleased(MouseEvent e) { drag = false; repaint(); }
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        private int x0() { return 10; }

        private int x1() { return getWidth() - 84; }

        private void setFrom(int mx) {
            double t = (mx - x0()) / (double) Math.max(1, x1() - x0());
            t = Math.max(0.0, Math.min(1.0, t));
            int v = (int) Math.round((min + t * (max - min)) / (double) step) * step;
            v = Math.max(min, Math.min(max, v));
            if (v != value) {
                value = v;
                repaint();
                cb.accept(v);
            } else {
                repaint();
            }
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            int w = getWidth(), h = getHeight();
            float cy = h / 2f;
            float xa = x0(), xb = Math.max(xa + 10, x1());
            float t = (value - min) / (float) Math.max(1, max - min);
            float tx = xa + t * (xb - xa);
            g.setColor(new Color(0x1a2235));
            g.fill(rr(xa, cy - 3, xb - xa, 6, 6));
            g.setPaint(new GradientPaint(xa, cy, Theme.ACCENT_DARK, xb, cy, Theme.ACCENT_HI));
            g.fill(rr(xa, cy - 3, Math.max(6f, tx - xa), 6, 6));
            if (drag || hover) {
                g.setColor(Theme.alpha(Theme.ACCENT, 50));
                g.fill(new Ellipse2D.Double(tx - 13, cy - 13, 26, 26));
            }
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(tx - 8, cy - 8, 16, 16));
            g.setColor(Theme.ACCENT);
            g.setStroke(new BasicStroke(2f));
            g.draw(new Ellipse2D.Double(tx - 8, cy - 8, 16, 16));
            Font f = Theme.monoBold(13.5f);
            String s = fmt.apply(value);
            float sw = textW(g, f, s);
            text(g, s, f, Theme.TEXT, w - 4 - sw, baseline(g, f, 0, h));
            g.dispose();
        }
    }

    static class Button extends JComponent {
        static final int PRIMARY = 0, GHOST = 1, DANGER = 2;
        private String text;
        private final int kind;
        private boolean hover, press;
        private final Runnable action;

        Button(String text, int kind, Runnable action) {
            this.text = text;
            this.kind = kind;
            this.action = action;
            setPreferredSize(kind == PRIMARY ? new Dimension(200, 56) : new Dimension(158, 42));
            setCursor(hand());
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; press = false; repaint(); }
                @Override public void mousePressed(MouseEvent e) { press = true; repaint(); }
                @Override public void mouseReleased(MouseEvent e) {
                    boolean fire = press && isEnabled() && contains(e.getPoint());
                    press = false;
                    repaint();
                    if (fire) Button.this.action.run();
                }
            });
        }

        void setText(String t) { text = t; repaint(); }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);

            int w = getWidth();
            int h = getHeight();
            float x = 4f;
            float y = 4f + (press ? 1f : 0f);
            float bw = w - 8f;
            float bh = h - 8f;

            Font f = kind == PRIMARY
                    ? Theme.uiSemiBold(18f)
                    : Theme.uiSemiBold(14.5f);
            Color textColor = Theme.TEXT;
            Shape button = rr(x, y, bw, bh, 8f);

            Color normal;
            Color hovered;

            if (kind == PRIMARY) {
                normal = new Color(25, 25, 25, 245);
                hovered = new Color(43, 43, 43, 250);
            } else if (kind == DANGER) {
                normal = new Color(35, 12, 14, 230);
                hovered = new Color(53, 19, 22, 240);
            } else {
                normal = new Color(8, 8, 8, 185);
                hovered = new Color(29, 29, 29, 225);
            }

            Color edge = kind == DANGER
                    ? Theme.alpha(Theme.RED, hover ? 190 : 110)
                    : new Color(255, 255, 255, hover ? 65 : 32);

            g.setColor(!isEnabled()
                    ? new Color(15, 15, 15, 180)
                    : hover ? hovered : normal);

            g.fill(button);

            g.setColor(edge);
            g.setStroke(new BasicStroke(1f));
            g.draw(button);

            if (!isEnabled()) {
                textColor = Theme.DIM;
            } else if (kind == DANGER) {
                textColor = Theme.RED;
            } else {
                textColor = Theme.TEXT;
            }

            float textWidth = textW(g, f, text);
            text(
                    g,
                    text,
                    f,
                    textColor,
                    x + (bw - textWidth) / 2f,
                    baseline(g, f, y, bh)
            );
            g.dispose();
        }
    }

    

    // ------------------------------------------------------------------ pickers
    /** Grid of resolution tiles. Numbers are set in the mono face, as the site does for technical values. */
    static class ResPicker extends Block {
        static final int COLS = 4, GAP = 10, TH = 66;
        int sel, hover = -1;
        final IntConsumer cb;

        ResPicker(int sel, IntConsumer cb) {
            this.sel = sel;
            this.cb = cb;
            setCursor(hand());
            MouseAdapter m = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    int i = at(e.getX(), e.getY());
                    if (i >= 0) { ResPicker.this.sel = i; repaint(); ResPicker.this.cb.accept(i); }
                }
                @Override public void mouseMoved(MouseEvent e) { hover = at(e.getX(), e.getY()); repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = -1; repaint(); }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        private int rows() { return (Settings.RES.length + COLS - 1) / COLS; }

        private Rectangle rect(int i) {
            int tw = (getWidth() - GAP * (COLS - 1)) / COLS;
            return new Rectangle((i % COLS) * (tw + GAP), (i / COLS) * (TH + GAP), tw, TH);
        }

        private int at(int x, int y) {
            for (int i = 0; i < Settings.RES.length; i++) if (rect(i).contains(x, y)) return i;
            return -1;
        }

        @Override public Dimension getPreferredSize() {
            return new Dimension(560, rows() * TH + (rows() - 1) * GAP + 2);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            for (int i = 0; i < Settings.RES.length; i++) {
                Rectangle r = rect(i);
                boolean active = i == sel;
                g.setColor(active ? Theme.alpha(Theme.ACCENT, 38) : (i == hover ? Theme.CARD_HI : new Color(0x0b101b)));
                g.fill(rr(r.x, r.y, r.width, r.height, 12));
                g.setColor(active ? Theme.ACCENT : Theme.BORDER);
                g.setStroke(new BasicStroke(active ? 1.6f : 1f));
                g.draw(rr(r.x + 0.5, r.y + 0.5, r.width - 1, r.height - 1, 12));
                String label = Settings.RES[i][1], cap = Settings.RES[i][2];
                boolean numeric = Character.isDigit(label.charAt(0));
                Font f = numeric ? Theme.monoBold(14f) : Theme.uiBold(16f);
                Font fc = Theme.ui(13f);
                float lw = textW(g, f, label), cw = textW(g, fc, cap);
                text(g, label, f, Theme.TEXT, r.x + (r.width - lw) / 2f, r.y + 29);
                text(g, cap, fc, active ? Theme.ACCENT_HI : Theme.MUTED, r.x + (r.width - cw) / 2f, r.y + 51);
            }
            g.dispose();
        }
    }

    /** Grid of on/off chips (used for the HUD lines). */
    static class Chips extends Block {
        static final int COLS = 4, GAP = 10, CH = 42;
        final String[] labels;
        final boolean[] on;
        int hover = -1;
        final IntConsumer cb;

        Chips(String[] labels, boolean[] on, IntConsumer cb) {
            this.labels = labels;
            this.on = on;
            this.cb = cb;
            setCursor(hand());
            MouseAdapter m = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    int i = at(e.getX(), e.getY());
                    if (i >= 0) { Chips.this.on[i] = !Chips.this.on[i]; repaint(); Chips.this.cb.accept(i); }
                }
                @Override public void mouseMoved(MouseEvent e) { hover = at(e.getX(), e.getY()); repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = -1; repaint(); }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        private int rows() { return (labels.length + COLS - 1) / COLS; }

        private Rectangle rect(int i) {
            int cw = (getWidth() - GAP * (COLS - 1)) / COLS;
            return new Rectangle((i % COLS) * (cw + GAP), (i / COLS) * (CH + GAP), cw, CH);
        }

        private int at(int x, int y) {
            for (int i = 0; i < labels.length; i++) if (rect(i).contains(x, y)) return i;
            return -1;
        }

        @Override public Dimension getPreferredSize() {
            return new Dimension(560, rows() * CH + (rows() - 1) * GAP + 2);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            for (int i = 0; i < labels.length; i++) {
                Rectangle r = rect(i);
                boolean active = on[i];
                g.setColor(active ? Theme.alpha(Theme.ACCENT, 34) : (i == hover ? Theme.CARD_HI : new Color(0x0b101b)));
                g.fill(rr(r.x, r.y, r.width, r.height, 14));
                g.setColor(active ? Theme.alpha(Theme.ACCENT, 200) : Theme.BORDER);
                g.setStroke(new BasicStroke(1f));
                g.draw(rr(r.x + 0.5, r.y + 0.5, r.width - 1, r.height - 1, 14));
                g.setColor(active ? Theme.ACCENT_HI : Theme.DIM);
                g.fill(new Ellipse2D.Double(r.x + 14, r.y + r.height / 2.0 - 4, 8, 8));
                Font f = active ? Theme.uiBold(14f) : Theme.ui(14f);
                text(g, labels[i], f, active ? Theme.TEXT : Theme.MUTED, r.x + 32, baseline(g, f, r.y, r.height));
            }
            g.dispose();
        }
    }

    /** Two-column key reference. */
    static class KeyList extends Block {
        final String[][] items;

        KeyList(String[][] items) { this.items = items; }

        @Override public Dimension getPreferredSize() {
            return new Dimension(560, ((items.length + 1) / 2) * 34 + 4);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            int perCol = (items.length + 1) / 2;
            int colW = getWidth() / 2;
            Font fk = Theme.monoBold(12.5f), fd = Theme.ui(14f);
            for (int i = 0; i < items.length; i++) {
                int col = i / perCol, row = i % perCol;
                int x = col * colW, y = row * 34;
                float kw = textW(g, fk, items[i][0]) + 20f;
                g.setColor(new Color(0x151c2d));
                g.fill(rr(x, y + 4, kw, 25, 9));
                g.setColor(Theme.BORDER_HI);
                g.setStroke(new BasicStroke(1f));
                g.draw(rr(x + 0.5, y + 4.5, kw - 1, 24, 9));
                text(g, items[i][0], fk, Theme.TEXT, x + 10, baseline(g, fk, y + 4, 25));
                text(g, items[i][1], fd, Theme.MUTED, x + kw + 12, baseline(g, fd, y + 4, 25));
            }
            g.dispose();
        }
    }

    /** Mock game screen showing the HUD as it will look with the current settings. */
    static class HudPreview extends Block implements Motion.Animated {
        final Settings s;

        /** The picture is drawn slightly larger than the box so it can drift without showing an edge. */
        private static final double ZOOM = 1.08;
        private static BufferedImage backdropSrc;
        private static boolean backdropTried;

        private BufferedImage cover;     // the picture scaled to cover the box (with ZOOM), cached per size
        private int coverW = -1, coverH = -1;
        private double phase;            // seconds of drift, continuous across hide / show
        private double last = -1.0;

        HudPreview(Settings s) {
            this.s = s;
            addHierarchyListener(e -> {
                if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) startMotion();
            });
        }

        @Override public Dimension getPreferredSize() { return new Dimension(560, 262); }

        // ---- background picture: /example.png, or /example.jpg if that is what is in the resources ----------------

        private static synchronized BufferedImage backdropSource() {
            if (!backdropTried) {
                backdropTried = true;
                for (String n : new String[]{"/example.png", "/example.jpg"}) {
                    try (java.io.InputStream in = HudPreview.class.getResourceAsStream(n)) {
                        if (in == null) continue;
                        BufferedImage im = ImageIO.read(in);
                        if (im != null) { backdropSrc = im; break; }
                    } catch (Exception ignored) { }
                }
            }
            return backdropSrc;
        }

        private static BufferedImage scaleTo(BufferedImage src, int tw, int th) {
            BufferedImage cur = src;
            int cw = src.getWidth(), ch = src.getHeight();
            while (cw / 2 >= tw && ch / 2 >= th) {
                cw /= 2;
                ch /= 2;
                BufferedImage n = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_RGB);
                Graphics2D gr = n.createGraphics();
                gr.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                gr.drawImage(cur, 0, 0, cw, ch, null);
                gr.dispose();
                cur = n;
            }
            BufferedImage out = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
            Graphics2D gr = out.createGraphics();
            gr.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            gr.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            gr.drawImage(cur, 0, 0, tw, th, null);
            gr.dispose();
            return out;
        }

        /** The picture scaled to cover a w x h box (plus the drift margin), cached; null if there is no picture. */
        private BufferedImage coverFor(int w, int h) {
            BufferedImage src = backdropSource();
            if (src == null || w < 8 || h < 8) return null;
            if (cover == null || coverW != w || coverH != h) {
                double sc = Math.max(w * ZOOM / src.getWidth(), h * ZOOM / src.getHeight());
                int tw = Math.max(w, (int) Math.ceil(src.getWidth() * sc));
                int th = Math.max(h, (int) Math.ceil(src.getHeight() * sc));
                cover = scaleTo(src, tw, th);
                coverW = w;
                coverH = h;
            }
            return cover;
        }

        // ---- motion: slow drift normally, a still picture when "Reduce motion" is on ------------------------------

        private void startMotion() {
            if (Motion.reduced || !isShowing() || backdropSource() == null) return;
            last = -1.0;
            Motion.run(this);
        }

        @Override public boolean tick(double now) {
            if (Motion.reduced || !isShowing() || backdropSource() == null) {
                last = -1.0;
                if (Motion.reduced) repaint();   // settle on the still frame
                return false;
            }
            if (last >= 0.0) phase += Math.min(0.1, now - last);
            last = now;
            repaint();
            return true;
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            int w = getWidth(), h = getHeight();
            Shape box = rr(0.5, 0.5, w - 1, h - 1, 16);
            g.setPaint(new GradientPaint(0, 0, new Color(0x0c1530), 0, h, new Color(0x020309)));
            g.fill(box);
            Shape oldClip = g.getClip();
            g.clip(box);
            BufferedImage pic = coverFor(w, h);
            if (pic != null) {
                // the picture, clipped into the rounded box; drifts slowly, or sits still with reduced motion
                double mx = (pic.getWidth() - w) / 2.0, my = (pic.getHeight() - h) / 2.0;
                double dx = 0.0, dy = 0.0;
                if (!Motion.reduced) {
                    dx = 0.85 * mx * Math.sin(phase * (2.0 * Math.PI / 38.0));
                    dy = 0.85 * my * Math.sin(phase * (2.0 * Math.PI / 53.0) + 1.3);
                }
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(pic, AffineTransform.getTranslateInstance(-mx + dx, -my + dy), null);
            } else {
                // no picture found: the original sky
                Random rnd = new Random(7);
                for (int i = 0; i < 90; i++) {
                    int x = rnd.nextInt(Math.max(1, w)), y = rnd.nextInt(Math.max(1, h));
                    g.setColor(new Color(255, 255, 255, 40 + rnd.nextInt(130)));
                    int sz = rnd.nextInt(5) == 0 ? 2 : 1;
                    g.fillRect(x, y, sz, sz);
                }
                g.setPaint(new GradientPaint(0, h - 70, new Color(30, 80, 170, 0), 0, h, new Color(40, 110, 220, 90)));
                g.fill(new Ellipse2D.Double(-w * 0.3, h - 36, w * 1.6, h));
            }
            double k = Math.max(0.3, Math.min(1.0, (w - 24) / (double) Hud.BW));
            BufferedImage img = Hud.render(s, Hud.sample(s), k);
            boolean right = "tr".equals(s.hudCorner) || "br".equals(s.hudCorner);
            boolean bottom = "bl".equals(s.hudCorner) || "br".equals(s.hudCorner);
            int x = right ? w - 10 - img.getWidth() : 10;
            int y = bottom ? h - 10 - img.getHeight() : 10;
            g.drawImage(img, x, y, null);
            g.setClip(oldClip);
            g.setColor(Theme.BORDER_HI);
            g.setStroke(new BasicStroke(1f));
            g.draw(box);
            g.dispose();
        }
    }

    /** Announcement-style card, like the ones on the website's home page. */
    static class NewsCard extends Block {
        final String tag, date, title, body;
        final Color tagColor, titleColor;

        NewsCard(String tag, Color tagColor, String date, String title, Color titleColor, String body) {
            this.tag = tag;
            this.tagColor = tagColor;
            this.date = date;
            this.title = title;
            this.titleColor = titleColor;
            this.body = body;
        }

        @Override public Dimension getPreferredSize() { return new Dimension(560, 112); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            aa(g);
            int w = getWidth(), h = getHeight();
            g.setColor(new Color(0x0b0f19));
            g.fill(rr(0.5, 0.5, w - 1, h - 1, 16));
            g.setColor(Theme.BORDER);
            g.setStroke(new BasicStroke(1f));
            g.draw(rr(0.5, 0.5, w - 1, h - 1, 16));
            Font fc = Theme.uiBold(13.5f);
            float cw = textW(g, fc, tag) + 26f;
            g.setColor(Theme.alpha(tagColor, 34));
            g.fill(rr(22, 18, cw, 28, 28));
            g.setColor(Theme.alpha(tagColor, 130));
            g.draw(rr(22.5, 18.5, cw - 1, 27, 28));
            text(g, tag, fc, tagColor, 35, baseline(g, fc, 18, 28));
            Font fd = Theme.mono(13.5f);
            text(g, date, fd, Theme.DIM, 22 + cw + 14, baseline(g, fd, 18, 28));
            text(g, title, Theme.uiBold(20f), titleColor, 22, 74);
            text(g, body, Theme.ui(14.5f), Theme.MUTED, 22, 98);
            g.dispose();
        }
    }
}
