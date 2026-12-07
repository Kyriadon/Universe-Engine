package ue;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** All user settings. The launcher edits them, the engine reads them. Stored in settings.properties. */
public final class Settings {
    /** {key, label, caption} */
    public static final String[][] RES = {
        {"1280x720", "1280 \u00d7 720", "720p"},
        {"1366x768", "1366 \u00d7 768", "Laptop"},
        {"1600x900", "1600 \u00d7 900", "HD+"},
        {"1920x1080", "1920 \u00d7 1080", "1080p"},
        {"2560x1440", "2560 \u00d7 1440", "1440p"},
        {"3840x2160", "3840 \u00d7 2160", "4K"},
        {"native", "Native", "Your screen"}
    };
    public static final String[] MODES = {"fullscreen", "windowed", "borderless"};
    public static final String[] MODE_LABELS = {"Fullscreen", "Windowed", "Borderless"};
    public static final String[] CORNERS = {"tl", "tr", "bl", "br"};
    public static final String[] CORNER_LABELS = {"Top left", "Top right", "Bottom left", "Bottom right"};
    public static final String[] COLORS = {"azure", "white", "gold", "green", "pink"};
    public static final String[] COLOR_LABELS = {"Azure", "White", "Gold", "Green", "Pink"};
    public static final int[] FPS_CAPS = {0, 30, 60, 120, 144};
    public static final int[] MEMORY_MB = {2048, 3072, 4096, 6144};

    // display
    public String resolution = "native";
    public String windowMode = "fullscreen";
    public boolean vsync = false;
    public int fpsCap = 0;
    public int renderScale = 80;      // percent
    public boolean dynRes = true;
    public int fov = 65;              // degrees
    public int exposure = 0;          // tenths of EV
    // controls and world
    public int mouseSens = 100;       // percent
    public boolean invertY = false;
    public int speed = 100;           // percent
    public int startHour = 15;        // local solar time at the start position
    // hud
    public boolean hudFps = true, hudTime = true, hudLocation = true, hudSpeed = true, hudPhysics = true, hudTarget = true, hudControls = true;
    public boolean hudPanel = true;
    public int hudScale = 100;        // percent
    public String hudCorner = "tl";
    public String hudColor = "azure";
    // advanced
    public int memoryMb = 3072;
    public boolean reduceMotion = false;

    public static Settings load() {
        Settings s = new Settings();
        Path f = Env.settingsFile();
        if (!Files.isRegularFile(f)) return s;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (Exception e) {
            System.err.println("Could not read settings, using defaults: " + e);
            return s;
        }
        s.resolution = gets(p, "resolution", s.resolution, "native", "1280x720", "1366x768", "1600x900", "1920x1080", "2560x1440", "3840x2160");
        s.windowMode = gets(p, "windowMode", s.windowMode, MODES);
        s.vsync = getb(p, "vsync", s.vsync);
        s.fpsCap = geti(p, "fpsCap", s.fpsCap, 0, 1000);
        s.renderScale = geti(p, "renderScale", s.renderScale, 50, 100);
        s.dynRes = getb(p, "dynRes", s.dynRes);
        s.fov = geti(p, "fov", s.fov, 40, 110);
        s.exposure = geti(p, "exposure", s.exposure, -20, 20);
        s.mouseSens = geti(p, "mouseSens", s.mouseSens, 25, 300);
        s.invertY = getb(p, "invertY", s.invertY);
        s.speed = geti(p, "speed", s.speed, 25, 400);
        s.startHour = geti(p, "startHour", s.startHour, 0, 24);
        s.hudFps = getb(p, "hudFps", s.hudFps);
        s.hudTime = getb(p, "hudTime", s.hudTime);
        s.hudLocation = getb(p, "hudLocation", s.hudLocation);
        s.hudSpeed = getb(p, "hudSpeed", s.hudSpeed);
        s.hudPhysics = getb(p, "hudPhysics", s.hudPhysics);
        s.hudTarget = getb(p, "hudTarget", s.hudTarget);
        s.hudControls = getb(p, "hudControls", s.hudControls);
        s.hudPanel = getb(p, "hudPanel", s.hudPanel);
        s.hudScale = geti(p, "hudScale", s.hudScale, 60, 250);
        s.hudCorner = gets(p, "hudCorner", s.hudCorner, CORNERS);
        s.hudColor = gets(p, "hudColor", s.hudColor, COLORS);
        s.memoryMb = geti(p, "memoryMb", s.memoryMb, 1024, 32768);
        s.reduceMotion = getb(p, "reduceMotion", s.reduceMotion);
        return s;
    }

