package ue.Game;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.system.MemoryUtil.NULL;
import static ue.Game.Solar.Universe.*;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.opengl.GL;
import ue.Env;
import ue.Game.Solar.Universe;
import ue.Hud;
import ue.Settings;
import ue.Theme;

/** The engine. Started by the launcher (or directly with `gradlew runEngine`); reads settings.properties. */
public final class Main {
    static final String TITLE = "Universe Engine";

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        try {
            new Main().run();
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
        System.exit(0);
    }

    static final int[] NUM = {SUN, MERCURY, VENUS, EARTH, MARS, JUPITER, SATURN, URANUS, NEPTUNE, PLUTO};
    Settings S;
    long win;
    Universe U;
    Camera cam;
    Renderer R;
    final boolean[] keys = new boolean[GLFW_KEY_LAST + 1];
    double mdx, mdy, lastX, lastY;
    boolean firstMouse = true, paused, showHelp = true, fullscreen;
    double simT, timeScale = 1, fov = 65;
    int target = MOON, wx = 100, wy = 100, ww = 1280, wh = 720, refresh = 60, good = 0;
    float comp = 1f, scale = 0.8f, maxScale = 0.8f;
    boolean dynRes = true;
    BufferedImage hudImg;
    Graphics2D hudG;

    static double nowJ2000() { return System.currentTimeMillis() / 1000.0 - 946728000.0; }

    void hints(boolean decorated) {
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        glfwWindowHint(GLFW_DECORATED, decorated ? GLFW_TRUE : GLFW_FALSE);
    }

    void createWindow() {
        long mon = glfwGetPrimaryMonitor();
        GLFWVidMode vm0 = glfwGetVideoMode(mon);
        int nw = vm0.width(), nh = vm0.height();
        refresh = vm0.refreshRate();
        int[] res = S.resolve(nw, nh);
        ww = Math.max(640, Math.min(res[0], nw));
        wh = Math.max(360, Math.min(res[1], Math.max(360, nh - 80)));
        wx = Math.max(0, (nw - ww) / 2);
        wy = Math.max(0, (nh - wh) / 2 - 20);
        win = NULL;
        fullscreen = false;
        if ("fullscreen".equals(S.windowMode)) {
            hints(true);
            glfwWindowHint(GLFW_REFRESH_RATE, vm0.refreshRate());
            win = glfwCreateWindow(res[0], res[1], TITLE, mon, NULL);
            fullscreen = win != NULL;
        }
        if (win == NULL) {
            boolean borderless = "borderless".equals(S.windowMode);
            if (borderless) { ww = Math.max(640, Math.min(res[0], nw)); wh = Math.max(360, Math.min(res[1], nh)); }
            hints(!borderless);
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            win = glfwCreateWindow(ww, wh, TITLE, NULL, NULL);
            if (win == NULL) throw new IllegalStateException("Could not create an OpenGL 3.3 window");
            int[] mx = new int[1], my = new int[1];
            glfwGetMonitorPos(mon, mx, my);
            wx = mx[0] + Math.max(0, (nw - ww) / 2);
            wy = my[0] + Math.max(0, (nh - wh) / 2 - (borderless ? 0 : 20));
            glfwSetWindowPos(win, wx, wy);
            glfwShowWindow(win);
        }
    }

    void run() {
        S = Settings.load();
        Theme.init();
        System.out.println("Universe Engine starting. Root: " + Env.root() + "   settings: " + Env.settingsFile());
        System.out.println("Resolution " + S.resolution + ", mode " + S.windowMode + ", render scale " + S.renderScale + "%, vsync " + S.vsync + ", fps cap " + S.fpsCap);

        GLFWErrorCallback.createPrint(System.err).set();
        if (!glfwInit()) throw new IllegalStateException("GLFW init failed");
        createWindow();
        glfwMakeContextCurrent(win);
        glfwSwapInterval(S.vsync ? 1 : 0);
        GL.createCapabilities();
        System.out.println("OpenGL " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION));

