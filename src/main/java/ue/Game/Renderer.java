package ue.Game;

import static org.lwjgl.opengl.GL33.*;
import static ue.Game.Solar.Universe.*;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.Raster;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;
import ue.Env;
import ue.Game.Solar.Universe;
import ue.Hud;
import ue.Settings;

/**
 * Renderer: the one class that talks to OpenGL 3.3 core (LWJGL 3.3.x). It owns every GL object, the window-size dependent targets, the greyscale layer
 * stack of each body, the cubemap bakes, the terrain tile cache and the pass order. Universe supplies positions, rotations and terrain data; Shaders
 * supplies every program and the uniform helpers; Effects supplies the effect objects that are compiled into those programs.
 *
 * ---- CONTRACT WITH Main ------------------------------------------------------------------------------------------------------------------------
 *   new Renderer(Universe U); init(); resize(w, h, scale); fields W, H (window framebuffer size, pixels), scale (render scale of the HDR scene);
 *   render(Camera, simT, now, dt, fovDegrees, comp): fovDegrees is the VERTICAL field of view, comp the exposure compensation as a linear factor;
 *   drawHud(corner) / setHudSize(w, h) / uploadHud(BufferedImage ARGB): the HUD quad is drawn by Main's call to drawHud AFTER render();
 *   fields rate, beta, gamma: proper-time rate, v/c and Lorentz factor of the camera, refreshed every render().
 *   Extra, optional: cutaway / cutawayBody / toggleCutaway(), layers(int), fx (the Effects.Suite), dispose().
 *
 * ---- CONTRACT WITH Shaders ---------------------------------------------------------------------------------------------------------------------
 *   Programs come only from Shaders.Programs (null = skip the pass, logged). Per body: Shaders.configureEffects, then Programs.body(fx), then
 *   Shaders.uploadView / uploadSun / uploadFrame / uploadBody, Program.occluders, the effects' upload(program), textures at the UNIT_* units.
 *   Depth is logarithmic (uLogC = Shaders.logDepthCoef(1e30)); there is no far plane and no distance culling anywhere.
 *   Own GLSL: a small cutaway program (sliced body with its concentric layers). Nothing else.
 *
 * ---- CONTRACT WITH Universe --------------------------------------------------------------------------------------------------------------------
 *   pos / rotMat / properTimeRate every frame (double, camera relative before anything reaches a float); Terrain.select / request / tile / positions /
 *   direction for the quadtree; the star arrays (sx, sy, sz, slum, stemp, nStars) as a point cloud; gcDir and SGRA for the galactic frame and the black hole.
 *
 * ---- FRAME GRAPH (one render() call) -----------------------------------------------------------------------------------------------------------
 *   a. state in double: body positions and rotations minus the camera, nearest star per body (direction, lux, angular radius, kelvin), eclipse occluders,
 *      screen rectangle of every body shell, point/disc classification (points: far (> 1e15 m) or smaller than half a pixel)
 *   b. GL housekeeping on the GL thread with budgets: terrain tiles uploaded (max tilesPerFrame), one bake step, PBO readback of last frame's luminance
 *   c. exposure: glare sources (Sun, bright bodies, Sgr A*, brightest catalogue star, each occluded by bodies in front), Exposure.update, uPre
 *   d. HDR scene FBO (RGBA16F + DEPTH32F, scale * window): clear; Milky Way sky (or Programs.blackHole when the shadow is larger than a pixel)
 *   e. points: catalogue stars, planets, the Sun and Sgr A* when they are points (additive, GL_POINTS)
 *   f. terrain of the nearest body within 12 radii (log depth written by the tile shader), then the depth is blitted to a separate texture
 *   g. body passes far to near (blend ONE, ONE_MINUS_SRC_ALPHA), the terrain body last; flames overlay if enabled
 *   h. post: motion blur (rotation reprojection) -> bloom chain -> log-luminance (centre weighted, PBO, one frame late) -> tone map to the window
 *   i. rate / beta / gamma
 *
 * ---- GREYSCALE LAYER SYSTEM --------------------------------------------------------------------------------------------------------------------
 *   LayerStack (nested) is built per body from its kind and Catalog data. Every field a layer contributes is one greyscale channel on the sphere
 *   (cube0.rgb albedo, cube0.a relief, cube1.r clouds, cube1.g lights, cube1.b water, cube1.a ice). Interior layers are never drawn in the normal
 *   view; cutaway mode draws the body sliced open. The stack is exposed through layers(int).
 */
public final class Renderer {

    // =================================================================================================================================================
    //  GREYSCALE LAYER STACK (data model)
    // =================================================================================================================================================

    /** One layer of a body: a shell between two radii, backed by a greyscale channel of the bake or by a Shaders program. */
    public static final class Layer {
        public static final int CH_NONE = 0, CH_CUBE0_RGB = 1, CH_CUBE0_A = 2, CH_CUBE1_R = 3, CH_CUBE1_G = 4, CH_CUBE1_B = 5, CH_CUBE1_A = 6,
                CH_PROGRAM_BODY = 7, CH_PROGRAM_CLOUDS = 8, CH_PROGRAM_ATMOSPHERE = 9, CH_PROGRAM_AURORA = 10, CH_CUTAWAY_SHELL = 11;

        public final String name, kind, shows;
        /** Inner and outer radius in metres from the body centre (for relief, clouds, atmosphere and aurora: radii of the shell above the datum). */
        public final double inner, outer;
        /** Mean density in kg/m^3 (solid layers) or sea-level density (gas layers). */
        public final double density;
        /** Which baked channel or which Shaders program shows the layer. */
        public final int channel;
        /** Solid interior layers take part in the cutaway; the others are thin shells over the surface. */
        public final boolean solid;
        /** Colour of the layer in the cutaway (linear albedo). */
        public final float[] color;
        /** True if the layer is part of the normal view. Interior layers stay false. */
        public boolean drawn;

        Layer(String name, String kind, double inner, double outer, double density, int channel, boolean solid, boolean drawn, float r, float g, float b, String shows) {
            this.name = name; this.kind = kind; this.inner = inner; this.outer = outer; this.density = density;
            this.channel = channel; this.solid = solid; this.drawn = drawn; this.color = new float[]{r, g, b}; this.shows = shows;
        }

        public double thickness() { return outer - inner; }
        @Override public String toString() { return name + " [" + (long) inner + " m .. " + (long) outer + " m] " + (drawn ? "drawn" : "hidden") + " <- " + shows; }
    }

    /** All layers of one body, innermost first. Empty for stars and black holes. */
    public static final class LayerStack {
        public final String body;
        public final int bodyIndex;
        private final List<Layer> list = new ArrayList<>();

        LayerStack(String body, int bodyIndex) { this.body = body; this.bodyIndex = bodyIndex; }

        public int size() { return list.size(); }
        public Layer get(int i) { return list.get(i); }
        public List<Layer> layers() { return Collections.unmodifiableList(list); }
        public Layer find(String name) {
            for (Layer l : list) if (l.name.equalsIgnoreCase(name)) return l;
            return null;
        }
        public int drawnCount() { int c = 0; for (Layer l : list) if (l.drawn) c++; return c; }

        private Layer add(Layer l) { list.add(l); return l; }

        /** Fills out (length at least 4 * max) with {r, g, b, outer radius}, solid layers outwards, the last one reaching the surface. Returns the count. */
        int cutawayShells(float[] out, int max, double surfaceR) {
            int c = 0;
            for (Layer l : list) {
                if (!l.solid || c >= max) continue;
                out[c * 4] = l.color[0]; out[c * 4 + 1] = l.color[1]; out[c * 4 + 2] = l.color[2]; out[c * 4 + 3] = (float) l.outer;
                c++;
            }
            if (c > 0) out[(c - 1) * 4 + 3] = (float) surfaceR;
            return c;
        }

        /** Builds the stack for a body from its Shaders kind, its Universe.Body and its Look. */
        static LayerStack build(Universe.Body b, int index, int kind, Shaders.Look look) {
            LayerStack s = new LayerStack(b.name, index);
            if (b.type == Shaders.T_STAR || b.type == Shaders.T_BLACK_HOLE) return s;
            String nm = b.name == null ? "" : b.name.toLowerCase(Locale.ROOT);
            double R = b.r;
            double atm = Math.max(b.atmH, look.atmosphereHeight);
            double relief = Math.max(200.0, b.hScale);
            switch (kind) {
                case Shaders.K_EARTH: {
                    double ocean = 3700.0;
                    s.add(new Layer("inner core", "core", 0, 0.1917 * R, 13000, Layer.CH_CUTAWAY_SHELL, true, false, 1.00f, 0.82f, 0.45f, "analytic shell (cutaway)"));
                    s.add(new Layer("outer core", "core", 0.1917 * R, 0.5463 * R, 11000, Layer.CH_CUTAWAY_SHELL, true, false, 0.95f, 0.45f, 0.12f, "analytic shell (cutaway)"));
                    s.add(new Layer("mantle", "mantle", 0.5463 * R, 0.9945 * R, 4500, Layer.CH_CUTAWAY_SHELL, true, false, 0.55f, 0.18f, 0.08f, "analytic shell (cutaway)"));
                    s.add(new Layer("crust (ocean floor)", "crust", 0.9945 * R, R - ocean, 2900, Layer.CH_CUBE0_RGB, true, true, 0.25f, 0.22f, 0.20f, "cube0.rgb albedo"));
                    s.add(new Layer("water", "water", R - ocean, R, 1025, Layer.CH_CUBE1_B, false, true, 0.02f, 0.09f, 0.20f, "cube1.b water mask"));
                    s.add(new Layer("land relief", "relief", R, R + relief, 2700, Layer.CH_CUBE0_A, false, true, 0.3f, 0.3f, 0.3f, "cube0.a relief"));
                    s.add(new Layer("ice", "ice", R, R + 3000.0, 920, Layer.CH_CUBE1_A, false, true, 0.9f, 0.92f, 0.95f, "cube1.a ice"));
                    s.add(new Layer("volumetric clouds", "clouds", R + look.cloudBaseKm * 1e3, R + (look.cloudBaseKm + look.cloudThicknessKm) * 1e3, 0.5,
                            Layer.CH_PROGRAM_CLOUDS, false, look.clouds, 1f, 1f, 1f, "cube1.r cloud cover + Effects.Clouds"));
                    s.add(new Layer("atmosphere", "atmosphere", R, R + atm, 1.225, Layer.CH_PROGRAM_ATMOSPHERE, false, atm > 0, 0.3f, 0.5f, 1f, "Shaders body program (scattering)"));
                    s.add(new Layer("aurora shell", "aurora", R + 90e3, R + 460e3, 1e-9, Layer.CH_PROGRAM_AURORA, false, look.aurora, 0.2f, 1f, 0.4f, "Effects.Aurora"));
                    break;
                }
                case Shaders.K_MARS: case Shaders.K_VENUS: case Shaders.K_ICE: {
                    if (kind == Shaders.K_ICE && atm <= 0.0) { addRocky(s, nm, R, relief); break; }
                    double core = nm.equals("mars") ? 0.52 : nm.equals("venus") ? 0.50 : 0.55;
                    double mantle = nm.equals("mars") ? 0.985 : nm.equals("venus") ? 0.992 : 0.93;
                    s.add(new Layer("core", "core", 0, core * R, nm.equals("titan") ? 2600 : 7500, Layer.CH_CUTAWAY_SHELL, true, false, 0.9f, 0.5f, 0.2f, "analytic shell (cutaway)"));
                    s.add(new Layer("mantle", "mantle", core * R, mantle * R, nm.equals("titan") ? 1500 : 3500, Layer.CH_CUTAWAY_SHELL, true, false, 0.5f, 0.2f, 0.1f, "analytic shell (cutaway)"));
                    s.add(new Layer("crust", "crust", mantle * R, R, nm.equals("titan") ? 950 : 2900, Layer.CH_CUBE0_RGB, true, true, 0.35f, 0.28f, 0.22f, "cube0.rgb albedo"));
                    s.add(new Layer("land relief", "relief", R, R + relief, 2700, Layer.CH_CUBE0_A, false, true, 0.3f, 0.3f, 0.3f, "cube0.a relief"));
                    if (look.clouds) {
                        s.add(new Layer("clouds", "clouds", R + look.cloudBaseKm * 1e3, R + (look.cloudBaseKm + look.cloudThicknessKm) * 1e3, 0.1,
                                Layer.CH_PROGRAM_CLOUDS, false, true, 1f, 1f, 1f, look.cloudMap ? "cube1.r cloud cover + Effects.Clouds" : "Effects.Clouds (procedural)"));
                    } else {
                        s.add(new Layer("haze", "haze", R, R + 0.6 * atm, 0.05, Layer.CH_PROGRAM_ATMOSPHERE, false, true, 0.8f, 0.5f, 0.2f, "Shaders body program (scattering)"));
                    }
                    s.add(new Layer("atmosphere", "atmosphere", R, R + atm, 1.0, Layer.CH_PROGRAM_ATMOSPHERE, false, atm > 0, 0.6f, 0.6f, 0.5f, "Shaders body program (scattering)"));
                    break;
                }
                case Shaders.K_GIANT: {
                    double core = nm.equals("jupiter") ? 0.15 : nm.equals("saturn") ? 0.20 : 0.30;
                    s.add(new Layer("core", "core", 0, core * R, 20000, Layer.CH_CUTAWAY_SHELL, true, false, 1.0f, 0.7f, 0.3f, "analytic shell (cutaway)"));
                    s.add(new Layer("mantle", "mantle", core * R, 0.995 * R, nm.equals("uranus") || nm.equals("neptune") ? 1500 : 700, Layer.CH_CUTAWAY_SHELL, true, false, 0.6f, 0.45f, 0.35f, "analytic shell (cutaway)"));
                    s.add(new Layer("cloud-top swirl field", "swirl", 0.995 * R, R, 0.2, Layer.CH_CUBE0_RGB, false, true, 0.7f, 0.6f, 0.5f, "cube0.rgb + cube0.a swirl field"));
                    s.add(new Layer("atmosphere", "atmosphere", R, R + Math.max(atm, 5.0 * Math.max(b.hR, 1.0)), 0.2, Layer.CH_PROGRAM_ATMOSPHERE, false, true, 0.5f, 0.6f, 0.8f, "Shaders body program (scattering)"));
                    break;
                }
                default:
                    addRocky(s, nm, R, relief);
                    break;
            }
            return s;
        }

        private static void addRocky(LayerStack s, String nm, double R, double relief) {
            double core = nm.equals("mercury") ? 0.83 : nm.equals("moon") ? 0.19 : 0.35;
            double mantle = nm.equals("mercury") ? 0.985 : nm.equals("moon") ? 0.977 : 0.97;
            s.add(new Layer("core", "core", 0, core * R, nm.equals("mercury") ? 7000 : 6000, Layer.CH_CUTAWAY_SHELL, true, false, 0.8f, 0.55f, 0.35f, "analytic shell (cutaway)"));
            s.add(new Layer("mantle", "mantle", core * R, mantle * R, 3300, Layer.CH_CUTAWAY_SHELL, true, false, 0.45f, 0.25f, 0.15f, "analytic shell (cutaway)"));
            s.add(new Layer("regolith relief", "regolith", mantle * R, R + relief, 1500, Layer.CH_CUBE0_RGB, true, true, 0.4f, 0.38f, 0.35f, "cube0.rgb albedo + cube0.a relief"));
        }
    }

