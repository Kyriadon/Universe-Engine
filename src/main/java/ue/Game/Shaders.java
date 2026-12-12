package ue.Game;

import static org.lwjgl.opengl.GL33.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import ue.Env;
import ue.Game.Solar.Universe;

/*
 * ============================================================================================================
 *  SHADERS  (global, lives directly under Game/, next to Effects.java and Renderer.java)
 * ============================================================================================================
 *  Every GLSL program of the engine, the Program wrapper that compiles them, and the per-body Look that carries the
 *  custom controls (cloud saturation / volume / density / thickness, ocean colour, lights, atmosphere, ...).
 *  Written the way SpaceEngine does planets, as far as its public developer posts and manual describe it:
 *    - every planet is six quadtrees (one per cube face); a node splits when its texture would be stretched on screen;
 *      each node has its own tile (heights, normals, albedo) and its own mesh; deeper levels than the real data are
 *      "virtual" (colour and micro detail only);   - textures are cubemaps (the planet-wide base is a 2:1 map, tiles come
 *      from cubemap faces with a border so there are no gaps or seams);   - the atmosphere is scattering, eclipses are analytic.
 *
 *  SECTIONS
 *    1. Imports and these comments.
 *    2. What the other files call: Program (implements Effects.Uniforms), Programs (every program, with fallbacks), Look,
 *       helpers (units, projection constants, shell radius) and the GLSL library every program shares (colour, cube and
 *       equirect mapping, noise, stable ray / ellipsoid maths, phase functions).
 *    3. TEXTURE MAPPING: seam-free equirect sampling, bicubic magnification, the water-mask refinement, the cloud map that
 *       drives Effects.Clouds (so the volume is the texture seen from far away, and the volume appears only when you
 *       get close), city lights, ocean, giant-planet detail synthesis, micro detail below one texel.
 *    4. BAKED CUBEMAPS, RAY TRACING AND RAY MARCHING: bake program (six faces, MRT, GLSL only; Renderer allocates the
 *       cubemaps, framebuffers, mipmaps, caches), seamless cubemap sampling, the analytic ellipsoid ray trace, the
 *       ray-marched atmosphere, rings, eclipses, and the quadtree terrain tile program (log depth, skirts, slope /
 *       water / snow blending, bump from the cubemap relief).
 *    5. EFFECT SHADERS ON BODIES: the body pass that applies Clouds, Aurora, Doppler, Shift to planets, moons, stars and
 *       (through FS_BH) black holes and their discs; sky, stars, bloom, adaptation, tone map (Effects.Exposure),
 *       motion blur and the HUD quad.
 *
 *  FRAMES AND UNITS (identical to Universe.java)
 *    World = ecliptic J2000, metres. Body-fixed: +z = rotation pole, dir = (cos lat cos lon, cos lat sin lon, sin lat),
 *    texture u = lon / 2pi + 0.5, v = 0.5 - lat / pi. uM = body-fixed -> world (Universe.rotMat, row-major, upload with
 *    Program.m3). Radiance is cd/m^2 times uPre (pre-exposure, so a half-float target holds 1e-4 .. 6e4 around the eye's
 *    adaptation); tone map divides it out again. Illuminance (uSunLux) is in lux (Earth 1.27e5).
 *
 *  GL 3.3 core only: no compute shaders, no SSBO, no textureQueryLod. Cubemaps need GL_TEXTURE_CUBE_MAP_SEAMLESS.
 *
 *  HONEST NOTES
 *    - Written without compiling or running anything. GLSL especially is unverified until your first run. Programs.build
 *      logs every compile error to Env.logFile() and falls back (effects off, then a plain variant) instead of going black.
 *    - A Java string constant may not exceed 64 KB, so each GLSL section is its own constant and they are joined at run time.
 *    - Detail can never exceed the source: Earth is 8192 wide (4.9 km per texel), Jupiter 4096 (107 km per texel). Below that
 *      the shaders synthesise detail (noise, advected swirls), they do not recover it.
 *    - Aurora and Clouds are configured and placed together by Shaders.configureEffects (Look carries their per-body values).
 *    - Terrain tiles are drawn in the observer's frame, so special-relativistic aberration is only applied to ray-traced passes;
 *      Renderer should draw the analytic body (uTerrain = 0) in relativistic mode.
 * ============================================================================================================
 */
public final class Shaders {
    private Shaders() { }

    // ============================================================================================================
    //  2. WHAT THE OTHER FILES CALL
    // ============================================================================================================

    /** Terrain.Profile kinds (Universe.java), used for uKind. */
    public static final int K_NONE = 0, K_AIRLESS = 1, K_EARTH = 2, K_MARS = 3, K_VENUS = 4, K_ICE = 5, K_GIANT = 6;
    /** Universe.Body.type, used for uType. */
    public static final int T_AIRLESS = 0, T_ATMOSPHERE = 1, T_GAS = 2, T_STAR = 3, T_BLACK_HOLE = 4;
    /** Number of eclipse occluders the body program accepts. */
    public static final int MAX_OCCLUDERS = 6;
    /** Texture units the shaders expect (Renderer binds these, then calls Program.tex). */
    public static final int UNIT_CUBE0 = 0, UNIT_CUBE1 = 1, UNIT_RING = 2, UNIT_DEPTH = 3, UNIT_BLACKBODY = 4, UNIT_HUD = 5, UNIT_SCENE = 6, UNIT_BLOOM = 7,
            UNIT_SRC0 = 8, UNIT_SRC1 = 9, UNIT_SRC2 = 10, UNIT_SRC3 = 11, UNIT_SRC4 = 12, UNIT_EXTRA = 13;

    private static void log(String s) {
        System.err.println(s);
        try {
            Files.write(Env.logFile(), (Instant.now() + "  " + s + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ignored) { }
    }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }

    /** Joins GLSL pieces at run time (a compile-time + of big constants would overflow the 64 KB constant limit). */
    static String join(String... parts) {
        StringBuilder s = new StringBuilder();
        for (String p : parts) s.append(p).append('\n');
        return s.toString();
    }

    // ---- units and constants ----------------------------------------------------------------------------------

    /** Illuminance in lux of a star of apparent magnitude m (0 mag = 2.54e-6 lx). */
    public static double luxFromMagnitude(double m) { return 2.54e-6 * Math.pow(10.0, -0.4 * m); }
    /** Illuminance in lux of a star of luminosity watts at distance metres (about 93 lm/W for sunlight). */
    public static double luxFromLuminosity(double watts, double distanceM) { return watts * 93.0 / (4.0 * Math.PI * distanceM * distanceM); }
    /** Equatorial radius from the mean radius and the flattening f = (a - c) / a, the convention of Universe.Terrain (R = a (1 - f/3)). */
    public static double equatorialRadius(double meanRadius, double flat) { return flat > 0.0 ? meanRadius / (1.0 - flat / 3.0) : meanRadius; }
    /** Colour of a star's light with luminance 1 (what uSunCol wants). */
    public static double[] sunColor(double kelvin) {
        double[] c = Effects.Spectrum.blackbodyRgb(clamp(kelvin, 1000.0, 40000.0));
        double l = Math.max(1e-30, 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]);
        return new double[]{c[0] / l, c[1] / l, c[2] / l};
    }
    /** Coefficient for the logarithmic depth buffer: uLogC = 2 / log2(far + 1). Same value for the terrain pass and the body pass. */
    public static double logDepthCoef(double farMetres) { return 2.0 / (Math.log(farMetres + 1.0) / Math.log(2.0)); }
    /** Angle of one texel at the centre of a cube face. */
    public static double texelAngle(int faceSize) { return 0.5 * Math.PI / Math.max(1, faceSize); }
    /**
     * Face size for an equirectangular source map.
     *
     * sourceResolution is the map's effective equirectangular width:
     * min(width, 2 * height). At the centre of a cube face, one texel spans
     * approximately 2 / faceSize radians; an equirectangular texel spans
     * approximately 2 * PI / sourceResolution radians. Round the required
     * size UP to a power of two so the cubemap does not undersample the source.
     *
     * Focused bodies may use the full source-driven size. Other bodies retain
     * a smaller preview bake, which is upgraded when they become the focus.
     * maxTexture is the actual GL_MAX_CUBE_MAP_TEXTURE_SIZE reported by the GPU.
     */
    public static int faceSize(int kind, boolean focus, int maxTexture, int sourceResolution) {
        int baseline = focus ? 2048 : 1024;
        int fromSource = sourceResolution > 0
                ? nextPowerOfTwo(sourceResolution / Math.PI)
                : baseline;
        int wanted = focus
                ? Math.max(baseline, fromSource)
                : Math.max(baseline, Math.min(2048, fromSource));
        return Math.max(1, Math.min(wanted, Math.max(1, maxTexture)));
    }

    private static int nextPowerOfTwo(double value) {
        if (!Double.isFinite(value) || value <= 256.0) return 256;
        long target = (long) Math.ceil(value);
        long power = 256;
        while (power < target && power < (1L << 30)) power <<= 1;
        return (int) Math.min(power, Integer.MAX_VALUE);
    }
    /** Radius in metres of the sphere that contains everything the body program can draw: atmosphere, cloud top, aurora (460 km), rings. */
    public static double shellRadius(Universe.Body b, Look l) {
        double mean = b.r;
        double eq = equatorialRadius(b.r, b.flat);
        double top = Math.max(b.atmH, l.atmosphereHeight);
        top = Math.max(top, (l.cloudBaseKm + l.cloudThicknessKm) * 1e3);
        if (l.aurora) top = Math.max(top, 460e3);
        double r = Math.max(eq, mean) + top;
        return Math.max(r * 1.02, b.ringOut);
    }

    // ============================================================================================================
    //  PROGRAM: compile, link, uniforms (implements Effects.Uniforms, so Effects.X.upload(program) works)
    // ============================================================================================================

    public static final class Program implements Effects.Uniforms {
        public final String name;
        public final int id;
        private final Map<String, Integer> locs = new HashMap<>();

        private Program(String name, int id) { this.name = name; this.id = id; }

        private static int compile(int type, String src, String what) {
            int s = glCreateShader(type);
            glShaderSource(s, src);
            glCompileShader(s);
            if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) {
                String msg = glGetShaderInfoLog(s);
                glDeleteShader(s);
                throw new RuntimeException(what + " shader failed:\n" + msg);
            }
            return s;
        }

        /** Compiles and links, or throws RuntimeException with the info log. Must run on the GL thread. */
        public static Program link(String name, String vs, String fs) {
            int v = compile(GL_VERTEX_SHADER, vs, name + " vertex");
            int f;
            try { f = compile(GL_FRAGMENT_SHADER, fs, name + " fragment"); } catch (RuntimeException e) { glDeleteShader(v); throw e; }
            int p = glCreateProgram();
            glAttachShader(p, v);
            glAttachShader(p, f);
            glLinkProgram(p);
            glDeleteShader(v);
            glDeleteShader(f);
            if (glGetProgrami(p, GL_LINK_STATUS) == 0) {
                String msg = glGetProgramInfoLog(p);
                glDeleteProgram(p);
                throw new RuntimeException(name + " link failed:\n" + msg);
            }
            return new Program(name, p);
        }

        /** Tries each fragment source in order and returns the first that builds; null (and a log entry) if none does. */
        public static Program build(String name, String vs, String... fragmentCandidates) {
            for (int i = 0; i < fragmentCandidates.length; i++) {
                try {
                    Program p = link(name, vs, fragmentCandidates[i]);
                    if (i > 0) log("Shaders: " + name + " is running its fallback variant " + i + " (see the errors above).");
                    return p;
                } catch (RuntimeException e) {
                    log("Shaders: " + e.getMessage());
                }
            }
            log("Shaders: " + name + " could not be built at all.");
            return null;
        }

        public void use() { glUseProgram(id); }
        public void delete() { glDeleteProgram(id); }

        private int loc(String n) {
            Integer c = locs.get(n);
            if (c == null) { c = glGetUniformLocation(id, n); locs.put(n, c); }
            return c;
        }

        @Override public void f1(String n, double v) { int l = loc(n); if (l >= 0) glUniform1f(l, (float) v); }
        @Override public void f2(String n, double x, double y) { int l = loc(n); if (l >= 0) glUniform2f(l, (float) x, (float) y); }
        @Override public void f3(String n, double x, double y, double z) { int l = loc(n); if (l >= 0) glUniform3f(l, (float) x, (float) y, (float) z); }
        @Override public void f4(String n, double x, double y, double z, double w) { int l = loc(n); if (l >= 0) glUniform4f(l, (float) x, (float) y, (float) z, (float) w); }
        @Override public void i1(String n, int v) { int l = loc(n); if (l >= 0) glUniform1i(l, v); }
        @Override public void f4v(String n, float[] v) { int l = loc(n); if (l >= 0 && v != null && v.length >= 4) glUniform4fv(l, v); }
        @Override public void m4(String n, float[] m) { int l = loc(n); if (l >= 0 && m != null && m.length >= 16) glUniformMatrix4fv(l, false, m); }