        glfwSetKeyCallback(win, (w, key, sc, act, mods) -> {
            if (key < 0 || key > GLFW_KEY_LAST) return;
            keys[key] = act != GLFW_RELEASE;
            if (act == GLFW_PRESS) onKey(key);
        });
        glfwSetCursorPosCallback(win, (w, x, y) -> {
            if (firstMouse) { lastX = x; lastY = y; firstMouse = false; }
            mdx += x - lastX; mdy += y - lastY; lastX = x; lastY = y;
        });
        glfwSetScrollCallback(win, (w, xo, yo) -> onScroll(yo));
        glfwSetInputMode(win, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
        if (glfwRawMouseMotionSupported()) glfwSetInputMode(win, GLFW_RAW_MOUSE_MOTION, GLFW_TRUE);

        fov = S.fov;
        comp = (float) Math.pow(2.0, S.exposure / 10.0);
        maxScale = S.renderScale / 100f;
        scale = maxScale;
        dynRes = S.dynRes;
        Camera.SENS = 0.0022 * S.mouseSens / 100.0;

        U = new Universe();
        cam = new Camera(U);
        cam.speedMul = S.speed / 100.0;
        R = new Renderer(U);
        int[] fw = new int[1], fh = new int[1];
        glfwGetFramebufferSize(win, fw, fh);
        R.init();
        R.resize(fw[0], fh[0], scale);
        simT = nowJ2000();
        cam.placeLocalTime(simT, (double) S.startHour);
        updateHud(0);

        double last = glfwGetTime(), acc = 0, hudT = 0, fps = 0;
        int frames = 0;
        while (!glfwWindowShouldClose(win)) {
            glfwPollEvents();
            double now = glfwGetTime();
            double dt = Math.min(now - last, 0.1);
            last = now;
            if (!paused) simT += dt * timeScale;
            simT = Math.max(-1e12, Math.min(1e12, simT));
            cam.update(dt, simT, keys, mdx, S.invertY ? -mdy : mdy);
            mdx = 0; mdy = 0;
            glfwGetFramebufferSize(win, fw, fh);
            if (fw[0] <= 0 || fh[0] <= 0) { glfwWaitEventsTimeout(0.1); continue; }
            if (fw[0] != R.W || fh[0] != R.H || Math.abs(scale - R.scale) > 1e-4f) R.resize(fw[0], fh[0], scale);
            R.render(cam, simT, now, dt, fov, comp);
            hudT += dt;
            if (hudT > 0.25) { hudT = 0; updateHud(fps); }
            R.drawHud(S.cornerIndex());
            glfwSwapBuffers(win);

            acc += dt; frames++;
            if (frames >= 60) {
                double ms = acc / frames * 1000.0;
                fps = 1000.0 / ms;
                acc = 0; frames = 0;
                adaptResolution(ms);
            }
            limitFps(now);
        }
        glfwTerminate();
    }

    /** Dynamic resolution: drops the render scale when frames are slow, raises it again when there is headroom. */
    void adaptResolution(double ms) {
        if (!dynRes) return;
        boolean capped = S.fpsCap > 0 || S.vsync;
        double targetMs = S.fpsCap > 0 ? 1000.0 / S.fpsCap : (S.vsync ? 1000.0 / Math.max(30, refresh) : 16.7);
        float ns = scale;
        if (ms > targetMs * 1.18) {
            ns = Math.max(0.5f, scale - 0.1f);
            good = 0;
        } else if (capped) {
            if (ms < targetMs * 1.06 && ++good >= 4) { ns = Math.min(maxScale, scale + 0.1f); good = 0; }
        } else if (ms < targetMs * 0.75) {
            ns = Math.min(maxScale, scale + 0.1f);
        }
        scale = ns;
    }

    void limitFps(double frameStart) {
        if (S.fpsCap <= 0 || S.vsync) return;
        double want = 1.0 / S.fpsCap;
        double left = want - (glfwGetTime() - frameStart);
        if (left <= 0) return;
        long ms = (long) (left * 1000.0) - 1L;
        if (ms > 0) {
            try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
        }
        while (glfwGetTime() - frameStart < want) Thread.onSpinWait();
    }

    void onKey(int k) {
        if (k == GLFW_KEY_ESCAPE) glfwSetWindowShouldClose(win, true);
        else if (k == GLFW_KEY_TAB) target = (target + 1) % U.n;
        else if (k >= GLFW_KEY_0 && k <= GLFW_KEY_9) target = NUM[k - GLFW_KEY_0];
        else if (k == GLFW_KEY_M) target = MOON;
        else if (k == GLFW_KEY_B) { target = SGRA; cam.goTo(SGRA, simT); }
        else if (k == GLFW_KEY_G) cam.goTo(target, simT);
        else if (k == GLFW_KEY_L) { if (cam.landed) cam.lift(simT); else cam.land(simT); }
        else if (k == GLFW_KEY_V) { cam.mode = 1 - cam.mode; cam.vel = new double[3]; }
        else if (k == GLFW_KEY_P) paused = !paused;
        else if (k == GLFW_KEY_R) timeScale = -timeScale;
        else if (k == GLFW_KEY_N) { simT = nowJ2000(); timeScale = 1; paused = false; }
        else if (k == GLFW_KEY_COMMA) timeScale = Math.signum(timeScale) * Math.max(1.0 / 64, Math.abs(timeScale) / 4);
        else if (k == GLFW_KEY_PERIOD) timeScale = Math.signum(timeScale) * Math.min(1e9, Math.abs(timeScale) * 4);
        else if (k == GLFW_KEY_LEFT_BRACKET) comp /= 1.25f;
        else if (k == GLFW_KEY_RIGHT_BRACKET) comp *= 1.25f;
        else if (k == GLFW_KEY_H) showHelp = !showHelp;
        else if (k == GLFW_KEY_C) R.toggleCutaway();
        else if (k == GLFW_KEY_F11) toggleFullscreen();
        else if (k == GLFW_KEY_F10) { dynRes = !dynRes; if (!dynRes) scale = maxScale; }
    }