    // =================================================================================================================================================
    //  CONSTANTS
    // =================================================================================================================================================

    private static final double FAR_M = 1.0e30;                 // log depth reaches this
    private static final double POINT_DIST = 1.0e15;            // beyond this a body is only ever a point
    private static final double BH_EDDINGTON = 0.1;             // keeps the point flux of Sgr A* equal to the disk model
    private static final int GRID = Universe.Terrain.GRID;      // 65
    private static final int BASE_VERTS = GRID * GRID;          // 4225
    private static final int PERIM = 4 * (GRID - 1);            // 256 boundary vertices duplicated for the skirt
    private static final int TILE_FLOATS = 13;                  // pos3 nrm3 dir3 info4
    private static final int TILE_INDEX_COUNT = (GRID - 1) * (GRID - 1) * 6 + PERIM * 6;
    private static final int MAX_NODES = 512;
    private static final int MAX_POINTS = 96;
    private static final int LUM_SIZE = 64;
    private static final int SRC_ALBEDO = 0, SRC_CLOUDS = 1, SRC_LIGHTS = 2, SRC_SPEC = 3, SRC_HEIGHT = 4;
    private static final int M_COLOR = 0, M_LUM = 1, M_HEIGHT = 2;
    private static final double MB_NEAR = 0.1;
    private static final double[] NGP_EQ = {Math.cos(27.12825 * DEG) * Math.cos(192.85948 * DEG), Math.cos(27.12825 * DEG) * Math.sin(192.85948 * DEG), Math.sin(27.12825 * DEG)};
    private static final double BLOOM_K = 0.02;
    /** Shaders now returns alpha = 1 - Tatm * Tclouds on terrain pixels, so the terrain body uses the normal blend. Set true to fall back to additive. */
    private static final boolean TERRAIN_BODY_ADDITIVE = false;

    // =================================================================================================================================================
    //  PUBLIC STATE (Main reads W, H, scale, rate, beta, gamma)
    // =================================================================================================================================================

    public int W = 1, H = 1;
    public float scale = 1f;
    public double rate = 1.0, beta = 0.0, gamma = 1.0;

    /** Every effect object. Programs are rebuilt (and cached) by Shaders whenever one of them is switched on or off. */
    public final Effects.Suite fx = new Effects.Suite();
    /** Slice the body named by cutawayBody (or the camera's reference body when -1) open and show its concentric layers. */
    public volatile boolean cutaway = false;
    public volatile int cutawayBody = -1;
    public boolean debugGl = false;
    /** Fragments baked per frame (bake steps are bands of a face, so a bake never stalls a frame). */
    public double bakePixelsPerFrame = 1.2e6;
    /** New terrain tiles uploaded per frame. */
    public int tilesPerFrame = 4;
    public int maxGpuTiles = 480;
    /** Cache-management budget for evicting inactive cubemaps; it never reduces a body's requested resolution. */
    public long vramBudgetBytes = 1024L << 20;
    public double terrainRadii = 12.0;
    /** Wind sound of Effects.Clouds (assets/sounds/wind.midi): runs while a body with clouds is drawn, stops when none is. */
    public boolean cloudSound = true;

    public void toggleCutaway() { cutaway = !cutaway; }
    public LayerStack layers(int body) { return body >= 0 && body < n ? bodies[body].stack : null; }
    public LayerStack layersOfFocus() { return lastFocus >= 0 ? layers(lastFocus) : null; }

    // =================================================================================================================================================
    //  INTERNAL TYPES
    // =================================================================================================================================================

    /** A decoded source map, owned by a direct buffer until it has been uploaded. */
    private static final class Img {
        int w, h, bytes = 1;
        ByteBuffer data;
        void free() { if (data != null) { MemoryUtil.memFree(data); data = null; } }
    }

    /** Everything the renderer keeps per body. */
    private static final class BodyGpu {
        final int idx;
        final Universe.Body b;
        final Shaders.Look look;
        final int kind;
        final LayerStack stack;
        final Path[] files = new Path[5];
        Path ringFile;
        int sourceResolution;
        boolean extraSources;
        int placeCube, cube0, cube1, cubeN = 1, ringTex;
        boolean aux, ready, needFull, failed, ringRequested;
        long lastSeen, bytes;
        Future<int[]> ringFut;

        BodyGpu(int idx, Universe.Body b, Shaders.Look look, int kind, LayerStack stack) {
            this.idx = idx; this.b = b; this.look = look; this.kind = kind; this.stack = stack;
        }
    }

    /** One bake in progress: decode (worker) -> upload sources (one per frame) -> bake bands -> mips, calibration, swap. */
    private static final class Job {
        final BodyGpu g;
        final boolean quick;
        final int n;
        boolean aux;
        Future<Img[]> fut;
        Img[] imgs = new Img[5];
        final int[] src = new int[5], srcW = new int[5], srcH = new int[5];
        int uploadIdx, stage, c0, c1, face, row, attached = -1;
        boolean linear = true;
        Job(BodyGpu g, boolean quick, int n) { this.g = g; this.quick = quick; this.n = n; }
    }

    private static final class GpuTile {
        final long key;
        final int vao, vbo, level;
        final double ox, oy, oz;
        final boolean water;
        long lastFrame;
        GpuTile(long key, int vao, int vbo, int level, double ox, double oy, double oz, boolean water) {
            this.key = key; this.vao = vao; this.vbo = vbo; this.level = level; this.ox = ox; this.oy = oy; this.oz = oz; this.water = water;
        }
    }

    private static final class PackedTile {
        final long key;
        final int body, level;
        final float[] data;
        final double ox, oy, oz;
        final boolean water;
        PackedTile(long key, int body, int level, float[] data, double ox, double oy, double oz, boolean water) {
            this.key = key; this.body = body; this.level = level; this.data = data; this.ox = ox; this.oy = oy; this.oz = oz; this.water = water;
        }
    }

    // =================================================================================================================================================
    //  FIELDS
    // =================================================================================================================================================

    private final Universe U;
    private final int n;
    private final BodyGpu[] bodies;
    private Shaders.Programs programs;
    private Shaders.Program cutProg;
    private boolean cutFailed, inited;
    private GLCapabilities caps;
    private int maxTex = 4096, maxCube = 2048;
    private float anisoMax = 1f;
    private boolean reduceMotion;

    // fixed GL objects
    private int emptyVao, lutTex, dummy2d, dummyRing, dummyCube1, farDepthTex, hudTex, bakeFbo, lumTex, lumFbo, lumReadFbo, tileIbo;
    private final int[] lumPbo = new int[2];
    private final boolean[] lumPboFilled = new boolean[2];
    private int lumPboCur;
    private int starVao, starVbo, pointVao, pointVbo;
    private float[] lutLum;
    private FloatBuffer lumRead;
    private FloatBuffer starBuf;
    private final float[] pointArr = new float[MAX_POINTS * 5];
    private FloatBuffer pointBuf;
    private int pointCount;

    // size dependent
    private int sw = 1, sh = 1;
    private int sceneTex, sceneDepth, sceneFbo, depthCopyTex, depthCopyFbo, mbTex, mbFbo;
    private int[] bloomTex = new int[0], bloomFbo = new int[0], bloomW = new int[0], bloomH = new int[0];

    // HUD
    private int hudW = 1, hudH = 1;
    private IntBuffer hudBuf;

    // workers and hand-off queues
    private ExecutorService io, packers;
    private final ConcurrentLinkedQueue<PackedTile> packQueue = new ConcurrentLinkedQueue<>();
    private final Set<Long> inflight = new HashSet<>();
    private final LinkedHashMap<Long, GpuTile> tileCache = new LinkedHashMap<>(512, 0.75f, true);
    private int tileBody = -1;
    private boolean terrainShownLast;

    // bake
    private Job job;

    // per frame, double precision, camera relative
    private final double[][] P, rel, Mrot, sunDir, rect;
    private final double[] dist, lux, sunAng, kelvin, starLum, starTemp;
    private final int[] mode, order, occN;
    private final double[][][] occ;
    private final boolean[] wantCube;
    private final double[] camPos = new double[3], camRight = new double[3], camUp = new double[3], camFwd = new double[3];
    private final double[] prevRight = {1, 0, 0}, prevUp = {0, 0, 1}, prevFwd = {0, 1, 0};
    private boolean prevValid;
    private final double[] velW = new double[3], betaHat = new double[3];
    private final double[] galMat = new double[9], galNorth = new double[3];
    private boolean galReady;
    private double tanX, tanY, pixAng, logC, pre = 1.0, fovY, aspect;
    private double measuredLum = 1000.0;
    private boolean relat;
    private long frame;
    private int lastFocus = -1;
    private double bhMassKg, bhRs, bhPointFlux, bhPointKelvin, bhBlend;
    private double bhFluxDraw;
    private boolean bhView;

    // stars
    private double[] starCam = new double[3];
    private double starMinDist = 1e30, starFluxMax, starDirMaxX, starDirMaxY, starDirMaxZ;
    private int starCount, starUploaded = -1;
    private boolean starsDirty = true;

    // scratch
    private final float[] cutShells = new float[32];
    private final double[] tmpA = new double[3], tmpB = new double[3], tmpC = new double[3];
    private final List<double[]> glare = new ArrayList<>();
    private final double[][] glarePool = new double[16][4];
    private final Universe.Frustum frustum = new Universe.Frustum();
    private final GpuTile[] ownTiles = new GpuTile[MAX_NODES];
    private final GpuTile[] ancTiles = new GpuTile[MAX_NODES];
    private final long[] ancKeys = new long[MAX_NODES];
    private final Set<String> loggedOnce = new HashSet<>();
    private int warm;

    // =================================================================================================================================================
    //  CONSTRUCTION
    // =================================================================================================================================================

    public Renderer(Universe U) {
        this.U = U;
        this.n = U.n;
        bodies = new BodyGpu[n];
        P = new double[n][3]; rel = new double[n][3]; Mrot = new double[n][9]; sunDir = new double[n][3]; rect = new double[n][4];
        dist = new double[n]; lux = new double[n]; sunAng = new double[n]; kelvin = new double[n]; starLum = new double[n]; starTemp = new double[n];
        mode = new int[n]; order = new int[n]; occN = new int[n]; wantCube = new boolean[n];
        sunDist = new double[n]; sizePx = new double[n];
        occ = new double[n][Shaders.MAX_OCCLUDERS][4];
        for (int i = 0; i < n; i++) {
            Universe.Body b = U.bodies[i];
            Shaders.Look look = Shaders.Look.forBody(b);
            int kind = Shaders.kindOf(b);
            BodyGpu g = new BodyGpu(i, b, look, kind, LayerStack.build(b, i, kind, look));
            String base = b.name == null ? "" : b.name.toLowerCase(Locale.ROOT);
            if (b.type != Shaders.T_STAR && b.type != Shaders.T_BLACK_HOLE) {
                Path alb = b.tex != null ? findAsset(b.tex) : null;
                g.files[SRC_ALBEDO] = alb != null ? alb : findAsset(base + ".jpg");
                g.files[SRC_CLOUDS] = findAsset(base + "_clouds.jpg");
                g.files[SRC_LIGHTS] = findAsset(base + "_night.jpg");
                g.files[SRC_SPEC] = findAsset(base + "_spec.jpg");
                g.files[SRC_HEIGHT] = findAsset(base + "_height.png");
                g.extraSources = g.files[SRC_CLOUDS] != null || g.files[SRC_LIGHTS] != null || g.files[SRC_HEIGHT] != null;
                // Read image headers only (no pixel decode) and retain the highest effective
                // equirectangular resolution across all maps that feed this body's cubemap.
                for (Path file : g.files) {
                    g.sourceResolution = Math.max(g.sourceResolution, imageResolution(file));
                }
            }
            if (b.ringOut > 0.0) g.ringFile = findAsset(base + "_rings.png");
            bodies[i] = g;
            if (b.type == Shaders.T_STAR) {
                double L = b.cat != null && b.cat.luminosityW > 0.0 ? b.cat.luminosityW : L_SUN;
                starLum[i] = L;
                starTemp[i] = clamp(Math.pow(L / (4.0 * Math.PI * Effects.SIGMA_SB * b.r * b.r), 0.25), 1500.0, 60000.0);
            }
        }
        try { Settings s = Settings.load(); reduceMotion = s != null && s.reduceMotion; } catch (Throwable t) { reduceMotion = false; }
    }

    private static Path findAsset(String name) {
        try {
            Path p = asset(name);
            return Files.isRegularFile(p) ? p : null;
        } catch (Throwable t) { return null; }
    }

