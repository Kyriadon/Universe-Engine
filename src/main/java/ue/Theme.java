package ue;

import java.awt.Color;
import java.awt.Font;
import java.io.InputStream;

/**
 * Universe Engine desktop design system.
 *
 * Based on the Kyriadon website's design tokens:
 * Outfit = display headings
 * Figtree = normal interface text
 * JetBrains Mono = technical text
 */
public final class Theme {

    static final String UI_FAMILY = "Figtree";
    static final String DISPLAY_FAMILY = "Outfit";
    static final String MONO_FAMILY = "JetBrains Mono";

    // ------------------------------------------------------------------
    // Surfaces: aligned with the website's dark theme
    // ------------------------------------------------------------------

    // Launcher surfaces — pure black foundation.

    public static final Color BG = Color.BLACK;
    public static final Color BG_TOP = Color.BLACK;
    public static final Color BG_RAISED = new Color(0x080808);

    static final Color PANEL = new Color(0, 0, 0, 190);

    public static final Color CARD = new Color(0, 0, 0, 150);
    public static final Color CARD_HI = new Color(255, 255, 255, 18);

    public static final Color BORDER = new Color(255, 255, 255, 25);
    public static final Color BORDER_HI = new Color(255, 255, 255, 48);

    // ------------------------------------------------------------------
    // Typography colours
    // ------------------------------------------------------------------

    public static final Color TEXT = new Color(0xf4f7fb);
    public static final Color MUTED = new Color(0xaab4c3);
    public static final Color DIM = new Color(0x6f7a8b);

    // ------------------------------------------------------------------
    // Brand colours
    // ------------------------------------------------------------------

    public static final Color ACCENT = new Color(0x3b9bff);
    public static final Color ACCENT_HI = new Color(0x7cc4ff);
    public static final Color ACCENT_DARK = new Color(0x1f55d6);

    static final Color HERO_A = new Color(0x7dc8ff);
    static final Color HERO_B = new Color(0x3b9bff);
    static final Color HERO_C = new Color(0x061028);

    public static final Color GOLD = new Color(0xfbbf24);
    public static final Color RED = new Color(0xf87171);
    public static final Color GREEN = new Color(0x34d399);

    // ------------------------------------------------------------------
    // Website gradient families
    // ------------------------------------------------------------------

    public static final Color[] G_TEAL = {
            new Color(0x14b8a6),
            new Color(0x22d3ee),
            new Color(0x38bdf8)
    };

    public static final Color[] G_AZURE = {
            new Color(0x3b9bff),
            new Color(0x7cc4ff),
            new Color(0xbfe6ff)
    };

    public static final Color[] G_VIOLET = {
            new Color(0x8b5cf6),
            new Color(0xa78bfa),
            new Color(0xc084fc)
    };

    public static final Color[] G_PINK = {
            new Color(0xff6fb5),
            new Color(0xff9ad5),
            new Color(0xf0abfc)
    };

    public static final Color[] G_SKY = {
            new Color(0x38bdf8),
            new Color(0x3b9bff),
            new Color(0x818cf8)
    };

    public static final Color[] G_LAV = {
            new Color(0xa78bfa),
            new Color(0xf0abfc),
            new Color(0xff9ad5)
    };

    public static final Color[] G_INDIGO = {
            new Color(0x818cf8),
            new Color(0x3b9bff),
            new Color(0x22d3ee)
    };

    public static final Color[] G_ICE = {
            new Color(0x8ec5ff),
            new Color(0xbfe6ff),
            new Color(0xc4b5fd)
    };

    public static final Color[] G_CYANBLUE = {
            new Color(0x22d3ee),
            new Color(0x3b9bff),
            new Color(0xa78bfa)
    };

    // Website holographic hero title: exact colour stops.
    public static final Color[] G_HERO_TITLE = {
            new Color(0x3b9bff),
            new Color(0x7cc4ff),
            new Color(0xbfe6ff),
            new Color(0xffd1e8),
            new Color(0xff9ad5),
            new Color(0xff6fb5)
    };

    public static final Color[] G_HOLO = G_HERO_TITLE;

    // ------------------------------------------------------------------
    // Fonts
    // ------------------------------------------------------------------

    private static Font regular;
    private static Font semibold;
    private static Font bold;
    private static Font displayBold;
    private static Font monoRegular;
    private static Font monoBold;

    private static boolean loaded;

    private Theme() { }

    public static synchronized void init() {
        if (loaded) return;

        Font systemRegular =
                new Font(Font.SANS_SERIF, Font.PLAIN, 14);

        Font systemBold =
                new Font(Font.SANS_SERIF, Font.BOLD, 14);

        Font outfitRegular = first(
                load("/fonts/Outfit-Regular.ttf"),
                systemRegular
        );

        Font outfitBold = first(
                load("/fonts/Outfit-Bold.ttf"),
                systemBold
        );

        // Website body/UI font, falling back safely if not bundled.
        regular = first(
                load("/fonts/Figtree-Regular.ttf"),
                outfitRegular
        );

        bold = first(
                load("/fonts/Figtree-Bold.ttf"),
                outfitBold
        );

        semibold = first(
                load("/fonts/Figtree-SemiBold.ttf"),
                bold
        );

        // Website display/headline font.
        displayBold = outfitBold;

        monoRegular = first(
                load("/fonts/JetBrainsMono-Regular.ttf"),
                new Font(Font.MONOSPACED, Font.PLAIN, 14)
        );

        monoBold = first(
                load("/fonts/JetBrainsMono-Bold.ttf"),
                monoRegular.deriveFont(Font.BOLD)
        );

        loaded = true;
    }

    private static Font first(Font preferred, Font fallback) {
        return preferred != null ? preferred : fallback;
    }

    private static Font load(String resource) {
        try (InputStream in = Theme.class.getResourceAsStream(resource)) {
            if (in == null) return null;

            return Font.createFont(
                    Font.TRUETYPE_FONT,
                    in
            ).deriveFont(14f);

        } catch (Exception ignored) {
            return null;
        }
    }

    public static Font ui(float size) {
        init();
        return regular.deriveFont(size);
    }

    public static Font uiSemiBold(float size) {
        init();
        return semibold.deriveFont(size);
    }

    public static Font uiBold(float size) {
        init();
        return bold.deriveFont(size);
    }

    public static Font displayBold(float size) {
        init();
        return displayBold.deriveFont(size);
    }

    public static Font mono(float size) {
        init();
        return monoRegular.deriveFont(size);
    }

    public static Font monoBold(float size) {
        init();
        return monoBold.deriveFont(size);
    }

    // ------------------------------------------------------------------
    // Colour helpers
    // ------------------------------------------------------------------

    public static Color mix(Color a, Color b, double t) {
        double k = Math.max(0.0, Math.min(1.0, t));

        return new Color(
                (int) Math.round(a.getRed()
                        + (b.getRed() - a.getRed()) * k),

                (int) Math.round(a.getGreen()
                        + (b.getGreen() - a.getGreen()) * k),

                (int) Math.round(a.getBlue()
                        + (b.getBlue() - a.getBlue()) * k)
        );
    }

    public static Color alpha(Color c, int a) {
        return new Color(
                c.getRed(),
                c.getGreen(),
                c.getBlue(),
                Math.max(0, Math.min(255, a))
        );
    }

    static Color hudAccent(String name) {
        switch (name) {
            case "white":
                return new Color(0xdfe5f1);
            case "gold":
                return new Color(0xfbbf24);
            case "green":
                return new Color(0x34d399);
            case "pink":
                return new Color(0xf472b6);
            default:
                return new Color(0x3b9bff);
        }
    }
}