    public void save() {
        Properties p = new Properties();
        p.setProperty("resolution", resolution);
        p.setProperty("windowMode", windowMode);
        p.setProperty("vsync", String.valueOf(vsync));
        p.setProperty("fpsCap", String.valueOf(fpsCap));
        p.setProperty("renderScale", String.valueOf(renderScale));
        p.setProperty("dynRes", String.valueOf(dynRes));
        p.setProperty("fov", String.valueOf(fov));
        p.setProperty("exposure", String.valueOf(exposure));
        p.setProperty("mouseSens", String.valueOf(mouseSens));
        p.setProperty("invertY", String.valueOf(invertY));
        p.setProperty("speed", String.valueOf(speed));
        p.setProperty("startHour", String.valueOf(startHour));
        p.setProperty("hudFps", String.valueOf(hudFps));
        p.setProperty("hudTime", String.valueOf(hudTime));
        p.setProperty("hudLocation", String.valueOf(hudLocation));
        p.setProperty("hudSpeed", String.valueOf(hudSpeed));
        p.setProperty("hudPhysics", String.valueOf(hudPhysics));
        p.setProperty("hudTarget", String.valueOf(hudTarget));
        p.setProperty("hudControls", String.valueOf(hudControls));
        p.setProperty("hudPanel", String.valueOf(hudPanel));
        p.setProperty("hudScale", String.valueOf(hudScale));
        p.setProperty("hudCorner", hudCorner);
        p.setProperty("hudColor", hudColor);
        p.setProperty("memoryMb", String.valueOf(memoryMb));
        p.setProperty("reduceMotion", String.valueOf(reduceMotion));
        try (OutputStream out = Files.newOutputStream(Env.settingsFile())) {
            p.store(out, "Universe Engine settings (edited by the launcher)");
        } catch (Exception e) {
            System.err.println("Could not save settings: " + e);
        }
    }

    public void copyFrom(Settings o) {
        resolution = o.resolution; windowMode = o.windowMode; vsync = o.vsync; fpsCap = o.fpsCap;
        renderScale = o.renderScale; dynRes = o.dynRes; fov = o.fov; exposure = o.exposure;
        mouseSens = o.mouseSens; invertY = o.invertY; speed = o.speed; startHour = o.startHour;
        hudFps = o.hudFps; hudTime = o.hudTime; hudLocation = o.hudLocation; hudSpeed = o.hudSpeed;
        hudPhysics = o.hudPhysics; hudTarget = o.hudTarget; hudControls = o.hudControls; hudPanel = o.hudPanel;
        hudScale = o.hudScale; hudCorner = o.hudCorner; hudColor = o.hudColor; memoryMb = o.memoryMb; reduceMotion = o.reduceMotion;
    }

    /** Window / video-mode size for this monitor. */
    public int[] resolve(int nativeW, int nativeH) {
        if (!"native".equals(resolution)) {
            try {
                String[] t = resolution.split("x");
                return new int[]{Integer.parseInt(t[0]), Integer.parseInt(t[1])};
            } catch (Exception ignored) { }
        }
        return new int[]{nativeW, nativeH};
    }

    public int cornerIndex() {
        for (int i = 0; i < CORNERS.length; i++) if (CORNERS[i].equals(hudCorner)) return i;
        return 0;
    }

    public static int indexOf(String[] a, String v) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(v)) return i;
        return 0;
    }

    public static int indexOf(int[] a, int v) {
        for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
        return 0;
    }

    private static int geti(Properties p, String k, int d, int lo, int hi) {
        try {
            int v = Integer.parseInt(p.getProperty(k, "").trim());
            return Math.max(lo, Math.min(hi, v));
        } catch (Exception e) {
            return d;
        }
    }

    private static boolean getb(Properties p, String k, boolean d) {
        String v = p.getProperty(k);
        return v == null ? d : v.trim().equalsIgnoreCase("true");
    }

    private static String gets(Properties p, String k, String d, String... ok) {
        String v = p.getProperty(k);
        if (v == null) return d;
        v = v.trim();
        for (String o : ok) if (o.equals(v)) return v;
        return d;
    }
}