    void onScroll(double yo) {
        if (cam.landed || cam.mode == 0) cam.speedMul = Math.max(0.05, Math.min(100.0, cam.speedMul * Math.pow(1.5, yo)));
        else cam.eta = Math.max(0.0001, Math.min(9.0, cam.eta + 0.4 * yo));
    }

    void toggleFullscreen() {
        long mon = glfwGetPrimaryMonitor();
        GLFWVidMode vm = glfwGetVideoMode(mon);
        if (!fullscreen) {
            int[] x = new int[1], y = new int[1], w = new int[1], h = new int[1];
            glfwGetWindowPos(win, x, y); glfwGetWindowSize(win, w, h);
            wx = x[0]; wy = y[0]; ww = w[0]; wh = h[0];
            glfwSetWindowMonitor(win, mon, 0, 0, vm.width(), vm.height(), vm.refreshRate());
            fullscreen = true;
        } else {
            glfwSetWindowMonitor(win, NULL, wx, wy, ww, wh, 0);
            fullscreen = false;
        }
        glfwSwapInterval(S.vsync ? 1 : 0);
    }

    static String fmtDist(double m) {
        if (m < 1e3) return String.format(Locale.ROOT, "%.2f m", m);
        if (m < 1e11) return String.format(Locale.ROOT, "%.1f km", m / 1e3);
        if (m < 9.4607e14) return String.format(Locale.ROOT, "%.4f AU", m / AU);
        return String.format(Locale.ROOT, "%.4f ly", m / 9.4607e15);
    }

    static String fmtSpeed(double v) {
        if (v < 1e3) return String.format(Locale.ROOT, "%.2f m/s", v);
        if (v < 1e6) return String.format(Locale.ROOT, "%.2f km/s", v / 1e3);
        return String.format(Locale.ROOT, "%.4g c", v / C);
    }

    /** Re-renders the HUD canvas (re-allocating it when the HUD scale or screen size changed) and uploads it. */
    void updateHud(double fps) {
        double k = Hud.scaleFor(S, R.H);
        int hw = (int) Math.round(Hud.BW * k), hh = (int) Math.round(Hud.BH * k);
        if (hudImg == null || hw != hudImg.getWidth() || hh != hudImg.getHeight()) {
            if (hudG != null) hudG.dispose();
            R.setHudSize(hw, hh);
            hudImg = new BufferedImage(hw, hh, BufferedImage.TYPE_INT_ARGB);
            hudG = hudImg.createGraphics();
        }
        Hud.paint(hudG, hw, hh, k, S, buildRows(fps));
        R.uploadHud(hudImg);
    }

    List<String[]> buildRows(double fps) {
        Universe.Body b = U.bodies[cam.ref];
        List<String[]> L = new ArrayList<>();
        if (S.hudFps) {
            L.add(new String[]{"FPS", String.format(Locale.ROOT, "%.0f   render %d%%   dynamic res %s (F10)", fps, Math.round(scale * 100f), dynRes ? "on" : "off")});
        }
        if (S.hudTime) {
            String utc;
            try { utc = Instant.parse("2000-01-01T12:00:00Z").plusMillis((long) (simT * 1000)).toString().replace('T', ' ').substring(0, 19) + " UTC"; }
            catch (Exception e) { utc = "t = " + simT + " s"; }
            L.add(new String[]{"Time", utc + (paused ? "  [paused]" : "") + String.format(Locale.ROOT, "   time x%.4g", timeScale)});
        }
        if (S.hudLocation) {
            if (cam.landed) {
                double n = len(cam.bf);
                L.add(new String[]{"Location", String.format(Locale.ROOT, "Standing on %s   lat %.2f  lon %.2f   eye height 1.7 m", b.name,
                        Math.toDegrees(Math.asin(cam.bf[2] / n)), Math.toDegrees(Math.atan2(cam.bf[1], cam.bf[0])))});
            } else {
                L.add(new String[]{"Location", String.format(Locale.ROOT, "Near %s   altitude %s", b.name, fmtDist(cam.alt))});
            }
        }
        double v = cam.landed ? cam.speed : len(cam.vel);
        double r = cam.landed ? b.r : Math.max(len(cam.rel), b.r);
        if (S.hudSpeed) {
            L.add(new String[]{"Speed", fmtSpeed(v) + "   " + (cam.mode == 0 ? "WARP (auto speed)" : "RELATIVISTIC (SR visuals)")});
        }
        if (S.hudPhysics) {
            L.add(new String[]{"Physics", String.format(Locale.ROOT, "g %.4g m/s^2   dtau/dt = 1 - %.3e   beta %.6f  gamma %.4f", b.gm / (r * r), 1.0 - R.rate, R.beta, R.gamma)});
        }
        if (S.hudTarget) {
            L.add(new String[]{"Target", U.bodies[target].name + "   (Tab / 0-9 / M / B, then G)"});
        }
        if (S.hudControls && showHelp) {
            for (String line : Hud.HELP) L.add(new String[]{null, line});
        }
        return L;
    }
}
