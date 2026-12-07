package ue.Launcher;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Frame;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagLayout;
import java.awt.LinearGradientPaint;
import java.awt.Point;
import java.awt.RadialGradientPaint;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;

import ue.Env;
import ue.Settings;
import ue.Theme;

/**
 * Universe Engine launcher (this is the main class of UniverseEngine.exe).
 * Pick a resolution, edit settings and the HUD, then press Launch. The engine runs in its own process
 * and the launcher comes back when you quit it.
 */
public final class Launcher {
    static final int W = 900, H = 560;

    final Settings S = Settings.load();
    JFrame f;
    boolean rounded;
    BufferedImage icon;
    BufferedImage backgroundImage;
    Process engine;
    boolean running, statusErr, resetArmed;
    String statusTitle = "Ready to launch", statusSub = "";
    int page;
    final Fader pages = new Fader();
    Sidebar sidebar;
    JComponent footerStatus;
    Ui.Button launchBtn, resetBtn;
    Ui.HudPreview preview;
    boolean launcherFull;
    Rectangle normalBounds;
    Ui.Toggle fullToggle;
    final List<Ui.Page> pageList = new ArrayList<>();
    final JScrollPane[] scrolls = new JScrollPane[5];

    public static void main(String[] args) {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");
        SwingUtilities.invokeLater(() -> {
            try {
                new Launcher().open();
            } catch (Throwable t) {
                fatal(t);
            }
        });
    }