    /** Returns min(width, 2 * height) for an equirectangular map without decoding its pixels. */
    private static int imageResolution(Path path) {
        if (path == null) return 0;
        try (ImageInputStream in = ImageIO.createImageInputStream(path.toFile())) {
            if (in == null) return 0;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return 0;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 2 || height < 2) return 0;
                return (int) Math.min(width, 2L * height);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ignored) {
            return 0;
        }
    }

    /** The requested source resolution is never reduced to fit the cache budget. */
    private int faceSize(BodyGpu body, boolean focus) {
        return Shaders.faceSize(body.kind, focus, maxCube, body.sourceResolution);
    }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }
    private static double smoothstep(double a, double b, double x) { double t = clamp((x - a) / (b - a), 0.0, 1.0); return t * t * (3.0 - 2.0 * t); }

    // =================================================================================================================================================
    //  LOGGING AND GL ERRORS
    // =================================================================================================================================================

    private static void log(String s) {
        System.err.println("Renderer: " + s);
        try {
            Files.write(Env.logFile(), (Instant.now() + "  Renderer: " + s + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ignored) { }
    }

    private void logOnce(String key, String s) { if (loggedOnce.add(key)) log(s); }

    private void glCheck(String where) {
        if (!debugGl) return;
        for (int i = 0; i < 8; i++) {
            int e = glGetError();
            if (e == GL_NO_ERROR) return;
            logOnce("gl" + e + where, "GL error 0x" + Integer.toHexString(e) + " after " + where);
        }
    }

    private static void clearGlErrors() { for (int i = 0; i < 8 && glGetError() != GL_NO_ERROR; i++) { /* drain */ } }

    // =================================================================================================================================================
    //  INIT
    // =================================================================================================================================================

    public void init() {
        try {
            ImageIO.setUseCache(false);
            caps = GL.getCapabilities();
            maxTex = glGetInteger(GL_MAX_TEXTURE_SIZE);
            maxCube = glGetInteger(GL_MAX_CUBE_MAP_TEXTURE_SIZE);
            anisoMax = caps.GL_EXT_texture_filter_anisotropic ? glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT) : 1f;
            glEnable(GL_TEXTURE_CUBE_MAP_SEAMLESS);
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);

            ThreadFactory daemon = new ThreadFactory() {
                private int k;
                @Override public Thread newThread(Runnable r) { Thread t = new Thread(r, "ue-renderer-" + (k++)); t.setDaemon(true); t.setPriority(Thread.NORM_PRIORITY - 1); return t; }
            };
            io = Executors.newSingleThreadExecutor(daemon);
            packers = Executors.newFixedThreadPool(2, daemon);

            programs = Shaders.Programs.build();
            emptyVao = glGenVertexArrays();

            // blackbody LUT (Effects.Spectrum) and its luminance for the CPU Doppler shift of points
            float[] lut = Effects.Spectrum.blackbodyLut();
            lutTex = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, lutTex);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB32F, Effects.Spectrum.BB_N, 1, 0, GL_RGB, GL_FLOAT, lut);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            lutLum = new float[Effects.Spectrum.BB_N];
            for (int i = 0; i < lutLum.length; i++) lutLum[i] = 0.2126f * lut[i * 3] + 0.7152f * lut[i * 3 + 1] + 0.0722f * lut[i * 3 + 2];

            // dummies: a sampler must always point at a texture of its own type
            dummy2d = tex2D(1, 1, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, true);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, new int[]{0});
            dummyRing = tex2D(1, 1, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, true);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, new int[]{0});
            farDepthTex = tex2D(1, 1, GL_R32F, GL_RED, GL_FLOAT, false);
            glBindTexture(GL_TEXTURE_2D, farDepthTex);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R32F, 1, 1, 0, GL_RED, GL_FLOAT, new float[]{1f});
            dummyCube1 = flatCube(0, 0, 0, 0);
            for (BodyGpu g : bodies) {
                if (g.b.type == Shaders.T_STAR || g.b.type == Shaders.T_BLACK_HOLE) { g.placeCube = dummyCube1; continue; }
                double[] a = {0.5 * (g.b.c0[0] + g.b.c1[0]), 0.5 * (g.b.c0[1] + g.b.c1[1]), 0.5 * (g.b.c0[2] + g.b.c1[2])};
                double l = Math.max(1e-3, 0.2126 * a[0] + 0.7152 * a[1] + 0.0722 * a[2]);
                int[] c = new int[3];
                for (int k = 0; k < 3; k++) c[k] = (int) Math.round(255.0 * Math.sqrt(clamp(g.b.target * a[k] / l, 0.0, 1.0)));
                g.placeCube = flatCube(c[0], c[1], c[2], 128);
            }

            // fullscreen and quad passes use an empty VAO; stars and points have streamed VBOs
            starVao = glGenVertexArrays();
            starVbo = glGenBuffers();
            setupPointVao(starVao, starVbo);
            pointVao = glGenVertexArrays();
            pointVbo = glGenBuffers();
            setupPointVao(pointVao, pointVbo);
            pointBuf = BufferUtils.createFloatBuffer(MAX_POINTS * 5);
            glBindBuffer(GL_ARRAY_BUFFER, pointVbo);
            glBufferData(GL_ARRAY_BUFFER, (long) MAX_POINTS * 5 * 4, GL_STREAM_DRAW);
            glBindVertexArray(0);

            buildTileIndexBuffer();

            bakeFbo = glGenFramebuffers();
            lumTex = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, lumTex);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R16F, LUM_SIZE, LUM_SIZE, 0, GL_RED, GL_FLOAT, 0L);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            lumFbo = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, lumFbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, lumTex, 0);
            lumReadFbo = glGenFramebuffers();
            glGenerateMipmap(GL_TEXTURE_2D);
            int lumLevel = 31 - Integer.numberOfLeadingZeros(LUM_SIZE);
            glBindFramebuffer(GL_FRAMEBUFFER, lumReadFbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, lumTex, lumLevel);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            for (int i = 0; i < 2; i++) {
                lumPbo[i] = glGenBuffers();
                glBindBuffer(GL_PIXEL_PACK_BUFFER, lumPbo[i]);
                glBufferData(GL_PIXEL_PACK_BUFFER, 4L, GL_STREAM_READ);
            }
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            lumRead = BufferUtils.createFloatBuffer(1);

            hudTex = tex2D(1, 1, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, true);

            // galactic frame (world is ecliptic J2000): x to the centre, z to the north galactic pole
            double[] z = norm(eqToEcl(NGP_EQ.clone()));
            double[] gc = U.gcDir != null ? U.gcDir : new double[]{0.0, -1.0, 0.0};
            double[] x = norm(sub(gc, mul(z, dot(gc, z))));
            double[] y = cross(z, x);
            System.arraycopy(x, 0, galMat, 0, 3); System.arraycopy(y, 0, galMat, 3, 3); System.arraycopy(z, 0, galMat, 6, 3);
            System.arraycopy(z, 0, galNorth, 0, 3);
            galReady = true;

            // black hole (Sgr A*): mass from its GM, point flux from the same Eddington model the disk uses
            Universe.Body bh = U.bodies[SGRA];
            bhMassKg = bh.gm / Effects.G;
            bhRs = 2.0 * bh.gm / (C * C);
            bhLum = BH_EDDINGTON * Effects.Physics.eddingtonLuminance(bhMassKg);
            fx.relativity.mass(bhMassKg).spin(0.0).spinAxis(galNorth).enabled(false);
            fx.disk.eddingtonFraction(BH_EDDINGTON);
            fx.disk.enabled(false);
            bhPointKelvin = clamp(0.45 * fx.disk.temperatureScale(), 3000.0, 2.0e6);

            fx.lensing.enabled(false);
            fx.flames.enabled(false);
            fx.doppler.enabled(false);
            fx.shift.enabled(false);
            fx.motionBlur.enabled(!reduceMotion);
            fx.motionBlur.strength(3.0);
            fx.clouds.soundEnabled(cloudSound);

            for (BodyGpu g : bodies) startRingLoad(g);
            inited = true;
            glCheck("init");
        } catch (Throwable t) {
            log("init failed: " + t);
            logOnce("initfail", stack(t));
        }
    }

    private static String stack(Throwable t) {
        StringBuilder s = new StringBuilder(t.toString());
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < Math.min(8, st.length); i++) s.append("\n    at ").append(st[i]);
        return s.toString();
    }

    private void setupPointVao(int vao, int vbo) {
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, 20, 0L);
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 1, GL_FLOAT, false, 20, 12L);
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 1, GL_FLOAT, false, 20, 16L);
    }

    private static int tex2D(int w, int h, int internal, int format, int type, boolean linear) {
        int t = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, t);
        glTexImage2D(GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, 0L);
        int f = linear ? GL_LINEAR : GL_NEAREST;
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, f);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return t;
    }

    private static int flatCube(int r, int g, int b, int a) {
        int t = glGenTextures();
        glBindTexture(GL_TEXTURE_CUBE_MAP, t);
        ByteBuffer px = BufferUtils.createByteBuffer(4);
        px.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
        px.flip();
        for (int f = 0; f < 6; f++) glTexImage2D(GL_TEXTURE_CUBE_MAP_POSITIVE_X + f, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, px);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        return t;
    }

    /** One shared index buffer for every tile: the 65 x 65 grid plus a ring of skirt quads along the boundary. */
    private void buildTileIndexBuffer() {
        short[] idx = new short[TILE_INDEX_COUNT];
        int k = 0;
        for (int j = 0; j < GRID - 1; j++) {
            for (int i = 0; i < GRID - 1; i++) {
                int a = j * GRID + i, b = a + 1, c = a + GRID, d = c + 1;
                idx[k++] = (short) a; idx[k++] = (short) b; idx[k++] = (short) c;
                idx[k++] = (short) b; idx[k++] = (short) d; idx[k++] = (short) c;
            }
        }
        for (int p = 0; p < PERIM; p++) {
            int q = (p + 1) % PERIM;
            int a = perimIndex(p), b = perimIndex(q);
            int sa = BASE_VERTS + p, sb = BASE_VERTS + q;
            idx[k++] = (short) a; idx[k++] = (short) b; idx[k++] = (short) sb;
            idx[k++] = (short) a; idx[k++] = (short) sb; idx[k++] = (short) sa;
        }
        glBindVertexArray(0);
        tileIbo = glGenBuffers();
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, tileIbo);
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, idx, GL_STATIC_DRAW);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    /** Base-grid vertex index of boundary vertex p (0..255), walking around the tile. */
    private static int perimIndex(int p) {
        int e = GRID - 1;
        if (p < e) return p;                           // j = 0, i = p
        if (p < 2 * e) return (p - e) * GRID + e;      // i = e, j = p - e
        if (p < 3 * e) return e * GRID + (e - (p - 2 * e)); // j = e, i = e - (p - 2e)
        return (e - (p - 3 * e)) * GRID;               // i = 0, j = e - (p - 3e)
    }

    // =================================================================================================================================================
    //  RESIZE, TARGETS, HUD, DISPOSE
    // =================================================================================================================================================

    /** Recreates every window-size dependent target. W and H are the window; the HDR scene is W * scale by H * scale. */
    public void resize(int w, int h, float s) {
        W = Math.max(1, w);
        H = Math.max(1, h);
        scale = s;
        if (!inited) return;
        try {
            destroyTargets();
            sw = Math.max(1, Math.round(W * s));
            sh = Math.max(1, Math.round(H * s));
            createTargets();
            prevValid = false;
            glCheck("resize");
        } catch (Throwable t) {
            logOnce("resize" + t, "resize failed: " + stack(t));
        }
    }

    private void fboCheck(String name) {
        int st = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (st != GL_FRAMEBUFFER_COMPLETE) logOnce("fbo" + name, "framebuffer " + name + " is incomplete: 0x" + Integer.toHexString(st));
    }

    private void createTargets() {
        sceneTex = tex2D(sw, sh, GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT, true);
        sceneDepth = tex2D(sw, sh, GL_DEPTH_COMPONENT32F, GL_DEPTH_COMPONENT, GL_FLOAT, false);
        sceneFbo = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, sceneTex, 0);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, sceneDepth, 0);
        fboCheck("scene");

        depthCopyTex = tex2D(sw, sh, GL_DEPTH_COMPONENT32F, GL_DEPTH_COMPONENT, GL_FLOAT, false);
        depthCopyFbo = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, depthCopyFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depthCopyTex, 0);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);
        fboCheck("depth copy");

        mbTex = tex2D(sw, sh, GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT, true);
        mbFbo = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, mbFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, mbTex, 0);
        fboCheck("motion blur");

        int nb = 0;
        while (nb < 6 && (Math.min(sw, sh) >> (nb + 1)) >= 8) nb++;
        bloomTex = new int[nb]; bloomFbo = new int[nb]; bloomW = new int[nb]; bloomH = new int[nb];
        for (int i = 0; i < nb; i++) {
            bloomW[i] = Math.max(1, sw >> (i + 1));
            bloomH[i] = Math.max(1, sh >> (i + 1));
            bloomTex[i] = tex2D(bloomW[i], bloomH[i], GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT, true);
            bloomFbo[i] = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, bloomFbo[i]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, bloomTex[i], 0);
            fboCheck("bloom" + i);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }

    private static void delTex(int t) { if (t != 0) glDeleteTextures(t); }
    private static void delFbo(int f) { if (f != 0) glDeleteFramebuffers(f); }

    private void destroyTargets() {
        delFbo(sceneFbo); delFbo(depthCopyFbo); delFbo(mbFbo);
        delTex(sceneTex); delTex(sceneDepth); delTex(depthCopyTex); delTex(mbTex);
        sceneFbo = depthCopyFbo = mbFbo = sceneTex = sceneDepth = depthCopyTex = mbTex = 0;
        for (int i = 0; i < bloomTex.length; i++) { delFbo(bloomFbo[i]); delTex(bloomTex[i]); }
        bloomTex = new int[0]; bloomFbo = new int[0]; bloomW = new int[0]; bloomH = new int[0];
    }

    /** Main calls this when the HUD canvas changes size (before uploadHud). */
    public void setHudSize(int w, int h) {
        hudW = Math.max(1, w);
        hudH = Math.max(1, h);
        if (!inited) return;
        if (hudBuf != null) { MemoryUtil.memFree(hudBuf); hudBuf = null; }
        hudBuf = MemoryUtil.memAllocInt(hudW * hudH);
        glBindTexture(GL_TEXTURE_2D, hudTex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, hudW, hudH, 0, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, 0L);
    }

    /** Uploads the ARGB canvas (straight alpha; the HUD program premultiplies). */
    public void uploadHud(BufferedImage img) {
        if (!inited || img == null || hudBuf == null) return;
        int w = img.getWidth(), h = img.getHeight();
        if (w != hudW || h != hudH) return;
        hudBuf.clear();
        if (img.getType() == BufferedImage.TYPE_INT_ARGB && img.getRaster().getDataBuffer() instanceof DataBufferInt) {
            int[] src = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
            hudBuf.put(src, 0, Math.min(src.length, w * h));
        } else {
            int[] row = new int[w];
            for (int y = 0; y < h; y++) { img.getRGB(0, y, w, 1, row, 0, w); hudBuf.put(row); }
        }
        hudBuf.position(0);
        hudBuf.limit(w * h);
        glBindTexture(GL_TEXTURE_2D, hudTex);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, hudBuf);
    }

    /** Draws the HUD canvas in one corner of the window (0 top left, 1 top right, 2 bottom left, 3 bottom right) over whatever render() left. */
    public void drawHud(int corner) {
        if (!inited || programs == null || programs.hud == null || hudBuf == null) return;
        try {
            Shaders.Program p = programs.hud;
            int margin = Math.max(4, Math.round(12f * hudH / Hud.BH));
            boolean right = corner == 1 || corner == 3, bottom = corner == 2 || corner == 3;
            double x0 = right ? W - hudW - margin : margin;
            double y0 = bottom ? margin : H - hudH - margin;
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glViewport(0, 0, W, H);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_SCISSOR_TEST);
            glEnable(GL_BLEND);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            p.use();
            p.f4("uRect", 2.0 * x0 / W - 1.0, 2.0 * y0 / H - 1.0, 2.0 * (x0 + hudW) / W - 1.0, 2.0 * (y0 + hudH) / H - 1.0);
            p.f1("uOpacity", 1.0);
            p.tex("uTex", Shaders.UNIT_HUD, GL_TEXTURE_2D, hudTex);
            glBindVertexArray(emptyVao);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            glDisable(GL_BLEND);
            glActiveTexture(GL_TEXTURE0);
            glCheck("hud");
        } catch (Throwable t) {
            logOnce("hud" + t, "drawHud failed: " + stack(t));
        }
    }

    /** Frees every GL object and stops the workers. The Renderer is unusable afterwards. */
    public void dispose() {
        if (!inited) return;
        inited = false;
        try { fx.clouds.stopSound(); } catch (Throwable ignored) { }
        try { io.shutdownNow(); packers.shutdownNow(); } catch (Throwable ignored) { }
        try {
            if (job != null) { freeJob(job); job = null; }
            for (BodyGpu g : bodies) {
                if (g.ready) { delTex(g.cube0); delTex(g.cube1); }
                if (g.placeCube != dummyCube1) delTex(g.placeCube);
                delTex(g.ringTex);
            }
            clearTiles();
            destroyTargets();
            delTex(lutTex); delTex(dummy2d); delTex(dummyRing); delTex(dummyCube1); delTex(farDepthTex); delTex(hudTex); delTex(lumTex);
            delFbo(bakeFbo); delFbo(lumFbo); delFbo(lumReadFbo);
            for (int i = 0; i < 2; i++) if (lumPbo[i] != 0) glDeleteBuffers(lumPbo[i]);
            if (starVbo != 0) glDeleteBuffers(starVbo);
            if (pointVbo != 0) glDeleteBuffers(pointVbo);
            if (tileIbo != 0) glDeleteBuffers(tileIbo);
            if (starVao != 0) glDeleteVertexArrays(starVao);
            if (pointVao != 0) glDeleteVertexArrays(pointVao);
            if (emptyVao != 0) glDeleteVertexArrays(emptyVao);
            if (hudBuf != null) { MemoryUtil.memFree(hudBuf); hudBuf = null; }
            if (starBuf != null) { MemoryUtil.memFree(starBuf); starBuf = null; }
            if (cutProg != null) cutProg.delete();
            if (programs != null) programs.delete();
        } catch (Throwable t) {
            log("dispose: " + t);
        }
    }

    // =================================================================================================================================================
    //  SOURCE MAPS: decode on a worker, upload one per frame on the GL thread
    // =================================================================================================================================================

    /**
     * Worker thread. Preserve every source pixel that fits in one OpenGL 2D texture.
     * maxTex is queried from GL_MAX_TEXTURE_SIZE; it is a hardware limit, not a
     * renderer quality setting. Images exceeding it need virtual/tiled texturing.
     */
    private Img[] decodeSources(BodyGpu g, boolean quick, int faceN) {
        Img[] out = new Img[5];
        int maxW = Math.max(1, maxTex);
        int maxH = Math.max(1, maxTex);
        out[SRC_ALBEDO] = readImg(g.files[SRC_ALBEDO], M_COLOR, maxW);
        out[SRC_SPEC] = readImg(g.files[SRC_SPEC], M_LUM, maxW);
        if (!quick) {
            out[SRC_CLOUDS] = readImg(g.files[SRC_CLOUDS], M_LUM, maxW);
            out[SRC_LIGHTS] = readImg(g.files[SRC_LIGHTS], M_COLOR, maxW);
            out[SRC_HEIGHT] = readImg(g.files[SRC_HEIGHT], M_HEIGHT, maxH);
        }
        return out;
    }

    private static Img readImg(Path p, int mode, int maxW) {
        if (p == null) return null;
        try (ImageInputStream in = ImageIO.createImageInputStream(p.toFile())) {
            if (in == null) return null;
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (!it.hasNext()) return null;
            ImageReader rd = it.next();
            try {
                rd.setInput(in, true, true);
                int w0 = rd.getWidth(0);
                int h0 = rd.getHeight(0);
                int limit = Math.max(1, maxW);
                // No quality/downscale heuristic: only subsample when one source
                // dimension exceeds GL_MAX_TEXTURE_SIZE, which a single GL_TEXTURE_2D
                // cannot legally exceed. Use the larger axis so both dimensions fit.
                long subW = ((long) w0 + limit - 1L) / limit;
                long subH = ((long) h0 + limit - 1L) / limit;
                int sub = (int) Math.max(1L, Math.max(subW, subH));
                ImageReadParam prm = rd.getDefaultReadParam();
                if (sub > 1) prm.setSourceSubsampling(sub, sub, 0, 0);
                BufferedImage img = rd.read(0, prm);
                return convert(img, mode);
            } finally {
                rd.dispose();
            }
        } catch (Throwable t) {
            log("could not decode " + p.getFileName() + ": " + t);
            return null;
        }
    }

    private static Img convert(BufferedImage img, int mode) {
        int w = img.getWidth(), h = img.getHeight();
        Img o = new Img();
        o.w = w; o.h = h;
        try {
            if (mode == M_COLOR) {
                o.bytes = 1;
                o.data = MemoryUtil.memAlloc(w * h * 3);
                byte[] row3 = new byte[w * 3];
                boolean bgr = img.getType() == BufferedImage.TYPE_3BYTE_BGR && img.getRaster().getDataBuffer() instanceof DataBufferByte;
                byte[] src = bgr ? ((DataBufferByte) img.getRaster().getDataBuffer()).getData() : null;
                int[] row = bgr ? null : new int[w];
                for (int y = 0; y < h; y++) {
                    if (bgr) {
                        int s = y * w * 3;
                        for (int x = 0; x < w; x++) { row3[x * 3] = src[s + x * 3 + 2]; row3[x * 3 + 1] = src[s + x * 3 + 1]; row3[x * 3 + 2] = src[s + x * 3]; }
                    } else {
                        img.getRGB(0, y, w, 1, row, 0, w);
                        for (int x = 0; x < w; x++) { int c = row[x]; row3[x * 3] = (byte) (c >> 16); row3[x * 3 + 1] = (byte) (c >> 8); row3[x * 3 + 2] = (byte) c; }
                    }
                    o.data.put(row3);
                }
            } else if (mode == M_LUM) {
                o.bytes = 1;
                o.data = MemoryUtil.memAlloc(w * h);
                byte[] row1 = new byte[w];
                boolean gray = img.getType() == BufferedImage.TYPE_BYTE_GRAY && img.getRaster().getDataBuffer() instanceof DataBufferByte;
                byte[] src = gray ? ((DataBufferByte) img.getRaster().getDataBuffer()).getData() : null;
                int[] row = gray ? null : new int[w];
                for (int y = 0; y < h; y++) {
                    if (gray) {
                        System.arraycopy(src, y * w, row1, 0, w);
                    } else {
                        img.getRGB(0, y, w, 1, row, 0, w);
                        for (int x = 0; x < w; x++) {
                            int c = row[x];
                            row1[x] = (byte) Math.round(0.2126 * ((c >> 16) & 255) + 0.7152 * ((c >> 8) & 255) + 0.0722 * (c & 255));
                        }
                    }
                    o.data.put(row1);
                }
            } else {
                Raster r = img.getRaster();
                boolean wide = img.getColorModel().getComponentSize(0) > 8;
                o.bytes = wide ? 2 : 1;
                o.data = MemoryUtil.memAlloc(w * h * o.bytes).order(ByteOrder.nativeOrder());
                int[] row = new int[w];
                ShortBuffer sv = wide ? o.data.asShortBuffer() : null;
                for (int y = 0; y < h; y++) {
                    r.getSamples(0, y, w, 1, 0, row);
                    if (wide) { for (int x = 0; x < w; x++) sv.put((short) row[x]); }
                    else { for (int x = 0; x < w; x++) o.data.put((byte) row[x]); }
                }
                o.data.position(0);
                o.data.limit(w * h * o.bytes);
                return o;
            }
            o.data.flip();
            return o;
        } catch (Throwable t) {
            o.free();
            log("image conversion failed: " + t);
            return null;
        }
    }

    /** GL thread. */
    private int uploadSource(Img im, int k, Job j) {
        int t = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, t);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        if (anisoMax > 1f) glTexParameterf(GL_TEXTURE_2D, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, Math.min(anisoMax, 8f));
        clearGlErrors();
        if (k == SRC_ALBEDO || k == SRC_LIGHTS) {
            glTexImage2D(GL_TEXTURE_2D, 0, j.linear ? GL_SRGB8 : GL_RGB8, im.w, im.h, 0, GL_RGB, GL_UNSIGNED_BYTE, im.data);
            glGenerateMipmap(GL_TEXTURE_2D);
            if (j.linear && glGetError() != GL_NO_ERROR) {
                clearGlErrors();
                logOnce("srgb", "this driver cannot mip an SRGB8 texture, using RGB8 and decoding in the shader");
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB8, im.w, im.h, 0, GL_RGB, GL_UNSIGNED_BYTE, im.data);
                glGenerateMipmap(GL_TEXTURE_2D);
                j.linear = false;
            }
        } else {
            boolean wide = k == SRC_HEIGHT && im.bytes == 2;
            glTexImage2D(GL_TEXTURE_2D, 0, wide ? GL_R16 : GL_R8, im.w, im.h, 0, GL_RED, wide ? GL_UNSIGNED_SHORT : GL_UNSIGNED_BYTE, im.data);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_R, GL_RED);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_G, GL_RED);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_B, GL_RED);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_A, GL_ONE);
            glGenerateMipmap(GL_TEXTURE_2D);
        }
        return t;
    }

    // ---- rings --------------------------------------------------------------------------------------------------------------------------------

    private void startRingLoad(final BodyGpu g) {
        if (g.b.ringOut <= 0.0 || g.ringRequested) return;
        g.ringRequested = true;
        if (g.ringFile == null) { g.ringTex = proceduralRing(); return; }
        final Path f = g.ringFile;
        g.ringFut = io.submit((Callable<int[]>) () -> readRingRow(f));
    }

    /** Worker: the middle row of the ring strip (the shader samples v = 0.5), as {width, argb...}. */
    private static int[] readRingRow(Path f) {
        try {
            BufferedImage img = ImageIO.read(f.toFile());
            if (img == null) return null;
            int w = img.getWidth(), h = img.getHeight();
            int[] out = new int[w + 1];
            out[0] = w;
            img.getRGB(0, h / 2, w, 1, out, 1, w);
            return out;
        } catch (Throwable t) {
            log("could not read ring texture " + f.getFileName() + ": " + t);
            return null;
        }
    }

    private int ringTexture(ByteBuffer rgba, int w) {
        int t = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, t);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glGenerateMipmap(GL_TEXTURE_2D);
        return t;
    }

    /** Used when the ring image is missing: tan ring with a dark Cassini-like gap. */
    private int proceduralRing() {
        int w = 1024;
        ByteBuffer bb = BufferUtils.createByteBuffer(w * 4);
        for (int i = 0; i < w; i++) {
            double u = i / (w - 1.0);
            double a = 0.55 + 0.25 * Math.sin(u * 90.0) * Math.sin(u * 23.0 + 1.0);
            if (u < 0.12) a *= u / 0.12;
            if (u > 0.47 && u < 0.53) a *= 0.06;
            if (u > 0.93) a *= (1.0 - u) / 0.07;
            bb.put((byte) 205).put((byte) 190).put((byte) 160).put((byte) Math.round(255.0 * clamp(a, 0.0, 1.0)));
        }
        bb.flip();
        return ringTexture(bb, w);
    }

    private void pollRings() {
        for (BodyGpu g : bodies) {
            if (g.ringFut == null || !g.ringFut.isDone()) continue;
            int[] a = null;
            try { a = g.ringFut.get(); } catch (Exception e) { log("ring texture: " + e); }
            g.ringFut = null;
            if (a == null || a[0] < 2) { g.ringTex = proceduralRing(); continue; }
            int w = a[0];
            ByteBuffer bb = BufferUtils.createByteBuffer(w * 4);
            for (int i = 0; i < w; i++) { int c = a[i + 1]; bb.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c).put((byte) (c >>> 24)); }
            bb.flip();
            g.ringTex = ringTexture(bb, w);
        }
    }

    // =================================================================================================================================================
    //  BAKE: sources -> two RGBA8 cubemaps (cube0 = sqrt(albedo) + relief, cube1 = clouds, sqrt(lights), water, ice)
    // =================================================================================================================================================

    private static long cubeBytes(int n, boolean aux) { return (6L * n * n * 4L * 4L / 3L) * (aux ? 2 : 1); }

    private int makeCube(int size) {
        int t = glGenTextures();
        glBindTexture(GL_TEXTURE_CUBE_MAP, t);
        for (int f = 0; f < 6; f++) glTexImage2D(GL_TEXTURE_CUBE_MAP_POSITIVE_X + f, 0, GL_RGBA8, size, size, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        if (anisoMax > 1f) glTexParameterf(GL_TEXTURE_CUBE_MAP, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, Math.min(anisoMax, 8f));
        return t;
    }

    private void freeJob(Job j) {
        for (int k = 0; k < 5; k++) {
            delTex(j.src[k]); j.src[k] = 0;
            if (j.imgs[k] != null) { j.imgs[k].free(); j.imgs[k] = null; }
        }
        if (j.fut != null) j.fut.cancel(false);
        delTex(j.c0); delTex(j.c1);
        j.c0 = j.c1 = 0;
    }

    private void evict(BodyGpu g) {
        delTex(g.cube0); delTex(g.cube1);
        g.cube0 = g.cube1 = 0;
        g.ready = false; g.aux = false; g.cubeN = 1; g.bytes = 0; g.needFull = false;
    }

    private void makeRoom(long need) {
        long total = 0;
        for (BodyGpu g : bodies) if (g.ready) total += g.bytes;
        while (total + need > vramBudgetBytes) {
            BodyGpu victim = null;
            for (BodyGpu g : bodies) {
                if (!g.ready || g.idx == lastFocus || frame - g.lastSeen < 30) continue;
                if (victim == null || g.lastSeen < victim.lastSeen) victim = g;
            }
            if (victim == null) break;
            total -= victim.bytes;
            evict(victim);
        }
    }

    private void pickJob() {
        BodyGpu best = null;
        double bestScore = -1.0;
        for (BodyGpu g : bodies) {
            if (g.failed || g.b.type == Shaders.T_STAR || g.b.type == Shaders.T_BLACK_HOLE || !wantCube[g.idx]) continue;
            int want = faceSize(g, g.idx == lastFocus);
            if (g.ready && !g.needFull && g.cubeN >= want) continue;
            double score = (g.idx == lastFocus ? 1e9 : 0.0) + (g.ready ? 0.0 : 1e6) + sizePx[g.idx];
            if (score > bestScore) { bestScore = score; best = g; }
        }
        if (best == null) return;
        int want = faceSize(best, best.idx == lastFocus);
        boolean quick = !best.ready && best.extraSources;
        int size = want; // even the first focused bake uses the full source-derived resolution
        makeRoom(cubeBytes(size, true));
        startJob(best, quick, size);
    }

    private void startJob(final BodyGpu g, final boolean quick, final int size) {
        Job j = new Job(g, quick, size);
        boolean any = false;
        for (int k = 0; k < 5; k++) if (g.files[k] != null && (!quick || k == SRC_ALBEDO || k == SRC_SPEC)) any = true;
        if (any) { j.fut = io.submit((Callable<Img[]>) () -> decodeSources(g, quick, size)); j.stage = 0; }
        else j.stage = 1;
        job = j;
    }

    private double[] sizePx;

    private void bakeStep() {
        if (programs == null || programs.bake == null) return;
        if (job == null) { pickJob(); if (job == null) return; }
        Job j = job;
        try {
            switch (j.stage) {
                case 0: {
                    if (j.fut != null) {
                        if (!j.fut.isDone()) return;
                        try { j.imgs = j.fut.get(); } catch (Exception e) { log("decode of " + j.g.b.name + " failed: " + e); j.imgs = new Img[5]; }
                        j.fut = null;
                    }
                    j.stage = 1;
                    break;
                }
                case 1: {
                    while (j.uploadIdx < 5 && j.imgs[j.uploadIdx] == null) j.uploadIdx++;
                    if (j.uploadIdx >= 5) {
                        j.aux = j.src[SRC_CLOUDS] != 0 || j.src[SRC_LIGHTS] != 0 || j.src[SRC_SPEC] != 0;
                        j.c0 = makeCube(j.n);
                        j.c1 = j.aux ? makeCube(j.n) : 0;
                        j.stage = 2;
                        break;
                    }
                    int k = j.uploadIdx++;
                    Img im = j.imgs[k];
                    j.imgs[k] = null;
                    j.src[k] = uploadSource(im, k, j);
                    j.srcW[k] = im.w; j.srcH[k] = im.h;
                    im.free();
                    break;
                }
                case 2:
                    stageBake(j);
                    break;
                default:
                    stageFinish(j);
                    break;
            }
            glCheck("bake");
        } catch (Throwable t) {
            logOnce("bake" + j.g.idx + t, "bake of " + j.g.b.name + " failed: " + stack(t));
            freeJob(j);
            j.g.failed = true;
            job = null;
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDisable(GL_SCISSOR_TEST);
        }
    }

    private void stageBake(Job j) {
        Shaders.Program p = programs.bake;
        BodyGpu g = j.g;
        Universe.Body b = g.b;
        glBindFramebuffer(GL_FRAMEBUFFER, bakeFbo);
        if (j.aux) glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1});
        else glDrawBuffers(GL_COLOR_ATTACHMENT0);
        p.use();
        p.f1("uN", j.n);
        p.f1("uSeed", Math.abs(b.name.hashCode() % 997) * 0.731 + 3.1);
        p.i1("uProc", b.proc);
        p.f3("uC0", b.c0);
        p.f3("uC1", b.c1);
        p.i1("uKind", g.kind);
        p.i1("uType", b.type);
        p.i1("uHasAlbedo", j.src[SRC_ALBEDO] != 0 ? 1 : 0);
        p.i1("uHasClouds", j.src[SRC_CLOUDS] != 0 ? 1 : 0);
        p.i1("uHasLights", j.src[SRC_LIGHTS] != 0 ? 1 : 0);
        p.i1("uHasSpec", j.src[SRC_SPEC] != 0 ? 1 : 0);
        p.i1("uHasHeight", j.src[SRC_HEIGHT] != 0 ? 1 : 0);
        p.i1("uSrcLinear", j.linear ? 1 : 0);
        p.f2("uSrcSize", Math.max(1, j.srcW[SRC_ALBEDO]), Math.max(1, j.srcH[SRC_ALBEDO]));
        p.f2("uCloudSize", Math.max(1, j.srcW[SRC_CLOUDS]), Math.max(1, j.srcH[SRC_CLOUDS]));
        p.f2("uLightsSize", Math.max(1, j.srcW[SRC_LIGHTS]), Math.max(1, j.srcH[SRC_LIGHTS]));
        p.f2("uSpecSize", Math.max(1, j.srcW[SRC_SPEC]), Math.max(1, j.srcH[SRC_SPEC]));
        p.f2("uHeightSize", Math.max(1, j.srcW[SRC_HEIGHT]), Math.max(1, j.srcH[SRC_HEIGHT]));
        String[] names = {"uSrcAlbedo", "uSrcClouds", "uSrcLights", "uSrcSpec", "uSrcHeight"};
        for (int k = 0; k < 5; k++) p.tex(names[k], Shaders.UNIT_SRC0 + k, GL_TEXTURE_2D, j.src[k] != 0 ? j.src[k] : dummy2d);
        p.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        p.tex("uCube0", Shaders.UNIT_CUBE0, GL_TEXTURE_CUBE_MAP, g.placeCube);
        p.tex("uCube1", Shaders.UNIT_CUBE1, GL_TEXTURE_CUBE_MAP, dummyCube1);
        glViewport(0, 0, j.n, j.n);
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glEnable(GL_SCISSOR_TEST);
        glBindVertexArray(emptyVao);
        double budget = bakePixelsPerFrame * (g.ready || g.idx != lastFocus ? 1.0 : 2.0);
        while (budget > 0.0 && j.face < 6) {
            if (j.attached != j.face) {
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_CUBE_MAP_POSITIVE_X + j.face, j.c0, 0);
                if (j.aux) glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_TEXTURE_CUBE_MAP_POSITIVE_X + j.face, j.c1, 0);
                else glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_TEXTURE_2D, 0, 0);
                j.attached = j.face;
                int st = glCheckFramebufferStatus(GL_FRAMEBUFFER);
                if (st != GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("bake framebuffer incomplete: 0x" + Integer.toHexString(st));
            }
            p.i1("uFace", j.face);
            int rows = (int) Math.min(j.n - j.row, Math.max(16.0, budget / j.n));
            glScissor(0, j.row, j.n, rows);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            j.row += rows;
            budget -= (double) rows * j.n;
            if (j.row >= j.n) { j.row = 0; j.face++; }
        }
        glDisable(GL_SCISSOR_TEST);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        if (j.face >= 6) j.stage = 3;
    }

    private void stageFinish(Job j) {
        BodyGpu g = j.g;
        int levels = 31 - Integer.numberOfLeadingZeros(j.n);
        glBindTexture(GL_TEXTURE_CUBE_MAP, j.c0);
        glGenerateMipmap(GL_TEXTURE_CUBE_MAP);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        if (j.aux) {
            glBindTexture(GL_TEXTURE_CUBE_MAP, j.c1);
            glGenerateMipmap(GL_TEXTURE_CUBE_MAP);
            glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        }
        // calibration: the mean linear albedo from the 2 x 2 mip of each face (cube0 stores sqrt(albedo))
        glBindTexture(GL_TEXTURE_CUBE_MAP, j.c0);
        int lvl = Math.max(0, levels - 1);
        int side = Math.max(1, j.n >> lvl);
        ByteBuffer rb = BufferUtils.createByteBuffer(side * side * 4);
        double sum = 0.0;
        int cnt = 0;
        for (int f = 0; f < 6; f++) {
            rb.clear();
            glGetTexImage(GL_TEXTURE_CUBE_MAP_POSITIVE_X + f, lvl, GL_RGBA, GL_UNSIGNED_BYTE, rb);
            for (int i = 0; i < side * side; i++) {
                double r = (rb.get(i * 4) & 255) / 255.0, gg = (rb.get(i * 4 + 1) & 255) / 255.0, bb = (rb.get(i * 4 + 2) & 255) / 255.0;
                sum += 0.2126 * r * r + 0.7152 * gg * gg + 0.0722 * bb * bb;
                cnt++;
            }
        }
        g.look.calibrate(sum / Math.max(1, cnt), g.b);
        // swap in the new cubes, drop the old ones and the sources
        if (g.ready) { delTex(g.cube0); delTex(g.cube1); }
        g.cube0 = j.c0; g.cube1 = j.c1; g.cubeN = j.n; g.aux = j.aux; g.ready = true;
        g.bytes = cubeBytes(j.n, j.aux);
        g.needFull = j.quick && g.extraSources;
        j.c0 = j.c1 = 0;
        freeJob(j);
        job = null;
        glBindTexture(GL_TEXTURE_CUBE_MAP, 0);
    }

    // =================================================================================================================================================
    //  STATE: everything in double precision, camera relative, before a single float is uploaded
    // =================================================================================================================================================

    private double[] sunDist;
    private double bhLum;
    private int terrainIdx = -1, cutawayTarget = -1, glareCount;
    private boolean aber;
    private final double[] ext = new double[2];

    /** Aberrates a unit direction toward a source (scene frame) into the observed direction of the moving camera. */
    private void aberrate(double nx, double ny, double nz, double[] out) {
        double nb = nx * betaHat[0] + ny * betaHat[1] + nz * betaHat[2];
        double k = (gamma - 1.0) * nb + gamma * beta;
        double x = nx + k * betaHat[0], y = ny + k * betaHat[1], z = nz + k * betaHat[2];
        double l = Math.sqrt(x * x + y * y + z * z);
        out[0] = x / l; out[1] = y / l; out[2] = z / l;
    }

    /** Luminance of a blackbody of temperature T from the LUT (only ratios matter). */
    private double bbY(double T) {
        double u = Math.log(clamp(T, Effects.Spectrum.BB_TMIN, Effects.Spectrum.BB_TMAX) / Effects.Spectrum.BB_TMIN) / Math.log(Effects.Spectrum.BB_TMAX / Effects.Spectrum.BB_TMIN) * (Effects.Spectrum.BB_N - 1);
        int i0 = (int) Math.floor(u), i1 = Math.min(i0 + 1, Effects.Spectrum.BB_N - 1);
        double f = u - i0;
        return lutLum[i0] * (1.0 - f) + lutLum[i1] * f;
    }

    private void updateState(Camera cam, double simT) {
        System.arraycopy(cam.pos, 0, camPos, 0, 3);
        System.arraycopy(cam.right, 0, camRight, 0, 3);
        System.arraycopy(cam.up, 0, camUp, 0, 3);
        System.arraycopy(cam.fwd, 0, camFwd, 0, 3);
        for (int i = 0; i < n; i++) {
            U.pos(i, simT, P[i]);
            U.rotMat(i, simT, Mrot[i]);
            for (int k = 0; k < 3; k++) rel[i][k] = P[i][k] - camPos[k];
        }
        // the body the camera belongs to: exact offset (the difference of two 1e11 m numbers has only 3e-5 m of precision)
        if (cam.ref >= 0 && cam.ref < n) {
            double[] c = cam.landed ? mv(Mrot[cam.ref], cam.bf) : cam.rel;
            for (int k = 0; k < 3; k++) rel[cam.ref][k] = -c[k];
        }
        for (int i = 0; i < n; i++) dist[i] = Math.max(1e-3, len(rel[i]));

        // special relativity of the observer
        double sp = len(cam.vel);
        relat = cam.mode == 1;
        double v = relat ? Math.min(sp, 0.9999999 * C) : 0.0;
        beta = v / C;
        gamma = 1.0 / Math.sqrt(Math.max(1e-18, 1.0 - beta * beta));
        rate = U.properTimeRate(camPos, P, v * v);
        if (sp > 1e-9) { betaHat[0] = cam.vel[0] / sp; betaHat[1] = cam.vel[1] / sp; betaHat[2] = cam.vel[2] / sp; }
        else { betaHat[0] = 0; betaHat[1] = 0; betaHat[2] = 1; }
        aber = relat && beta > 1e-4;
        fx.doppler.enabled(relat);
        fx.shift.enabled(relat);
        if (relat) { fx.doppler.observerVelocity(cam.vel); fx.shift.cosmologicalRedshift(0.0); }

        // the star lighting each body, eclipse occluders
        for (int i = 0; i < n; i++) {
            Universe.Body b = U.bodies[i];
            lux[i] = 0.0; sunAng[i] = 0.0046; kelvin[i] = 5772.0; sunDist[i] = 1e30; occN[i] = 0;
            sunDir[i][0] = 0; sunDir[i][1] = 0; sunDir[i][2] = 1;
            if (b.type == Shaders.T_STAR) { kelvin[i] = starTemp[i]; continue; }
            int best = -1;
            double bd = Double.MAX_VALUE;
            for (int s = 0; s < n; s++) {
                if (U.bodies[s].type != Shaders.T_STAR) continue;
                double dx = P[s][0] - P[i][0], dy = P[s][1] - P[i][1], dz = P[s][2] - P[i][2];
                double d2 = dx * dx + dy * dy + dz * dz;
                if (d2 < bd) { bd = d2; best = s; }
            }
            if (best < 0) continue;
            double d = Math.sqrt(Math.max(bd, 1.0));
            sunDir[i][0] = (P[best][0] - P[i][0]) / d; sunDir[i][1] = (P[best][1] - P[i][1]) / d; sunDir[i][2] = (P[best][2] - P[i][2]) / d;
            sunDist[i] = d;
            lux[i] = Shaders.luxFromLuminosity(starLum[best], d);
            sunAng[i] = Math.asin(Math.min(1.0, U.bodies[best].r / d));
            kelvin[i] = starTemp[best];
            if (b.type == Shaders.T_BLACK_HOLE) continue;
            for (int j = 0; j < n; j++) {
                Universe.Body o = U.bodies[j];
                if (j == i || o.type == Shaders.T_STAR || o.type == Shaders.T_BLACK_HOLE) continue;
                double ox = P[j][0] - P[i][0], oy = P[j][1] - P[i][1], oz = P[j][2] - P[i][2];
                double dj = Math.sqrt(ox * ox + oy * oy + oz * oz);
                if (dj > d || dj < 1.0) continue;
                double cosT = (ox * sunDir[i][0] + oy * sunDir[i][1] + oz * sunDir[i][2]) / dj;
                if (cosT <= 0.0) continue;
                double ro = Shaders.equatorialRadius(o.r, o.flat);
                double oa = Math.asin(Math.min(1.0, ro / dj));
                if (Math.acos(Math.min(1.0, cosT)) >= sunAng[i] + oa * 1.05 + 1e-4) continue;
                int slot = -1;
                if (occN[i] < Shaders.MAX_OCCLUDERS) slot = occN[i]++;
                else {
                    double smallest = 1e300;
                    for (int q = 0; q < occN[i]; q++) if (occ[i][q][3] / Math.max(1.0, len3(occ[i][q])) < smallest) { smallest = occ[i][q][3] / Math.max(1.0, len3(occ[i][q])); slot = q; }
                    if (oa <= smallest) slot = -1;
                }
                if (slot >= 0) { occ[i][slot][0] = ox; occ[i][slot][1] = oy; occ[i][slot][2] = oz; occ[i][slot][3] = ro; }
            }
        }

        // classification: black hole handled apart; points (far or under half a pixel) versus discs (ray-traced shell)
        cutawayTarget = cutaway ? (cutawayBody >= 0 && cutawayBody < n ? cutawayBody : cam.ref) : -1;
        for (int i = 0; i < n; i++) {
            mode[i] = 0; wantCube[i] = false; sizePx[i] = 0.0;
            Universe.Body b = U.bodies[i];
            if (b.type == Shaders.T_BLACK_HOLE) continue;
            double d = dist[i];
            double req = Shaders.equatorialRadius(b.r, b.flat);
            double ang = d > req ? Math.asin(Math.min(1.0, req / d)) : Math.PI * 0.5;
            sizePx[i] = ang / pixAng;
            if (d > POINT_DIST || ang < 0.5 * pixAng) { mode[i] = 1; continue; }
            double shell = shellOf(i);
            if (shellRect(i, shell)) {
                mode[i] = 2;
                wantCube[i] = b.type != Shaders.T_STAR && (sizePx[i] > 6.0 || i == cam.ref);
            }
        }

        // terrain: the nearest body with terrain inside about 12 radii (not giants, stars, black holes; analytic body in relativistic flight)
        terrainIdx = -1;
        double bestAlt = Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            Universe.Body b = U.bodies[i];
            if (b.type == Shaders.T_STAR || b.type == Shaders.T_BLACK_HOLE || bodies[i].kind == Shaders.K_GIANT || bodies[i].kind == Shaders.K_NONE) continue;
            if (i == cutawayTarget) continue;
            double req = Shaders.equatorialRadius(b.r, b.flat);
            if (dist[i] > terrainRadii * req) continue;
            double alt = dist[i] - req;
            if (alt < bestAlt) { bestAlt = alt; terrainIdx = i; }
        }
        if (relat && beta > 1e-3) terrainIdx = -1;

        // black hole hand-over: point of light until its shadow is a pixel wide
        double d = dist[SGRA];
        double sinSh = d > bhRs ? Math.min(1.0, 2.598076211353316 * bhRs / d * Math.sqrt(Math.max(0.0, 1.0 - bhRs / d))) : 1.0;
        bhBlend = smoothstep(0.5, 1.0, Math.asin(sinSh) / pixAng);
    }

    private static double len3(double[] a) { return Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); }

    private double shellOf(int i) {
        Universe.Body b = U.bodies[i];
        return b.type == Shaders.T_STAR ? 12.5 * b.r : Shaders.shellRadius(b, bodies[i].look);
    }

    /** Bounds of a cone seen from the camera along one screen axis, in NDC. False when the cone straddles the camera plane. */
    private static boolean extent(double a, double uz, double sinA, double tanHalf, double[] out) {
        double rho = Math.sqrt(a * a + uz * uz);
        if (rho <= sinA * 1.0001 || uz <= 0.0) return false;
        double phi = Math.atan2(a, uz), dphi = Math.asin(Math.min(1.0, sinA / rho));
        double p0 = phi - dphi, p1 = phi + dphi;
        if (p0 <= -1.5707 || p1 >= 1.5707) return false;
        out[0] = Math.tan(p0) / tanHalf;
        out[1] = Math.tan(p1) / tanHalf;
        return true;
    }

    /** Screen rectangle (NDC, clamped) of the shell sphere of body i. False if it does not touch the screen. */
    private boolean shellRect(int i, double R) {
        double[] out = rect[i];
        double d = dist[i];
        if (d <= R * 1.0005) { out[0] = -1; out[1] = -1; out[2] = 1; out[3] = 1; return true; }
        double sinA = R / d, alpha = Math.asin(sinA);
        double pad = 4.0 / Math.max(1, sw);
        double x0 = -1, x1 = 1, y0 = -1, y1 = 1;
        boolean fullX = false, fullY = false;
        if (!aber) {
            double ux = dot(rel[i], camRight) / d, uy = dot(rel[i], camUp) / d, uz = dot(rel[i], camFwd) / d;
            if (Math.acos(clamp(uz, -1.0, 1.0)) - alpha > Math.atan(Math.hypot(tanX, tanY)) + 0.01) return false;
            if (extent(ux, uz, sinA, tanX, ext)) { x0 = ext[0] - pad; x1 = ext[1] + pad; } else fullX = true;
            if (extent(uy, uz, sinA, tanY, ext)) { y0 = ext[0] - pad; y1 = ext[1] + pad; } else fullY = true;
        } else {
            double wx = rel[i][0] / d, wy = rel[i][1] / d, wz = rel[i][2] / d;
            double[] t = Math.abs(wx) < 0.9 ? new double[]{1, 0, 0} : new double[]{0, 1, 0};
            double[] e1 = norm(cross(new double[]{wx, wy, wz}, t));
            double[] e2 = cross(new double[]{wx, wy, wz}, e1);
            double cosA = Math.sqrt(Math.max(0.0, 1.0 - sinA * sinA));
            double mnx = 1e30, mxx = -1e30, mny = 1e30, mxy = -1e30;
            double[] o = tmpA;
            for (int s = 0; s < 24; s++) {
                double ang = s * (Math.PI / 12.0), cs = Math.cos(ang) * sinA, sn = Math.sin(ang) * sinA;
                double dx = wx * cosA + e1[0] * cs + e2[0] * sn, dy = wy * cosA + e1[1] * cs + e2[1] * sn, dz = wz * cosA + e1[2] * cs + e2[2] * sn;
                aberrate(dx, dy, dz, o);
                double zc = o[0] * camFwd[0] + o[1] * camFwd[1] + o[2] * camFwd[2];
                if (zc <= 1e-3) { fullX = true; fullY = true; break; }
                double xc = (o[0] * camRight[0] + o[1] * camRight[1] + o[2] * camRight[2]) / (zc * tanX);
                double yc = (o[0] * camUp[0] + o[1] * camUp[1] + o[2] * camUp[2]) / (zc * tanY);
                mnx = Math.min(mnx, xc); mxx = Math.max(mxx, xc); mny = Math.min(mny, yc); mxy = Math.max(mxy, yc);
            }
            if (!fullX) {
                double mx = 0.03 * (mxx - mnx) + pad, my = 0.03 * (mxy - mny) + pad;
                x0 = mnx - mx; x1 = mxx + mx; y0 = mny - my; y1 = mxy + my;
            }
        }
        if (fullX) { x0 = -1; x1 = 1; }
        if (fullY) { y0 = -1; y1 = 1; }
        if (x0 >= 1 || x1 <= -1 || y0 >= 1 || y1 <= -1) return false;
        out[0] = Math.max(-1, x0); out[1] = Math.max(-1, y0); out[2] = Math.min(1, x1); out[3] = Math.min(1, y1);
        return true;
    }

    /** Fraction of a source (unit direction, angular radius) that is not hidden by a nearer body. */
    private double visibleFraction(double dx, double dy, double dz, double angR, double dSrc, int skip) {
        double v = 1.0;
        for (int j = 0; j < n; j++) {
            Universe.Body b = U.bodies[j];
            if (j == skip || b.type == Shaders.T_STAR || b.type == Shaders.T_BLACK_HOLE || dist[j] >= dSrc) continue;
            double req = Shaders.equatorialRadius(b.r, b.flat);
            double ar = dist[j] > req ? Math.asin(Math.min(1.0, req / dist[j])) : Math.PI * 0.5;
            double cosS = (dx * rel[j][0] + dy * rel[j][1] + dz * rel[j][2]) / dist[j];
            if (cosS <= 0.0) continue;
            double sep = Math.acos(Math.min(1.0, cosS));
            v = Math.min(v, clamp(0.5 + 0.5 * (sep - ar) / Math.max(angR, 1e-6), 0.0, 1.0));
        }
        return v;
    }

    /** Reflected light of a lit body as an illuminance at the camera: geometric albedo, Lambert phase function. */
    private double bodyPointFlux(int i) {
        Universe.Body b = U.bodies[i];
        if (lux[i] <= 0.0) return 0.0;
        double d = dist[i];
        double cosA = -(sunDir[i][0] * rel[i][0] + sunDir[i][1] * rel[i][1] + sunDir[i][2] * rel[i][2]) / d;
        double a = Math.acos(clamp(cosA, -1.0, 1.0));
        double phase = (Math.sin(a) + (Math.PI - a) * Math.cos(a)) / Math.PI;
        double r = Shaders.equatorialRadius(b.r, b.flat);
        return b.albedo * lux[i] * r * r * phase / (d * d);
    }

    private void addPoint(double dx, double dy, double dz, double flux, double temp) {
        if (pointCount >= MAX_POINTS || flux <= 0.0) return;
        double[] o = tmpB;
        o[0] = dx; o[1] = dy; o[2] = dz;
        double T = temp;
        if (aber) {
            double dop = gamma * (1.0 + beta * (dx * betaHat[0] + dy * betaHat[1] + dz * betaHat[2]));
            flux *= bbY(dop * T) / Math.max(1e-30, bbY(T)) / (dop * dop);
            T *= dop;
            aberrate(dx, dy, dz, o);
        }
        int k = pointCount * 5;
        pointArr[k] = (float) o[0]; pointArr[k + 1] = (float) o[1]; pointArr[k + 2] = (float) o[2];
        pointArr[k + 3] = (float) flux; pointArr[k + 4] = (float) T;
        pointCount++;
    }

    private void glareAdd(double ux, double uy, double uz, double flux, double angR, double dSrc, int skip) {
        double e = flux * visibleFraction(ux, uy, uz, angR, dSrc, skip);
        if (e < 1e-6 || glareCount >= glarePool.length) return;
        double[] g = glarePool[glareCount++];
        g[0] = ux * camRight[0] + uy * camRight[1] + uz * camRight[2];
        g[1] = ux * camUp[0] + uy * camUp[1] + uz * camUp[2];
        g[2] = -(ux * camFwd[0] + uy * camFwd[1] + uz * camFwd[2]);
        g[3] = e;
        glare.add(g);
    }

    /** Points (planets, far Sun, Sgr A*) and the bright sources the exposure model wants for glare. */
    private void buildPointsAndGlare() {
        pointCount = 0; glareCount = 0; glare.clear();
        for (int i = 0; i < n; i++) {
            Universe.Body b = U.bodies[i];
            if (b.type == Shaders.T_BLACK_HOLE) continue;
            double d = dist[i];
            double ux = rel[i][0] / d, uy = rel[i][1] / d, uz = rel[i][2] / d;
            double req = Shaders.equatorialRadius(b.r, b.flat);
            double ang = d > req ? Math.asin(Math.min(1.0, req / d)) : Math.PI * 0.5;
            if (b.type == Shaders.T_STAR) {
                double flux = Shaders.luxFromLuminosity(starLum[i], d);
                glareAdd(ux, uy, uz, flux, ang, d, i);
                if (mode[i] == 1) addPoint(ux, uy, uz, flux, starTemp[i]);
            } else {
                double flux = bodyPointFlux(i);
                if (flux > 0.03) glareAdd(ux, uy, uz, flux, ang, d, i);
                if (mode[i] == 1) addPoint(ux, uy, uz, flux, kelvin[i]);
            }
        }
        double d = dist[SGRA];
        double ux = rel[SGRA][0] / d, uy = rel[SGRA][1] / d, uz = rel[SGRA][2] / d;
        double flux = Shaders.luxFromLuminosity(bhLum, d) * (1.0 - bhBlend);
        addPoint(ux, uy, uz, flux, bhPointKelvin);
        if (flux > 1e-5) glareAdd(ux, uy, uz, flux, 1e-6, d, SGRA);
        if (starFluxMax > 0.02) glareAdd(starDirMaxX, starDirMaxY, starDirMaxZ, starFluxMax, 1e-6, 1e30, -1);
        fx.exposure.glareSources(glare);
    }

    /** Catalogue stars as one static VBO, re-uploaded only when the camera has moved far enough to shift the nearest star by a fraction of a pixel. */
    private void updateStars() {
        int ns = Math.min(U.nStars, Math.min(U.sx.length, Math.min(U.slum.length, U.stemp.length)));
        double mx = camPos[0] - starCam[0], my = camPos[1] - starCam[1], mz = camPos[2] - starCam[2];
        double moved = Math.sqrt(mx * mx + my * my + mz * mz);
        boolean need = starsDirty || ns != starUploaded || aber || moved > 0.15 * pixAng * starMinDist;
        if (!need) return;
        starsDirty = false;
        starUploaded = ns;
        starCount = 0;
        starFluxMax = 0.0;
        if (ns <= 0) return;
        if (starBuf == null || starBuf.capacity() < ns * 5) {
            if (starBuf != null) MemoryUtil.memFree(starBuf);
            starBuf = MemoryUtil.memAllocFloat(ns * 5);
        }
        starBuf.clear();
        double minD = 1e30;
        double[] o = tmpC;
        for (int i = 0; i < ns; i++) {
            double dx = U.sx[i] - camPos[0], dy = U.sy[i] - camPos[1], dz = U.sz[i] - camPos[2];
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < 1e9) continue;
            double watts = U.slum[i];
            if (watts < 1e12) watts *= L_SUN;
            double flux = Shaders.luxFromLuminosity(watts, d);
            double T = U.stemp[i] > 100f ? U.stemp[i] : 5772.0;
            double ux = dx / d, uy = dy / d, uz = dz / d;
            if (d < minD) minD = d;
            if (flux > starFluxMax) { starFluxMax = flux; starDirMaxX = ux; starDirMaxY = uy; starDirMaxZ = uz; }
            if (aber) {
                double dop = gamma * (1.0 + beta * (ux * betaHat[0] + uy * betaHat[1] + uz * betaHat[2]));
                flux *= bbY(dop * T) / Math.max(1e-30, bbY(T)) / (dop * dop);
                T *= dop;
                aberrate(ux, uy, uz, o);
                ux = o[0]; uy = o[1]; uz = o[2];
            }
            starBuf.put((float) ux).put((float) uy).put((float) uz).put((float) flux).put((float) T);
            starCount++;
        }
        starBuf.flip();
        glBindBuffer(GL_ARRAY_BUFFER, starVbo);
        glBufferData(GL_ARRAY_BUFFER, starBuf, GL_STREAM_DRAW);
        starMinDist = minD;
        starCam[0] = camPos[0]; starCam[1] = camPos[1]; starCam[2] = camPos[2];
    }

    private void updateExposure(double dt, double now, float comp) {
        fx.exposure.camera(aspect, fovY).time(now).bias(Math.log(Math.max(1e-3, comp)) / Math.log(2.0));
        double veil = fx.exposure.veilAtFovea();
        fx.exposure.update(dt, measuredLum, veil);
        double adapt = fx.exposure.adaptationLuminance();
        pre = clamp(0.18 / clamp(adapt, 1e-4, 1e7), 1e-8, 1e5);
    }

    // =================================================================================================================================================
    //  TERRAIN: quadtree tiles -> static VBOs (built on workers, uploaded within a budget), skirts, ancestors as fallback
    // =================================================================================================================================================

    /** Worker thread: packs one tile into aPos, aNrm, aDir, aInfo (13 floats per vertex) plus the skirt ring. */
    private static PackedTile pack(Universe.Terrain T, Universe.Tile t, int body) {
        float[] pos = new float[BASE_VERTS * 3];
        T.positions(t, pos);
        float[] v = new float[(BASE_VERTS + PERIM) * TILE_FLOATS];
        double[] d = new double[3];
        int S = Universe.Terrain.SAMPLES;
        for (int j = 0; j < GRID; j++) {
            for (int i = 0; i < GRID; i++) {
                int q = j * GRID + i, o = q * TILE_FLOATS;
                v[o] = pos[q * 3]; v[o + 1] = pos[q * 3 + 1]; v[o + 2] = pos[q * 3 + 2];
                v[o + 3] = t.normal[q * 3]; v[o + 4] = t.normal[q * 3 + 1]; v[o + 5] = t.normal[q * 3 + 2];
                Universe.Terrain.direction(t.face, t.s0 + t.ds * i / (GRID - 1), t.t0 + t.ds * j / (GRID - 1), d);
                v[o + 6] = (float) d[0]; v[o + 7] = (float) d[1]; v[o + 8] = (float) d[2];
                float water = t.water != null ? (t.water[q] & 255) / 255f : 0f;
                float depth = 0f;
                if (water > 0f && t.waterLevel != null) depth = Math.max(0f, t.waterLevel[q] - t.height[(j + 1) * S + i + 1]);
                v[o + 9] = (t.slope[q] & 255) / 255f; v[o + 10] = water; v[o + 11] = depth; v[o + 12] = 0f;
            }
        }
        for (int p = 0; p < PERIM; p++) {
            int dst = (BASE_VERTS + p) * TILE_FLOATS;
            System.arraycopy(v, perimIndex(p) * TILE_FLOATS, v, dst, TILE_FLOATS);
            v[dst + 12] = 1f;
        }
        return new PackedTile(t.key, body, t.level, v, t.ox, t.oy, t.oz, t.water != null);
    }

    private void enqueuePack(final Universe.Terrain T, final Universe.Tile t) {
        if (tileCache.containsKey(t.key) || inflight.size() >= 24 || !inflight.add(t.key)) return;
        final int body = tileBody;
        packers.execute(new Runnable() {
            @Override public void run() {
                try { packQueue.add(pack(T, t, body)); }
                catch (Throwable e) { packQueue.add(new PackedTile(t.key, body, 0, null, 0, 0, 0, false)); }
            }
        });
    }

    private void uploadTiles() {
        int budget = tilesPerFrame;
        PackedTile p;
        while (budget > 0 && (p = packQueue.poll()) != null) {
            inflight.remove(p.key);
            if (p.data == null || p.body != tileBody || tileCache.containsKey(p.key)) continue;
            int vao = glGenVertexArrays(), vbo = glGenBuffers();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, p.data, GL_STATIC_DRAW);
            int stride = TILE_FLOATS * 4;
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0L);
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 3, GL_FLOAT, false, stride, 12L);
            glEnableVertexAttribArray(2); glVertexAttribPointer(2, 3, GL_FLOAT, false, stride, 24L);
            glEnableVertexAttribArray(3); glVertexAttribPointer(3, 4, GL_FLOAT, false, stride, 36L);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, tileIbo);
            glBindVertexArray(0);
            tileCache.put(p.key, new GpuTile(p.key, vao, vbo, p.level, p.ox, p.oy, p.oz, p.water));
            budget--;
        }
    }

    private void clearTiles() {
        for (GpuTile g : tileCache.values()) { glDeleteBuffers(g.vbo); glDeleteVertexArrays(g.vao); }
        tileCache.clear();
        packQueue.clear();
        inflight.clear();
        terrainShownLast = false;
    }

    private void trimTiles() {
        if (tileCache.size() <= maxGpuTiles) return;
        Iterator<Map.Entry<Long, GpuTile>> it = tileCache.entrySet().iterator();
        while (tileCache.size() > maxGpuTiles && it.hasNext()) {
            GpuTile g = it.next().getValue();
            if (g.lastFrame >= frame) break;
            it.remove();
            glDeleteBuffers(g.vbo);
            glDeleteVertexArrays(g.vao);
        }
    }

    private boolean coveredByAncestor(Universe.Node nd, int ancN) {
        int lv = nd.level, ax = nd.x, ay = nd.y;
        while (lv > 0) {
            lv--; ax >>= 1; ay >>= 1;
            long key = Universe.Terrain.key(nd.face, lv, ax, ay);
            for (int q = 0; q < ancN; q++) if (ancKeys[q] == key) return true;
        }
        return false;
    }

    private void drawTile(Shaders.Program tp, GpuTile g, Universe.Terrain T, double[] cbf) {
        tp.f3("uTileOff", g.ox - cbf[0], g.oy - cbf[1], g.oz - cbf[2]);
        tp.f1("uSkirt", 0.03 * Math.PI * 0.5 * T.radius / (double) (1L << g.level));
        tp.i1("uTileWater", g.water ? 1 : 0);
        glBindVertexArray(g.vao);
        glDrawElements(GL_TRIANGLES, TILE_INDEX_COUNT, GL_UNSIGNED_SHORT, 0L);
    }

    /** Selects, uploads and draws the quadtree of body bi into the scene (log depth written by the tile shader). True if something was drawn. */
    private boolean terrainPass(int bi, double now) {
        Shaders.Program tp = programs.terrain;
        if (tp == null) { logOnce("noterrain", "the terrain program is missing, terrain is skipped"); return false; }
        Universe.Terrain T = U.terrain(bi);
        if (T == null) return false;
        if (tileBody != bi) { clearTiles(); tileBody = bi; }
        BodyGpu g = bodies[bi];
        double[] m = Mrot[bi];
        double[] cRel = {-rel[bi][0], -rel[bi][1], -rel[bi][2]};
        double[] cbf = mtv(m, cRel);
        frustum.set(mtv(m, camRight), mtv(m, camUp), mtv(m, camFwd), fovY, aspect, 0.0);
        Universe.Selection sel = T.select(cbf[0], cbf[1], cbf[2], fovY, sh, frustum);
        if (sel == null || sel.count <= 0) return false;
        int cnt = Math.min(sel.count, MAX_NODES);
        int ancN = 0, holes = 0;
        for (int k = 0; k < cnt; k++) {
            Universe.Node nd = sel.nodes[k];
            GpuTile gt = tileCache.get(nd.key);
            ownTiles[k] = gt;
            if (gt != null) { gt.lastFrame = frame; continue; }
            if (nd.tile != null) enqueuePack(T, nd.tile);
            GpuTile anc = null;
            int lv = nd.level, ax = nd.x, ay = nd.y;
            while (lv > 0 && anc == null) {
                lv--; ax >>= 1; ay >>= 1;
                anc = tileCache.get(Universe.Terrain.key(nd.face, lv, ax, ay));
                if (anc == null) {
                    Universe.Tile at = T.request(nd.face, lv, ax, ay);
                    if (at != null) enqueuePack(T, at);
                }
            }
            if (anc == null) { holes++; continue; }
            anc.lastFrame = frame;
            boolean dup = false;
            for (int q = 0; q < ancN; q++) if (ancKeys[q] == anc.key) { dup = true; break; }
            if (!dup && ancN < MAX_NODES) { ancKeys[ancN] = anc.key; ancTiles[ancN++] = anc; }
        }
        // until the coarse tiles are on the GPU the analytic body is shown instead (same surface function, so no pop)
        if (holes > 0 && !terrainShownLast) { terrainShownLast = false; return false; }

        tp.use();
        Shaders.uploadView(tp, camRight, camUp, camFwd, tanX, tanY, pixAng, pre, logC);
        Shaders.uploadSun(tp, sunDir[bi], lux[bi], sunAng[bi], kelvin[bi]);
        Shaders.uploadFrame(tp, m, cRel);
        boolean ready = g.ready;
        Shaders.uploadBody(tp, g.b, g.look, g.kind, ready ? g.cubeN : 1, ready && g.aux);
        tp.occluders(occ[bi], occN[bi]);
        tp.f1("uTime", now);
        tp.tex("uCube0", Shaders.UNIT_CUBE0, GL_TEXTURE_CUBE_MAP, ready ? g.cube0 : g.placeCube);
        tp.tex("uCube1", Shaders.UNIT_CUBE1, GL_TEXTURE_CUBE_MAP, ready && g.aux ? g.cube1 : dummyCube1);
        tp.tex("uRing", Shaders.UNIT_RING, GL_TEXTURE_2D, g.ringTex != 0 ? g.ringTex : dummyRing);
        tp.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_LESS);
        glDepthMask(true);
        glDisable(GL_BLEND);
        int drawn = 0;
        for (int k = 0; k < cnt; k++) {
            GpuTile gt = ownTiles[k];
            if (gt == null || (ancN > 0 && coveredByAncestor(sel.nodes[k], ancN))) continue;
            drawTile(tp, gt, T, cbf);
            drawn++;
        }
        for (int q = 0; q < ancN; q++) { drawTile(tp, ancTiles[q], T, cbf); drawn++; }
        glBindVertexArray(0);
        glDepthMask(false);
        trimTiles();
        terrainShownLast = drawn > 0;
        return drawn > 0;
    }

    // =================================================================================================================================================
    //  CUTAWAY (own tiny program: a body sliced open, one octant removed, concentric layers visible)
    // =================================================================================================================================================

    private static final String CUT_VS = """
            #version 330 core
            uniform vec4 uRect;
            out vec2 vNdc;
            void main() {
                vec2 p = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
                vNdc = mix(uRect.xy, uRect.zw, p);
                gl_Position = vec4(vNdc, 0.0, 1.0);
            }
            """;

    private static final String CUT_FS = """
            #version 330 core
            in vec2 vNdc;
            out vec4 fragColor;
            uniform vec3 uCamR;
            uniform vec3 uCamU;
            uniform vec3 uCamF;
            uniform vec2 uTanHalf;
            uniform float uPre;
            uniform vec3 uBUp;
            uniform float uBDist;
            uniform mat3 uM;
            uniform float uR;
            uniform vec3 uSunDir;
            uniform float uSunLux;
            uniform vec3 uSunCol;
            uniform samplerCube uCube0;
            uniform int uHasCube;
            uniform int uShellN;
            uniform vec4 uShell[8];

            bool sphereHit(vec3 o, vec3 d, float r, out float t) {
                float b = dot(o, d);
                float h = b * b - (dot(o, o) - r * r);
                t = 0.0;
                if (h < 0.0) return false;
                t = -b - sqrt(h);
                return t > 0.0;
            }
            bool inCut(vec3 p) { return p.x > 0.0 && p.y > 0.0 && p.z > 0.0; }
            vec3 lit(vec3 alb, vec3 nWorld) {
                float l = max(dot(nWorld, uSunDir), 0.0);
                return alb * uSunCol * uSunLux * (0.04 + 0.96 * l) / 3.14159265;
            }
            void main() {
                vec3 rd = normalize(uCamF + vNdc.x * uTanHalf.x * uCamR + vNdc.y * uTanHalf.y * uCamU);
                vec3 ro = uBUp * uBDist;
                vec3 ob = ro * uM;
                vec3 db = rd * uM;
                float best = 1.0e30;
                vec3 rad = vec3(0.0);
                float t;
                if (sphereHit(ob, db, uR, t)) {
                    vec3 p = ob + db * t;
                    if (!inCut(p)) {
                        vec3 dir = normalize(p);
                        vec3 alb = uShell[max(uShellN - 1, 0)].rgb;
                        if (uHasCube != 0) { alb = texture(uCube0, dir).rgb; alb = alb * alb; }
                        best = t;
                        rad = lit(alb, normalize(uM * dir));
                    }
                }
                for (int k = 0; k < 7; k++) {
                    if (k >= uShellN - 1) break;
                    if (sphereHit(ob, db, uShell[k].w, t) && t < best) {
                        vec3 p = ob + db * t;
                        if (inCut(p)) { best = t; rad = lit(uShell[k].rgb, normalize(uM * normalize(p))); }
                    }
                }
                for (int a = 0; a < 3; a++) {
                    float da = db[a];
                    if (abs(da) < 1.0e-9) continue;
                    float tp = -ob[a] / da;
                    if (tp <= 0.0 || tp >= best) continue;
                    vec3 p = ob + db * tp;
                    float l = length(p);
                    if (l > uR) continue;
                    bool ok = true;
                    for (int c = 0; c < 3; c++) { if (c != a && p[c] < 0.0) ok = false; }
                    if (!ok) continue;
                    int kk = max(uShellN - 1, 0);
                    for (int k = 7; k >= 0; k--) { if (k < uShellN && l <= uShell[k].w) kk = k; }
                    vec3 nb = vec3(0.0);
                    nb[a] = 1.0;
                    best = tp;
                    rad = lit(uShell[kk].rgb, normalize(uM * nb));
                }
                if (best > 1.0e29) { fragColor = vec4(0.0); return; }
                fragColor = vec4(min(rad * uPre, vec3(6.0e4)), 1.0);
            }
            """;

    private Shaders.Program cutawayProgram() {
        if (cutProg != null || cutFailed) return cutProg;
        try {
            cutProg = Shaders.Program.build("cutaway", CUT_VS, CUT_FS);
        } catch (Throwable t) {
            cutFailed = true;
            logOnce("cutaway", "the cutaway program failed to build: " + t);
        }
        return cutProg;
    }

    // =================================================================================================================================================
    //  RENDER
    // =================================================================================================================================================

    /** Effects whose flags change the program signature are switched off between bodies so sky, tone map and the rest keep one stable variant. */
    private void neutralFx() {
        if (fx.clouds.enabled()) fx.clouds.enabled(false);
        if (fx.aurora.enabled()) fx.aurora.enabled(false);
    }

    private void skyUniforms(Shaders.Program p) {
        Shaders.uploadView(p, camRight, camUp, camFwd, tanX, tanY, pixAng, pre, logC);
        p.m3("uGal", galMat);
        p.f1("uSkyGain", 1.0);
        fx.doppler.upload(p);
        fx.shift.upload(p);
        p.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
    }

    private void drawSky(double now) {
        glBindVertexArray(emptyVao);
        if (bhBlend < 1.0) {
            Shaders.Program s = programs.sky(fx);
            if (s == null) logOnce("nosky", "the sky program is missing, the sky is skipped");
            else { s.use(); skyUniforms(s); glDrawArrays(GL_TRIANGLES, 0, 3); }
        }
        if (bhBlend > 0.0) {
            fx.relativity.enabled(true);
            fx.disk.enabled(true);
            Shaders.Program bh = programs.blackHole(fx);
            if (bh == null) {
                logOnce("nobh", "the black hole program is missing, Sgr A* is skipped");
            } else {
                fx.relativity.mass(bhMassKg).position(rel[SGRA]).pixelAngle(pixAng);
                fx.disk.time(now);
                bh.use();
                skyUniforms(bh);
                fx.relativity.upload(bh);
                fx.disk.upload(bh);
                if (bhBlend < 1.0) {
                    glEnable(GL_BLEND);
                    glBlendColor(0f, 0f, 0f, (float) bhBlend);
                    glBlendFunc(GL_CONSTANT_ALPHA, GL_ONE_MINUS_CONSTANT_ALPHA);
                } else {
                    glDisable(GL_BLEND);
                }
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glDisable(GL_BLEND);
            }
            fx.relativity.enabled(false);
            fx.disk.enabled(false);
        }
    }

    private void drawPoints() {
        if (starCount <= 0 && pointCount <= 0) return;
        Shaders.Program sp = programs.stars;
        if (sp == null) { logOnce("nostars", "the star program is missing, stars are skipped"); return; }
        glEnable(GL_PROGRAM_POINT_SIZE);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE);
        sp.use();
        Shaders.uploadView(sp, camRight, camUp, camFwd, tanX, tanY, pixAng, pre, logC);
        sp.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        if (starCount > 0) {
            glBindVertexArray(starVao);
            glDrawArrays(GL_POINTS, 0, starCount);
        }
        if (pointCount > 0) {
            pointBuf.clear();
            pointBuf.put(pointArr, 0, pointCount * 5);
            pointBuf.flip();
            glBindBuffer(GL_ARRAY_BUFFER, pointVbo);
            glBufferSubData(GL_ARRAY_BUFFER, 0L, pointBuf);
            glBindVertexArray(pointVao);
            glDrawArrays(GL_POINTS, 0, pointCount);
        }
        glBindVertexArray(0);
        glDisable(GL_BLEND);
        glDisable(GL_PROGRAM_POINT_SIZE);
    }

    private boolean cloudDrawn, cloudDrawnLast;

    private void drawBodies(double now, boolean terrainDrawn) {
        cloudDrawn = false;
        int cnt = 0;
        for (int i = 0; i < n; i++) if (mode[i] == 2) order[cnt++] = i;
        for (int a = 1; a < cnt; a++) {                       // far to near
            int v = order[a], b = a - 1;
            while (b >= 0 && dist[order[b]] < dist[v]) { order[b + 1] = order[b]; b--; }
            order[b + 1] = v;
        }
        glEnable(GL_BLEND);
        glDepthMask(false);
        for (int k = 0; k < cnt; k++) {
            int i = order[k];
            try {
                drawBody(i, terrainDrawn && i == terrainIdx, terrainDrawn, now);
            } catch (Throwable t) {
                logOnce("body" + i + t, "drawing " + U.bodies[i].name + " failed: " + stack(t));
            }
        }
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glBindVertexArray(0);
        if (cloudDrawnLast && !cloudDrawn) fx.clouds.stopSound();
        cloudDrawnLast = cloudDrawn;
    }

    private void drawBody(int i, boolean isTerrainBody, boolean terrainDrawn, double now) {
        BodyGpu g = bodies[i];
        Universe.Body b = g.b;
        double[] cRel = {-rel[i][0], -rel[i][1], -rel[i][2]};
        double req = Shaders.equatorialRadius(b.r, b.flat);
        g.lastSeen = frame;
        boolean cut = i == cutawayTarget && g.stack.size() > 0 && cutawayProgram() != null;
        Shaders.Program p;
        if (cut) {
            p = cutProg;
        } else {
            Shaders.configureEffects(fx, b, g.look, Mrot[i], cRel, sunDir[i], lux[i], kelvin[i], now, pixAng);
            p = programs.body(fx);
        }
        if (p == null) { logOnce("nobody", "the body program is missing, bodies are skipped"); return; }

        if (isTerrainBody && TERRAIN_BODY_ADDITIVE) {
            glDisable(GL_DEPTH_TEST);
            glBlendFunc(GL_ONE, GL_ONE);
        } else {
            if (terrainDrawn && !cut && !isTerrainBody) { glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LESS); } else glDisable(GL_DEPTH_TEST);
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        }

        p.use();
        Shaders.uploadView(p, camRight, camUp, camFwd, tanX, tanY, pixAng, pre, logC);
        Shaders.uploadSun(p, sunDir[i], lux[i], sunAng[i], kelvin[i]);
        Shaders.uploadFrame(p, Mrot[i], cRel);
        boolean ready = g.ready;
        double[] r = rect[i];
        p.f4("uRect", r[0], r[1], r[2], r[3]);
        p.tex("uCube0", Shaders.UNIT_CUBE0, GL_TEXTURE_CUBE_MAP, ready ? g.cube0 : g.placeCube);
        if (cut) {
            p.f1("uR", req);
            p.i1("uHasCube", ready ? 1 : 0);
            int cntShell = g.stack.cutawayShells(cutShells, 8, req);
            p.i1("uShellN", cntShell);
            p.f4v("uShell", cutShells);
            if (cntShell == 0) return;
        } else {
            Shaders.uploadBody(p, b, g.look, g.kind, ready ? g.cubeN : 1, ready && g.aux);
            p.f1("uShellR", shellOf(i));
            p.occluders(occ[i], occN[i]);
            p.f1("uTime", now);
            p.i1("uTerrain", isTerrainBody ? 1 : 0);
            double rs = 2.0 * b.gm / (C * C);
            p.f1("uRsOverR", rs / req);
            p.f1("uRsOverD", rs / Math.max(dist[i], req));
            fx.doppler.upload(p);
            fx.shift.upload(p);
            if (fx.clouds.enabled()) { fx.clouds.upload(p); cloudDrawn = true; }
            if (fx.aurora.enabled()) fx.aurora.upload(p);
            p.tex("uCube1", Shaders.UNIT_CUBE1, GL_TEXTURE_CUBE_MAP, ready && g.aux ? g.cube1 : dummyCube1);
            p.tex("uRing", Shaders.UNIT_RING, GL_TEXTURE_2D, g.ringTex != 0 ? g.ringTex : dummyRing);
            p.tex("uDepth", Shaders.UNIT_DEPTH, GL_TEXTURE_2D, depthCopyTex);
            p.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        }
        glBindVertexArray(emptyVao);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glCheck("body " + b.name);
    }

    private void drawOverlay() {
        if (!fx.flames.enabled()) return;
        Shaders.Program o = programs.overlay(fx);
        if (o == null) { logOnce("nooverlay", "the overlay program is missing, flames are skipped"); return; }
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        o.use();
        Shaders.uploadView(o, camRight, camUp, camFwd, tanX, tanY, pixAng, pre, logC);
        o.i1("uHasDepth", 1);
        o.tex("uDepth", Shaders.UNIT_DEPTH, GL_TEXTURE_2D, depthCopyTex);
        o.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        fx.flames.upload(o);
        fx.doppler.upload(o);
        glBindVertexArray(emptyVao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glDisable(GL_BLEND);
    }

    /** Compiles one program variant per frame for the first frames so a hitch does not wait for the first sight of each planet. */
    private void warmup(double now) {
        int[] list = {EARTH, JUPITER, MARS, VENUS, TITAN, SATURN, MOON};
        while (warm < list.length) {
            int i = list[warm++];
            if (i < 0 || i >= n) continue;
            BodyGpu g = bodies[i];
            double[] c = {0.0, 0.0, 3.0 * g.b.r};
            Shaders.configureEffects(fx, g.b, g.look, Mrot[i], c, sunDir[i], lux[i], kelvin[i], now, pixAng);
            programs.body(fx);
            neutralFx();
            return;
        }
    }

    public void render(Camera cam, double simT, double now, double dt, double fov, float comp) {
        if (!inited || programs == null || sceneFbo == 0 || cam == null) { clearOnly(); return; }
        try {
            renderImpl(cam, simT, now, dt, fov, comp);
        } catch (Throwable t) {
            logOnce("render" + t, "render failed: " + stack(t));
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, W, H);
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_SCISSOR_TEST);
        glDepthMask(true);
        glActiveTexture(GL_TEXTURE0);
        glBindVertexArray(0);
    }

    private void clearOnly() {
        try { glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, W, H); glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT); } catch (Throwable ignored) { }
    }

    private void renderImpl(Camera cam, double simT, double now, double dt, double fov, float comp) {
        frame++;
        fovY = Math.toRadians(clamp(fov, 0.01, 170.0));
        tanY = Math.tan(0.5 * fovY);
        aspect = (double) sw / sh;
        tanX = tanY * aspect;
        pixAng = 2.0 * tanY / sh;
        logC = Shaders.logDepthCoef(FAR_M);
        lastFocus = cam.ref;
        updateState(cam, simT);

        // GL housekeeping with budgets (never more than a slice of work per frame)
        pollRings();
        uploadTiles();
        bakeStep();
        updateStars();
        buildPointsAndGlare();
        updateExposure(dt, now, comp);
        glCheck("update");

        // d. HDR scene
        glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo);
        glViewport(0, 0, sw, sh);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_BLEND);
        glDisable(GL_CULL_FACE);
        glDepthMask(true);
        glClearColor(0f, 0f, 0f, 0f);
        glClearDepth(1.0);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        glDisable(GL_DEPTH_TEST);
        glDepthMask(false);
        neutralFx();
        drawSky(now);
        glCheck("sky");

        // e. points
        drawPoints();
        glCheck("points");

        // f. terrain, then the depth copy the body shaders sample
        boolean terrainDrawn = false;
        if (terrainIdx >= 0) {
            try { terrainDrawn = terrainPass(terrainIdx, now); }
            catch (Throwable t) { logOnce("terrain" + t, "terrain pass failed: " + stack(t)); glDepthMask(false); }
        }
        glCheck("terrain");
        if (terrainDrawn || fx.flames.enabled()) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, sceneFbo);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, depthCopyFbo);
            glBlitFramebuffer(0, 0, sw, sh, 0, 0, sw, sh, GL_DEPTH_BUFFER_BIT, GL_NEAREST);
            glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo);
        }

        // g. bodies far to near, h. overlay
        if (warm < 8 && frame > 2) warmup(now);
        drawBodies(now, terrainDrawn);
        neutralFx();
        drawOverlay();
        glCheck("bodies");

        // i. post
        int finalTex = motionBlurPass();
        boolean bloom = bloomPass(finalTex);
        luminancePass(bloom && bloomTex.length >= 3 ? bloomTex[2] : finalTex);
        tonePass(finalTex, bloom);
        glCheck("post");

        System.arraycopy(camRight, 0, prevRight, 0, 3);
        System.arraycopy(camUp, 0, prevUp, 0, 3);
        System.arraycopy(camFwd, 0, prevFwd, 0, 3);
        prevValid = true;
    }

    // =================================================================================================================================================
    //  POST: motion blur (rotation reprojection), bloom, log-luminance (PBO, one frame late), tone map
    // =================================================================================================================================================

    private static double[] mul4(double[] a, double[] b) {
        double[] c = new double[16];
        for (int r = 0; r < 4; r++)
            for (int k = 0; k < 4; k++) {
                double s = 0.0;
                for (int j = 0; j < 4; j++) s += a[r * 4 + j] * b[j * 4 + k];
                c[r * 4 + k] = s;
            }
        return c;
    }

    /** Current NDC (with the depth of an infinite far plane) -> previous NDC, column-major. Depth is "at infinity", so only the camera rotation counts. */
    private float[] reprojection() {
        double n2 = 2.0 * MB_NEAR;
        double[] pinv = {tanX, 0, 0, 0, 0, tanY, 0, 0, 0, 0, 0, 1, 0, 0, -1.0 / n2, 1.0 / n2};
        double[] rot = new double[16];
        double[][] pa = {prevRight, prevUp, prevFwd}, ca = {camRight, camUp, camFwd};
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) rot[i * 4 + j] = dot(pa[i], ca[j]);
        rot[15] = 1.0;
        double[] pprev = {1.0 / tanX, 0, 0, 0, 0, 1.0 / tanY, 0, 0, 0, 0, 1, -n2, 0, 0, 1, 0};
        double[] m = mul4(pprev, mul4(rot, pinv));
        float[] out = new float[16];
        for (int r = 0; r < 4; r++) for (int c = 0; c < 4; c++) out[c * 4 + r] = (float) m[r * 4 + c];
        return out;
    }

    private int motionBlurPass() {
        if (!fx.motionBlur.enabled() || !prevValid) return sceneTex;
        double d = Math.max(len(sub(camRight, prevRight)), Math.max(len(sub(camUp, prevUp)), len(sub(camFwd, prevFwd))));
        if (d / pixAng < 0.4) return sceneTex;
        Shaders.Program mb = programs.motionBlur(fx);
        if (mb == null) { logOnce("nomb", "the motion blur program is missing, motion blur is skipped"); return sceneTex; }
        fx.motionBlur.viewport(sw, sh).depthRange(MB_NEAR, 0.0).frame((int) (frame & 0x7fffffff)).useVelocityTexture(false).reprojection(reprojection());
        glBindFramebuffer(GL_FRAMEBUFFER, mbFbo);
        glViewport(0, 0, sw, sh);
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        mb.use();
        mb.tex("uMbColor", Shaders.UNIT_SCENE, GL_TEXTURE_2D, sceneTex);
        mb.tex("uMbDepth", Shaders.UNIT_EXTRA, GL_TEXTURE_2D, farDepthTex);
        mb.tex("uMbVelocity", Shaders.UNIT_BLOOM, GL_TEXTURE_2D, dummy2d);
        mb.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        fx.motionBlur.upload(mb);
        glBindVertexArray(emptyVao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        return mbTex;
    }

    private boolean bloomPass(int src) {
        Shaders.Program dn = programs.down, up = programs.up;
        int nb = bloomTex.length;
        if (dn == null || up == null || nb == 0) return false;
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glBindVertexArray(emptyVao);
        dn.use();
        for (int i = 0; i < nb; i++) {
            glBindFramebuffer(GL_FRAMEBUFFER, bloomFbo[i]);
            glViewport(0, 0, bloomW[i], bloomH[i]);
            dn.tex("uSrc", Shaders.UNIT_BLOOM, GL_TEXTURE_2D, i == 0 ? src : bloomTex[i - 1]);
            dn.f2("uTexel", 1.0 / (i == 0 ? sw : bloomW[i - 1]), 1.0 / (i == 0 ? sh : bloomH[i - 1]));
            dn.i1("uFirst", i == 0 ? 1 : 0);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
        up.use();
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE);
        for (int i = nb - 2; i >= 0; i--) {
            glBindFramebuffer(GL_FRAMEBUFFER, bloomFbo[i]);
            glViewport(0, 0, bloomW[i], bloomH[i]);
            up.tex("uSrc", Shaders.UNIT_BLOOM, GL_TEXTURE_2D, bloomTex[i + 1]);
            up.f2("uTexel", 1.0 / bloomW[i + 1], 1.0 / bloomH[i + 1]);
            up.f1("uRadius", 1.0);
            up.f1("uWeight", 1.0);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
        glDisable(GL_BLEND);
        return true;
    }

    /** Centre-weighted log-luminance of the frame: 64 x 64 render of the middle half, mips to 1 x 1, read back through a PBO one frame late. */
    private void luminancePass(int src) {
        Shaders.Program lp = programs.lum;
        if (lp == null) { logOnce("nolum", "the luminance program is missing, exposure keeps its last measurement"); return; }
        glBindFramebuffer(GL_FRAMEBUFFER, lumFbo);
        glViewport(-LUM_SIZE / 2, -LUM_SIZE / 2, LUM_SIZE * 2, LUM_SIZE * 2);
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        lp.use();
        lp.tex("uSrc", Shaders.UNIT_BLOOM, GL_TEXTURE_2D, src);
        lp.f1("uPre", pre);
        lp.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        glBindVertexArray(emptyVao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindTexture(GL_TEXTURE_2D, lumTex);
        glGenerateMipmap(GL_TEXTURE_2D);

        int prev = 1 - lumPboCur;
        if (lumPboFilled[prev]) {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, lumPbo[prev]);
            lumRead.clear();
            glGetBufferSubData(GL_PIXEL_PACK_BUFFER, 0L, lumRead);
            float v = lumRead.get(0);
            if (!Float.isNaN(v) && !Float.isInfinite(v)) measuredLum = Math.exp(clamp(v, -14.0, 22.0));
        }
        glBindFramebuffer(GL_READ_FRAMEBUFFER, lumReadFbo);
        glReadBuffer(GL_COLOR_ATTACHMENT0);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, lumPbo[lumPboCur]);
        glReadPixels(0, 0, 1, 1, GL_RED, GL_FLOAT, 0L);
        lumPboFilled[lumPboCur] = true;
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
        lumPboCur = prev;
    }

    private void tonePass(int finalTex, boolean bloom) {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, W, H);
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        Shaders.Program tp = programs.tone(fx);
        if (tp == null) {
            logOnce("notone", "the tone program is missing, the frame cannot be shown");
            glClearColor(0f, 0f, 0f, 1f);
            glClear(GL_COLOR_BUFFER_BIT);
            return;
        }
        tp.use();
        tp.tex("uScene", Shaders.UNIT_SCENE, GL_TEXTURE_2D, finalTex);
        tp.tex("uBloom", Shaders.UNIT_BLOOM, GL_TEXTURE_2D, bloom ? bloomTex[0] : dummy2d);
        tp.tex("uBlackbodyLut", Shaders.UNIT_BLACKBODY, GL_TEXTURE_2D, lutTex);
        tp.f1("uPre", pre);
        tp.f1("uBloomK", bloom ? BLOOM_K : 0.0);
        fx.exposure.upload(tp);
        glBindVertexArray(emptyVao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glActiveTexture(GL_TEXTURE0);
    }
}