        public void f3(String n, double[] v) { f3(n, v[0], v[1], v[2]); }
        /** 3x3 matrix given row-major in doubles (Universe.rotMat). */
        public void m3(String n, double[] rowMajor) {
            int l = loc(n);
            if (l < 0 || rowMajor == null || rowMajor.length < 9) return;
            float[] f = new float[9];
            for (int i = 0; i < 9; i++) f[i] = (float) rowMajor[i];
            glUniformMatrix3fv(l, true, f);
        }
        /** Points a sampler uniform at a texture unit and binds the texture there. */
        public void tex(String sampler, int unit, int target, int texture) {
            glActiveTexture(GL_TEXTURE0 + unit);
            glBindTexture(target, texture);
            i1(sampler, unit);
        }
        /** Occluders for eclipses: xyz relative to the body centre in world metres, w radius. At most MAX_OCCLUDERS. */
        public void occluders(double[][] xyzr, int count) {
            int n = Math.max(0, Math.min(MAX_OCCLUDERS, count));
            float[] a = new float[MAX_OCCLUDERS * 4];
            for (int i = 0; i < n; i++) for (int k = 0; k < 4; k++) a[i * 4 + k] = (float) xyzr[i][k];
            int l = loc("uOcc");
            if (l >= 0) glUniform4fv(l, a);
            i1("uOccN", n);
        }
    }

    // ============================================================================================================
    //  GLSL LIBRARY: colour, cube and equirect mapping, noise, stable ray maths, phase functions (prefix ue)
    //  Goes after Effects.common(), so saturate, sq, luminance, hash12, hash13, ign, vnoise, fbm3, bbRgb, PI, TAU exist.
    // ============================================================================================================

    static final String LIB = """
        // ---- colour -------------------------------------------------------------------------------------------
        vec3 ueSrgbToLinear(vec3 c) {
            return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
        }
        vec3 ueLinearToSrgb(vec3 c) {
            c = clamp(c, 0.0, 1.0);
            return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
        }

        // ---- GL cube map faces: direction of the texel (s, t in -1..1, t grows down the image), exactly as GL samples them --------
        vec3 ueGlFaceDir(int face, vec2 sc) {
            if (face == 0) return normalize(vec3(1.0, -sc.y, -sc.x));
            if (face == 1) return normalize(vec3(-1.0, -sc.y, sc.x));
            if (face == 2) return normalize(vec3(sc.x, 1.0, sc.y));
            if (face == 3) return normalize(vec3(sc.x, -1.0, -sc.y));
            if (face == 4) return normalize(vec3(sc.x, -sc.y, 1.0));
            return normalize(vec3(-sc.x, -sc.y, -1.0));
        }

        // ---- equirect maps (+z pole): u = lon / 2pi + 0.5, v = 0.5 - lat / pi ----------------------------------------------
        vec2 ueEqUv(vec3 d) {
            return vec2(atan(d.y, d.x) * (1.0 / TAU) + 0.5, 0.5 - asin(clamp(d.z, -1.0, 1.0)) * (1.0 / PI));
        }
        vec3 ueEqDir(vec2 uv) {
            float lon = (uv.x - 0.5) * TAU;
            float lat = (0.5 - uv.y) * PI;
            float c = cos(lat);
            return vec3(c * cos(lon), c * sin(lon), sin(lat));
        }

        // Catmull-Rom through nine bilinear taps: sharp magnification (plain bilinear looks like soft diamonds when zoomed in)
        vec4 ueCatmull(sampler2D tex, vec2 uv, vec2 texSize) {
            vec2 samplePos = uv * texSize;
            vec2 p1 = floor(samplePos - 0.5) + 0.5;
            vec2 f = samplePos - p1;
            vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
            vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
            vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
            vec2 w3 = f * f * (-0.5 + 0.5 * f);
            vec2 w12 = w1 + w2;
            vec2 o12 = w2 / w12;
            vec2 t0 = (p1 - 1.0) / texSize;
            vec2 t3 = (p1 + 2.0) / texSize;
            vec2 t12 = (p1 + o12) / texSize;
            vec4 r = vec4(0.0);
            r += textureLod(tex, vec2(t0.x, t0.y), 0.0) * (w0.x * w0.y);
            r += textureLod(tex, vec2(t12.x, t0.y), 0.0) * (w12.x * w0.y);
            r += textureLod(tex, vec2(t3.x, t0.y), 0.0) * (w3.x * w0.y);
            r += textureLod(tex, vec2(t0.x, t12.y), 0.0) * (w0.x * w12.y);
            r += textureLod(tex, vec2(t12.x, t12.y), 0.0) * (w12.x * w12.y);
            r += textureLod(tex, vec2(t3.x, t12.y), 0.0) * (w3.x * w12.y);
            r += textureLod(tex, vec2(t0.x, t3.y), 0.0) * (w0.x * w3.y);
            r += textureLod(tex, vec2(t12.x, t3.y), 0.0) * (w12.x * w3.y);
            r += textureLod(tex, vec2(t3.x, t3.y), 0.0) * (w3.x * w3.y);
            return r;
        }

        // Seam-free filtered lookup of an equirect map by direction. The derivatives of u jump by one across the lon = +-pi seam,
        // which would pick the smallest mip and draw a line; they are wrapped here. Magnified texels use Catmull-Rom.
        // Needs derivatives, so call it in uniform control flow (the bake does).
        vec4 ueTexEq(sampler2D t, vec2 texSize, vec3 d) {
            vec2 uv = ueEqUv(d);
            vec2 dx = dFdx(uv);
            vec2 dy = dFdy(uv);
            dx.x -= floor(dx.x + 0.5);
            dy.x -= floor(dy.x + 0.5);
            float mag = max(length(dx * texSize), length(dy * texSize));
            vec4 tri = textureGrad(t, uv, dx, dy);
            vec4 cub = max(ueCatmull(t, uv, texSize), vec4(0.0));
            return mix(cub, tri, smoothstep(0.7, 1.0, mag));
        }

        // ---- noise ---------------------------------------------------------------------------------------------
        vec3 ueGrad(vec3 i) {
            float a = hash13(i) * TAU;
            float z = hash13(i + vec3(17.3, 5.1, 9.7)) * 2.0 - 1.0;
            float r = sqrt(max(1.0 - z * z, 0.0));
            return vec3(r * cos(a), r * sin(a), z);
        }
        // gradient (Perlin) noise, about -1 to 1
        float uePerlin(vec3 p) {
            vec3 i = floor(p);
            vec3 f = fract(p);
            vec3 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            float a = dot(ueGrad(i), f);
            float b = dot(ueGrad(i + vec3(1.0, 0.0, 0.0)), f - vec3(1.0, 0.0, 0.0));
            float c = dot(ueGrad(i + vec3(0.0, 1.0, 0.0)), f - vec3(0.0, 1.0, 0.0));
            float d = dot(ueGrad(i + vec3(1.0, 1.0, 0.0)), f - vec3(1.0, 1.0, 0.0));
            float e = dot(ueGrad(i + vec3(0.0, 0.0, 1.0)), f - vec3(0.0, 0.0, 1.0));
            float g = dot(ueGrad(i + vec3(1.0, 0.0, 1.0)), f - vec3(1.0, 0.0, 1.0));
            float h = dot(ueGrad(i + vec3(0.0, 1.0, 1.0)), f - vec3(0.0, 1.0, 1.0));
            float k = dot(ueGrad(i + vec3(1.0, 1.0, 1.0)), f - vec3(1.0, 1.0, 1.0));
            return 1.15 * mix(mix(mix(a, b, u.x), mix(c, d, u.x), u.y), mix(mix(e, g, u.x), mix(h, k, u.x), u.y), u.z);
        }
        float ueFbm(vec3 p, int oct) {
            float s = 0.0;
            float a = 0.5;
            float n = 0.0;
            for (int i = 0; i < 8; ++i) {
                if (i >= oct) break;
                s += a * uePerlin(p);
                n += a;
                p = p * 2.03 + vec3(11.7, 3.1, 7.9);
                a *= 0.5;
            }
            return s / max(n, 1e-4);
        }
        float ueRidged(vec3 p, int oct) {
            float s = 0.0;
            float a = 0.5;
            float n = 0.0;
            for (int i = 0; i < 8; ++i) {
                if (i >= oct) break;
                float r = 1.0 - abs(uePerlin(p));
                s += a * r * r;
                n += a;
                p = p * 2.07 + vec3(5.3, 9.1, 2.7);
                a *= 0.5;
            }
            return s / max(n, 1e-4);
        }
        // value noise that repeats every 'period' lattice cells (period divides 4096 m of the micro-detail grid), 0 to 1
        float ueVnoiseP(vec3 p, float period) {
            vec3 i = floor(p);
            vec3 f = fract(p);
            vec3 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            vec3 i0 = mod(i, period);
            vec3 i1 = mod(i + 1.0, period);
            float a = hash13(vec3(i0.x, i0.y, i0.z));
            float b = hash13(vec3(i1.x, i0.y, i0.z));
            float c = hash13(vec3(i0.x, i1.y, i0.z));
            float d = hash13(vec3(i1.x, i1.y, i0.z));
            float e = hash13(vec3(i0.x, i0.y, i1.z));
            float g = hash13(vec3(i1.x, i0.y, i1.z));
            float h = hash13(vec3(i0.x, i1.y, i1.z));
            float k = hash13(vec3(i1.x, i1.y, i1.z));
            return mix(mix(mix(a, b, u.x), mix(c, d, u.x), u.y), mix(mix(e, g, u.x), mix(h, k, u.x), u.y), u.z);
        }

        // ---- ray maths (stable: no cancellation when the camera is millions of km away) ----------------------------------
        bool ueSphere(vec3 oc, vec3 rd, float r, out float t0, out float t1) {
            float b = dot(oc, rd);
            vec3 cr = cross(oc, rd);
            float d2 = r * r - dot(cr, cr);
            if (d2 < 0.0) { t0 = -1.0; t1 = -1.0; return false; }
            float s = sqrt(d2);
            t0 = -b - s;
            t1 = -b + s;
            return true;
        }
        // oblate ellipsoid in the body-fixed frame: equatorial radius R, flattening f along z. oc and rd are body-fixed, rd unit.
        bool ueEllipsoid(vec3 oc, vec3 rd, float R, float f, out float t0, out float t1) {
            float k = 1.0 / max(1.0 - f, 0.05);
            vec3 o = vec3(oc.xy, oc.z * k);
            vec3 d = vec3(rd.xy, rd.z * k);
            float a = dot(d, d);
            float b = dot(o, d);
            vec3 cr = cross(o, d);
            float disc = a * R * R - dot(cr, cr);
            if (disc < 0.0) { t0 = -1.0; t1 = -1.0; return false; }
            float s = sqrt(disc);
            t0 = (-b - s) / a;
            t1 = (-b + s) / a;
            return true;
        }
        vec3 ueEllNormal(vec3 pB, float f) {
            float k = 1.0 / max(1.0 - f, 0.05);
            return normalize(vec3(pB.xy, pB.z * k * k));
        }

        // ---- scattering phase functions ----------------------------------------------------------------------------
        float ueHG(float c, float g) {
            float g2 = g * g;
            return (1.0 - g2) / (12.566370614 * pow(max(1.0 + g2 - 2.0 * g * c, 1e-4), 1.5));
        }
        float ueRayleighPhase(float c) { return 0.0596831 * (1.0 + c * c); }

        // fraction of a disc of radius rs (the sun) covered by a disc of radius ro whose centre is d away (all angles)
        float ueCircleOverlap(float rs, float ro, float d) {
            if (d >= rs + ro) return 0.0;
            if (d <= abs(ro - rs)) return ro >= rs ? 1.0 : (ro * ro) / (rs * rs);
            float a0 = rs * rs * acos(clamp((d * d + rs * rs - ro * ro) / (2.0 * d * rs), -1.0, 1.0));
            float a1 = ro * ro * acos(clamp((d * d + ro * ro - rs * rs) / (2.0 * d * ro), -1.0, 1.0));
            float tri = 0.5 * sqrt(max((-d + rs + ro) * (d + rs - ro) * (d - rs + ro) * (d + rs + ro), 0.0));
            return clamp((a0 + a1 - tri) / (PI * rs * rs), 0.0, 1.0);
        }
        """;

    // ============================================================================================================
    //  3. TEXTURE MAPPING
    //  The baked cubemaps are the one place textures are read. Everything that shows a texture (terrain tiles, the ray-traced
    //  sphere, the cloud map that drives Effects.Clouds, shadows of clouds, city lights) reads it through these functions, so a cloud
    //  seen from orbit and the same cloud seen from below are the same cloud: the volumetric effect takes its coverage from here.
    //  Nothing in this section touches Effects.java's own noise; the only link is the three cloudMap* hooks at the end.
    // ============================================================================================================

    static final String SURF = """
        uniform samplerCube uCube0;   // rgb = sqrt(albedo), a = fine relief (0..1)
        uniform samplerCube uCube1;   // r = cloud cover, g = sqrt(city lights), b = water mask, a = ice
        uniform int uHasAux;
        uniform float uCubeN;         // face size in texels
        uniform float uMaxLod;        // log2(face size)
        uniform int uKind;            // Terrain.Profile kind
        uniform int uType;            // Universe.Body.type
        uniform float uR;             // EQUATORIAL radius (m)
        uniform float uFlat;          // flattening
        uniform vec4 uLookA;          // x saturation, y contrast, z brightness (albedo scale), w micro detail amount
        uniform vec4 uLookB;          // x city light luminance (cd/m2), y ocean roughness, z bump strength, w cloud shadow strength
        uniform vec3 uOceanDeep;      // linear water-leaving colour in deep water
        uniform vec3 uOceanShallow;
        uniform vec3 uMicroOff;       // camera position in the body-fixed frame, wrapped to 4096 m
        uniform float uCloudH;        // height of the cloud layer above the surface (m), for cloud shadows
        uniform float uTime;          // seconds, wrapped (ocean waves)

        struct UeSurf { vec3 albedo; float relief; float cloud; float lights; float water; float ice; };

        float ueTexelAngle() { return 1.5707963 / max(uCubeN, 1.0); }
        float ueLodFor(float footAng) { return clamp(log2(max(footAng, 1e-9) / ueTexelAngle()), 0.0, uMaxLod); }

        // the one cubemap read: albedo (linear), relief, cloud cover, lights, water, ice at a body-fixed direction and mip level
        UeSurf ueFetch(vec3 d, float lod) {
            UeSurf s;
            vec4 a = textureLod(uCube0, d, lod);
            s.albedo = a.rgb * a.rgb;
            s.relief = a.a;
            s.cloud = 0.0;
            s.lights = 0.0;
            s.water = 0.0;
            s.ice = 0.0;
            if (uHasAux != 0) {
                vec4 b = textureLod(uCube1, d, lod);
                s.cloud = b.r;
                s.lights = b.g * b.g;
                s.water = b.b;
                s.ice = b.a;
            }
            return s;
        }

        vec3 ueGrade(vec3 c) {
            float l = luminance(c);
            c = mix(vec3(l), c, uLookA.x);
            c = 0.18 * pow(max(c / 0.18, vec3(0.0)), vec3(uLookA.y));
            return c * uLookA.z;
        }

        // ---- detail below one texel: zero-mean multi-octave noise, only wavelengths the pixels can resolve (>= 2.5 px) --------------
        // pm = metres in the body-fixed frame wrapped to 4096 m (uMicroOff + position relative to the camera), so it is precise
        // next to the camera and repeats seamlessly; lamMax = longest wavelength (about one source texel), fp = pixel footprint in m.
        float ueMicroField(vec3 pm, float fp, float lamMax) {
            float lamMin = 2.5 * fp;
            lamMax = min(lamMax, 2048.0);
            if (lamMax <= lamMin) return 0.0;
            float rr = clamp(pow(lamMax / lamMin, 0.2), 1.7, 8.0);
            float decay = pow(rr, -0.85);
            float s = 0.0;
            float amp = 1.0;
            float norm = 0.0;
            float lam = lamMax;
            vec3 q = pm;
            for (int k = 0; k < 6; ++k) {
                if (lam < lamMin) break;
                float P = 4096.0;
                float nc = P / lam;
                if (nc > 4096.0) {
                    P = 4096.0 * exp2(-ceil(log2(nc / 4096.0)));
                    nc = P / lam;
                }
                nc = max(floor(nc + 0.5), 1.0);
                float w = smoothstep(lamMin, 2.0 * lamMin, lam);
                vec3 p = mod(q, P) * (nc / P);
                s += w * amp * (ueVnoiseP(p, nc) - 0.5);
                norm += amp;
                amp *= decay;
                lam /= rr;
                q = q.yzx + vec3(31.7, 11.3, 5.9);
            }
            return s / max(norm * 0.5, 1e-3);
        }

        // albedo mottling from the micro field (kept small: the texture decides the colour, this only keeps it alive when zoomed in)
        vec3 ueMicroAlbedo(vec3 alb, vec3 pm, float fp) {
            float lamMax = min(uR * ueTexelAngle(), 2048.0);
            float m = ueMicroField(pm, fp, lamMax);
            return alb * (1.0 + 0.30 * uLookA.w * m);
        }

        // bump: slope of the micro field along the tangent plane (finite differences), strength in uLookB.z
        vec3 ueMicroNormal(vec3 n, vec3 pm, float fp) {
            float lamMax = min(uR * ueTexelAngle(), 2048.0);
            if (lamMax <= 2.5 * fp || uLookB.z <= 0.0) return n;
            vec3 up = abs(n.z) < 0.95 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0);
            vec3 T = normalize(cross(up, n));
            vec3 B = cross(n, T);
            float e = max(fp * 1.5, 1e-4);
            float h0 = ueMicroField(pm, fp, lamMax);
            float hx = ueMicroField(pm + T * e, fp, lamMax);
            float hy = ueMicroField(pm + B * e, fp, lamMax);
            vec2 g = (vec2(hx, hy) - h0) / e * (0.02 * lamMax * uLookB.z * uLookA.w);
            float gl = length(g);
            if (gl > 1.5) g *= 1.5 / gl;
            return normalize(n - g.x * T - g.y * B);
        }

        // ---- giant planets: guided detail synthesis ---------------------------------------------------------------------
        // The source is 107 km per texel at Jupiter. What it cannot hold is made by advecting the lookup through nested curl-like
        // warps, strongest where the texture itself is busy (belt and zone edges, storms) and over the poles (chaotic cyclones),
        // stretched east-west elsewhere. Only octaves the pixels resolve are evaluated.
        vec3 ueGiantWarp(vec3 q) {
            return vec3(uePerlin(q), uePerlin(q + vec3(5.2, 1.3, 8.1)), uePerlin(q + vec3(9.7, 3.1, 2.4)));
        }
        // returns the displaced direction; busy = local structure 0..1, footAng = pixel footprint (rad)
        vec3 ueGiantDisplace(vec3 d, float busy, float footAng, out float turb) {
            float lat = asin(clamp(d.z, -1.0, 1.0));
            float pol = smoothstep(0.95, 1.30, abs(lat));
            turb = max(0.30 + 0.70 * busy, pol * 0.95);
            float stretch = mix(3.5, 1.0, pol);
            vec3 e = vec3(d.xy / stretch, d.z);
            float lamMin = 2.5 * footAng;
            vec3 off = vec3(0.0);
            float f = 38.0;
            for (int k = 0; k < 6; ++k) {
                float lam = 1.0 / f;
                if (lam < lamMin) break;
                float w = smoothstep(lamMin, 2.0 * lamMin, lam);
                off += ueGiantWarp(e * f + float(k) * 7.31) * (0.45 / f * w);
                f *= 2.1;
            }
            vec3 tang = off - d * dot(off, d);
            return normalize(d + tang * turb);
        }
        // runtime version on the baked cubemap (adds detail finer than the bake)
        vec3 ueGiantAlbedo(vec3 d, float lod, float footAng) {
            vec3 b0 = textureLod(uCube0, d, lod).rgb;
            vec3 b2 = textureLod(uCube0, d, min(lod + 2.5, uMaxLod)).rgb;
            float busy = saturate(length(b0 * b0 - b2 * b2) * 5.0);
            float turb;
            vec3 dw = ueGiantDisplace(d, busy, footAng, turb);
            vec3 c = textureLod(uCube0, dw, lod).rgb;
            c *= c;
            float lamMin = 2.5 * footAng;
            float wf = smoothstep(lamMin, 2.0 * lamMin, 1.0 / 150.0);
            if (wf > 0.0) {
                vec3 off = dw - d;
                vec3 e = vec3(d.xy / 2.0, d.z);
                c *= 1.0 + 0.35 * turb * wf * uePerlin(e * 150.0 + off * 400.0);
            }
            return c;
        }

        // ---- the cloud map: Effects.Clouds (CL_MAP) calls these three, so the volume follows the texture exactly -----------------
        float cloudMapCover(vec3 dirBF, float pixelAngle) {
            float lod = ueLodFor(pixelAngle);
            if (uKind == 6) return 0.55 + 0.45 * textureLod(uCube0, dirBF, lod).a;
            if (uHasAux == 0) return 0.0;
            return textureLod(uCube1, dirBF, lod).r;
        }
        // radius (rad) around dirBF where the coarse map is exactly zero: a whole quadtree node the ray can hop over
        float cloudMapEmpty(vec3 dirBF) {
            if (uKind == 6 || uHasAux == 0) return 0.0;
            float m = textureLod(uCube1, dirBF, 4.0).r;
            return m < 0.002 ? 0.33 * ueTexelAngle() * 16.0 : 0.0;
        }
        // colour of the cloud material (white for water clouds; the planet's own cloud-top colour for giants)
        vec3 cloudMapTint(vec3 dirBF) {
            if (uKind == 6) {
                vec3 c = textureLod(uCube0, dirBF, 1.0).rgb;
                return clamp(c * c * 1.6, 0.0, 1.5);
            }
            return vec3(1.0);
        }

        // shadow of the cloud layer on the ground: one lookup of the same map along the sun direction (pBF, LBF body-fixed)
        float ueCloudShadow(vec3 pBF, vec3 LBF) {
            if (uHasAux == 0 || uCloudH <= 0.0 || uLookB.w <= 0.0) return 1.0;
            float r = length(pBF);
            float rc = r + uCloudH;
            float b = dot(pBF, LBF);
            float s = -b + sqrt(max(b * b + rc * rc - r * r, 0.0));
            vec3 q = normalize(pBF + LBF * s);
            float c = textureLod(uCube1, q, 2.0).r;
            return exp(-uLookB.w * c * 3.0 / max(dot(pBF / r, LBF), 0.15));
        }

        // city lights: only on the night side, dimmed by cloud
        vec3 ueNightLights(UeSurf s, float mu0, float cloudTrans) {
            if (uHasAux == 0 || s.lights <= 0.0) return vec3(0.0);
            float night = smoothstep(0.10, -0.12, mu0);
            return vec3(1.0, 0.78, 0.45) * (s.lights * uLookB.x * night * cloudTrans);
        }
        """;

    // ============================================================================================================
    //  4a. RAY MARCHING AND RAY TRACING SHARED BY THE TERRAIN AND THE BODY PROGRAMS
    //  Ray-marched single-scattering atmosphere (Rayleigh + Mie + absorber) with analytic sun paths and a soft planet shadow,
    //  analytic eclipses (circle overlap of the solar disc), ring plane trace and ring shadows, ocean, and the surface radiance
    //  function that both the quadtree tiles and the ray-traced sphere call, so the far body and the near terrain look the same.
    // ============================================================================================================

    static final String ATMO = """
        uniform mat3 uM;              // body-fixed -> world
        uniform vec3 uSunDir;         // world, from the body toward the star
        uniform float uSunLux;        // illuminance at the body (lux)
        uniform float uSunAng;        // angular radius of the star seen from the body (rad)
        uniform vec3 uSunCol;         // colour of the star's light, luminance 1
        uniform float uAtmH;          // atmosphere height (m), 0 = none
        uniform float uHR;            // Rayleigh scale height (m)
        uniform float uHM;            // Mie scale height (m)
        uniform float uBetaM;         // Mie scattering at sea level (1/m)
        uniform vec3 uBetaR;          // Rayleigh scattering at sea level (1/m)
        uniform vec3 uBetaO;          // absorber (ozone, methane) extinction at its peak (1/m)
        uniform vec2 uOzone;          // absorber layer centre and half width (m); half width 0 = follows the Rayleigh profile
        uniform float uMieG;          // Mie anisotropy
        uniform float uAtmAmb;        // multiple scattering fraction (0.15 .. 0.4)
        uniform vec4 uOcc[6];         // eclipse occluders: xyz relative to the body centre (world m), w radius
        uniform int uOccN;
        uniform int uHasRing;
        uniform float uRingIn;
        uniform float uRingOut;
        uniform sampler2D uRing;

        float ueRmean() { return uR * (1.0 - uFlat / 3.0); }

        vec3 ueExt(float h) {
            float dR = exp(-h / max(uHR, 1.0));
            float dM = exp(-h / max(uHM, 1.0));
            float dO = uOzone.y > 0.0 ? max(0.0, 1.0 - abs(h - uOzone.x) / uOzone.y) : dR;
            return uBetaR * dR + vec3(uBetaM * 1.11 * dM) + uBetaO * dO;
        }

        // transmittance of the sunlight from p (relative to the centre, world) to the top of the atmosphere, times the planet's shadow
        vec3 ueSunTrans(vec3 p, vec3 L) {
            float Rm = ueRmean();
            float r2 = dot(p, p);
            float b = dot(p, L);
            float vis = 1.0;
            if (b < 0.0) {
                float dperp = sqrt(max(r2 - b * b, 0.0));
                float w = max(-b * uSunAng, 1.0);
                vis = smoothstep(-w, w, dperp - Rm);
            }
            if (vis <= 0.0) return vec3(0.0);
            if (uAtmH <= 0.0) return vec3(vis);
            float Ratm = Rm + uAtmH;
            float disc = b * b - r2 + Ratm * Ratm;
            if (disc <= 0.0) return vec3(vis);
            float tEnd = -b + sqrt(disc);
            if (tEnd <= 0.0) return vec3(vis);
            vec3 tau = vec3(0.0);
            float dl = tEnd / 5.0;
            for (int i = 0; i < 5; ++i) {
                vec3 q = p + L * (dl * (float(i) + 0.5));
                tau += ueExt(max(length(q) - Rm, 0.0)) * dl;
            }
            return vis * exp(-tau);
        }

        // single scattering along (ro, rd) from t0 to t1 (ro relative to the centre, world). Multiply the result by uSunCol * uSunLux.
        vec3 ueInscatter(vec3 ro, vec3 rd, float t0, float t1, vec3 L, int n, out vec3 trans) {
            trans = vec3(1.0);
            if (t1 <= t0 || uAtmH <= 0.0) return vec3(0.0);
            float Rm = ueRmean();
            float cosT = dot(rd, L);
            float phR = ueRayleighPhase(cosT);
            float phM = ueHG(cosT, uMieG);
            float fn = float(max(n, 1));
            float ds = (t1 - t0) / fn;
            float jit = ign(gl_FragCoord.xy);
            vec3 sum = vec3(0.0);
            vec3 tr = vec3(1.0);
            for (int i = 0; i < 24; ++i) {
                if (i >= n) break;
                float t = t0 + ds * (float(i) + jit);
                vec3 p = ro + rd * t;
                float h = max(length(p) - Rm, 0.0);
                float dR = exp(-h / max(uHR, 1.0));
                float dM = exp(-h / max(uHM, 1.0));
                vec3 sunT = ueSunTrans(p, L);
                vec3 sc = uBetaR * (dR * (phR + uAtmAmb * 0.0796)) + vec3(uBetaM * dM * phM);
                sum += tr * sc * sunT * ds;
                tr *= exp(-ueExt(h) * ds);
            }
            trans = tr;
            return sum;
        }

        // sky radiance seen from p along dir (used for the ocean's reflection)
        vec3 ueSkyRadiance(vec3 pW, vec3 dir) {
            if (uAtmH <= 0.0) return vec3(0.0);
            float t0;
            float t1;
            float Ratm = ueRmean() + uAtmH;
            if (!ueSphere(pW, dir, Ratm, t0, t1) || t1 <= 0.0) return vec3(0.0);
            vec3 tr;
            return ueInscatter(pW, dir, 0.0, t1, uSunDir, 8, tr) * uSunCol * uSunLux;
        }

        // irradiance (lux, rgb) of the sky on a surface at pW facing nW. The sun path is taken a little above the ground so twilight fades smoothly
        vec3 ueSkyAmbient(vec3 pW, vec3 nW) {
            if (uAtmH <= 0.0) return vec3(0.0);
            vec3 up = normalize(pW);
            vec3 sunT = ueSunTrans(pW + up * min(uAtmH * 0.2, 15000.0), uSunDir);
            vec3 tau = uBetaR * uHR + vec3(uBetaM * uHM);
            vec3 skyTint = 1.0 - exp(-tau * 1.4);
            return uSunCol * uSunLux * sunT * skyTint * (0.5 * (0.55 + 0.45 * dot(nW, up)));
        }

        // fraction of the sun's disc that is visible at p (analytic eclipses by the occluders)
        float ueEclipse(vec3 p, vec3 L) {
            float vis = 1.0;
            for (int i = 0; i < 6; ++i) {
                if (i >= uOccN) break;
                vec3 v = uOcc[i].xyz - p;
                float dist = length(v);
                if (dist <= uOcc[i].w) return 0.0;
                float ao = asin(min(uOcc[i].w / dist, 1.0));
                float d = acos(clamp(dot(v / dist, L), -1.0, 1.0));
                vis *= 1.0 - ueCircleOverlap(uSunAng, ao, d);
            }
            return vis;
        }

        // ---- rings (equatorial plane of the body-fixed frame) ---------------------------------------------------------
        vec4 ueRingTex(float r, float lod) {
            float u = (r - uRingIn) / max(uRingOut - uRingIn, 1.0);
            vec4 c = textureLod(uRing, vec2(clamp(u, 0.0, 1.0), 0.5), lod);
            return vec4(ueSrgbToLinear(c.rgb), c.a);
        }
        // transmittance of the sunlight through the rings for a point pB (body-fixed) and sun direction LB (body-fixed)
        float ueRingShadow(vec3 pB, vec3 LB) {
            if (uHasRing == 0 || abs(LB.z) < 1e-4) return 1.0;
            float s = -pB.z / LB.z;
            if (s <= 0.0) return 1.0;
            vec3 q = pB + LB * s;
            float r = length(q.xy);
            if (r < uRingIn || r > uRingOut) return 1.0;
            float a = ueRingTex(r, 2.0).a;
            float tau = -log(max(1.0 - a, 0.002));
            return exp(-tau / max(abs(LB.z), 0.05));
        }

        // ---- ocean --------------------------------------------------------------------------------------------------
        // pB position (body-fixed), pm micro coordinates, depth in m, fp pixel footprint in m. sunIrr = sun illuminance on a surface facing it.
        vec3 ueOcean(vec3 pB, vec3 pm, vec3 nB, vec3 vB, vec3 LB, float mu0, vec3 sunIrr, float depth, float fp) {
            float rough = clamp(uLookB.y, 0.01, 0.6);
            vec3 up = abs(nB.z) < 0.95 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0);
            vec3 T = normalize(cross(up, nB));
            vec3 B = cross(nB, T);
            // waves: three octaves (16, 4, 1 m) that fade out when the pixel is too coarse to resolve them
            vec2 sl = vec2(0.0);
            float amp = clamp(rough * 2.5, 0.02, 0.45);
            vec2 drift = vec2(uTime * 0.6, -uTime * 0.4);
            for (int k = 0; k < 3; ++k) {
                float nc = 256.0 * exp2(2.0 * float(k));
                float wl = 4096.0 / nc;
                float fade = smoothstep(2.5 * fp, 5.0 * fp, wl);
                vec3 p = vec3(mod(pm.xy + drift * (1.0 + float(k)), 4096.0), mod(pm.z, 4096.0)) * (nc / 4096.0);
                sl += vec2(ueVnoiseP(p, nc) - 0.5, ueVnoiseP(p + vec3(7.7, 3.1, 5.3), nc) - 0.5) * (2.0 * amp * fade);
                amp *= 0.5;
            }
            vec3 nW = normalize(nB - sl.x * T - sl.y * B);
            float mu = max(dot(nW, vB), 0.02);
            float m0 = max(dot(nW, LB), 0.0);
            vec3 h = normalize(LB + vB);
            float nh = max(dot(nW, h), 0.0);
            float vh = max(dot(vB, h), 1e-3);
            float a2 = rough * rough;
            float dd = nh * nh * (a2 - 1.0) + 1.0;
            float D = a2 / (PI * dd * dd);
            float G = min(1.0, min(2.0 * nh * mu / vh, 2.0 * nh * m0 / vh));
            float Fs = 0.02 + 0.98 * pow(1.0 - vh, 5.0);
            vec3 spec = sunIrr * min(D * G * Fs / (4.0 * mu), 4.0e6) * step(0.0, mu0);
            float Fv = 0.02 + 0.98 * pow(1.0 - mu, 5.0);
            vec3 pW = uM * pB;
            vec3 upW = normalize(pW);
            vec3 rW = reflect(-(uM * vB), uM * nW);
            rW -= upW * (2.0 * min(dot(rW, upW), 0.0));
            vec3 sky = ueSkyRadiance(pW, normalize(rW)) * Fv;
            float k = 1.0 - exp(-depth / 25.0);
            vec3 body = mix(uOceanShallow, uOceanDeep, k) * (sunIrr * (max(mu0, 0.0) / PI) + ueSkyAmbient(pW, uM * nW) / PI) * (1.0 - Fv);
            float foam = smoothstep(2.5, 0.0, depth) * (0.55 + 0.9 * sl.x);
            vec3 foamRad = vec3(0.85) * (sunIrr * (max(mu0, 0.0) / PI) + ueSkyAmbient(pW, uM * nW) / PI);
            return mix(body + sky + spec, foamRad, saturate(foam));
        }

        // ---- surface radiance (cd/m^2): what both the tiles and the ray-traced sphere call --------------------------------
        // pB position rel. centre (body-fixed), nB shading normal, ngB geometric normal, vB unit vector to the camera (body-fixed),
        // pm micro coordinates (m), fp pixel footprint (m), waterCov / waterDepth from the tile (or the cubemap on the far sphere).
        vec3 ueSurfaceRadiance(vec3 pB, vec3 pm, vec3 nB, vec3 ngB, vec3 vB, UeSurf s, float waterCov, float waterDepth, float fp) {
            vec3 pW = uM * pB;
            vec3 L = uSunDir;
            vec3 LB = L * uM;
            float mu0 = dot(nB, LB);
            float mu0g = dot(ngB, LB);
            float mu = max(dot(nB, vB), 0.02);
            vec3 E = uSunCol * uSunLux;
            float vis = ueEclipse(pW, L) * ueRingShadow(pB, LB) * ueCloudShadow(pB, LB);
            vec3 sunT = ueSunTrans(pW, L);
            vec3 sunIrr = E * sunT * vis;
            float lit = smoothstep(0.0, 0.12, mu0g);
            vec3 albedo = ueGrade(s.albedo);
            vec3 amb = ueSkyAmbient(pW, uM * nB) * ueEclipse(pW, L);
            vec3 landRad;
            if (uKind == 1 || uKind == 5) {
                // airless and icy: Lommel-Seeliger with an opposition surge (flat full-moon disc, bright limbs)
                float m0 = max(mu0, 0.0);
                float g = acos(clamp(dot(LB, vB), -1.0, 1.0));
                float surge = 1.0 + 0.5 / (1.0 + tan(0.5 * g) / 0.1);
                float ls = 2.0 * m0 / (m0 + mu);
                landRad = albedo * sunIrr * (ls * lit * surge / PI) + albedo * amb / PI;
            } else {
                float m0 = max(mu0, 0.0) * lit;
                landRad = albedo * (sunIrr * (m0 / PI) + amb / PI);
            }
            vec3 rad = landRad;
            float wMask = smoothstep(0.35, 0.65, waterCov);
            if (wMask > 0.0 && uKind == 2) {
                vec3 oc = ueOcean(pB, pm, nB, vB, LB, mu0 * lit, sunIrr, waterDepth, fp);
                rad = mix(landRad, oc, wMask);
            } else {
                rad += ueNightLights(s, mu0g, 1.0 - 0.85 * s.cloud);
            }
            return rad;
        }
        """;

    // ============================================================================================================
    //  4b. BAKED SIX-FACE CUBEMAPS (GLSL only; Renderer allocates, binds the six faces, bakes, caches, builds mips)
    //  Render the fullscreen triangle once per face with uFace = 0..5 into TWO colour attachments (MRT):
    //     o0 = cube0: rgb sqrt(albedo), a fine relief          o1 = cube1: r cloud cover, g sqrt(city lights), b water mask, a ice
    //  The greyscale layers the renderer feeds in are the source maps (uSrcAlbedo, uSrcClouds, uSrcLights, uSrcSpec, uSrcHeight, each
    //  with its uHas* flag and size); the layers it does not have are made procedurally (uProc, uC0, uC1). Bodies without
    //  textures (Io, Europa, Titan haze...) come out of the procedural branch. Nothing here reads terrain: the bake is the base the
    //  tiles from Universe.java are shaded with, and the detail finer than a tile comes from the micro field at draw time.
    // ============================================================================================================

    static final String BAKE = """
        uniform int uFace;
        uniform float uN;
        uniform int uProc;
        uniform vec3 uC0;
        uniform vec3 uC1;
        uniform float uSeed;
        uniform sampler2D uSrcAlbedo;
        uniform sampler2D uSrcClouds;
        uniform sampler2D uSrcLights;
        uniform sampler2D uSrcSpec;
        uniform sampler2D uSrcHeight;
        uniform int uHasAlbedo;
        uniform int uHasClouds;
        uniform int uHasLights;
        uniform int uHasSpec;
        uniform int uHasHeight;
        uniform int uSrcLinear;       // 1 if the albedo sampler already returns linear colour (sRGB internal format)
        uniform vec2 uSrcSize;
        uniform vec2 uCloudSize;
        uniform vec2 uLightsSize;
        uniform vec2 uSpecSize;
        uniform vec2 uHeightSize;
        layout(location = 0) out vec4 o0;
        layout(location = 1) out vec4 o1;

        vec3 ueSrcLin(vec3 c) { return uSrcLinear != 0 ? c : ueSrgbToLinear(c); }

        // anticyclonic ovals and cyclones: hashed cells in (lon, lat), elongated east-west, a few per size class; the lookup is swirled
        vec3 ueVortices(vec3 d, out float gain) {
            gain = 1.0;
            float lat = asin(clamp(d.z, -1.0, 1.0));
            float lon = atan(d.y, d.x);
            if (abs(lat) > 1.30) return d;
            vec2 ll = vec2(lon, lat);
            vec2 dl = vec2(0.0);
            for (int k = 0; k < 3; ++k) {
                float sz = 0.16 * pow(0.43, float(k));
                vec2 cell = vec2(2.0 * sz, sz);
                vec2 g = ll / cell;
                vec2 cid = floor(g);
                vec2 f = fract(g);
                float h1 = hash12(cid + vec2(uSeed + float(k) * 13.0, 3.7));
                float h2 = hash12(cid + vec2(11.3, uSeed + float(k) * 7.0));
                float h3 = hash12(cid + vec2(29.1 + float(k), 17.7));
                float on = step(0.62 - 0.1 * float(k), h3);
                vec2 c = vec2(0.28 + 0.44 * h1, 0.28 + 0.44 * h2);
                vec2 rel = (f - c) * cell;
                rel.x *= cos(lat);
                float R = sz * (0.22 + 0.16 * h1);
                float kk = on * saturate(1.0 - length(rel) / R);
                float sgn = (lat >= 0.0 ? 1.0 : -1.0) * (h2 > 0.5 ? 1.0 : -1.0);
                float ang = sgn * 3.2 * kk * kk;
                vec2 rot = vec2(cos(ang) * rel.x - sin(ang) * rel.y, sin(ang) * rel.x + cos(ang) * rel.y);
                vec2 dd = rot - rel;
                dd.x /= max(cos(lat), 0.2);
                dl += dd * on;
                gain *= 1.0 + 0.30 * kk * (h2 > 0.5 ? 1.0 : -0.6);
            }
            vec2 ll2 = ll + dl;
            float c2 = cos(ll2.y);
            return vec3(c2 * cos(ll2.x), c2 * sin(ll2.x), sin(ll2.y));
        }

        // craters for bodies without a texture: bowl, rim, bright rim; cell based, four sizes
        float ueCraters(vec3 d, out float h) {
            float bright = 0.0;
            h = 0.0;
            for (int k = 0; k < 4; ++k) {
                float scale = 10.0 * exp2(float(k) * 1.5);
                vec3 p = d * scale + uSeed;
                vec3 ip = floor(p);
                vec3 fq = fract(p);
                vec3 c = vec3(hash13(ip + vec3(float(k) * 13.1)), hash13(ip.yzx + vec3(7.7 + float(k))), hash13(ip.zxy + vec3(3.3 + float(k)))) * 0.4 + 0.3;
                float on = step(0.55, hash13(ip + vec3(91.7 + float(k) * 5.3)));
                float r = on * (0.12 + 0.16 * hash13(ip + vec3(17.9)));
                float x = length(fq - c) / max(r, 1e-3);
                float bowl = x < 1.0 ? -(1.0 - x * x) : 0.0;
                float rim = exp(-sq((x - 1.0) * 5.0)) * 0.5 * on;
                float w = 1.0 / (1.0 + float(k));
                h += w * (bowl * 0.8 + rim);
                bright += w * (rim * 0.6 + bowl * 0.25);
            }
            return bright;
        }

        vec3 ueProcAlbedo(vec3 d, out float relief) {
            float n = ueFbm(d * 3.0 + uSeed, 5);
            if (uProc == 3) {
                float lat = asin(clamp(d.z, -1.0, 1.0));
                vec3 q = vec3(d.xy / 2.5, d.z) * 3.0 + uSeed;
                vec3 wq = q + 1.5 * vec3(ueFbm(q * 1.7, 3), ueFbm(q * 1.7 + 4.3, 3), 0.0);
                float w = ueFbm(wq, 5);
                float band = 0.5 + 0.5 * sin(lat * 6.0 + 2.0 * w);
                relief = saturate(0.5 + 0.5 * w);
                return mix(uC0, uC1, saturate(0.5 + 0.9 * (band - 0.5) + 0.5 * w));
            }
            float h;
            float cr = ueCraters(d, h);
            relief = saturate(0.5 + 0.35 * h + 0.15 * n);
            return mix(uC0, uC1, saturate(0.5 + 0.8 * n)) * (1.0 + 0.45 * cr);
        }

        void main() {
            vec2 uv = gl_FragCoord.xy / uN;
            vec3 d = ueGlFaceDir(uFace, uv * 2.0 - 1.0);
            float footAng = 1.5707963 / uN;
            vec3 alb = vec3(0.0);
            float relief = 0.5;
            if (uHasAlbedo != 0) {
                float lodBase = max(log2(footAng * uSrcSize.x / TAU), 0.0);
                if (uKind == 6) {
                    float vg;
                    vec3 dv = ueVortices(d, vg);
                    vec2 uvv = ueEqUv(dv);
                    vec3 c0 = ueSrcLin(textureLod(uSrcAlbedo, uvv, lodBase).rgb);
                    vec3 c1 = ueSrcLin(textureLod(uSrcAlbedo, uvv, lodBase + 2.5).rgb);
                    float busy = saturate(length(c0 - c1) * 5.0);
                    float turb;
                    vec3 dw = ueGiantDisplace(dv, busy, footAng, turb);
                    alb = ueSrcLin(textureLod(uSrcAlbedo, ueEqUv(dw), lodBase).rgb) * vg;
                    relief = saturate(0.5 + 3.0 * (luminance(c0) - luminance(c1)));
                } else {
                    alb = ueSrcLin(ueTexEq(uSrcAlbedo, uSrcSize, d).rgb);
                    vec3 coarse = ueSrcLin(textureLod(uSrcAlbedo, ueEqUv(d), lodBase + 3.0).rgb);
                    relief = saturate(0.5 + 2.0 * (luminance(alb) - luminance(coarse)));
                }
            } else {
                alb = ueProcAlbedo(d, relief);
            }
            if (uHasHeight != 0) relief = ueTexEq(uSrcHeight, uHeightSize, d).r;

            float cloud = 0.0;
            float lights = 0.0;
            float water = 0.0;
            if (uHasClouds != 0) {
                vec3 c = ueTexEq(uSrcClouds, uCloudSize, d).rgb;
                cloud = saturate((luminance(c) - 0.03) / 0.95);
            }
            if (uHasLights != 0) {
                vec3 l = ueSrcLin(ueTexEq(uSrcLights, uLightsSize, d).rgb);
                lights = saturate(luminance(l) - 0.002);
            }
            if (uKind == 2 && uHasAlbedo != 0) {
                // coastlines: the spec map is coarse (19.6 km per texel on Earth), the albedo is not: use the colour to sharpen the edge
                float wCol = smoothstep(0.0, 0.012, alb.b - max(alb.r, alb.g * 0.8));
                float sp = uHasSpec != 0 ? ueTexEq(uSrcSpec, uSpecSize, d).r : 1.0;
                water = wCol * smoothstep(0.1, 0.4, sp);
            }
            o0 = vec4(sqrt(max(alb, vec3(0.0))), relief);
            o1 = vec4(cloud, sqrt(lights), water, 0.0);
        }
        """;

    // ============================================================================================================
    //  4c. QUADTREE TERRAIN TILES (SpaceEngine style: every node is its own mesh, every vertex knows its exact direction)
    //  Renderer draws Universe.Terrain's selected nodes. Per tile it builds one VBO (and shares one index buffer for all tiles, with a skirt):
    //     location 0  aPos   vec3  position relative to the tile origin, body-fixed, metres   (Terrain.positions)
    //     location 1  aNrm   vec3  unit normal, body-fixed                                   (Tile normals, from the heights + border: no seams)
    //     location 2  aDir   vec3  exact unit direction of the vertex, body-fixed             (so the cubemap is sampled by direction: no seams, no spill)
    //     location 3  aInfo  vec4  slope, water coverage, water depth (m), skirt flag (1 on the skirt ring)
    //  Per tile uniform: uTileOff = tile origin minus camera in the body-fixed frame, subtracted in double on the CPU.
    //  Depth is logarithmic (uLogC = Shaders.logDepthCoef(far)), written per fragment, so metres to AU share one depth buffer.
    // ============================================================================================================

    static final String TERRAIN_VS = """
        #version 330 core
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aNrm;
        layout(location = 2) in vec3 aDir;
        layout(location = 3) in vec4 aInfo;
        uniform vec3 uTileOff;
        uniform mat3 uM;
        uniform vec3 uCamR;
        uniform vec3 uCamU;
        uniform vec3 uCamF;
        uniform vec2 uTanHalf;
        uniform float uLogC;
        uniform float uSkirt;      // skirt depth in metres (a few percent of the tile edge)
        out vec3 vDir;
        out vec3 vNrm;
        out vec3 vRelBF;
        out vec4 vInfo;
        out float vW;
        void main() {
            vec3 rel = aPos + uTileOff - aDir * (aInfo.w * uSkirt);
            vec3 relW = uM * rel;
            vec3 v = vec3(dot(relW, uCamR), dot(relW, uCamU), dot(relW, uCamF));
            float w = v.z;
            float zc = (log2(max(1.0 + w, 1e-6)) * uLogC - 1.0) * w;
            gl_Position = vec4(v.x / uTanHalf.x, v.y / uTanHalf.y, zc, w);
            vDir = aDir;
            vNrm = aNrm;
            vRelBF = rel;
            vInfo = aInfo;
            vW = w;
        }
        """;

    static final String TERRAIN_FS = """
        in vec3 vDir;
        in vec3 vNrm;
        in vec3 vRelBF;
        in vec4 vInfo;
        in float vW;
        out vec4 fragColor;
        uniform float uLogC;
        uniform float uPre;
        uniform float uPixAng;
        uniform vec3 uCamBF;       // camera position in the body-fixed frame (m); only used for lighting
        uniform int uTileWater;    // 1 = vInfo.y / vInfo.z carry the tile's water, 0 = use the cubemap's water mask

        void main() {
            gl_FragDepth = clamp(log2(max(1.0 + vW, 1e-6)) * uLogC * 0.5, 0.0, 1.0);
            vec3 d = normalize(vDir);
            vec3 ng = normalize(vNrm);
            float dist = max(length(vRelBF), 1e-3);
            vec3 vB = -vRelBF / dist;
            float cosv = max(dot(ng, vB), 0.12);
            float fpM = dist * uPixAng / cosv;              // pixel footprint on the ground (m)
            float footAng = fpM / uR;
            float lod = ueLodFor(footAng);
            UeSurf s = ueFetch(d, lod);
            vec3 pm = uMicroOff + vRelBF;
            vec3 pB = uCamBF + vRelBF;

            // steep ground shows rock: the texture keeps its biome colour, slope pulls it toward bare stone as the pixels get small enough to see it
            float slope = vInfo.x;
            if (uKind == 2 || uKind == 3) {
                float rockK = smoothstep(0.50, 0.85, slope) * (1.0 - smoothstep(200.0, 4000.0, fpM));
                s.albedo = mix(s.albedo, vec3(0.16, 0.145, 0.13) * (0.7 + 0.6 * luminance(s.albedo)), rockK * 0.6);
            }
            s.albedo = ueMicroAlbedo(s.albedo, pm, fpM);
            vec3 n = ueMicroNormal(ng, pm, fpM);

            float wcov = uTileWater != 0 ? vInfo.y : s.water;
            float depth = uTileWater != 0 ? max(vInfo.z, 0.3) : 30.0;
            vec3 rad = ueSurfaceRadiance(pB, pm, n, ng, vB, s, wcov, depth, fpM);
            fragColor = vec4(min(rad * uPre, vec3(6.0e4)), 1.0);
        }
        """;

    // ============================================================================================================
    //  5. EFFECT SHADERS ON BODIES, STARS, BLACK HOLES; SKY; POST; HUD
    //  The body pass is drawn per body into a screen rectangle (uRect, NDC), far to near, blended premultiplied
    //  (ONE, ONE_MINUS_SRC_ALPHA). It ray traces the ellipsoid (or, with uTerrain = 1, reads the depth the terrain tiles left), then
    //  applies in physical order: surface -> rings -> ray-marched atmosphere -> Effects.Clouds -> Effects.Aurora -> Doppler / Shift.
    //  Effects are clipped three ways: the pass only covers uShellR (atmosphere, cloud top, aurora, rings), rays that miss that shell
    //  are discarded, and every effect receives tScene, the distance of the nearest opaque thing, so terrain and the planet itself cut them.
    //  Stars use the photosphere branch (limb darkening, granulation, spots, corona); black holes are FS_BH (Effects GR + disc + lensing).
    // ============================================================================================================

    static final String SKY = """
        uniform mat3 uGal;           // world -> galactic (x toward the centre, z toward the north galactic pole)
        uniform float uSkyGain;      // 1 = real surface brightness (a few 1e-3 cd/m^2 along the plane)

        // procedural Milky Way: bulge, thin disc, dust rift and lanes, unresolved-star grain. cd/m^2.
        vec3 ueGalaxy(vec3 dir) {
            vec3 g = uGal * dir;
            float b = asin(clamp(g.z, -1.0, 1.0));
            float ang = acos(clamp(g.x, -1.0, 1.0));
            float bulge = exp(-sq(ang / 0.35));
            float disc = exp(-abs(b) / 0.07) * (0.35 + 0.65 * exp(-ang / 1.6));
            float dust = smoothstep(0.30, 0.75, 0.5 + 0.5 * ueFbm(g * 6.0 + vec3(3.1), 4));
            float rift = exp(-sq(b / 0.03));
            float lane = 1.0 - 0.65 * dust * (0.3 + 0.7 * rift) * smoothstep(0.0, 0.4, disc + bulge);
            float grain = 1.0 + 0.35 * uePerlin(g * 220.0) + 0.2 * uePerlin(g * 520.0);
            vec3 warm = vec3(1.0, 0.82, 0.58);
            vec3 cool = vec3(0.78, 0.88, 1.0);
            vec3 c = (cool * disc * 0.55 + warm * bulge * 1.5) * lane * grain;
            return uSkyGain * (c * 2.2e-3 + vec3(2.5e-5));
        }

        vec3 effectsBackground(vec3 dir) { return ueGalaxy(dir); }
        """;

    static final String NO_BACKGROUND = """
        vec3 effectsBackground(vec3 dir) { return vec3(0.0); }
        """;

    static final String SKY_FS = """
        in vec2 vUv;
        out vec4 fragColor;
        uniform vec3 uCamR;
        uniform vec3 uCamU;
        uniform vec3 uCamF;
        uniform vec2 uTanHalf;
        uniform float uPre;
        void main() {
            vec2 ndc = vUv * 2.0 - 1.0;
            vec3 rdObs = normalize(uCamF + uCamR * (ndc.x * uTanHalf.x) + uCamU * (ndc.y * uTanHalf.y));
            vec3 rd = dopUnaberrate(rdObs);
            vec3 c = ueGalaxy(rd);
            c = dopApply(c, rdObs, 5500.0);
            fragColor = vec4(min(c * uPre, vec3(6.0e4)), 1.0);
        }
        """;

    // ---- stars: point sprites. Renderer gives per star: unit direction camera -> star (double on the CPU, then float), illuminance in lux, temperature ----
    static final String STAR_VS = """
        #version 330 core
        layout(location = 0) in vec3 aDir;
        layout(location = 1) in float aFlux;
        layout(location = 2) in float aTemp;
        uniform vec3 uCamR;
        uniform vec3 uCamU;
        uniform vec3 uCamF;
        uniform vec2 uTanHalf;
        flat out float vFlux;
        flat out float vTemp;
        flat out float vSigma;
        flat out float vSize;
        void main() {
            float z = dot(aDir, uCamF);
            vFlux = aFlux;
            vTemp = aTemp;
            if (z <= 0.01 || aFlux < 5.0e-10) {
                gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
                gl_PointSize = 0.0;
                vSigma = 1.0;
                vSize = 1.0;
                return;
            }
            vec2 ndc = vec2(dot(aDir, uCamR) / (z * uTanHalf.x), dot(aDir, uCamU) / (z * uTanHalf.y));
            gl_Position = vec4(ndc, 0.0, 1.0);
            vSigma = 0.65 + 0.22 * log2(1.0 + aFlux / 1.0e-7);
            vSize = clamp(6.0 * vSigma + 1.0, 3.0, 64.0);
            gl_PointSize = vSize;
        }
        """;

    static final String STAR_FS = """
        flat in float vFlux;
        flat in float vTemp;
        flat in float vSigma;
        flat in float vSize;
        out vec4 fragColor;
        uniform float uPre;
        uniform float uPixAng;
        void main() {
            vec2 p = (gl_PointCoord - 0.5) * vSize;
            float r2 = dot(p, p);
            float g = exp(-0.5 * r2 / (vSigma * vSigma)) / (TAU * vSigma * vSigma);
            vec3 bb = bbRgb(vTemp);
            vec3 col = bb / max(luminance(bb), 1e-20);
            vec3 rad = col * (vFlux * g / (uPixAng * uPixAng));
            fragColor = vec4(min(rad * uPre, vec3(6.0e4)), 1.0);
        }
        """;

    // ---- the body pass ---------------------------------------------------------------------------------------------
    static final String BODY_VS = """
        #version 330 core
        uniform vec4 uRect;      // NDC rectangle: x0, y0, x1, y1. Draw 4 vertices as GL_TRIANGLE_STRIP with an empty VAO.
        out vec2 vNdc;
        void main() {
            vec2 p = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
            vec2 ndc = mix(uRect.xy, uRect.zw, p);
            vNdc = ndc;
            gl_Position = vec4(ndc, 0.0, 1.0);
        }
        """;

    static final String BODY_FS = """
        in vec2 vNdc;
        out vec4 fragColor;
        uniform vec3 uCamR;
        uniform vec3 uCamU;
        uniform vec3 uCamF;
        uniform vec2 uTanHalf;
        uniform float uPre;
        uniform float uLogC;
        uniform float uPixAng;
        uniform float uBDist;         // camera distance from the body centre (m)
        uniform vec3 uBUp;            // unit vector from the body centre to the camera (world)
        uniform float uShellR;        // radius of everything this pass can draw (Shaders.shellRadius)
        uniform int uTerrain;         // 1 = tiles are drawn (depth in uDepth), only atmosphere / effects here
        uniform sampler2D uDepth;     // log depth written by the terrain pass
        uniform float uStarT;         // temperature of the light (the star's own when uType == 3)
        uniform float uRsOverR;       // Schwarzschild radius / body radius
        uniform float uRsOverD;       // Schwarzschild radius / camera distance
        uniform int uHasClouds;
        uniform int uHasAurora;

        void main() {
            vec3 rdObs = normalize(uCamF + uCamR * (vNdc.x * uTanHalf.x) + uCamU * (vNdc.y * uTanHalf.y));
            vec3 rd = dopUnaberrate(rdObs);
            vec3 oc = uBUp * uBDist;
            vec3 ocB = oc * uM;
            vec3 rdB = rd * uM;
            float Rm = ueRmean();
            float Ratm = Rm + max(uAtmH, 0.0);
            vec3 L = uSunDir;
            vec3 LB = L * uM;

            float s0;
            float s1;
            if (!ueSphere(oc, rd, uShellR, s0, s1) || s1 <= 0.0) discard;

            // gravitational + kinematic + cosmological colour shift of what this pass draws
            float gShift = shCombine(dopFactorFromObs(rdObs), shGravStatic(uRsOverR, uRsOverD));

            // ---- stars: photosphere with limb darkening, granulation and spots, plus the corona (additive) -----------------------
            if (uType == 3) {
                float t0;
                float t1;
                vec3 bb = bbRgb(uStarT);
                vec3 cs = vec3(0.0);
                float alphaS = 0.0;
                if (ueSphere(oc, rd, uR, t0, t1) && t0 > 0.0) {
                    vec3 p = oc + rd * t0;
                    vec3 nW = normalize(p);
                    float om = 1.0 - max(dot(nW, -rd), 0.0);
                    float limb = max(1.0 - 0.47 * om - 0.23 * om * om, 0.05);
                    vec3 nBf = nW * uM;
                    float gran = 1.0 + 0.10 * ueFbm(nBf * 90.0, 3);
                    float spot = 1.0 - 0.45 * smoothstep(0.58, 0.68, 0.5 + 0.5 * ueFbm(nBf * 6.0 + vec3(4.4), 3));
                    cs = bb * (limb * gran * spot);
                    alphaS = 1.0;
                } else {
                    float x = length(cross(oc, rd)) / uR;
                    if (x > 1.0 && x < 12.0) cs = bb * (2.0e-6 * pow(x, -3.0));
                }
                cs = shApply(cs, gShift, uStarT);
                fragColor = vec4(min(cs * uPre, vec3(6.0e4)), alphaS);
                return;
            }

            // ---- the opaque surface: terrain depth, or the ray-traced ellipsoid ------------------------------------------------
            float tSurf = 1.0e30;
            bool hitSurf = false;
            float e0;
            float e1;
            bool hitEll = ueEllipsoid(ocB, rdB, uR, uFlat, e0, e1);
            if (uTerrain != 0) {
                float dp = texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r;
                if (dp < 1.0) {
                    float w = exp2(2.0 * dp / uLogC) - 1.0;
                    tSurf = w / max(dot(rdObs, uCamF), 1e-4);
                    hitSurf = true;
                }
            } else if (hitEll && e0 > 0.0) {
                tSurf = e0;
                hitSurf = true;
            }

            vec3 col = vec3(0.0);
            if (uTerrain == 0 && hitSurf) {
                vec3 pB = ocB + rdB * tSurf;
                vec3 nG = ueEllNormal(pB, uFlat);
                vec3 dBF = normalize(pB);
                vec3 vB = -rdB;
                float cosv = max(dot(nG, vB), 0.12);
                float fpM = tSurf * uPixAng / cosv;
                float footAng = fpM / uR;
                float lod = ueLodFor(footAng);
                UeSurf s = ueFetch(dBF, lod);
                vec3 pm = uMicroOff + rdB * tSurf;
                vec3 n = nG;
                if (uKind == 6) {
                    s.albedo = ueGiantAlbedo(dBF, lod, footAng);
                } else {
                    s.albedo = ueMicroAlbedo(s.albedo, pm, fpM);
                    n = ueMicroNormal(nG, pm, fpM);
                }
                col = ueSurfaceRadiance(pB, pm, n, nG, vB, s, s.water, 30.0, fpM);
            }

            // ---- rings: the equatorial plane, lit from either side, shadowed by the planet, transmitting what is behind ------------
            float bgTrans = (hitSurf && uTerrain == 0) ? 0.0 : 1.0;
            if (uHasRing != 0 && abs(rdB.z) > 1e-5) {
                float tr = -ocB.z / rdB.z;
                if (tr > 0.0 && tr < tSurf) {
                    vec3 q = ocB + rdB * tr;
                    float r = length(q.xy);
                    if (r > uRingIn && r < uRingOut) {
                        float rtm = (uRingOut - uRingIn) / float(textureSize(uRing, 0).x);
                        float fpR = tr * uPixAng / max(abs(rdB.z), 0.1);
                        float lodR = clamp(log2(max(fpR / rtm, 1.0)), 0.0, 8.0);
                        vec4 rt = ueRingTex(r, lodR);
                        float tau = -log(max(1.0 - rt.a, 0.002));
                        float m0 = max(abs(LB.z), 0.02);
                        float mv = max(abs(rdB.z), 0.02);
                        bool sameSide = LB.z * ocB.z >= 0.0;
                        vec3 omega = rt.rgb;
                        float F;
                        if (sameSide) {
                            F = (m0 / (m0 + mv)) * (1.0 - exp(-tau * (1.0 / m0 + 1.0 / mv)));
                        } else {
                            float ex0 = exp(-tau / m0);
                            float exv = exp(-tau / mv);
                            F = abs(m0 - mv) < 1e-3 ? (tau / m0) * ex0 : (m0 / (m0 - mv)) * (ex0 - exv);
                            F *= 1.0 + 3.0 * pow(max(dot(rd, L), 0.0), 8.0);
                        }
                        vec3 qW = uM * q;
                        float b = dot(qW, L);
                        float vis = 1.0;
                        if (b < 0.0) {
                            float dperp = length(cross(qW, L));
                            float w = max(-b * uSunAng, 1.0);
                            vis = smoothstep(-w, w, dperp - Rm);
                        }
                        vec3 ringRad = omega * F * (uSunCol * uSunLux * vis / PI);
                        float ringT = exp(-tau / mv);
                        col = ringRad + ringT * col;
                        bgTrans *= ringT;
                    }
                }
            }

            // ---- atmosphere: ray-marched single scattering from the camera to the surface (or out of the shell) ---------------
            vec3 Tatm = vec3(1.0);
            if (uAtmH > 0.0) {
                float a0;
                float a1;
                if (ueSphere(oc, rd, Ratm, a0, a1) && a1 > 0.0) {
                    float ta = max(a0, 0.0);
                    float tb = min(a1, tSurf);
                    if (tb > ta) {
                        vec3 ins = ueInscatter(oc, rd, ta, tb, L, 20, Tatm);
                        float ecl = ueEclipse(oc + rd * (0.5 * (ta + tb)), L);
                        col = col * Tatm + ins * uSunCol * uSunLux * ecl;
                        bgTrans *= dot(Tatm, vec3(1.0 / 3.0));
                    }
                }
            }

            // ---- effects, clipped by tScene (km for clouds and aurora) --------------------------------------------------------
            float tSceneKm = tSurf * 1.0e-3;
            if (uHasClouds != 0) {
                float Tc;
                vec3 cl = cloudsRadiance(rd, tSceneKm, Tc);
                col = col * Tc + cl;
                bgTrans *= Tc;
            }
            if (uHasAurora != 0) col += auroraAirglow(vec3(0.0), rd, tSceneKm);

            col = shApply(col, gShift, uStarT);
            float alpha = (hitSurf && uTerrain == 0) ? 1.0 : saturate(1.0 - bgTrans);
            fragColor = vec4(min(col * uPre, vec3(6.0e4)), alpha);
        }
        """;

    // ---- black hole (and anything the Effects GR trace owns: discs, lensing, neutron-star style lensed backgrounds) --------------------
    static final String BH_FS = """
        in vec2 vUv;
        out vec4 fragColor;
        uniform vec3 uCamR;
        uniform vec3 uCamU;
        uniform vec3 uCamF;
        uniform vec2 uTanHalf;
        uniform float uPre;
        void main() {
            vec2 ndc = vUv * 2.0 - 1.0;
            vec3 rdObs = normalize(uCamF + uCamR * (ndc.x * uTanHalf.x) + uCamU * (ndc.y * uTanHalf.y));
            vec3 c = blackHoleRadiance(rdObs, gl_FragCoord.xy);
            fragColor = vec4(min(c * uPre, vec3(6.0e4)), 1.0);
        }
        """;

    // ---- screen-wide overlay: Effects.Flames (metres) clipped by the terrain depth ------------------------------------------------
    static final String OVERLAY_FS = """
        in vec2 vUv;
        out vec4 fragColor;
        uniform vec3 uCamR;
        uniform vec3 uCamU;
        uniform vec3 uCamF;
        uniform vec2 uTanHalf;
        uniform float uPre;
        uniform float uLogC;
        uniform int uHasDepth;
        uniform sampler2D uDepth;
        void main() {
            vec2 ndc = vUv * 2.0 - 1.0;
            vec3 rdObs = normalize(uCamF + uCamR * (ndc.x * uTanHalf.x) + uCamU * (ndc.y * uTanHalf.y));
            vec3 rd = dopUnaberrate(rdObs);
            float tScene = 1.0e30;
            if (uHasDepth != 0) {
                float dp = texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r;
                if (dp < 1.0) tScene = (exp2(2.0 * dp / uLogC) - 1.0) / max(dot(rdObs, uCamF), 1e-4);
            }
            float Tf;
            vec3 fl = flameRadiance(vec3(0.0), rd, tScene, Tf);
            fragColor = vec4(min(fl * uPre, vec3(6.0e4)), saturate(1.0 - Tf));
        }
        """;

    // ---- post: bloom, adaptation measurement, tone map (Effects.Exposure), motion blur, HUD ------------------------------------------
    static final String DOWN_FS = """
        #version 330 core
        in vec2 vUv;
        out vec4 fragColor;
        uniform sampler2D uSrc;
        uniform vec2 uTexel;     // 1 / size of the SOURCE
        uniform int uFirst;      // 1 on the first pass: Karis average so single hot pixels do not flicker
        vec3 tap(vec2 o) { return texture(uSrc, vUv + o * uTexel).rgb; }
        float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
        float kw(vec3 c) { return 1.0 / (1.0 + luma(c)); }
        void main() {
            vec3 a = tap(vec2(-2.0, -2.0));
            vec3 b = tap(vec2(0.0, -2.0));
            vec3 c = tap(vec2(2.0, -2.0));
            vec3 d = tap(vec2(-1.0, -1.0));
            vec3 e = tap(vec2(1.0, -1.0));
            vec3 f = tap(vec2(-2.0, 0.0));
            vec3 g = tap(vec2(0.0, 0.0));
            vec3 h = tap(vec2(2.0, 0.0));
            vec3 i = tap(vec2(-1.0, 1.0));
            vec3 j = tap(vec2(1.0, 1.0));
            vec3 k = tap(vec2(-2.0, 2.0));
            vec3 l = tap(vec2(0.0, 2.0));
            vec3 m = tap(vec2(2.0, 2.0));
            vec3 r;
            if (uFirst != 0) {
                vec3 g0 = (a + b + f + g) * 0.25;
                vec3 g1 = (b + c + g + h) * 0.25;
                vec3 g2 = (f + g + k + l) * 0.25;
                vec3 g3 = (g + h + l + m) * 0.25;
                vec3 g4 = (d + e + i + j) * 0.25;
                float w0 = kw(g0);
                float w1 = kw(g1);
                float w2 = kw(g2);
                float w3 = kw(g3);
                float w4 = kw(g4);
                r = (g0 * w0 + g1 * w1 + g2 * w2 + g3 * w3) * 0.125 + g4 * w4 * 0.5;
                r /= max((w0 + w1 + w2 + w3) * 0.125 + w4 * 0.5, 1e-6);
            } else {
                r = (a + c + k + m) * 0.03125 + (b + f + h + l) * 0.0625 + (d + e + i + j) * 0.125 + g * 0.125;
            }
            fragColor = vec4(r, 1.0);
        }
        """;

    static final String UP_FS = """
        #version 330 core
        in vec2 vUv;
        out vec4 fragColor;
        uniform sampler2D uSrc;
        uniform vec2 uTexel;     // 1 / size of the source (the smaller level)
        uniform float uRadius;   // 1.0
        uniform float uWeight;   // contribution of this level when blended additively
        void main() {
            vec2 t = uTexel * uRadius;
            vec3 r = texture(uSrc, vUv + vec2(-t.x, -t.y)).rgb + texture(uSrc, vUv + vec2(t.x, -t.y)).rgb
                   + texture(uSrc, vUv + vec2(-t.x, t.y)).rgb + texture(uSrc, vUv + vec2(t.x, t.y)).rgb;
            r += 2.0 * (texture(uSrc, vUv + vec2(0.0, -t.y)).rgb + texture(uSrc, vUv + vec2(0.0, t.y)).rgb
                      + texture(uSrc, vUv + vec2(-t.x, 0.0)).rgb + texture(uSrc, vUv + vec2(t.x, 0.0)).rgb);
            r += 4.0 * texture(uSrc, vUv).rgb;
            fragColor = vec4(r * (uWeight / 16.0), 1.0);
        }
        """;

    // log luminance of the scene (cd/m^2) into an R16F / R32F target; Renderer mips it to 1x1 and reads exp(mean) back for Exposure.update
    static final String LUM_FS = """
        in vec2 vUv;
        out vec4 fragColor;
        uniform sampler2D uSrc;
        uniform float uPre;
        void main() {
            vec3 c = texture(uSrc, vUv).rgb / max(uPre, 1e-12);
            fragColor = vec4(log(max(luminance(c), 1.0e-6)), 0.0, 0.0, 1.0);
        }
        """;

    static final String TONE_FS = """
        in vec2 vUv;
        out vec4 fragColor;
        uniform sampler2D uScene;
        uniform sampler2D uBloom;
        uniform float uPre;
        uniform float uBloomK;
        void main() {
            vec3 hdr = texture(uScene, vUv).rgb / max(uPre, 1e-12);
            hdr += texture(uBloom, vUv).rgb / max(uPre, 1e-12) * uBloomK;
            vec3 c = expEyeApply(hdr, vUv);
            c += (ign(gl_FragCoord.xy) - 0.5) / 255.0;
            fragColor = vec4(c, 1.0);
        }
        """;

    static final String MBLUR_FS = """
        in vec2 vUv;
        out vec4 fragColor;
        void main() { fragColor = motionBlur(vUv); }
        """;

    // HUD: a quad from uRect (NDC) showing a premultiplied-by-us ARGB texture in display space, drawn after the tone map
    static final String HUD_VS = """
        #version 330 core
        uniform vec4 uRect;
        out vec2 vUv;
        void main() {
            vec2 p = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
            vUv = vec2(p.x, 1.0 - p.y);
            gl_Position = vec4(mix(uRect.xy, uRect.zw, p), 0.0, 1.0);
        }
        """;

    static final String HUD_FS = """
        #version 330 core
        in vec2 vUv;
        out vec4 fragColor;
        uniform sampler2D uTex;
        uniform float uOpacity;
        void main() {
            vec4 c = texture(uTex, vUv);
            fragColor = vec4(c.rgb * c.a, c.a) * uOpacity;
        }
        """;

    // ============================================================================================================
    //  LOOK: per-body appearance and the custom controls of the effect shaders
    //  Everything a body can be tuned with lives here: surface grading, ocean, city lights, atmosphere, and the cloud controls
    //  (thickness, volume, density, coverage, saturation, brightness, speed, tint...) that are forwarded to Effects.Clouds.
    //  Fields left at NaN mean "keep what the preset says".
    // ============================================================================================================

    public static final class Look {
        // surface
        public double saturation = 1.0, contrast = 1.0, albedoScale = 1.0, brightness = 1.0, microDetail = 1.0;
        public double lightsLuminance = 0.8, oceanRoughness = 0.07, bump = 1.0, cloudShadow = 0.6;
        /** Water-leaving reflectance (not radiance): deep and shallow. */
        public double[] oceanDeep = {0.004, 0.018, 0.05}, oceanShallow = {0.02, 0.09, 0.12};
        // atmosphere: values above 0 / non-null replace what Universe.Body holds
        public double atmosphereHeight, hR, hM, betaM, mieG = 0.76, ambient = 0.25;
        public double[] betaR, betaO, ozone = {0.0, 0.0};
        // clouds and aurora
        public boolean clouds, cloudMap, aurora;
        // aurora and airglow (Effects.Aurora): kilorayleigh of the green 557.7, red 630.0 and blue 427.8 nm lines, activity (1 = quiet),
        // magnetic latitude of the oval at midnight and its poleward shift at noon (degrees), how far the magnetic axis leans from the spin axis
        // and toward which body-fixed longitude (degrees), airglow kilorayleigh (green, red, sodium) and gravity-wave strength
        public double auroraGreenKR = 8.0, auroraRedKR = 2.0, auroraBlueKR = 3.0, auroraActivity = 1.0, auroraOvalDeg = 67.0, auroraDayShiftDeg = 9.0;
        public double magneticTiltDeg = 9.3, magneticAzimuthDeg = -72.7;
        public double airglowGreenKR = 0.25, airglowRedKR = 0.05, airglowSodiumKR = 0.03, airglowWaves = 0.35;
        public int cloudPreset = Effects.Clouds.EARTH;
        public double cloudBaseKm = 1.0, cloudThicknessKm = 5.0, cloudHeightM = 3500.0;
        public double cloudCoverage = Double.NaN, cloudVolume = Double.NaN, cloudDensity = Double.NaN, cloudContrast = Double.NaN,
                cloudSaturation = Double.NaN, cloudBrightness = Double.NaN, cloudSpeed = Double.NaN, cloudRotation = Double.NaN,
                cloudShear = Double.NaN, cloudTurbulence = Double.NaN, cloudErosion = Double.NaN;
        public double[] cloudTint, cloudTintB;

        public Look cloudLayer(double baseKm, double thicknessKm) { cloudBaseKm = baseKm; cloudThicknessKm = thicknessKm; cloudHeightM = (baseKm + 0.5 * thicknessKm) * 1e3; return this; }

        /** Sensible defaults per body, by name (Earth, Venus, Mars, Jupiter, Saturn, Uranus, Neptune, Titan); everything else is a plain rock. */
        public static Look forBody(Universe.Body b) {
            Look l = new Look();
            String n = b.name == null ? "" : b.name.toLowerCase(Locale.ROOT);
            switch (n) {
                case "earth":
                    l.clouds = true; l.cloudMap = true; l.aurora = true; l.cloudPreset = Effects.Clouds.EARTH;
                    l.cloudLayer(1.0, 5.0); l.ozone = new double[]{25e3, 15e3};
                    l.lightsLuminance = 0.8; l.oceanRoughness = 0.07;
                    l.auroraGreenKR = 8.0; l.auroraRedKR = 2.0; l.auroraBlueKR = 3.0; l.auroraActivity = 1.0;
                    l.auroraOvalDeg = 67.0; l.auroraDayShiftDeg = 9.0; l.magneticTiltDeg = 9.3; l.magneticAzimuthDeg = -72.7;
                    break;
                case "venus":
                    l.clouds = true; l.cloudMap = true; l.cloudPreset = Effects.Clouds.VENUS; l.cloudLayer(48.0, 20.0);
                    l.atmosphereHeight = 90e3; l.hR = 6e3; l.hM = 4e3; l.betaM = 2.5e-5; l.mieG = 0.7; l.ambient = 0.35;
                    l.betaR = new double[]{2.0e-5, 3.5e-5, 6.0e-5};
                    break;
                case "mars":
                    l.clouds = true; l.cloudMap = false; l.cloudPreset = Effects.Clouds.MARS; l.cloudLayer(12.0, 8.0);
                    break;
                case "jupiter":
                    l.aurora = true; l.cloudPreset = Effects.Clouds.JUPITER; l.cloudLayer(5.0, 60.0);
                    l.atmosphereHeight = 120e3; l.hR = 27e3; l.hM = 12e3; l.betaM = 1.2e-6; l.mieG = 0.5; l.ambient = 0.30;
                    l.betaR = new double[]{1.5e-6, 3.2e-6, 7.5e-6};
                    l.saturation = 1.10; l.contrast = 1.08; l.microDetail = 1.0;
                    // Jupiter's visible aurora is faint and pink-red (hydrogen); the strong emission is ultraviolet and infrared
                    l.auroraGreenKR = 0.4; l.auroraRedKR = 3.0; l.auroraBlueKR = 0.8; l.auroraActivity = 1.5;
                    l.auroraOvalDeg = 74.0; l.auroraDayShiftDeg = 4.0; l.magneticTiltDeg = 9.6; l.magneticAzimuthDeg = 202.0;
                    l.airglowGreenKR = 0.0; l.airglowRedKR = 0.0; l.airglowSodiumKR = 0.0; l.airglowWaves = 0.0;
                    break;
                case "saturn":
                    l.aurora = true; l.cloudPreset = Effects.Clouds.SATURN; l.cloudLayer(5.0, 80.0);
                    l.atmosphereHeight = 150e3; l.hR = 59e3; l.hM = 20e3; l.betaM = 6.0e-7; l.mieG = 0.5; l.ambient = 0.30;
                    l.betaR = new double[]{8.0e-7, 1.7e-6, 4.0e-6};
                    l.saturation = 1.05;
                    l.auroraGreenKR = 0.2; l.auroraRedKR = 1.2; l.auroraBlueKR = 0.5; l.auroraActivity = 1.0;
                    l.auroraOvalDeg = 76.0; l.auroraDayShiftDeg = 3.0; l.magneticTiltDeg = 0.0; l.magneticAzimuthDeg = 0.0;
                    l.airglowGreenKR = 0.0; l.airglowRedKR = 0.0; l.airglowSodiumKR = 0.0; l.airglowWaves = 0.0;
                    break;
                case "uranus":
                case "neptune":
                    l.cloudPreset = Effects.Clouds.JUPITER; l.cloudLayer(5.0, 50.0);
                    l.atmosphereHeight = 100e3; l.hR = 28e3; l.hM = 12e3; l.betaM = 4.0e-7; l.mieG = 0.5; l.ambient = 0.30;
                    l.betaR = new double[]{2.0e-6, 4.5e-6, 1.0e-5};
                    l.betaO = new double[]{1.1e-5, 1.5e-6, 0.0};     // methane eats the red: cyan and blue
                    break;
                case "titan":
                    l.clouds = true; l.cloudMap = false; l.cloudPreset = Effects.Clouds.TITAN; l.cloudLayer(40.0, 60.0);
                    l.atmosphereHeight = 500e3; l.hR = 40e3; l.hM = 40e3; l.betaM = 3.0e-5; l.mieG = 0.6; l.ambient = 0.40;
                    l.betaR = new double[]{1.0e-6, 2.0e-6, 5.0e-6};
                    l.betaO = new double[]{0.0, 2.0e-6, 6.0e-6};
                    break;
                default:
                    break;
            }
            return l;
        }

        /** Pushes this look's appearance into the shared Clouds effect instance. Placement and time are set separately (Shaders.placeClouds). */
        public void configureClouds(Effects.Clouds c, double[] bodyToWorld) {
            c.look(Effects.Clouds.preset(cloudPreset));
            c.layer(cloudBaseKm, cloudThicknessKm);
            if (!Double.isNaN(cloudCoverage)) c.coverage(cloudCoverage);
            if (!Double.isNaN(cloudVolume)) c.volume(cloudVolume);
            if (!Double.isNaN(cloudDensity)) c.density(cloudDensity);
            if (!Double.isNaN(cloudContrast)) c.contrast(cloudContrast);
            if (!Double.isNaN(cloudSaturation)) c.saturation(cloudSaturation);
            if (!Double.isNaN(cloudBrightness)) c.brightness(cloudBrightness);
            if (!Double.isNaN(cloudTurbulence)) c.turbulence(cloudTurbulence);
            if (!Double.isNaN(cloudErosion)) c.detail(cloudErosion, 5.0, 1.0);
            if (cloudTint != null) c.tint(cloudTint[0], cloudTint[1], cloudTint[2]);
            if (cloudTintB != null) c.tintB(cloudTintB[0], cloudTintB[1], cloudTintB[2]);
            if (!Double.isNaN(cloudSpeed) || !Double.isNaN(cloudRotation) || !Double.isNaN(cloudShear)) {
                c.motion(Double.isNaN(cloudSpeed) ? c.speed() : cloudSpeed, Double.isNaN(cloudRotation) ? c.rotation() : cloudRotation, Double.isNaN(cloudShear) ? c.shear() : cloudShear);
            }
            c.mapCover(cloudMap, bodyToWorld);
            c.enabled(clouds);
        }

        /** After calibrate: uLookA.z. meanLinearAlbedo = average linear luminance of the baked cube (read back from the smallest mip). */
        public Look calibrate(double meanLinearAlbedo, Universe.Body b) {
            if (meanLinearAlbedo > 1e-4 && b.target > 0.0) albedoScale = clamp(b.target / meanLinearAlbedo, 0.25, 4.0);
            return this;
        }

        /** Pushes this look's aurora and airglow into the shared Aurora effect instance and switches it on or off. Placement is Shaders.placeAurora. */
        public void configureAurora(Effects.Aurora a) {
            a.brightness(auroraGreenKR, auroraRedKR, auroraBlueKR).activity(auroraActivity).oval(auroraOvalDeg, auroraDayShiftDeg)
                    .airglow(airglowGreenKR, airglowRedKR, airglowSodiumKR, airglowWaves);
            a.enabled(aurora);
        }

        /** The magnetic axis in the world frame: the dipole leans magneticTiltDeg from the spin axis toward the body-fixed longitude magneticAzimuthDeg. */
        public double[] magneticAxisWorld(double[] bodyToWorld) {
            double t = Math.toRadians(magneticTiltDeg), az = Math.toRadians(magneticAzimuthDeg);
            double bx = Math.sin(t) * Math.cos(az), by = Math.sin(t) * Math.sin(az), bz = Math.cos(t);
            double[] m = bodyToWorld;
            return new double[]{m[0] * bx + m[1] * by + m[2] * bz, m[3] * bx + m[4] * by + m[5] * bz, m[6] * bx + m[7] * by + m[8] * bz};
        }

        public void uploadSurface(Program p) {
            p.f4("uLookA", saturation, contrast, albedoScale * brightness, microDetail);
            p.f4("uLookB", lightsLuminance, oceanRoughness, bump, cloudShadow);
            p.f3("uOceanDeep", oceanDeep);
            p.f3("uOceanShallow", oceanShallow);
            p.f1("uCloudH", clouds ? cloudHeightM : 0.0);
        }

        public void uploadAtmosphere(Program p, Universe.Body b) {
            p.f1("uAtmH", atmosphereHeight > 0.0 ? atmosphereHeight : b.atmH);
            p.f1("uHR", hR > 0.0 ? hR : Math.max(b.hR, 1.0));
            p.f1("uHM", hM > 0.0 ? hM : Math.max(b.hM, 1.0));
            p.f1("uBetaM", betaM > 0.0 ? betaM : b.betaM);
            p.f3("uBetaR", betaR != null ? betaR : b.betaR);
            p.f3("uBetaO", betaO != null ? betaO : b.betaO);
            p.f2("uOzone", ozone[0], ozone[1]);
            p.f1("uMieG", mieG);
            p.f1("uAtmAmb", ambient);
        }
    }

    /** The Terrain.Profile kind of a body, by name and type (the same split Universe.Terrain uses). */
    public static int kindOf(Universe.Body b) {
        String n = b.name == null ? "" : b.name.toLowerCase(Locale.ROOT);
        switch (n) {
            case "earth": return K_EARTH;
            case "mars": return K_MARS;
            case "venus": return K_VENUS;
            case "titan": return K_ICE;
            case "jupiter": case "saturn": case "uranus": case "neptune": return K_GIANT;
            default: break;
        }
        if (b.type == T_STAR || b.type == T_BLACK_HOLE) return K_NONE;
        if (b.type == T_GAS) return K_GIANT;
        if (b.type == T_ATMOSPHERE) return K_MARS;
        return K_AIRLESS;
    }

    // ---- uniform helpers: Renderer calls these so the uniform names live in one file ----------------------------------------------------

    /** Camera: world axes, tan of the half field of view, angle of one pixel, pre-exposure, log depth coefficient. */
    public static void uploadView(Program p, double[] camR, double[] camU, double[] camF, double tanHalfX, double tanHalfY, double pixelAngle, double preExposure, double logC) {
        p.f3("uCamR", camR);
        p.f3("uCamU", camU);
        p.f3("uCamF", camF);
        p.f2("uTanHalf", tanHalfX, tanHalfY);
        p.f1("uPixAng", pixelAngle);
        p.f1("uPre", preExposure);
        p.f1("uLogC", logC);
    }

    /** The star lighting the body: direction (world, unit), illuminance (lux), angular radius (rad), temperature (K). */
    public static void uploadSun(Program p, double[] dirWorld, double lux, double angularRadius, double kelvin) {
        p.f3("uSunDir", dirWorld);
        p.f1("uSunLux", lux);
        p.f1("uSunAng", angularRadius);
        p.f3("uSunCol", sunColor(kelvin));
        p.f1("uStarT", kelvin);
    }

    /**
     * The body's frame: bodyToWorld = Universe.rotMat row-major, camRelCentreWorld = camera minus body centre in world metres (double).
     * Sets uM, uBDist, uBUp, uCamBF and uMicroOff (the camera in the body-fixed frame wrapped to 4096 m, computed in double).
     */
    public static void uploadFrame(Program p, double[] bodyToWorld, double[] camRelCentreWorld) {
        double[] m = bodyToWorld;
        double x = camRelCentreWorld[0], y = camRelCentreWorld[1], z = camRelCentreWorld[2];
        double bx = m[0] * x + m[3] * y + m[6] * z;      // transpose(M) * c
        double by = m[1] * x + m[4] * y + m[7] * z;
        double bz = m[2] * x + m[5] * y + m[8] * z;
        double d = Math.sqrt(x * x + y * y + z * z);
        p.m3("uM", m);
        p.f1("uBDist", d);
        p.f3("uBUp", x / d, y / d, z / d);
        p.f3("uCamBF", bx, by, bz);
        p.f3("uMicroOff", wrap4096(bx), wrap4096(by), wrap4096(bz));
    }

    private static double wrap4096(double v) { double r = v % 4096.0; return r < 0.0 ? r + 4096.0 : r; }

    /** Per-body constants: radius, flattening, kind, type, cubemap size, rings, look, atmosphere and the shell radius of the body pass. */
    public static void uploadBody(Program p, Universe.Body b, Look look, int kind, int faceSize, boolean hasAux) {
        p.f1("uR", equatorialRadius(b.r, b.flat));
        p.f1("uFlat", b.flat);
        p.i1("uKind", kind);
        p.i1("uType", b.type);
        p.f1("uCubeN", faceSize);
        p.f1("uMaxLod", Math.log(Math.max(2, faceSize)) / Math.log(2.0));
        p.i1("uHasAux", hasAux ? 1 : 0);
        p.i1("uHasRing", b.ringOut > 0.0 ? 1 : 0);
        p.f1("uRingIn", b.ringIn);
        p.f1("uRingOut", b.ringOut);
        p.f1("uShellR", shellRadius(b, look));
        p.i1("uHasClouds", look.clouds ? 1 : 0);
        p.i1("uHasAurora", look.aurora ? 1 : 0);
        look.uploadSurface(p);
        look.uploadAtmosphere(p, b);
    }

    /** Places the Clouds effect: planet centre relative to the camera, sun, time, pixel size. Call after Look.configureClouds. */
    public static void placeClouds(Effects.Clouds c, Universe.Body b, double[] bodyToWorld, double[] camRelCentreWorld, double[] sunDirWorld, double lux, double kelvin, double timeSeconds, double pixelAngle) {
        double[] centreKm = {-camRelCentreWorld[0] * 1e-3, -camRelCentreWorld[1] * 1e-3, -camRelCentreWorld[2] * 1e-3};
        double[] axis = {bodyToWorld[2], bodyToWorld[5], bodyToWorld[8]};
        c.body(centreKm, b.r * 1e-3, axis, sunDirWorld).sun(lux, kelvin).time(timeSeconds).pixelAngle(pixelAngle);
    }

    /** Places the Aurora effect: planet centre relative to the camera, magnetic axis, sun, time, pixel size. Call after Look.configureAurora. */
    public static void placeAurora(Effects.Aurora a, Universe.Body b, Look look, double[] bodyToWorld, double[] camRelCentreWorld, double[] sunDirWorld, double timeSeconds, double pixelAngle) {
        double[] centreKm = {-camRelCentreWorld[0] * 1e-3, -camRelCentreWorld[1] * 1e-3, -camRelCentreWorld[2] * 1e-3};
        a.body(centreKm, b.r * 1e-3, look.magneticAxisWorld(bodyToWorld), sunDirWorld).time(timeSeconds % 100000.0).pixelAngle(pixelAngle);
    }

    /**
     * One call per body per frame, BEFORE Programs.body(fx) and before the effects' upload(program): configures and places Clouds and Aurora
     * (enabled or not according to the Look), so the body program is the right variant and every uniform is set.
     * bodyToWorld = Universe.rotMat row-major; camRelCentreWorld = camera minus body centre in world metres.
     */
    public static void configureEffects(Effects.Suite fx, Universe.Body b, Look look, double[] bodyToWorld, double[] camRelCentreWorld, double[] sunDirWorld, double lux, double kelvin, double timeSeconds, double pixelAngle) {
        look.configureClouds(fx.clouds, bodyToWorld);
        placeClouds(fx.clouds, b, bodyToWorld, camRelCentreWorld, sunDirWorld, lux, kelvin, timeSeconds, pixelAngle);
        look.configureAurora(fx.aurora);
        placeAurora(fx.aurora, b, look, bodyToWorld, camRelCentreWorld, sunDirWorld, timeSeconds, pixelAngle);
    }

    // ============================================================================================================
    //  PROGRAMS: every program of the engine, built once, with fallbacks
    //  Program-per-effect-state: the body, sky, black-hole, overlay, tone and motion-blur programs contain the effects, so they are
    //  rebuilt (and cached) whenever an effect is switched on or off or the cloud map mode changes: ask for them every frame, it is a map lookup.
    // ============================================================================================================

    /** Effect view that is always disabled: composes as its stub. Used to build fallback variants. */
    private static final class Off implements Effects.Effect {
        private final Effects.Effect e;
        Off(Effects.Effect e) { this.e = e; }
        @Override public String name() { return e.name(); }
        @Override public String define() { return e.define(); }
        @Override public int order() { return e.order(); }
        @Override public boolean enabled() { return false; }
        @Override public void enabled(boolean on) { }
        @Override public String glsl() { return e.glsl(); }
        @Override public String stub() { return e.stub(); }
        @Override public void upload(Effects.Uniforms u) { }
        @Override public String[] textures() { return e.textures(); }
    }

    /** Identifies the effect state the composed programs depend on. */
    public static String signature(Effects.Suite fx) {
        StringBuilder s = new StringBuilder();
        for (Effects.Effect e : fx.all()) s.append(e.name()).append(e.enabled() ? '1' : '0');
        s.append(fx.clouds.mapCover() ? 'M' : 'm');
        return s.toString();
    }

    private static Effects.Effect[] variant(Effects.Suite fx, boolean noClouds, boolean noOptional) {
        Effects.Effect[] a = fx.all();
        Effects.Effect[] r = new Effects.Effect[a.length];
        for (int i = 0; i < a.length; i++) {
            Effects.Effect e = a[i];
            boolean optional = e == fx.clouds || e == fx.aurora || e == fx.flames || e == fx.disk || e == fx.lensing || e == fx.relativity;
            boolean off = (noClouds && e == fx.clouds) || (noOptional && optional);
            r[i] = off ? new Off(e) : e;
        }
        return r;
    }

    public static final class Programs {
        /** Built once. Any of them can be null if even its fallback failed (see Env.logFile()); Renderer must skip a null program. */
        public final Program stars, terrain, bake, down, up, lum, hud;
        private final Map<String, Program> cache = new HashMap<>();
        private final Set<String> failed = new HashSet<>();

        private Programs() {
            stars = Program.build("stars", STAR_VS, Effects.compose(join(STAR_FS)));
            terrain = Program.build("terrain", TERRAIN_VS, Effects.compose(join(LIB, SURF, ATMO, TERRAIN_FS)));
            bake = Program.build("bake", Effects.vertexShader(), Effects.compose(join(LIB, SURF, BAKE)));
            down = Program.build("bloom-down", Effects.vertexShader(), DOWN_FS);
            up = Program.build("bloom-up", Effects.vertexShader(), UP_FS);
            lum = Program.build("log-luminance", Effects.vertexShader(), Effects.compose(join(LUM_FS)));
            hud = Program.build("hud", HUD_VS, HUD_FS);
        }

        /** Builds the always-the-same programs. Must run on the GL thread after the context exists. */
        public static Programs build() { return new Programs(); }

        private Program composed(String id, Effects.Suite fx, String vs, String main) {
            String key = id + "|" + signature(fx);
            Program p = cache.get(key);
            if (p != null || failed.contains(key)) return p;
            p = Program.build(id, vs,
                    Effects.compose(main, fx.all()),
                    Effects.compose(main, variant(fx, true, false)),
                    Effects.compose(main, variant(fx, true, true)));
            if (p == null) failed.add(key); else cache.put(key, p);
            return p;
        }

        /** The ray-traced body pass: surface, rings, atmosphere, clouds, aurora, Doppler / Shift. */
        public Program body(Effects.Suite fx) { return composed("body", fx, BODY_VS, join(LIB, SURF, ATMO, NO_BACKGROUND, BODY_FS)); }
        /** Fullscreen Milky Way. */
        public Program sky(Effects.Suite fx) { return composed("sky", fx, Effects.vertexShader(), join(LIB, SKY, SKY_FS)); }
        /** Fullscreen black hole: Effects GR trace with the Milky Way behind it. */
        public Program blackHole(Effects.Suite fx) { return composed("black-hole", fx, Effects.vertexShader(), join(LIB, SKY, BH_FS)); }
        /** Fullscreen flames overlay, clipped by the terrain depth. */
        public Program overlay(Effects.Suite fx) { return composed("overlay", fx, Effects.vertexShader(), join(LIB, NO_BACKGROUND, OVERLAY_FS)); }
        /** Final pass: bloom add, Effects.Exposure eye model, dither. */
        public Program tone(Effects.Suite fx) { return composed("tone", fx, Effects.vertexShader(), join(LIB, NO_BACKGROUND, TONE_FS)); }
        /** Motion blur resolve (Effects.MotionBlur). */
        public Program motionBlur(Effects.Suite fx) { return composed("motion-blur", fx, Effects.vertexShader(), join(NO_BACKGROUND, MBLUR_FS)); }

        public void delete() {
            for (Program p : new Program[]{stars, terrain, bake, down, up, lum, hud}) if (p != null) p.delete();
            for (Program p : cache.values()) p.delete();
            cache.clear();
        }
    }
}