    static void fatal(Throwable t) {
        t.printStackTrace();
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            Files.write(Env.logsDir().resolve("launcher-error.log"), sw.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
        JOptionPane.showMessageDialog(null, "The launcher could not start:\n" + t, "Universe Engine", JOptionPane.ERROR_MESSAGE);
        System.exit(1);
    }

    static BufferedImage loadIcon() {
        String[] names = {"/icon.jpg", "/icon.png"};
        for (String n : names) {
            try (java.io.InputStream in = Launcher.class.getResourceAsStream(n)) {
                if (in != null) {
                    BufferedImage im = ImageIO.read(in);
                    if (im != null) return im;
                }
            } catch (Exception ignored) { }
        }
        return null;
    }

    static BufferedImage loadBackground() {
        try (java.io.InputStream in =
                Launcher.class.getResourceAsStream("/background.png")) {

            if (in != null) {
                return ImageIO.read(in);
            }

        } catch (Exception e) {
            System.err.println("Could not load launcher background: " + e);
        }

        return null;
    }

    // ------------------------------------------------------------------ window
    void open() {
        Theme.init();
        Motion.reduced = S.reduceMotion;
        icon = loadIcon();
        backgroundImage = loadBackground();
        f = new JFrame("Universe Engine");
        f.setUndecorated(true);
        rounded = false;
        try {
            f.setBackground(new Color(0, 0, 0, 0));
            rounded = true;
        } catch (RuntimeException ex) {
            rounded = false;
        }
        if (icon != null) f.setIconImage(icon);
        f.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        f.getRootPane().setOpaque(false);
        f.getLayeredPane().setOpaque(false);

        Root root = new Root();
        f.setContentPane(root);
        root.add(new TitleBar(), BorderLayout.NORTH);
        sidebar = new Sidebar();
        root.add(sidebar, BorderLayout.WEST);
        pages.setOpaque(false);
        buildPages();
        root.add(pages, BorderLayout.CENTER);
        root.add(buildFooter(), BorderLayout.SOUTH);

        Rectangle sc = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        f.setSize(Math.min(W, sc.width - 20), Math.min(H, sc.height - 20));
        f.setLocationRelativeTo(null);
        f.getRootPane().registerKeyboardAction(e -> launch(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        f.getRootPane().registerKeyboardAction(e -> setLauncherFullscreen(!launcherFull), KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        f.getRootPane().registerKeyboardAction(e -> setLauncherFullscreen(false), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        updateStatus();
        f.setVisible(true);
    }

    void quit() {
        f.dispose();
        System.exit(0);
    }

    void showPage(int i) {
        boolean moved = i != page;
        page = i;
        if (moved && scrolls[i] != null) scrolls[i].getVerticalScrollBar().setValue(0);
        pages.show(i, moved);
        if (sidebar != null) sidebar.slideTo(i);
        if (preview != null) preview.repaint();
    }

    int sidePad() {
        if (!launcherFull || f == null || f.getGraphicsConfiguration() == null) return 24;
        return Math.max(24, (f.getGraphicsConfiguration().getBounds().width - 192 - 1040) / 2);
    }

    /** Launcher fullscreen: the window fills the screen; content stays centred at a readable width. */
    void setLauncherFullscreen(boolean on) {
        if (f == null || on == launcherFull) return;
        if (on) {
            normalBounds = f.getBounds();
            launcherFull = true;
            f.setBounds(f.getGraphicsConfiguration().getBounds());
        } else {
            launcherFull = false;
            if (normalBounds != null) f.setBounds(normalBounds);
        }
        for (Ui.Page p : pageList) p.setSidePadding(sidePad());
        if (fullToggle != null) fullToggle.setOn(launcherFull);
        f.getRootPane().revalidate();
        f.repaint();
    }

    void browse(String url) {
        try {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(new URI(url));
        } catch (Exception ignored) { }
    }

    void open(Path p) {
        try {
            if (!Files.exists(p)) {
                flash("Nothing there yet");
                return;
            }
            Desktop.getDesktop().open(p.toFile());
        } catch (Exception ex) {
            flash("Could not open " + p.getFileName());
        }
    }

    void flash(String msg) {
        statusErr = false;
        statusTitle = msg;
        statusSub = "";
        footerStatus.repaint();
        javax.swing.Timer t = new javax.swing.Timer(2500, e -> updateStatus());
        t.setRepeats(false);
        t.start();
    }

    String resLabel() {
        for (String[] r : Settings.RES) if (r[0].equals(S.resolution)) return "native".equals(r[0]) ? "Native resolution" : r[1];
        return S.resolution;
    }

    String modeLabel() {
        return Settings.MODE_LABELS[Settings.indexOf(Settings.MODES, S.windowMode)];
    }

    void updateStatus() {
        if (!statusErr && !running) {
            statusTitle = "Ready to launch";
            statusSub = resLabel() + "  \u00b7  " + modeLabel() + "  \u00b7  render " + S.renderScale + "%" + (S.dynRes ? " (dynamic)" : "");
        }
        if (footerStatus != null) footerStatus.repaint();
    }

    /** Called after every setting change: saves immediately. */
    void changed() {
        S.save();
        statusErr = false;
        updateStatus();
        if (preview != null) preview.repaint();
    }

    // ------------------------------------------------------------------ launching the engine
    static String javaBin() {
        Path home = Paths.get(System.getProperty("java.home"));
        Path win = home.resolve("bin").resolve("javaw.exe");
        if (Files.isRegularFile(win)) return win.toString();
        Path nix = home.resolve("bin").resolve("java");
        if (Files.isRegularFile(nix)) return nix.toString();
        return "java";
    }

    static String classpath() {
        try {
            Path loc = Paths.get(Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(loc) && loc.toString().endsWith(".jar")) {
                StringBuilder sb = new StringBuilder();
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(loc.getParent(), "*.jar")) {
                    for (Path p : ds) {
                        if (sb.length() > 0) sb.append(java.io.File.pathSeparator);
                        sb.append(p.toString());
                    }
                }
                if (sb.length() > 0) return sb.toString();
            }
        } catch (Exception ignored) { }
        return System.getProperty("java.class.path");
    }

    void launch() {
        if (running) return;
        S.save();
        List<String> cmd = new ArrayList<>();
        cmd.add(javaBin());
        cmd.add("-Xmx" + S.memoryMb + "m");
        cmd.add("-Dfile.encoding=UTF-8");
        cmd.add("-Djava.awt.headless=true");
        cmd.add("-Due.home=" + Env.root());
        cmd.add("-Due.assets=" + Env.assets());
        cmd.add("--enable-native-access=ALL-UNNAMED");
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")) cmd.add("-XstartOnFirstThread");
        cmd.add("-cp");
        cmd.add(classpath());
        cmd.add("ue.Game.Main");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(Env.root().toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.to(Env.logFile().toFile()));
            engine = pb.start();
        } catch (Exception ex) {
            statusErr = true;
            statusTitle = "Could not start the engine";
            statusSub = String.valueOf(ex.getMessage());
            footerStatus.repaint();
            return;
        }
        running = true;
        launchBtn.setEnabled(false);
        statusErr = false;
        statusTitle = "Engine running";
        statusSub = "The launcher returns when you quit the engine.";
        footerStatus.repaint();
        f.setVisible(false);
        Thread watcher = new Thread(() -> {
            int code = -1;
            try {
                code = engine.waitFor();
            } catch (InterruptedException ignored) { }
            final int c = code;
            SwingUtilities.invokeLater(() -> engineClosed(c));
        }, "engine-watch");
        watcher.start();
    }

    void engineClosed(int code) {
        running = false;
        launchBtn.setEnabled(true);
        if (code == 0) {
            statusErr = false;
            updateStatus();
        } else {
            statusErr = true;
            statusTitle = "The engine stopped unexpectedly";
            statusSub = "Exit code " + code + ". Open the log under Advanced.";
            footerStatus.repaint();
            showPage(4);
        }
        f.setVisible(true);
        f.setState(Frame.NORMAL);
        f.toFront();
    }

    // ------------------------------------------------------------------ chrome
    final class Root extends JPanel {
        Root() {
            super(new BorderLayout());
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            Ui.aa(g);

            int w = getWidth();
            int h = getHeight();

            double radius = (rounded && !launcherFull) ? 18 : 0;

            Shape surface = Ui.rr(0, 0, w, h, radius);

            g.setClip(surface);

            if (backgroundImage != null) {
                double scale = Math.max(
                        w / (double) backgroundImage.getWidth(),
                        h / (double) backgroundImage.getHeight()
                );

                int iw = (int) Math.ceil(backgroundImage.getWidth() * scale);
                int ih = (int) Math.ceil(backgroundImage.getHeight() * scale);

                int ix = (w - iw) / 2;
                int iy = (h - ih) / 2;

                g.drawImage(backgroundImage, ix, iy, iw, ih, null);
            } else {
                g.setColor(Color.BLACK);
                g.fillRect(0, 0, w, h);
            }

            // Dark overlay keeps launcher text and controls readable.
            g.setColor(new Color(0, 0, 0, 145));
            g.fillRect(0, 0, w, h);

            g.setClip(null);

            g.setColor(new Color(255, 255, 255, 24));
            g.setStroke(new BasicStroke(1f));
            g.draw(Ui.rr(0.5, 0.5, w - 1, h - 1, radius));

            g.dispose();
        }
    }

    final class TitleBar extends JPanel {
        int hover;
        Point drag;

        TitleBar() {
            setOpaque(false);
            setPreferredSize(new Dimension(10, 52));
            MouseAdapter m = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (closeR().contains(e.getPoint())) quit();
                    else if (minR().contains(e.getPoint())) f.setState(Frame.ICONIFIED);
                    else if (maxR().contains(e.getPoint())) setLauncherFullscreen(!launcherFull);
                    else drag = launcherFull ? null : e.getPoint();
                }
                @Override public void mouseClicked(MouseEvent e) {
                    boolean onButton = closeR().contains(e.getPoint()) || minR().contains(e.getPoint()) || maxR().contains(e.getPoint());
                    if (e.getClickCount() == 2 && !onButton) setLauncherFullscreen(!launcherFull);
                }
                @Override public void mouseReleased(MouseEvent e) { drag = null; }
                @Override public void mouseDragged(MouseEvent e) {
                    if (drag != null) {
                        Point p = e.getLocationOnScreen();
                        f.setLocation(p.x - drag.x, p.y - drag.y);
                    }
                }
                @Override public void mouseMoved(MouseEvent e) {
                    int hv = closeR().contains(e.getPoint()) ? 2 : (maxR().contains(e.getPoint()) ? 3 : (minR().contains(e.getPoint()) ? 1 : 0));
                    if (hv != hover) {
                        hover = hv;
                        setCursor(hv == 0 ? Cursor.getDefaultCursor() : Ui.hand());
                        repaint();
                    }
                }
                @Override public void mouseExited(MouseEvent e) {
                    if (hover != 0) { hover = 0; repaint(); }
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        Rectangle closeR() { return new Rectangle(getWidth() - 14 - 40, 11, 40, 30); }

        Rectangle maxR() { return new Rectangle(getWidth() - 14 - 40 - 4 - 40, 11, 40, 30); }

        Rectangle minR() { return new Rectangle(getWidth() - 14 - 40 - 4 - 40 - 4 - 40, 11, 40, 30); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            Ui.aa(g);
            int h = getHeight();
            if (icon != null) {
                g.drawImage(icon, 22, (h - 32) / 2, 32, 32, null);
            } else {
                g.setColor(Theme.CARD_HI);
                g.fill(Ui.rr(22, (h - 32) / 2.0, 32, 32, 9));
            }
            Font ft = Theme.uiBold(18f), fs = Theme.ui(14f);
            Ui.text(g, "Universe Engine", ft, Theme.TEXT, 66, Ui.baseline(g, ft, 0, h));
            float tw = Ui.textW(g, ft, "Universe Engine");
            Ui.text(g, "by Kyriadon", fs, Theme.DIM, 66 + tw + 12, Ui.baseline(g, fs, 0, h));

            Rectangle mr = minR(), xr = maxR(), cr = closeR();
            if (hover == 1) { g.setColor(Theme.alpha(Color.WHITE, 22)); g.fill(Ui.rr(mr.x, mr.y, mr.width, mr.height, 10)); }
            if (hover == 3) { g.setColor(Theme.alpha(Color.WHITE, 22)); g.fill(Ui.rr(xr.x, xr.y, xr.width, xr.height, 10)); }
            if (hover == 2) { g.setColor(Theme.alpha(Theme.RED, 200)); g.fill(Ui.rr(cr.x, cr.y, cr.width, cr.height, 10)); }
            g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(hover == 1 ? Theme.TEXT : Theme.MUTED);
            double mx = mr.x + mr.width / 2.0, my = mr.y + mr.height / 2.0;
            g.draw(new Line2D.Double(mx - 6, my + 3, mx + 6, my + 3));
            g.setColor(hover == 3 ? Theme.TEXT : Theme.MUTED);
            double fx = xr.x + xr.width / 2.0, fy = xr.y + xr.height / 2.0;
            if (launcherFull) {
                g.draw(Ui.rr(fx - 6, fy - 3, 9, 9, 3));
                g.draw(new Line2D.Double(fx - 3, fy - 6, fx + 6, fy - 6));
                g.draw(new Line2D.Double(fx + 6, fy - 6, fx + 6, fy + 3));
            } else {
                g.draw(Ui.rr(fx - 6, fy - 6, 12, 12, 3));
            }
            g.setColor(hover == 2 ? Color.WHITE : Theme.MUTED);
            double cx = cr.x + cr.width / 2.0, cy = cr.y + cr.height / 2.0;
            g.draw(new Line2D.Double(cx - 5, cy - 5, cx + 5, cy + 5));
            g.draw(new Line2D.Double(cx - 5, cy + 5, cx + 5, cy - 5));
            g.dispose();
        }
    }

    static void icon(Graphics2D g, int type, double x, double y, Color c) {
        g.setColor(c);
        g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (type) {
            case 0: {
                Path2D p = new Path2D.Double();
                p.moveTo(x + 4, y + 2);
                p.lineTo(x + 4, y + 16);
                p.lineTo(x + 16, y + 9);
                p.closePath();
                g.fill(p);
                break;
            }
            case 1:
                g.draw(Ui.rr(x + 1, y + 3, 16, 10, 4));
                g.draw(new Line2D.Double(x + 9, y + 13, x + 9, y + 16));
                g.draw(new Line2D.Double(x + 5, y + 16, x + 13, y + 16));
                break;
            case 2:
                g.draw(Ui.rr(x + 4, y + 1, 10, 16, 10));
                g.draw(new Line2D.Double(x + 9, y + 1.5, x + 9, y + 7));
                break;
            case 3:
                g.draw(Ui.rr(x + 1, y + 2, 16, 14, 4));
                g.draw(new Line2D.Double(x + 5, y + 6, x + 10, y + 6));
                g.draw(new Line2D.Double(x + 5, y + 9, x + 13, y + 9));
                g.draw(new Line2D.Double(x + 5, y + 12, x + 9, y + 12));
                break;
            default:
                g.draw(new Line2D.Double(x + 2, y + 5, x + 16, y + 5));
                g.draw(new Line2D.Double(x + 2, y + 9, x + 16, y + 9));
                g.draw(new Line2D.Double(x + 2, y + 13, x + 16, y + 13));
                g.fill(new Ellipse2D.Double(x + 4, y + 3, 4.4, 4.4));
                g.fill(new Ellipse2D.Double(x + 10, y + 7, 4.4, 4.4));
                g.fill(new Ellipse2D.Double(x + 5, y + 11, 4.4, 4.4));
                break;
        }
    }

    final class Sidebar extends JPanel implements Motion.Animated {
        final String[] names = {"Play", "Display", "Controls", "HUD", "Advanced"};
        int hover = -1;
        boolean hoverLink;
        final Motion.Tween hy = new Motion.Tween(10);
        final Motion.Tween[] hv = new Motion.Tween[5];

        Sidebar() {
            setOpaque(false);
            setPreferredSize(new Dimension(192, 10));
            for (int i = 0; i < hv.length; i++) hv[i] = new Motion.Tween(0);
            hy.set(10 + page * 50);
            MouseAdapter m = new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int i = itemAt(e.getX(), e.getY());
                    boolean link = linkRect().contains(e.getPoint());
                    if (i != hover || link != hoverLink) {
                        hover = i;
                        hoverLink = link;
                        setCursor(i >= 0 || link ? Ui.hand() : Cursor.getDefaultCursor());
                        syncHover();
                        repaint();
                    }
                }
                @Override public void mouseExited(MouseEvent e) {
                    hover = -1;
                    hoverLink = false;
                    syncHover();
                    repaint();
                }
                @Override public void mousePressed(MouseEvent e) {
                    int i = itemAt(e.getX(), e.getY());
                    if (i >= 0) showPage(i);
                    else if (linkRect().contains(e.getPoint())) browse("https://kyriadon.xyz");
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        void syncHover() {
            for (int i = 0; i < hv.length; i++) hv[i].go(i == hover ? 1.0 : 0.0, Motion.FAST, false);
            Motion.run(this);
        }

        void slideTo(int i) {
            hy.go(10 + i * 50, Motion.BASE, false);
            Motion.run(this);
            repaint();
        }

        @Override public boolean tick(double now) {
            boolean a = hy.step(now);
            for (Motion.Tween t : hv) a |= t.step(now);
            repaint();
            return a;
        }

        Rectangle itemRect(int i) { return new Rectangle(14, 10 + i * 50, getWidth() - 28, 42); }

        int itemAt(int x, int y) {
            for (int i = 0; i < names.length; i++) if (itemRect(i).contains(x, y)) return i;
            return -1;
        }

        Rectangle linkRect() { return new Rectangle(14, getHeight() - 66, getWidth() - 28, 52); }

       
@Override
protected void paintComponent(Graphics g0) {
    Graphics2D g = (Graphics2D) g0.create();
    Ui.aa(g);

    int w = getWidth();
    double hyv = hy.value;

    g.setPaint(new GradientPaint(
            14,
            0,
            Theme.alpha(Theme.ACCENT, 52),
            w - 14,
            0,
            Theme.alpha(Theme.ACCENT, 14)
    ));

    g.fill(Ui.rr(
            14,
            hyv,
            w - 28,
            42,
            14
    ));

    g.setColor(Theme.alpha(Theme.ACCENT, 90));
    g.setStroke(new BasicStroke(1f));

    g.draw(Ui.rr(
            14.5,
            hyv + 0.5,
            w - 29,
            41,
            14
    ));

    // Keep one font weight throughout the transition.
    // The selected label is highlighted using smooth colour blending.
    Font labelFont = Theme.ui(15.5f);

    for (int i = 0; i < names.length; i++) {
        Rectangle r = itemRect(i);

        double act = Math.max(
                0.0,
                1.0 - Math.abs(hyv - (10 + i * 50)) / 50.0
        );

        double hov = hv[i].value;

        if (hov > 0.01 && act < 0.95) {
            g.setColor(Theme.alpha(
                    Color.WHITE,
                    (int) Math.round(
                            12 * hov * (1.0 - act)
                    )
            ));

            g.fill(Ui.rr(
                    r.x,
                    r.y,
                    r.width,
                    r.height,
                    14
            ));
        }

        Color iconColor = Theme.mix(
                Theme.mix(Theme.MUTED, Theme.TEXT, hov),
                Theme.ACCENT_HI,
                act
        );

        icon(
                g,
                i,
                r.x + 16,
                r.y + 12,
                iconColor
        );

        Color textColor = Theme.mix(
                Theme.mix(Theme.MUTED, Theme.TEXT, hov),
                Theme.TEXT,
                act
        );

        Ui.text(
                g,
                names[i],
                labelFont,
                textColor,
                r.x + 46,
                Ui.baseline(g, labelFont, r.y, r.height)
        );
    }

    Rectangle lr = linkRect();

    g.setColor(hoverLink ? Theme.CARD_HI : Theme.CARD);

    g.fill(Ui.rr(
            lr.x,
            lr.y,
            lr.width,
            lr.height,
            14
    ));

    g.setColor(Theme.BORDER);
    g.setStroke(new BasicStroke(1f));

    g.draw(Ui.rr(
            lr.x + 0.5,
            lr.y + 0.5,
            lr.width - 1,
            lr.height - 1,
            14
    ));

    Ui.text(
            g,
            "Kyriadon community",
            Theme.uiBold(14f),
            Theme.TEXT,
            lr.x + 14,
            lr.y + 22
    );

    Ui.text(
            g,
            "kyriadon.xyz",
            Theme.mono(12.5f),
            Theme.ACCENT_HI,
            lr.x + 14,
            lr.y + 40
    );

    g.dispose();
}

    }

    /** Page container: the new page fades and rises in over 240ms with the site's easing (instant with reduced motion). */
    final class Fader extends JPanel implements Motion.Animated {
        final CardLayout cl = new CardLayout();
        final Motion.Tween fade = new Motion.Tween(1);

        Fader() {
            setLayout(cl);
            setOpaque(false);
        }

        void show(int i, boolean animate) {
            cl.show(this, String.valueOf(i));
            if (animate) {
                fade.set(0);
                fade.go(1.0, Motion.BASE, false);
                Motion.run(this);
            }
            repaint();
        }

        @Override public boolean tick(double now) {
            boolean a = fade.step(now);
            repaint();
            return a;
        }

        @Override protected void paintChildren(Graphics g) {
            if (fade.value >= 1.0) {
                super.paintChildren(g);
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            double e = Math.max(0.0, Math.min(1.0, fade.value));
            g2.translate(0, (1.0 - e) * 14.0);
            g2.setComposite(AlphaComposite.SrcOver.derive((float) e));
            super.paintChildren(g2);
            g2.dispose();
        }
    }

    JComponent buildFooter() {
        JPanel foot = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setColor(Theme.BORDER);
                g.fillRect(18, 0, getWidth() - 36, 1);
                g.dispose();
            }
        };
        foot.setOpaque(false);
        foot.setPreferredSize(new Dimension(10, 86));

        footerStatus = new JComponent() {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                Ui.aa(g);
                int h = getHeight();
                Color dot = statusErr ? Theme.RED : (running ? Theme.GOLD : Theme.GREEN);
                g.setColor(Theme.alpha(dot, 60));
                g.fill(new Ellipse2D.Double(26, h / 2.0 - 9, 18, 18));
                g.setColor(dot);
                g.fill(new Ellipse2D.Double(31, h / 2.0 - 4, 8, 8));
                Ui.text(g, statusTitle, Theme.uiBold(16f), Theme.TEXT, 58, h / 2f - 2);
                Ui.text(g, statusSub, Theme.ui(13.5f), Theme.MUTED, 58, h / 2f + 17);
                g.dispose();
            }
        };
        launchBtn = new Ui.Button("Launch", Ui.Button.PRIMARY, this::launch);
        JPanel east = new JPanel(new GridBagLayout());
        east.setOpaque(false);
        east.setBorder(new EmptyBorder(0, 0, 0, 22));
        east.add(launchBtn);
        foot.add(footerStatus, BorderLayout.CENTER);
        foot.add(east, BorderLayout.EAST);
        return foot;
    }

    // ------------------------------------------------------------------ pages
    void buildPages() {
        pages.removeAll();
        pageList.clear();
        Ui.Page[] built = {playPage(), displayPage(), controlsPage(), hudPage(), advancedPage()};
        for (int i = 0; i < built.length; i++) {
            pageList.add(built[i]);
            scrolls[i] = Ui.scroll(built[i]);
            pages.add(scrolls[i], String.valueOf(i));
        }
        for (Ui.Page p : pageList) p.setSidePadding(sidePad());
        pages.revalidate();
        pages.repaint();
        pages.show(page, false);
    }

    Ui.Page playPage() {
        Ui.Page p = new Ui.Page();
        p.add(new Hero());
        p.add(Box.createVerticalStrut(2));
        Ui.Card news = new Ui.Card().head("What's new", null, Theme.G_HOLO);
        news.add(new Ui.NewsCard("Update", Theme.GOLD, "Dec 04, 2026", "Launcher, fonts and HUD editor", new Color(0xffb020),
                "Pick 720p to 4K, tune performance and restyle the HUD before you fly."));
        news.add(Box.createVerticalStrut(10));
        news.add(new Ui.NewsCard("Tip", Theme.ACCENT_HI, "Dec 04, 2026", "Getting around", Theme.TEXT,
                "G travels to the target, L lands, V switches warp and relativistic modes."));
        news.add(Box.createVerticalStrut(4));
        p.add(news);
        return p;
    }

    static String[] resKeys() {
        String[] k = new String[Settings.RES.length];
        for (int i = 0; i < k.length; i++) k[i] = Settings.RES[i][0];
        return k;
    }

    Ui.Page displayPage() {
        Ui.Page p = new Ui.Page();

        Ui.Card res = new Ui.Card().head("Resolution", "Fullscreen uses this video mode. Windowed and borderless fit it to your screen.", Theme.G_TEAL);
        res.add(new Ui.ResPicker(Settings.indexOf(resKeys(), S.resolution), i -> { S.resolution = Settings.RES[i][0]; changed(); }));
        res.add(Box.createVerticalStrut(8));
        p.add(res);
        p.add(Box.createVerticalStrut(14));

        Ui.Card win = new Ui.Card().head("Window", null, Theme.G_AZURE);
        win.add(new Ui.Row("Window mode", "How the game window is shown",
                new Ui.Segmented(Settings.MODE_LABELS, Settings.indexOf(Settings.MODES, S.windowMode), i -> { S.windowMode = Settings.MODES[i]; changed(); })));
        win.add(new Ui.Row("VSync", "Smoother and easier on the battery",
                new Ui.Toggle(S.vsync, v -> { S.vsync = v; changed(); })));
        win.add(new Ui.Row("Frame limit", "Saves power. Ignored with VSync",
                new Ui.Segmented(new String[]{"Off", "30", "60", "120", "144"}, Settings.indexOf(Settings.FPS_CAPS, S.fpsCap),
                        i -> { S.fpsCap = Settings.FPS_CAPS[i]; changed(); })));
        p.add(win);
        p.add(Box.createVerticalStrut(14));

        Ui.Card img = new Ui.Card().head("Image", null, Theme.G_VIOLET);
        img.add(new Ui.Row("Render scale", "Lower is faster, 100% is sharpest",
                new Ui.Slider(50, 100, 5, S.renderScale, v -> v + "%", v -> { S.renderScale = v; changed(); })));
        img.add(new Ui.Row("Dynamic resolution", "Uses render scale as the maximum",
                new Ui.Toggle(S.dynRes, v -> { S.dynRes = v; changed(); })));
        img.add(new Ui.Row("Field of view", "Wider shows more of the sky",
                new Ui.Slider(40, 110, 1, S.fov, v -> v + "\u00b0", v -> { S.fov = v; changed(); })));
        img.add(new Ui.Row("Exposure", "Brightness offset (also [ and ])",
                new Ui.Slider(-20, 20, 1, S.exposure, v -> (v > 0 ? "+" : "") + String.format(Locale.ROOT, "%.1f", v / 10.0) + " EV",
                        v -> { S.exposure = v; changed(); })));
        p.add(img);
        return p;
    }

    Ui.Page controlsPage() {
        Ui.Page p = new Ui.Page();

        Ui.Card mouse = new Ui.Card().head("Movement and mouse", null, Theme.G_SKY);
        mouse.add(new Ui.Row("Mouse sensitivity", "How fast the view turns",
                new Ui.Slider(25, 300, 5, S.mouseSens, v -> v + "%", v -> { S.mouseSens = v; changed(); })));
        mouse.add(new Ui.Row("Invert vertical look", "Mouse up looks down",
                new Ui.Toggle(S.invertY, v -> { S.invertY = v; changed(); })));
        mouse.add(new Ui.Row("Starting speed", "Movement speed multiplier",
                new Ui.Slider(25, 400, 5, S.speed, v -> String.format(Locale.ROOT, "%.2f\u00d7", v / 100.0), v -> { S.speed = v; changed(); })));
        mouse.add(new Ui.Row("Start time of day", "Local solar time on Mauna Kea",
                new Ui.Slider(0, 24, 1, S.startHour, v -> String.format(Locale.ROOT, "%02d:00", v), v -> { S.startHour = v; changed(); })));
        p.add(mouse);
        p.add(Box.createVerticalStrut(14));

        Ui.Card keys = new Ui.Card().head("Keys", "These are fixed for now.", Theme.G_LAV);
        keys.add(new Ui.KeyList(new String[][]{
            {"W A S D", "Move"}, {"Space  Ctrl", "Up and down"}, {"Q  E", "Roll"}, {"Shift", "Move 5\u00d7 faster"},
            {"Wheel", "Change speed"}, {"G", "Go to target"}, {"L", "Land or lift off"}, {"V", "Warp or relativistic"},
            {"Tab  0-9", "Pick a target"}, {"M  B", "Moon, Sgr A*"}, {", .", "Time slower, faster"}, {"P  R  N", "Pause, reverse, now"},
            {"[ ]", "Exposure"}, {"F10", "Dynamic resolution"}, {"F11", "Fullscreen"}, {"Esc", "Quit"}}));
        keys.add(Box.createVerticalStrut(6));
        p.add(keys);
        return p;
    }

    Ui.Page hudPage() {
        Ui.Page p = new Ui.Page();
        preview = new Ui.HudPreview(S);

        Ui.Card pv = new Ui.Card().head("Preview", "A sample of the in-game HUD. It follows the settings below.", Theme.G_HOLO);
        pv.add(preview);
        pv.add(Box.createVerticalStrut(8));
        p.add(pv);
        p.add(Box.createVerticalStrut(14));

        Ui.Card lines = new Ui.Card().head("Lines", "Choose what the HUD shows.", Theme.G_CYANBLUE);
        final boolean[] st = {S.hudFps, S.hudTime, S.hudLocation, S.hudSpeed, S.hudPhysics, S.hudTarget, S.hudControls};
        lines.add(new Ui.Chips(new String[]{"FPS", "Time", "Location", "Speed", "Physics", "Target", "Controls help"}, st, i -> {
            S.hudFps = st[0]; S.hudTime = st[1]; S.hudLocation = st[2]; S.hudSpeed = st[3];
            S.hudPhysics = st[4]; S.hudTarget = st[5]; S.hudControls = st[6];
            changed();
        }));
        lines.add(Box.createVerticalStrut(8));
        p.add(lines);
        p.add(Box.createVerticalStrut(14));

        Ui.Card look = new Ui.Card().head("Appearance", null, Theme.G_PINK);
        look.add(new Ui.Row("Size", "Relative to screen height",
                new Ui.Slider(60, 250, 5, S.hudScale, v -> v + "%", v -> { S.hudScale = v; changed(); })));
        look.add(new Ui.Row("Position", null,
                new Ui.Segmented(Settings.CORNER_LABELS, Settings.indexOf(Settings.CORNERS, S.hudCorner), i -> { S.hudCorner = Settings.CORNERS[i]; changed(); })));
        look.add(new Ui.Row("Accent colour", "Label colour",
                new Ui.Segmented(Settings.COLOR_LABELS, Settings.indexOf(Settings.COLORS, S.hudColor), i -> { S.hudColor = Settings.COLORS[i]; changed(); })));
        look.add(new Ui.Row("Panel background", "Glass card behind the text",
                new Ui.Toggle(S.hudPanel, v -> { S.hudPanel = v; changed(); })));
        p.add(look);
        return p;
    }

    Ui.Page advancedPage() {
        Ui.Page p = new Ui.Page();

        Ui.Card lau = new Ui.Card().head("Launcher", "How this window looks and moves.", Theme.G_HOLO);
        fullToggle = new Ui.Toggle(launcherFull, v -> setLauncherFullscreen(v));
        lau.add(new Ui.Row("Fullscreen launcher", "Also F11. Esc leaves it", fullToggle));
        lau.add(new Ui.Row("Reduce motion", "No hero tilt, flowing text or fades",
                new Ui.Toggle(S.reduceMotion, v -> { S.reduceMotion = v; Motion.reduced = v; changed(); })));
        p.add(lau);
        p.add(Box.createVerticalStrut(14));

        Ui.Card mem = new Ui.Card().head("Performance", null, Theme.G_INDIGO);
        mem.add(new Ui.Row("Memory for the engine", "3 GB suits most laptops",
                new Ui.Segmented(new String[]{"2 GB", "3 GB", "4 GB", "6 GB"}, Settings.indexOf(Settings.MEMORY_MB, S.memoryMb),
                        i -> { S.memoryMb = Settings.MEMORY_MB[i]; changed(); })));
        p.add(mem);
        p.add(Box.createVerticalStrut(14));

        Ui.Card files = new Ui.Card().head("Files", "Settings save automatically. The log shows what the engine printed on its last run.", Theme.G_ICE);
        Ui.Strip strip = new Ui.Strip();
        strip.add(new Ui.Button("Open log", Ui.Button.GHOST, () -> open(Env.logFile())));
        strip.add(Box.createHorizontalStrut(10));
        strip.add(new Ui.Button("Open data folder", Ui.Button.GHOST, () -> open(Env.dataDir())));
        strip.add(Box.createHorizontalStrut(10));
        resetBtn = new Ui.Button("Reset settings", Ui.Button.DANGER, this::resetClicked);
        strip.add(resetBtn);
        files.add(Box.createVerticalStrut(4));
        files.add(strip);
        files.add(Box.createVerticalStrut(8));
        p.add(files);
        return p;
    }

    void resetClicked() {
        if (!resetArmed) {
            resetArmed = true;
            resetBtn.setText("Confirm reset");
            javax.swing.Timer t = new javax.swing.Timer(3500, e -> {
                resetArmed = false;
                resetBtn.setText("Reset settings");
            });
            t.setRepeats(false);
            t.start();
            return;
        }
        resetArmed = false;
        S.copyFrom(new Settings());
        S.save();
        buildPages();
        changed();
    }
}
