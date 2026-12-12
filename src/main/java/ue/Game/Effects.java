package ue.Game;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import javax.sound.midi.MidiSystem;
import javax.sound.midi.Receiver;
import javax.sound.midi.Sequencer;
import javax.sound.midi.Synthesizer;
import javax.sound.midi.SysexMessage;
import ue.Env;

/*
 * ============================================================================
 *  EFFECTS  (global, lives directly under Game/)
 * ============================================================================
 *  Every visual effect the engine uses, and nothing else:
 *
 *    1. MotionBlur              strength 1 (fast, light) to 10 (slow, heavy). GPU (GLSL) and CPU (BufferedImage, for the Launcher)
 *    2. Doppler                 kinematic Doppler: aberration, colour shift, beaming, for stars, planets, anything
 *    3. Shift                   redshift and blueshift: gravitational, cosmological and combined, kicks in only when needed
 *    4. Exposure                the human eye (not a camera): adaptation lag, pupil, rods and cones, Sun glare (PSF)
 *    5. GeneralRelativity       null geodesics in curved spacetime (Schwarzschild, first-order frame dragging)
 *    6. GravitationalLensing    3D lenses attached to bodies, only above a perceptible deflection
 *    7. Aurora                  aurora curtains + airglow shells, raymarched, attached to a planet's magnetic field
 *    8. AccretionDisk           thin disk with Doppler beaming, redshift and a photon ring that does not clip
 *    9. Flames                  buoyancy-shaped (sphere in microgravity, teardrop under gravity) raymarched flames
 *   10. Custom                  your own effect, registered the same way (the open slot for anything not listed here)
 *   11. Clouds                  raymarched, ray-traced volumetric clouds with quadtree LOD; thickness, volume, density, colour,
 *                               saturation, speed, rotation all tunable from Java and from GLSL; loops assets/sounds/wind.midi
 *
 *  STRUCTURE OF AN EFFECT
 *    - a Java class with the parameters (validated), CPU maths and upload(Uniforms)
 *    - glsl(): GLSL 330 functions (fragment-shader side), included only when the effect is enabled
 *    - stub(): the same function names as harmless no-ops, so shader code compiles with the effect switched off
 *
 *  HOW TO USE (Renderer.java / Shader.java)
 *    String frag = Effects.compose(myMain, effect1, effect2, ...);   // full fragment shader source
 *    for each effect: effect.upload(uniforms);                       // Uniforms is implemented by Shader.java
 *    your main must define:  vec3 effectsBackground(vec3 dir)        // starfield / sky lookup used by the GR trace
 *    bind the textures listed by effect.textures()  (the blackbody LUT comes from Spectrum.blackbodyLut())
 *
 *  UNITS
 *    metres, kilograms, seconds, radians unless a name says otherwise (km in the lensing, aurora and GR shaders for float
 *    precision; the Java side converts). Radiance is in cd/m^2 (luminance) so the Exposure effect can behave like an eye.
 *    The GR shader works in a frame centred on the black hole, lengths in Schwarzschild radii, spin axis = +z.
 *
 *  HONEST NOTES
 *    - Written without compiling or running anything. GLSL in particular is unverified until your first run.
 *    - Physics follows published models, but it is a real-time approximation, not a full simulation:
 *        GR: exact Schwarzschild light paths; spin only through first-order frame dragging and the Kerr disk velocity,
 *            not a full Kerr geodesic.  Lensing: weak-field point-mass deflection (+ second order and a spin term).
 *        Exposure: the glare PSF is a CIE-style fit written from memory; check the constants against CIE 135/1999
 *            before using it for anything scientific.
 *    - Raytracing and raymarching here are per-pixel shader work (OpenGL 3.3). Nothing needs a compute shader or RT cores.
 * ============================================================================
 */
public final class Effects {
    private Effects() { }

    // ============================================================================================================
    //  HELPERS
    // ============================================================================================================

    public static final double C = 299_792_458.0;
    public static final double G = 6.67430e-11;
    public static final double H_PLANCK = 6.62607015e-34;
    public static final double K_B = 1.380649e-23;
    public static final double SIGMA_SB = 5.670374419e-8;
    public static final double M_PROTON = 1.67262192369e-27;
    public static final double SIGMA_T = 6.6524587321e-29;
    public static final double M_SUN = 1.98841e30;
    public static final double LUMEN_PER_WATT = 683.002;

    public static final int ORDER_DISK = 10, ORDER_DOPPLER = 20, ORDER_SHIFT = 30, ORDER_GR = 40, ORDER_LENS = 50,
            ORDER_AURORA = 60, ORDER_FLAMES = 70, ORDER_EXPOSURE = 80, ORDER_MOTION_BLUR = 90, ORDER_CUSTOM = 100, ORDER_CLOUDS = 55;

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }

    private static double sq(double x) { return x * x; }

    /** GLSL float literal. */
    static String f(double v) { return Double.toString(v); }

    /** What Shader.java provides: named uniform setters. Arrays of vec4 are flat (x, y, z, w, x, y, z, w, ...). */
    public interface Uniforms {
        void f1(String name, double v);
        void f2(String name, double x, double y);
        void f3(String name, double x, double y, double z);
        void f4(String name, double x, double y, double z, double w);
        void i1(String name, int v);
        void f4v(String name, float[] vec4Array);
        /** Column-major 4x4 matrix. */
        void m4(String name, float[] m);
    }

    public interface Effect {
        String name();
        /** Preprocessor symbol defined when this effect is compiled in, e.g. FX_ACCRETION_DISK. */
        String define();
        /** Ordering inside the composed shader (functions must be declared before they are used). */
        int order();
        boolean enabled();
        void enabled(boolean on);
        /** GLSL functions and uniforms for the enabled effect. */
        String glsl();
        /** Same function names, no-ops, used while the effect is disabled. */
        String stub();
        void upload(Uniforms u);
        /** Samplers the renderer must bind, "uniformName: what it holds". */
        String[] textures();
    }

    public abstract static class Fx implements Effect {
        private final String name, define;
        private final int order;
        private boolean on = true;

        protected Fx(String name, String define, int order) {
            this.name = name;
            this.define = define;
            this.order = order;
        }

        @Override public String name() { return name; }
        @Override public String define() { return define; }
        @Override public int order() { return order; }
        @Override public boolean enabled() { return on; }
        @Override public void enabled(boolean on) { this.on = on; }
        @Override public String[] textures() { return new String[0]; }
    }

    /** Tiny 3-vector helpers on double[3]. */
    public static final class V {
        private V() { }
        public static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
        public static double len(double[] a) { return Math.sqrt(dot(a, a)); }
        public static double[] add(double[] a, double[] b) { return new double[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]}; }
        public static double[] sub(double[] a, double[] b) { return new double[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]}; }
        public static double[] scale(double[] a, double k) { return new double[]{a[0] * k, a[1] * k, a[2] * k}; }
        public static double[] cross(double[] a, double[] b) {
            return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
        }
        /** Unit vector; a zero vector returns +z. */
        public static double[] norm(double[] a) {
            double l = len(a);
            return l < 1e-300 ? new double[]{0.0, 0.0, 1.0} : new double[]{a[0] / l, a[1] / l, a[2] / l};
        }
        /** Any unit vector perpendicular to the unit vector z. */
        public static double[] perpendicular(double[] z) {
            double[] t = Math.abs(z[1]) < 0.99 ? new double[]{0.0, 1.0, 0.0} : new double[]{1.0, 0.0, 0.0};
            return norm(cross(t, z));
        }
    }

    /** Physics used by the effects, all on the CPU. */
    public static final class Physics {
        private Physics() { }

        public static double schwarzschildRadius(double massKg) { return 2.0 * G * massKg / (C * C); }

        /** nu_observed / nu_emitted for static emitter and static observer (radii in the same unit as rs). */
        public static double gravitationalRedshift(double rs, double rEmit, double rObs) {
            return Math.sqrt(Math.max(1.0 - rs / rEmit, 0.0) / Math.max(1.0 - rs / rObs, 1e-12));
        }

        /** Rate of a static clock at r relative to a clock at infinity. */
        public static double timeDilation(double rs, double r) { return Math.sqrt(Math.max(1.0 - rs / r, 0.0)); }

        public static double photonSphereRadius(double rs) { return 1.5 * rs; }

        /** Critical impact parameter: the radius of the black hole's shadow as seen from far away. */
        public static double shadowImpactParameter(double rs) { return 1.5 * Math.sqrt(3.0) * rs; }

        public static double horizonRadius(double rs, double spin) {
            double a = clamp(Math.abs(spin), 0.0, 1.0);
            return 0.5 * rs * (1.0 + Math.sqrt(1.0 - a * a));
        }

        /** Innermost stable circular orbit (Bardeen, Press and Teukolsky 1972). */
        public static double iscoRadius(double rs, double spin, boolean prograde) {
            double rg = 0.5 * rs;
            double a = clamp(Math.abs(spin), 0.0, 0.998);
            double z1 = 1.0 + Math.cbrt(1.0 - a * a) * (Math.cbrt(1.0 + a) + Math.cbrt(1.0 - a));
            double z2 = Math.sqrt(3.0 * a * a + z1 * z1);
            double s = prograde ? -1.0 : 1.0;
            return rg * (3.0 + z2 + s * Math.sqrt((3.0 - z1) * (3.0 + z1 + 2.0 * z2)));
        }

        /** Fraction of rest mass turned into radiation by a thin disk reaching the ISCO. */
        public static double radiativeEfficiency(double rs, double rIsco) {
            double x = rIsco / (0.5 * rs);
            return 1.0 - Math.sqrt(1.0 - 2.0 / (3.0 * x));
        }

        public static double eddingtonLuminance(double massKg) { return 4.0 * Math.PI * G * massKg * M_PROTON * C / SIGMA_T; }

        /** Accretion rate in kg/s for a fraction of the Eddington rate. */
        public static double accretionRate(double massKg, double eddingtonFraction, double efficiency) {
            return eddingtonFraction * eddingtonLuminance(massKg) / (efficiency * C * C);
        }

        /** Shakura-Sunyaev temperature scale: T(r) = Ts (r/rs)^-3/4 (1 - sqrt(rIn/r))^1/4. */
        public static double diskTemperatureScale(double massKg, double mdot, double rs) {
            return Math.pow(3.0 * G * massKg * mdot / (8.0 * Math.PI * SIGMA_SB * rs * rs * rs), 0.25);
        }

        public static double lorentzGamma(double beta) { return 1.0 / Math.sqrt(Math.max(1.0 - beta * beta, 1e-18)); }

        /** Velocity (m/s) of an observer, measured in the rest frame of a source. Both velocities are given in the lab frame. */
        public static double[] observerVelocityInSourceFrame(double[] observer, double[] source) {
            double c2 = C * C;
            double gv = 1.0 / Math.sqrt(Math.max(1.0 - V.dot(source, source) / c2, 1e-18));
            double uv = V.dot(observer, source);
            double den = 1.0 - uv / c2;
            double k = gv / (c2 * (1.0 + gv)) * uv;
            double[] out = new double[3];
            for (int i = 0; i < 3; i++) out[i] = (observer[i] / gv - source[i] + k * source[i]) / den;
            return out;
        }

        /**
         * Doppler factor nu_observed / nu_emitted = gamma (1 + beta . n), with beta the observer's velocity in the source's
         * rest frame and n the unit direction to the source (in the source's rest frame). Above 1 is a blueshift.
         */
        public static double dopplerFactor(double[] observerVel, double[] sourceVel, double[] dirToSource) {
            double[] w = observerVelocityInSourceFrame(observerVel, sourceVel);
            double[] beta = V.scale(w, 1.0 / C);
            double g = lorentzGamma(V.len(beta));
            return g * (1.0 + V.dot(beta, dirToSource));
        }

        /** Einstein radius (rad) of a point mass; distances in metres from the observer. */
        public static double einsteinRadius(double massKg, double lensDistance, double sourceDistance) {
            return Math.sqrt(4.0 * G * massKg / (C * C) * (sourceDistance - lensDistance) / (lensDistance * sourceDistance));
        }

        /** Weak-field deflection of light passing a point mass at impact parameter b: 4GM/(c^2 b). */
        public static double weakDeflection(double rs, double b) { return 2.0 * rs / b; }

        /**
         * Lightest body whose deflection at its own surface reaches alphaMin (rad). There is no absolute lower limit in
         * nature (every mass bends light); this is the perceptibility floor for a given display.
         */
        public static double minLensMass(double radiusM, double alphaMin) { return alphaMin * radiusM * C * C / (4.0 * G); }

        /** Pupil diameter in mm for an adaptation luminance in cd/m^2 (Moon and Spencer 1944). */
        public static double pupilDiameterMm(double luminance) {
            return 4.9 - 3.0 * Math.tanh(0.4 * (Math.log10(Math.max(luminance, 1e-6)) + 1.0));
        }

        /** Illuminance at the eye (lux) from a source of given luminance (cd/m^2) and solid angle (sr). */
        public static double illuminance(double luminance, double solidAngle) { return luminance * solidAngle; }
    }

    /** Colour science: Planck radiation, CIE 1931 (Wyman, Sloan and Shirley 2013 fits), linear sRGB. */
    public static final class Spectrum {
        private Spectrum() { }

        public static final double BB_TMIN = 200.0, BB_TMAX = 1.0e8;
        public static final int BB_N = 2048;
        private static float[] lut;

        private static double lobe(double l, double mu, double s1, double s2) {
            double t = (l - mu) / (l < mu ? s1 : s2);
            return Math.exp(-0.5 * t * t);
        }

        public static double xBar(double nm) {
            return 1.056 * lobe(nm, 599.8, 37.9, 31.0) + 0.362 * lobe(nm, 442.0, 16.0, 26.7) - 0.065 * lobe(nm, 501.1, 20.4, 26.2);
        }

        public static double yBar(double nm) {
            return 0.821 * lobe(nm, 568.8, 46.9, 40.5) + 0.286 * lobe(nm, 530.9, 16.3, 31.1);
        }

        public static double zBar(double nm) {
            return 1.217 * lobe(nm, 437.0, 11.8, 36.0) + 0.681 * lobe(nm, 459.0, 26.0, 13.8);
        }

        /** Spectral radiance of a blackbody, W / (m^2 sr m). */
        public static double planck(double nm, double kelvin) {
            double l = nm * 1e-9;
            double x = H_PLANCK * C / (l * K_B * kelvin);
            if (x > 700.0) return 0.0;
            return 2.0 * H_PLANCK * C * C / (l * l * l * l * l) / Math.expm1(x);
        }

        public static double[] xyzToLinearRgb(double x, double y, double z) {
            return new double[]{
                3.2404542 * x - 1.5371385 * y - 0.4985314 * z,
                -0.9692660 * x + 1.8760108 * y + 0.0415560 * z,
                0.0556434 * x - 0.2040259 * y + 1.0572252 * z};
        }

        /** Absolute linear sRGB of a blackbody surface: Y = luminance in cd/m^2. Negative lobes are clamped to zero. */
        public static double[] blackbodyRgb(double kelvin) {
            double x = 0.0, y = 0.0, z = 0.0;
            for (int nm = 360; nm <= 830; nm++) {
                double b = planck(nm, kelvin);
                x += b * xBar(nm);
                y += b * yBar(nm);
                z += b * zBar(nm);
            }
            double k = LUMEN_PER_WATT * 1e-9;
            double[] rgb = xyzToLinearRgb(x * k, y * k, z * k);
            for (int i = 0; i < 3; i++) rgb[i] = Math.max(rgb[i], 0.0);
            return rgb;
        }

        /** Colour of a single wavelength, normalised to luminance 1 (out-of-gamut negatives are clamped, then renormalised). */
        public static double[] wavelengthRgb(double nm) {
            double[] rgb = xyzToLinearRgb(xBar(nm), yBar(nm), zBar(nm));
            for (int i = 0; i < 3; i++) rgb[i] = Math.max(rgb[i], 0.0);
            double y = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
            if (y < 1e-12) return new double[]{0.0, 0.0, 0.0};
            return new double[]{rgb[0] / y, rgb[1] / y, rgb[2] / y};
        }

        /** Luminance (cd/m^2) of an emission line of the given brightness in kilorayleigh (1 R = 1e10 photons per m^2 per s, all directions). */
        public static double kiloRayleighToLuminance(double kR, double nm) {
            double photonsPerSr = kR * 1e13 / (4.0 * Math.PI);
            double energy = H_PLANCK * C / (nm * 1e-9);
            return photonsPerSr * energy * LUMEN_PER_WATT * yBar(nm);
        }

        /** BB_N x 1 RGB32F texture, log-spaced from BB_TMIN to BB_TMAX. Bind it as uBlackbodyLut with linear filtering. */
        public static synchronized float[] blackbodyLut() {
            if (lut == null) {
                float[] a = new float[BB_N * 3];
                double lr = Math.log(BB_TMAX / BB_TMIN);
                for (int i = 0; i < BB_N; i++) {
                    double t = BB_TMIN * Math.exp(lr * i / (BB_N - 1.0));
                    double[] rgb = blackbodyRgb(t);
                    for (int k = 0; k < 3; k++) a[i * 3 + k] = (float) Math.max(rgb[k], 1e-30);
                }
                lut = a;
            }
            return lut;
        }
    }

    // ============================================================================================================
    //  SHARED GLSL, SHADER ASSEMBLY, REGISTRY
    // ============================================================================================================

    /** GLSL shared by every effect. Starts with the #version line, so it must stay first. */
    public static String common() {
        return "#version 330 core\n"
            + "#define PI 3.14159265358979\n"
            + "#define TAU 6.28318530717959\n"
            + "#define BB_TMIN " + f(Spectrum.BB_TMIN) + "\n"
            + "#define BB_TMAX " + f(Spectrum.BB_TMAX) + "\n"
            + "#define BB_N " + f(Spectrum.BB_N) + "\n"
            + COMMON_BODY;
    }

    private static final String COMMON_BODY = """
        uniform sampler2D uBlackbodyLut;   // BB_N x 1 RGB32F, absolute linear RGB of a blackbody (cd/m^2)

        // The renderer's main shader must define this: the sky / starfield seen along a world-space direction.
        vec3 effectsBackground(vec3 dir);

        float saturate(float x) { return clamp(x, 0.0, 1.0); }
        vec3 saturate(vec3 x) { return clamp(x, 0.0, 1.0); }
        float sq(float x) { return x * x; }
        float luminance(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

        // hashes without sine (Hoskins)
        float hash12(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
        float hash13(vec3 p3) { p3 = fract(p3 * 0.1031); p3 += dot(p3, p3.zyx + 31.32); return fract((p3.x + p3.y) * p3.z); }

        // interleaved gradient noise (Jimenez): cheap, well distributed per-pixel jitter
        float ign(vec2 p) { return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }

        float vnoise(vec3 x) {
            vec3 i = floor(x);
            vec3 f = fract(x);
            f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            float n000 = hash13(i);
            float n100 = hash13(i + vec3(1.0, 0.0, 0.0));
            float n010 = hash13(i + vec3(0.0, 1.0, 0.0));
            float n110 = hash13(i + vec3(1.0, 1.0, 0.0));
            float n001 = hash13(i + vec3(0.0, 0.0, 1.0));
            float n101 = hash13(i + vec3(1.0, 0.0, 1.0));
            float n011 = hash13(i + vec3(0.0, 1.0, 1.0));
            float n111 = hash13(i + vec3(1.0, 1.0, 1.0));
            return mix(mix(mix(n000, n100, f.x), mix(n010, n110, f.x), f.y),
                       mix(mix(n001, n101, f.x), mix(n011, n111, f.x), f.y), f.z);
        }

        float fbm3(vec3 p, int oct) {
            float a = 0.5;
            float s = 0.0;
            for (int i = 0; i < 8; ++i) {
                if (i >= oct) break;
                s += a * vnoise(p);
                p = p * 2.03 + vec3(17.1, 5.3, 11.7);
                a *= 0.5;
            }
            return s / (1.0 - exp2(-float(oct)));
        }

        bool raySphere(vec3 ro, vec3 rd, vec3 c, float r, out float t0, out float t1) {
            vec3 oc = ro - c;
            float b = dot(oc, rd);
            float h = b * b - (dot(oc, oc) - r * r);
            if (h < 0.0) { t0 = -1.0; t1 = -1.0; return false; }
            h = sqrt(h);
            t0 = -b - h;
            t1 = -b + h;
            return true;
        }

        // ---- blackbody colour, absolute (cd/m^2) ----
        vec3 bbRgb(float T) {
            float u = log(clamp(T, BB_TMIN, BB_TMAX) / BB_TMIN) / log(BB_TMAX / BB_TMIN);
            return texture(uBlackbodyLut, vec2((u * (BB_N - 1.0) + 0.5) / BB_N, 0.5)).rgb;
        }
        vec3 bbRatio(float T1, float T0) { return bbRgb(T1) / max(bbRgb(T0), vec3(1e-30)); }

        // A surface of temperature T0 whose light is shifted by g = nu_observed / nu_emitted.
        // The observed specific intensity of a blackbody is exactly a blackbody at g*T0 (I_nu / nu^3 is invariant),
        // so colour and brightness both follow bbRatio. Reflected sunlight uses the Sun's temperature as T0.
        vec3 spectralShift(vec3 color, float g, float T0) {
            if (abs(g - 1.0) < 1e-5) return color;
            return color * min(bbRatio(g * T0, T0), vec3(1e12));
        }
        // Unresolved point sources also have their solid angle changed by aberration: flux scales by 1 / g^2.
        vec3 spectralShiftPoint(vec3 color, float g, float T0) { return spectralShift(color, g, T0) / (g * g); }
        """;

    public static String vertexShader() {
        return """
            #version 330 core
            out vec2 vUv;
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    }

    /** Assembles a fragment shader: common code, defines, effect code (disabled effects as stubs), then your main. */
    public static String compose(String fragmentMain, Effect... effects) {
        List<Effect> list = new ArrayList<>();
        Collections.addAll(list, effects);
        Collections.sort(list, new Comparator<Effect>() {
            @Override public int compare(Effect a, Effect b) { return Integer.compare(a.order(), b.order()); }
        });
        StringBuilder s = new StringBuilder(common());
        for (Effect e : list) if (e.enabled()) s.append("#define ").append(e.define()).append('\n');
        for (Effect e : list) {
            s.append("\n// ---- ").append(e.name()).append(e.enabled() ? "" : " (disabled)").append('\n');
            s.append(e.enabled() ? e.glsl() : e.stub()).append('\n');
        }
        s.append('\n').append(fragmentMain);
        return s.toString();
    }

    private static final List<Effect> REGISTRY = new ArrayList<>();

    /** Registers a custom effect so tools can list it. */
    public static synchronized void register(Effect e) { if (!REGISTRY.contains(e)) REGISTRY.add(e); }

    public static synchronized List<Effect> registered() { return Collections.unmodifiableList(new ArrayList<>(REGISTRY)); }

    /** One of every effect, wired together (the disk reads the black hole's mass and spin). */
    public static final class Suite {
        public final MotionBlur motionBlur = new MotionBlur();
        public final Doppler doppler = new Doppler();
        public final Shift shift = new Shift();
        public final Exposure exposure = new Exposure();
        public final GeneralRelativity relativity = new GeneralRelativity();
        public final AccretionDisk disk = new AccretionDisk(relativity);
        public final GravitationalLensing lensing = new GravitationalLensing();
        public final Aurora aurora = new Aurora();
        public final Flames flames = new Flames();
        public final Clouds clouds = new Clouds();

        public Effect[] all() {
            return new Effect[]{disk, doppler, shift, relativity, lensing, clouds, aurora, flames, exposure, motionBlur};
        }
    }

    // ============================================================================================================
    //  1. MOTION BLUR  (Launcher and Game)
    // ============================================================================================================

    /**
     * Motion blur with a single strength from 1 (smoothest and fastest: short shutter, 4 samples) to 10 (heaviest and slowest:
     * a full-frame shutter, 40 samples).
     *
     * GPU: per-pixel gather along the velocity, jittered with interleaved gradient noise, with McGuire-style soft depth
     * ordering so a moving foreground never smears into a still background, and the reverse (no halos).
     * Velocity comes from a velocity buffer or, if none, from reprojecting the depth buffer (also blurs rotations of the
     * camera over the far sky, so stars streak correctly).
     *
     * CPU: {@link #blur(BufferedImage, double, double, double)} does the same directional blur for Swing, in linear light.
     */
    public static final class MotionBlur extends Fx {
        public static final int MAX_SAMPLES = 40;

        private double strength = 5.0;
        private double texelW = 1.0 / 1920.0, texelH = 1.0 / 1080.0;
        private double near = 0.1, far = 0.0;
        private int frame;
        private boolean useVelocityTexture;
        private float[] reproject = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

        public MotionBlur() { super("Motion blur", "FX_MOTION_BLUR", ORDER_MOTION_BLUR); }

        public MotionBlur strength(double s) { strength = clamp(s, 1.0, 10.0); return this; }
        public double strength() { return strength; }
        public int samples() { return sampleCount(strength); }
        public double shutter() { return shutterFraction(strength); }
        public double maxBlurPixels() { return 24.0 + 8.0 * (strength - 1.0); }

        /** 4 samples at strength 1 up to 40 at strength 10. */
        public static int sampleCount(double strength) { return 4 + (int) Math.round((clamp(strength, 1.0, 10.0) - 1.0) * 4.0); }

        /** Fraction of the frame the shutter stays open: 0.10 at strength 1 up to 1.0 (360 degrees) at strength 10. */
        public static double shutterFraction(double strength) { return 0.10 + 0.90 * (clamp(strength, 1.0, 10.0) - 1.0) / 9.0; }

        /** Viewport size, to convert UV velocity to pixels. */
        public MotionBlur viewport(int width, int height) { texelW = 1.0 / Math.max(1, width); texelH = 1.0 / Math.max(1, height); return this; }
        /** Projection planes the depth buffer was rendered with. far = 0 means an infinite far plane. */
        public MotionBlur depthRange(double nearPlane, double farPlane) { near = nearPlane; far = farPlane; return this; }
        public MotionBlur frame(int n) { frame = n; return this; }
        public MotionBlur useVelocityTexture(boolean on) { useVelocityTexture = on; return this; }
        /** previousViewProj * inverse(currentViewProj), column-major. */
        public MotionBlur reprojection(float[] m) { if (m != null && m.length == 16) reproject = m.clone(); return this; }

        @Override public String[] textures() {
            return new String[]{"uMbColor: HDR scene colour", "uMbDepth: NDC depth [0,1]", "uMbVelocity: optional RG16F velocity in UV units"};
        }

        @Override public void upload(Uniforms u) {
            u.f1("uMbShutter", shutter());
            u.i1("uMbSamples", samples());
            u.f1("uMbMaxPx", maxBlurPixels());
            u.i1("uMbUseVelocity", useVelocityTexture ? 1 : 0);
            u.i1("uMbFrame", frame);
            u.f2("uMbTexel", texelW, texelH);
            u.f1("uMbNear", near);
            u.f1("uMbFar", far);
            u.m4("uMbReproject", reproject);
        }

        @Override public String glsl() {
            return """
                #define MB_MAX_SAMPLES 40
                uniform sampler2D uMbColor;
                uniform sampler2D uMbDepth;
                uniform sampler2D uMbVelocity;
                uniform vec2 uMbTexel;
                uniform float uMbShutter;
                uniform float uMbMaxPx;
                uniform int uMbSamples;
                uniform int uMbUseVelocity;
                uniform int uMbFrame;
                uniform float uMbNear;
                uniform float uMbFar;
                uniform mat4 uMbReproject;

                float mbLinear(float d) {
                    if (uMbFar > 0.0) return (2.0 * uMbNear * uMbFar) / (uMbFar + uMbNear - (2.0 * d - 1.0) * (uMbFar - uMbNear));
                    return uMbNear / max(1.0 - d, 1e-9);
                }

                // screen-space motion since the previous frame, in UV units
                vec2 mbVelocity(vec2 uv) {
                    if (uMbUseVelocity == 1) return texture(uMbVelocity, uv).rg;
                    float d = texture(uMbDepth, uv).r;
                    vec4 prev = uMbReproject * vec4(uv * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
                    vec2 puv = (prev.xy / prev.w) * 0.5 + 0.5;
                    return uv - puv;
                }

                float mbSoftZ(float a, float b) { return saturate(1.0 - (a - b) / max(0.1 * min(a, b), 1e-6)); }
                float mbCone(float dist, float len) { return saturate(1.0 - dist / max(0.5 * len, 1e-3)); }
                float mbCyl(float dist, float len) { return 1.0 - smoothstep(0.95 * 0.5 * len, 1.05 * 0.5 * len, dist); }

                vec4 motionBlur(vec2 uv) {
                    vec4 c0 = texture(uMbColor, uv);
                    vec2 v0 = mbVelocity(uv) * uMbShutter;
                    float l0 = length(v0 / uMbTexel);
                    if (l0 < 0.5) return c0;
                    if (l0 > uMbMaxPx) { v0 *= uMbMaxPx / l0; l0 = uMbMaxPx; }
                    float z0 = mbLinear(texture(uMbDepth, uv).r);
                    float jit = ign(gl_FragCoord.xy + float(uMbFrame) * 5.588238) - 0.5;
                    float n = float(uMbSamples);
                    vec3 acc = vec3(0.0);
                    float wsum = 0.0;
                    for (int i = 0; i < MB_MAX_SAMPLES; ++i) {
                        if (i >= uMbSamples) break;
                        float t = (float(i) + 0.5 + jit) / n - 0.5;
                        vec2 uvs = uv + v0 * t;
                        vec3 cs = texture(uMbColor, uvs).rgb;
                        float zs = mbLinear(texture(uMbDepth, uvs).r);
                        float ls = min(length(mbVelocity(uvs) * uMbShutter / uMbTexel), uMbMaxPx);
                        float dist = abs(t) * l0;
                        float w = mbSoftZ(zs, z0) * mbCone(dist, ls) + mbSoftZ(z0, zs) * mbCone(dist, l0)
                                + 2.0 * mbCyl(dist, ls) * mbCyl(dist, l0);
                        acc += cs * w;
                        wsum += w;
                    }
                    if (wsum < 1e-4) return c0;
                    return vec4(acc / wsum, c0.a);
                }
                """;
        }

        @Override public String stub() {
            return """
                uniform sampler2D uMbColor;
                vec4 motionBlur(vec2 uv) { return texture(uMbColor, uv); }
                """;
        }

        // ---------------------------------------------------------------- CPU (Swing)
        private static final float[] SRGB_TO_LINEAR = new float[256];
        private static final int[] LINEAR_TO_SRGB = new int[4097];

        static {
            for (int i = 0; i < 256; i++) {
                double c = i / 255.0;
                SRGB_TO_LINEAR[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
            }
            for (int i = 0; i <= 4096; i++) {
                double l = i / 4096.0;
                double c = l <= 0.0031308 ? l * 12.92 : 1.055 * Math.pow(l, 1.0 / 2.4) - 0.055;
                LINEAR_TO_SRGB[i] = (int) Math.max(0, Math.min(255, Math.round(c * 255.0)));
            }
        }

        private static int encode(float linear) {
            int i = (int) (linear * 4096.0f + 0.5f);
            return LINEAR_TO_SRGB[i < 0 ? 0 : Math.min(i, 4096)];
        }

        /**
         * Directional motion blur of a Swing image, in linear light with premultiplied alpha and bilinear sampling.
         * (vx, vy) is the motion in pixels over one frame; strength is 1 to 10 as for the GPU version.
         */
        public static BufferedImage blur(BufferedImage src, double vx, double vy, double strength) {
            final int w = src.getWidth(), h = src.getHeight();
            final double shutter = shutterFraction(strength);
            final double dx = vx * shutter, dy = vy * shutter;
            final double len = Math.hypot(dx, dy);
            final int[] in = src.getRGB(0, 0, w, h, null, 0, w);
            final BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            if (len < 0.5) {
                out.setRGB(0, 0, w, h, in, 0, w);
                return out;
            }
            final int n = Math.min(160, Math.max(sampleCount(strength), (int) Math.ceil(len)));
            final float[] pr = new float[w * h], pg = new float[w * h], pb = new float[w * h], pa = new float[w * h];
            for (int i = 0; i < in.length; i++) {
                int p = in[i];
                float a = ((p >>> 24) & 255) / 255f;
                pa[i] = a;
                pr[i] = SRGB_TO_LINEAR[(p >> 16) & 255] * a;
                pg[i] = SRGB_TO_LINEAR[(p >> 8) & 255] * a;
                pb[i] = SRGB_TO_LINEAR[p & 255] * a;
            }
            final int[] res = new int[w * h];
            final float inv = 1f / n;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    float sr = 0f, sg = 0f, sb = 0f, sa = 0f;
                    for (int s = 0; s < n; s++) {
                        double t = (s + 0.5) / n - 0.5;
                        double sx = Math.max(0.0, Math.min(w - 1.0, x + dx * t));
                        double sy = Math.max(0.0, Math.min(h - 1.0, y + dy * t));
                        int x0 = (int) sx, y0 = (int) sy;
                        int x1 = Math.min(x0 + 1, w - 1), y1 = Math.min(y0 + 1, h - 1);
                        float fx = (float) (sx - x0), fy = (float) (sy - y0);
                        float w00 = (1f - fx) * (1f - fy), w10 = fx * (1f - fy), w01 = (1f - fx) * fy, w11 = fx * fy;
                        int i00 = y0 * w + x0, i10 = y0 * w + x1, i01 = y1 * w + x0, i11 = y1 * w + x1;
                        sr += pr[i00] * w00 + pr[i10] * w10 + pr[i01] * w01 + pr[i11] * w11;
                        sg += pg[i00] * w00 + pg[i10] * w10 + pg[i01] * w01 + pg[i11] * w11;
                        sb += pb[i00] * w00 + pb[i10] * w10 + pb[i01] * w01 + pb[i11] * w11;
                        sa += pa[i00] * w00 + pa[i10] * w10 + pa[i01] * w01 + pa[i11] * w11;
                    }
                    float a = sa * inv;
                    float r = 0f, g = 0f, b = 0f;
                    if (a > 1e-6f) {
                        r = sr * inv / a;
                        g = sg * inv / a;
                        b = sb * inv / a;
                    }
                    res[y * w + x] = (Math.round(Math.min(a, 1f) * 255f) << 24) | (encode(r) << 16) | (encode(g) << 8) | encode(b);
                }
            }
            out.setRGB(0, 0, w, h, res, 0, w);
            return out;
        }
    }

    // ============================================================================================================
    //  2. DOPPLER  (kinematic: observer or source moving)
    // ============================================================================================================

    /**
     * Special-relativistic Doppler overlay for anything with a direction: stars, planets, the sky.
     *
     * Three parts, all driven by the observer velocity beta = v / c:
     *   aberration    dopAberrate / dopUnaberrate move directions (stars bunch toward the direction of travel)
     *   colour shift  dopApply: a surface of temperature T0 is seen as a blackbody at D*T0 (red behind, blue ahead);
     *                 visible light fades out as it shifts into the infrared or ultraviolet by itself
     *   beaming       included in the above (surface brightness follows the shifted blackbody); dopApplyPoint also applies the
     *                 1 / D^2 solid-angle change for unresolved point sources
     * For a moving source use Physics.dopplerFactor on the CPU and Shift.shApply with the result.
     * D = gamma (1 + beta . nSource) = 1 / (gamma (1 - beta . nObserved)). Above 1 is a blueshift.
     */
    public static final class Doppler extends Fx {
        private final double[] beta = new double[3];
        private double threshold = 1e-4;

        public Doppler() { super("Doppler", "FX_DOPPLER", ORDER_DOPPLER); }

        /** Observer velocity in m/s in the scene frame. */
        public Doppler observerVelocity(double[] v) {
            double[] b = V.scale(v, 1.0 / C);
            double l = V.len(b);
            if (l > 0.999999) b = V.scale(b, 0.999999 / l);
            beta[0] = b[0]; beta[1] = b[1]; beta[2] = b[2];
            return this;
        }

        public double speedFraction() { return V.len(beta); }
        public double gamma() { return Physics.lorentzGamma(speedFraction()); }
        /** Below this fraction of c the effect is invisible; the renderer may skip the calls. */
        public Doppler threshold(double beta) { threshold = Math.max(0.0, beta); return this; }
        public boolean needed() { return speedFraction() >= threshold; }

        @Override public void upload(Uniforms u) {
            u.f3("uDopBeta", beta[0], beta[1], beta[2]);
            u.f1("uDopGamma", gamma());
        }

        @Override public String glsl() {
            return """
                uniform vec3 uDopBeta;
                uniform float uDopGamma;

                // direction to a source in the scene frame -> direction in which the moving observer sees it
                vec3 dopAberrate(vec3 nSrc) {
                    float b = length(uDopBeta);
                    if (b < 1e-6) return nSrc;
                    vec3 bh = uDopBeta / b;
                    float g = uDopGamma;
                    float nb = dot(nSrc, bh);
                    return normalize((nSrc + ((g - 1.0) * nb + g * b) * bh) / (g * (1.0 + b * nb)));
                }

                // inverse: a camera ray (observed direction) -> direction in the scene frame, for ray tracing
                vec3 dopUnaberrate(vec3 nObs) {
                    float b = length(uDopBeta);
                    if (b < 1e-6) return nObs;
                    vec3 bh = uDopBeta / b;
                    float g = uDopGamma;
                    float nb = dot(nObs, bh);
                    return normalize((nObs + ((g - 1.0) * nb - g * b) * bh) / (g * (1.0 - b * nb)));
                }

                float dopFactorFromObs(vec3 nObs) { return 1.0 / (uDopGamma * (1.0 - dot(uDopBeta, nObs))); }
                float dopFactorFromSrc(vec3 nSrc) { return uDopGamma * (1.0 + dot(uDopBeta, nSrc)); }

                // T0: temperature of the surface (Sun: 5772 K for anything lit by the Sun)
                vec3 dopApply(vec3 color, vec3 nObs, float T0) { return spectralShift(color, dopFactorFromObs(nObs), T0); }
                vec3 dopApplyPoint(vec3 color, vec3 nObs, float T0) { return spectralShiftPoint(color, dopFactorFromObs(nObs), T0); }
                """;
        }

        @Override public String stub() {
            return """
                vec3 dopAberrate(vec3 n) { return n; }
                vec3 dopUnaberrate(vec3 n) { return n; }
                float dopFactorFromObs(vec3 n) { return 1.0; }
                float dopFactorFromSrc(vec3 n) { return 1.0; }
                vec3 dopApply(vec3 c, vec3 nObs, float T0) { return c; }
                vec3 dopApplyPoint(vec3 c, vec3 nObs, float T0) { return c; }
                """;
        }
    }

    // ============================================================================================================
    //  3. REDSHIFT AND BLUESHIFT  (gravitational, cosmological, combined)
    // ============================================================================================================

    /**
     * Frequency-ratio overlay for everything, rays and spacetime included. g = nu_observed / nu_emitted:
     *   gravitational  sqrt((1 - rs/rEmit) / (1 - rs/rObs)) between static emitter and observer (the GR trace computes its own)
     *   cosmological   1 / (1 + z)
     *   kinematic      from Doppler or Physics.dopplerFactor
     * shCombine multiplies them. shApply only does work when |g - 1| exceeds epsilon, so it costs nothing when no shift is
     * needed (a 0.1% shift moves a 5772 K surface by 6 K, which is invisible).
     */
    public static final class Shift extends Fx {
        private double epsilon = 1e-3;
        private double cosmologicalZ = 0.0;

        public Shift() { super("Redshift and blueshift", "FX_SHIFT", ORDER_SHIFT); }

        public Shift epsilon(double e) { epsilon = Math.max(0.0, e); return this; }
        public Shift cosmologicalRedshift(double z) { cosmologicalZ = Math.max(-0.999, z); return this; }

        /** True when a combined shift is large enough to be seen. */
        public boolean needed(double g) { return Math.abs(g - 1.0) >= epsilon; }

        @Override public void upload(Uniforms u) {
            u.f1("uShiftEps", epsilon);
            u.f1("uShiftZ", cosmologicalZ);
        }

        @Override public String glsl() {
            return """
                uniform float uShiftEps;
                uniform float uShiftZ;

                float shGravStatic(float rsOverEmit, float rsOverObs) {
                    return sqrt(max(1.0 - rsOverEmit, 1e-9) / max(1.0 - rsOverObs, 1e-9));
                }
                float shCosmological() { return 1.0 / (1.0 + uShiftZ); }
                float shCombine(float gKinematic, float gGravitational) { return gKinematic * gGravitational * shCosmological(); }

                vec3 shApply(vec3 color, float g, float T0) {
                    if (abs(g - 1.0) < uShiftEps) return color;
                    return spectralShift(color, g, T0);
                }
                vec3 shApplyPoint(vec3 color, float g, float T0) {
                    if (abs(g - 1.0) < uShiftEps) return color;
                    return spectralShiftPoint(color, g, T0);
                }
                """;
        }

        @Override public String stub() {
            return """
                float shGravStatic(float a, float b) { return 1.0; }
                float shCosmological() { return 1.0; }
                float shCombine(float k, float g) { return k * g; }
                vec3 shApply(vec3 color, float g, float T0) { return color; }
                vec3 shApplyPoint(vec3 color, float g, float T0) { return color; }
                """;
        }
    }

    // ============================================================================================================
    //  4. EXPOSURE  (a human eye, not a camera)
    // ============================================================================================================

    /**
     * Eye model instead of an auto-exposure camera.
     *
     * ADAPTATION  Two states relax toward the luminance the eye is looking at, in the log domain, with different speeds up and down:
     *   neural     0.35 s to brighten, 20 s to darken
     *   pigment    6 s to brighten, 300 s to darken (photopigment regeneration)
     * Adaptation luminance is their weighted geometric mean. Looking away for one second therefore changes almost nothing, and
     * stepping from darkness into sunlight overexposes briefly and then settles in seconds: no camera-style instant flip.
     *
     * RESPONSE  Naka-Rushton photoreceptor curve per channel (soft shoulder, no hard clipping, highlights desaturate like cones
     * saturating), semi-saturation tied to the adaptation level; rod vision below about 3 cd/m^2 fades colour toward a bluish
     * monochrome (Purkinje shift) and adds photon noise below about 0.01 cd/m^2.
     *
     * GLARE  Bright sources (the Sun, a lit horizon, a star field close up) add a veil by evaluating the eye's point spread
     * function per pixel, analytically, for up to 8 sources: CIE-style scatter (the veil that washes out the sky next to the Sun),
     * the ciliary corona (radial needles) and the lenticular halo (a coloured ring, radius proportional to wavelength).
     *
     * INPUT must be physical luminance in cd/m^2 (the Sun disc is about 1.6e9, a full Moon about 2.5e3, a faint aurora about
     * 1e-3). OUTPUT of expEyeApply is display-encoded (already gamma-encoded) for an 8-bit sRGB target; if your framebuffer does
     * the sRGB encoding itself, convert it back to linear first.
     *
     * Each frame:  exposure.glareSources(...);  exposure.update(dt, measuredLuminance, exposure.veilAtFovea());  exposure.upload(u);
     * where measuredLuminance is the foveal (centre-weighted, a few degrees) log-average of the HDR frame before glare.
     */
    public static final class Exposure extends Fx {
        private double lnNeural = Math.log(100.0), lnPigment = Math.log(100.0);
        private double tauNeuralUp = 0.35, tauNeuralDown = 20.0, tauPigmentUp = 6.0, tauPigmentDown = 300.0, neuralWeight = 0.6;
        private double minLuminance = 1e-5, maxLuminance = 1e9;
        private double glareStrength = 1.0, ageYears = 25.0, coronaStrength = 0.6, haloStrength = 0.35;
        private double cutDeg = 0.15, minAngleDeg = 0.03, biasEv = 0.0;
        private double aspect = 16.0 / 9.0, tanHalfFov = Math.tan(Math.toRadians(30.0)), time;
        private final float[] src = new float[32];
        private int srcCount;

        public Exposure() { super("Exposure", "FX_EXPOSURE", ORDER_EXPOSURE); }

        /** Start fully adapted to a luminance (cd/m^2). */
        public Exposure reset(double luminance) {
            lnNeural = Math.log(clamp(luminance, minLuminance, maxLuminance));
            lnPigment = lnNeural;
            return this;
        }

        public Exposure adaptationTimes(double neuralUp, double neuralDown, double pigmentUp, double pigmentDown) {
            tauNeuralUp = Math.max(1e-3, neuralUp); tauNeuralDown = Math.max(1e-3, neuralDown);
            tauPigmentUp = Math.max(1e-3, pigmentUp); tauPigmentDown = Math.max(1e-3, pigmentDown);
            return this;
        }

        public Exposure glare(double strength, double ageYears, double corona, double halo) {
            this.glareStrength = clamp(strength, 0.0, 4.0);
            this.ageYears = clamp(ageYears, 0.0, 90.0);
            this.coronaStrength = clamp(corona, 0.0, 2.0);
            this.haloStrength = clamp(halo, 0.0, 2.0);
            return this;
        }

        /** Artistic offset in stops on top of the eye model. */
        public Exposure bias(double stops) { biasEv = clamp(stops, -6.0, 6.0); return this; }

        public Exposure camera(double aspectRatio, double verticalFovRadians) {
            aspect = aspectRatio;
            tanHalfFov = Math.tan(0.5 * verticalFovRadians);
            minAngleDeg = Math.max(0.005, 0.5 * Math.toDegrees(verticalFovRadians) / 1080.0 * 1.0);
            return this;
        }

        public Exposure time(double seconds) { time = seconds; return this; }

        /** Brightest sources first. Each entry {x, y, z, illuminance in lux}: unit view-space direction (camera looks down -z). Up to 8 are used. */
        public Exposure glareSources(List<double[]> sources) {
            List<double[]> sorted = new ArrayList<>(sources);
            Collections.sort(sorted, new Comparator<double[]>() {
                @Override public int compare(double[] a, double[] b) { return Double.compare(b[3], a[3]); }
            });
            srcCount = Math.min(8, sorted.size());
            java.util.Arrays.fill(src, 0f);
            for (int i = 0; i < srcCount; i++) {
                double[] d = V.norm(new double[]{sorted.get(i)[0], sorted.get(i)[1], sorted.get(i)[2]});
                src[i * 4] = (float) d[0];
                src[i * 4 + 1] = (float) d[1];
                src[i * 4 + 2] = (float) d[2];
                src[i * 4 + 3] = (float) sorted.get(i)[3];
            }
            return this;
        }

        /** Advance the adaptation by dt seconds. sceneLuminance: foveal average in cd/m^2; veilLuminance: see {@link #veilAtFovea()}. */
        public void update(double dt, double sceneLuminance, double veilLuminance) {
            double target = clamp(sceneLuminance + veilLuminance, minLuminance, maxLuminance);
            double lt = Math.log(target);
            lnNeural = relax(lnNeural, lt, dt, tauNeuralUp, tauNeuralDown);
            lnPigment = relax(lnPigment, lt, dt, tauPigmentUp, tauPigmentDown);
        }

        private static double relax(double cur, double target, double dt, double up, double down) {
            double tau = target > cur ? up : down;
            return cur + (target - cur) * (1.0 - Math.exp(-Math.max(dt, 0.0) / tau));
        }

        /** Luminance (cd/m^2) the eye is currently adapted to. */
        public double adaptationLuminance() { return Math.exp(neuralWeight * lnNeural + (1.0 - neuralWeight) * lnPigment); }

        public double pupilDiameterMm() { return Physics.pupilDiameterMm(adaptationLuminance()); }

        /** A wide pupil admits more aberration: glare grows a little in the dark. */
        private double pupilFactor() { return clamp(pupilDiameterMm() / 4.0, 0.6, 1.8); }

        /** CIE-style glare spread function: luminance (cd/m^2) per lux of illuminance, angle in degrees. */
        public static double psf(double thetaDeg, double ageYears) {
            double th = Math.max(thetaDeg, 1e-3);
            double s1 = 9.2e6 / Math.pow(1.0 + sq(th / 0.0046), 1.5) + 1.5e5 / Math.pow(1.0 + sq(th / 0.045), 1.5);
            double s2 = (1.0 + 1.6 * Math.pow(th / 45.0, 4.0)) * (400.0 / (1.0 + sq(th / 0.1)) + 3.0e-8 * th * th);
            return (1.0 - 0.08 * ageYears / 70.0) * s1 + s2;
        }

        /** Veil luminance (cd/m^2) the current sources add at the centre of view; feed it to {@link #update}. */
        public double veilAtFovea() {
            double sum = 0.0;
            for (int i = 0; i < srcCount; i++) {
                double cosT = clamp(-src[i * 4 + 2], -1.0, 1.0);
                double th = Math.max(Math.toDegrees(Math.acos(cosT)), minAngleDeg);
                double x = clamp((th - 0.5 * cutDeg) / (0.5 * cutDeg), 0.0, 1.0);
                double tail = x * x * (3.0 - 2.0 * x);
                sum += src[i * 4 + 3] * psf(th, ageYears) * tail;
            }
            return sum * glareStrength * pupilFactor();
        }

        @Override public void upload(Uniforms u) {
            u.f1("uExpAdapt", adaptationLuminance());
            u.f4v("uExpSrc", src);
            u.i1("uExpSrcCount", srcCount);
            u.f1("uExpAspect", aspect);
            u.f1("uExpTanHalfFov", tanHalfFov);
            u.f4("uExpParams", glareStrength * pupilFactor(), ageYears, coronaStrength, haloStrength);
            u.f1("uExpCut", cutDeg);
            u.f1("uExpMinAngle", minAngleDeg);
            u.f1("uExpTime", time);
            u.f1("uExpBias", Math.pow(2.0, biasEv));
        }

        @Override public String glsl() {
            return """
                uniform float uExpAdapt;
                uniform vec4 uExpSrc[8];
                uniform int uExpSrcCount;
                uniform float uExpAspect;
                uniform float uExpTanHalfFov;
                uniform vec4 uExpParams;    // x glare strength, y age (years), z corona, w halo
                uniform float uExpCut;      // degrees: closer than this the scatter is already in the rendered image
                uniform float uExpMinAngle; // degrees: about one pixel
                uniform float uExpTime;
                uniform float uExpBias;

                // cd/m^2 per lux
                float expPsf(float th) {
                    float s1 = 9.2e6 / pow(1.0 + sq(th / 0.0046), 1.5) + 1.5e5 / pow(1.0 + sq(th / 0.045), 1.5);
                    float s2 = (1.0 + 1.6 * pow(th / 45.0, 4.0)) * (400.0 / (1.0 + sq(th / 0.1)) + 3.0e-8 * th * th);
                    return (1.0 - 0.08 * uExpParams.y / 70.0) * s1 + s2;
                }

                // ciliary corona: radial needles, drifting slowly (micro eye movements)
                float expCorona(float phi, float th) {
                    float t = uExpTime * 0.07;
                    float c = cos(phi);
                    float s = sin(phi);
                    float lobes = vnoise(vec3(c * 9.0 + 3.7, s * 9.0, t));
                    float fine = vnoise(vec3(c * 70.0, s * 70.0, t * 2.0));
                    float finer = vnoise(vec3(c * 190.0 - 11.0, s * 190.0, t * 3.0));
                    float lod = smoothstep(0.5, 3.0, th);
                    float needles = mix(0.5, fine, lod) * (0.45 + 0.9 * lobes) + 0.6 * mix(0.25, finer * finer, lod);
                    return pow(clamp(0.25 + 1.1 * needles, 0.0, 3.0), 2.0) * 0.55;
                }

                // lenticular halo: a ring whose radius grows with wavelength (red outside, blue inside)
                vec3 expHalo(float th) {
                    vec3 lam = vec3(1.11, 1.0, 0.85);
                    vec3 d = (vec3(th) - 3.0 * lam) / (0.55 * lam);
                    return exp(-d * d);
                }

                vec3 expGlare(vec2 uv) {
                    vec3 veil = vec3(0.0);
                    if (uExpSrcCount == 0 || uExpParams.x <= 0.0) return veil;
                    vec2 ndc = uv * 2.0 - 1.0;
                    vec3 pd = normalize(vec3(ndc.x * uExpAspect * uExpTanHalfFov, ndc.y * uExpTanHalfFov, -1.0));
                    for (int i = 0; i < 8; ++i) {
                        if (i >= uExpSrcCount) break;
                        vec3 sd = uExpSrc[i].xyz;
                        float E = uExpSrc[i].w;
                        float th = degrees(atan(length(cross(pd, sd)), dot(pd, sd)));
                        float thc = max(th, uExpMinAngle);
                        float tail = smoothstep(0.5 * uExpCut, uExpCut, thc);
                        if (tail <= 0.0) continue;
                        vec3 upv = abs(sd.y) < 0.99 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
                        vec3 ex = normalize(cross(upv, sd));
                        vec3 ey = cross(sd, ex);
                        vec3 pr = pd - sd * dot(pd, sd);
                        float phi = atan(dot(pr, ey), dot(pr, ex));
                        float cor = mix(1.0, expCorona(phi, thc), uExpParams.z * smoothstep(0.2, 1.0, thc) * (1.0 - smoothstep(18.0, 40.0, thc)));
                        vec3 halo = vec3(1.0) + uExpParams.w * 6.0 * expHalo(thc);
                        veil += E * expPsf(thc) * tail * cor * halo * uExpParams.x;
                    }
                    return veil;
                }

                // photoreceptor response with rod/cone mixing; returns display-encoded colour
                vec3 expResponse(vec3 L, float La) {
                    float lg = log(max(La, 1e-6)) * 0.4342944819;
                    float rod = 1.0 - smoothstep(-2.0, 0.5, lg);
                    float Ls = dot(L, vec3(0.0, 0.62, 0.38));
                    vec3 c = mix(L, Ls * vec3(0.777, 1.041, 1.254), rod);
                    float sigma = 1.28 * La / uExpBias;
                    vec3 xn = pow(max(c, vec3(0.0)) / sigma, vec3(0.65));
                    vec3 R = xn / (xn + vec3(1.0));
                    float shot = (hash12(gl_FragCoord.xy + fract(uExpTime) * 61.0) - 0.5) * 0.10 * rod * (1.0 - R.g);
                    float dither = (ign(gl_FragCoord.xy) - 0.5) / 255.0;
                    return clamp(R + vec3(shot + dither), 0.0, 1.0);
                }

                vec3 expEyeApply(vec3 hdr, vec2 uv) { return expResponse(hdr + expGlare(uv), uExpAdapt); }
                """;
        }

        @Override public String stub() {
            return """
                vec3 expEyeApply(vec3 hdr, vec2 uv) { vec3 x = hdr / (1.0 + hdr); return pow(x, vec3(1.0 / 2.2)); }
                """;
        }
    }

    // ============================================================================================================
    //  8. ACCRETION DISK  (defined before GR in the shader: the GR trace calls it)
    // ============================================================================================================

    /**
     * Geometrically thin, optically thick disk in the black hole's equatorial plane (Shakura-Sunyaev temperature profile).
     * It is rendered by the GR trace: every ray that crosses the plane inside the disk picks up emission, so the primary image,
     * the lensed far side over the top and every higher-order image (the photon ring) come from the same rays, with no
     * special-casing. The observed colour of an element is a blackbody at g*T, where g folds in the Doppler shift of the orbital
     * motion, the gravitational redshift and the observer's depth in the potential well (g from the Kerr circular-orbit
     * four-velocity and the ray's conserved angular momentum). The disk is differentially rotating (Kepler shear) so its
     * turbulence streaks into spirals.
     *
     * Temperature comes from the black hole mass and the accretion rate (fraction of the Eddington rate). Radiance is absolute
     * (cd/m^2), so it is blindingly bright to the eye model, as it should be.
     */
    public static final class AccretionDisk extends Fx {
        private final GeneralRelativity gr;
        private double eddingtonFraction = 0.1, innerRadiusRs = 0.0, outerRadiusRs = 24.0, opticalDepth = 8.0;
        private double visualPeriodSeconds = 6.0, turbulence = 0.35, brightness = 1.0, time;
        private boolean prograde = true;

        public AccretionDisk(GeneralRelativity gr) {
            super("Accretion disk", "FX_ACCRETION_DISK", ORDER_DISK);
            this.gr = gr;
        }

        public AccretionDisk eddingtonFraction(double f) { eddingtonFraction = clamp(f, 1e-6, 10.0); return this; }
        /** 0 means the ISCO. Radii in Schwarzschild radii. */
        public AccretionDisk radii(double innerRs, double outerRs) { innerRadiusRs = Math.max(0.0, innerRs); outerRadiusRs = Math.max(outerRs, 1.5); return this; }
        public AccretionDisk opticalDepth(double tau) { opticalDepth = clamp(tau, 0.01, 100.0); return this; }
        public AccretionDisk prograde(boolean on) { prograde = on; return this; }
        /** Seconds per orbit at the inner edge as shown on screen (real orbital periods are milliseconds for stellar holes). */
        public AccretionDisk visualPeriod(double seconds) { visualPeriodSeconds = Math.max(0.05, seconds); return this; }
        public AccretionDisk turbulence(double t) { turbulence = clamp(t, 0.0, 1.0); return this; }
        public AccretionDisk brightness(double b) { brightness = Math.max(0.0, b); return this; }
        public AccretionDisk time(double seconds) { time = seconds; return this; }

        public double innerRadiusRs() {
            if (innerRadiusRs > 0.0) return innerRadiusRs;
            double rs = gr.schwarzschildRadius();
            return Physics.iscoRadius(rs, gr.spin(), prograde) / rs;
        }

        /** Temperature scale Ts in kelvin (T(r) = Ts (r/rs)^-3/4 (1 - sqrt(rIn/r))^1/4). */
        public double temperatureScale() {
            double rs = gr.schwarzschildRadius();
            double eta = Physics.radiativeEfficiency(rs, Physics.iscoRadius(rs, gr.spin(), prograde));
            double mdot = Physics.accretionRate(gr.massKg(), eddingtonFraction, eta);
            return Physics.diskTemperatureScale(gr.massKg(), mdot, rs);
        }

        @Override public void upload(Uniforms u) {
            u.f4("uAd", innerRadiusRs(), outerRadiusRs, temperatureScale(), opticalDepth);
            u.f4("uAd2", prograde ? 1.0 : -1.0, visualPeriodSeconds, turbulence, brightness);
            u.f1("uAdSpin", gr.spin());
            u.f1("uAdTime", time);
        }

        @Override public String glsl() {
            return """
                uniform vec4 uAd;      // x inner radius (rs), y outer radius (rs), z temperature scale (K), w optical depth
                uniform vec4 uAd2;     // x +1 prograde / -1 retrograde, y visual orbital period at the inner edge (s), z turbulence, w brightness
                uniform float uAdSpin;
                uniform float uAdTime;

                // angular velocity of a circular equatorial orbit, in 1/rs (Kerr, Bardeen et al. 1972)
                float adOmega(float rc, float s, float a) {
                    float rho = 2.0 * rc;
                    return 2.0 * s / (rho * sqrt(rho) + s * a);
                }

                // radiance (cd/m^2) of the disk at equatorial radius rc (in rs) toward the observer.
                // lz: conserved L_z / E of the photon (rs); obsFactor: sqrt(1 - rs/r_observer); g: total frequency ratio (out)
                vec3 adEmission(vec3 pc, float rc, float lz, float obsFactor, out float g) {
                    float s = uAd2.x;
                    float a = uAdSpin;
                    float rho = 2.0 * rc;
                    float rho15 = rho * sqrt(rho);
                    float ut = (1.0 + s * a / rho15) / sqrt(max(1.0 - 3.0 / rho + 2.0 * s * a / rho15, 1e-4));
                    float omega = adOmega(rc, s, a);
                    g = clamp(1.0 / (ut * (1.0 - omega * lz)) / obsFactor, 0.05, 20.0);
                    float T = uAd.z * pow(rc, -0.75) * pow(max(1.0 - sqrt(uAd.x / rc), 0.0), 0.25);
                    float rat = abs(omega / adOmega(uAd.x, s, a));
                    float phase = atan(pc.y, pc.x) - s * rat * (TAU / uAd2.y) * uAdTime;
                    float n1 = fbm3(vec3(rc * 1.7, 4.0 * cos(phase), 4.0 * sin(phase)), 4);
                    float turb = max(1.0 + uAd2.z * 2.0 * (n1 - 0.5), 0.15);
                    float spiral = 1.0 + 0.25 * uAd2.z * sin(2.0 * phase + 6.0 * log(rc));
                    return bbRgb(g * T) * turb * spiral * uAd2.w;
                }
                """;
        }

        @Override public String stub() { return "// accretion disk disabled\n"; }
    }

    // ============================================================================================================
    //  5. GENERAL RELATIVITY
    // ============================================================================================================

    /**
     * Light travelling through the curved spacetime of a black hole (or any compact mass), traced per pixel.
     *
     * Rays follow exact Schwarzschild null geodesics: with u = 1/r the orbit equation is u'' + u = (3/2) rs u^2, which a
     * Cartesian integrator reproduces with the central acceleration a = -1.5 rs h^2 r_vec / r^5 (h = |r x v| is conserved). It is
     * integrated with a symplectic leapfrog and adaptive steps that shrink near the horizon and the photon sphere (1.5 rs).
     * The observer's local direction is converted to coordinates (radial component scaled by sqrt(1 - rs/r)), the conserved impact
     * parameter b is computed exactly, and the background is shifted by the observer's depth in the potential well.
     * Spin adds first-order frame dragging (Lense-Thirring rotation of the ray about the spin axis) and the Kerr circular-orbit
     * velocities in the disk; it is not a full Kerr geodesic integrator.
     *
     * blackHoleRadiance(rdWorld, fragCoord) returns everything: disk emission (if the disk effect is on) plus the lensed,
     * redshifted background from effectsBackground(). Pixels near the shadow edge (critical impact parameter, 3*sqrt(3)/2 rs)
     * are traced with several jittered sub-rays so the photon ring is resolved instead of clipped.
     * Pair it with Doppler: aberrate the camera ray first (dopUnaberrate), call this, then shift the result with dopFactorFromSrc.
     */
    public static final class GeneralRelativity extends Fx {
        private double massKg = 4.297e6 * M_SUN;
        private double spin = 0.0;
        private double[] bhRelCamera = {0.0, 0.0, -1.0e12};
        private double[] spinAxis = {0.0, 0.0, 1.0};
        private double stepScale = 1.0, escapeRadius = 120.0, ringBand = 0.06, bgTemperature = 5772.0, pixelAngle = 1.0e-3;
        private int maxSteps = 400, ringSamples = 8;

        public GeneralRelativity() { super("General relativity", "FX_GENERAL_RELATIVITY", ORDER_GR); }

        public GeneralRelativity mass(double kg) { massKg = Math.max(1.0, kg); return this; }
        /** Dimensionless spin a* (0 to 0.998). */
        public GeneralRelativity spin(double a) { spin = clamp(a, 0.0, 0.998); return this; }
        /** Position of the black hole in the world frame (m), relative to the camera. */
        public GeneralRelativity position(double[] relativeToCamera) { bhRelCamera = relativeToCamera.clone(); return this; }
        public GeneralRelativity spinAxis(double[] worldAxis) { spinAxis = V.norm(worldAxis); return this; }
        /** Integration quality: stepScale (smaller is more accurate), step budget, escape radius in rs. */
        public GeneralRelativity quality(double stepScale, int maxSteps, double escapeRadiusRs) {
            this.stepScale = clamp(stepScale, 0.2, 3.0);
            this.maxSteps = (int) clamp(maxSteps, 32, 640);
            this.escapeRadius = Math.max(20.0, escapeRadiusRs);
            return this;
        }
        /** Photon ring handling: band around the critical impact parameter (fraction) and sub-rays inside it (1 to 16). */
        public GeneralRelativity photonRing(double band, int subRays) { ringBand = clamp(band, 0.0, 0.5); ringSamples = (int) clamp(subRays, 1, 16); return this; }
        public GeneralRelativity pixelAngle(double radians) { pixelAngle = radians; return this; }
        public GeneralRelativity backgroundTemperature(double kelvin) { bgTemperature = kelvin; return this; }

        public double massKg() { return massKg; }
        public double spin() { return spin; }
        public double schwarzschildRadius() { return Physics.schwarzschildRadius(massKg); }
        public double shadowRadius() { return Physics.shadowImpactParameter(schwarzschildRadius()); }

        private double[] axisZ() { return V.norm(spinAxis); }
        private double[] axisX() { return V.perpendicular(axisZ()); }
        private double[] axisY() { return V.cross(axisZ(), axisX()); }

        /** Camera position in the black hole frame, in Schwarzschild radii. */
        public double[] cameraInFrame() {
            double rs = schwarzschildRadius();
            double[] c = V.scale(bhRelCamera, -1.0);
            return new double[]{V.dot(axisX(), c) / rs, V.dot(axisY(), c) / rs, V.dot(axisZ(), c) / rs};
        }

        /** Clock rate of a static observer at the camera relative to infinity. */
        public double cameraTimeDilation() { return Physics.timeDilation(1.0, V.len(cameraInFrame())); }

        @Override public void upload(Uniforms u) {
            double[] cam = cameraInFrame();
            double[] x = axisX(), y = axisY(), z = axisZ();
            u.f3("uGrCam", cam[0], cam[1], cam[2]);
            u.f3("uGrX", x[0], x[1], x[2]);
            u.f3("uGrY", y[0], y[1], y[2]);
            u.f3("uGrZ", z[0], z[1], z[2]);
            u.f4("uGr", stepScale, maxSteps, escapeRadius, spin);
            u.f4("uGr2", ringBand, ringSamples, pixelAngle, bgTemperature);
        }

        @Override public String glsl() {
            return """
                #define GR_MAX_STEPS 640
                #define GR_BC 2.598076211353316
                uniform vec3 uGrCam;   // camera in the black hole frame (rs); spin axis is +z
                uniform vec3 uGrX;
                uniform vec3 uGrY;
                uniform vec3 uGrZ;
                uniform vec4 uGr;      // x step scale, y max steps, z escape radius (rs), w spin a*
                uniform vec4 uGr2;     // x photon-ring band, y sub-rays, z pixel angle (rad), w background temperature (K)

                vec3 grToBh(vec3 d) { return vec3(dot(uGrX, d), dot(uGrY, d), dot(uGrZ, d)); }
                vec3 grToWorld(vec3 d) { return uGrX * d.x + uGrY * d.y + uGrZ * d.z; }

                // conserved impact parameter b = L / E (in rs) of the ray leaving a static observer at ro in local direction rd
                float grImpactParameter(vec3 ro, vec3 rd) {
                    float r = length(ro);
                    vec3 rh = ro / r;
                    float vr = dot(rd, rh);
                    float vt = length(rd - vr * rh);
                    float s = sqrt(max(1.0 - 1.0 / r, 1e-6));
                    float ratio = vr * s / max(vt, 1e-9);
                    return r / sqrt(ratio * ratio + max(1.0 - 1.0 / r, 1e-6));
                }

                struct GrResult {
                    vec3 dir;       // direction in the black hole frame the ray came from (valid when status == 0)
                    float gBg;      // frequency ratio for light arriving from infinity
                    vec3 emission;  // accumulated disk radiance (cd/m^2)
                    float trans;    // transmittance toward the background
                    int status;     // 0 escaped, 1 captured by the horizon, 3 blocked by the opaque disk
                    float minR;     // closest approach (rs)
                };

                GrResult grTrace(vec3 ro, vec3 rd) {
                    GrResult res;
                    res.dir = rd;
                    res.emission = vec3(0.0);
                    res.trans = 1.0;
                    res.status = 0;
                    res.minR = 1e9;
                    float r0 = length(ro);
                    float s0 = sqrt(max(1.0 - 1.0 / r0, 1e-6));
                    res.gBg = 1.0 / s0;
                    vec3 rh = ro / r0;
                    float vr = dot(rd, rh);
                    vec3 vel = normalize((rd - vr * rh) + vr * s0 * rh);   // local direction -> coordinate direction
                    vec3 pos = ro;
                    vec3 hv = cross(pos, vel);
                    float h2 = max(dot(hv, hv), 1e-12);
                    float b = grImpactParameter(ro, rd);
                    float lzPhys = -b * hv.z / sqrt(h2);                    // the traced ray runs backwards in time
                    float rEsc = max(uGr.z, 1.2 * r0);
                    int maxSteps = int(uGr.y);
                    float spin = uGr.w;
                    for (int i = 0; i < GR_MAX_STEPS; ++i) {
                        if (i >= maxSteps) {
                            res.status = (dot(pos, vel) < 0.0 && length(pos) < 3.0) ? 1 : 0;
                            break;
                        }
                        float r = length(pos);
                        res.minR = min(res.minR, r);
                        if (r < 1.0005) { res.status = 1; break; }
                        float ds = uGr.x * min(0.5 * (r - 0.95), 0.08 * r + 0.05);
                        float dt = ds / max(length(vel), 1e-3);
                        vec3 a0 = -1.5 * h2 * pos / (r * r * r * r * r);
                        vel += 0.5 * dt * a0;
                        vec3 prev = pos;
                        pos += vel * dt;
                        float r1 = length(pos);
                        vec3 a1 = -1.5 * h2 * pos / (r1 * r1 * r1 * r1 * r1);
                        vel += 0.5 * dt * a1;
                        if (spin > 0.0) {
                            float dphi = -spin * 0.5 / (r1 * r1 * r1) * ds;   // frame dragging, reversed because we trace backwards
                            float cs = cos(dphi);
                            float sn = sin(dphi);
                            pos = vec3(cs * pos.x - sn * pos.y, sn * pos.x + cs * pos.y, pos.z);
                            vel = vec3(cs * vel.x - sn * vel.y, sn * vel.x + cs * vel.y, vel.z);
                        }
                #ifdef FX_ACCRETION_DISK
                        if (prev.z * pos.z < 0.0) {
                            float f = prev.z / (prev.z - pos.z);
                            vec3 pc = mix(prev, pos, f);
                            float rc = length(pc.xy);
                            if (rc > uAd.x && rc < uAd.y) {
                                float g;
                                vec3 e = adEmission(pc, rc, lzPhys, s0, g);
                                float alpha = 1.0 - exp(-uAd.w);
                                res.emission += res.trans * e * alpha;
                                res.trans *= 1.0 - alpha;
                                if (res.trans < 0.01) { res.trans = 0.0; res.status = 3; break; }
                            }
                        }
                #endif
                        if (r1 > rEsc && dot(pos, vel) > 0.0) break;
                    }
                    if (res.status == 1) res.trans = 0.0;
                    res.dir = normalize(vel);
                    return res;
                }

                // Everything the black hole does to one pixel. rdWorld: camera ray in the world frame.
                vec3 blackHoleRadiance(vec3 rdWorld, vec2 fragCoord) {
                    vec3 ro = uGrCam;
                    vec3 rd0 = normalize(grToBh(rdWorld));
                    float b = grImpactParameter(ro, rd0);
                    int n = 1;
                    if (abs(b - GR_BC) < uGr2.x * GR_BC) n = int(clamp(uGr2.y, 1.0, 16.0));
                    vec3 right = normalize(cross(rd0, abs(rd0.z) < 0.99 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0)));
                    vec3 upv = cross(right, rd0);
                    float rnd = hash12(fragCoord);
                    vec3 acc = vec3(0.0);
                    for (int k = 0; k < 16; ++k) {
                        if (k >= n) break;
                        vec2 j = (n == 1) ? vec2(0.0) : fract(vec2(0.5) + float(k) * vec2(0.7548776662, 0.5698402910) + vec2(rnd)) - vec2(0.5);
                        vec3 d = normalize(rd0 + (right * j.x + upv * j.y) * uGr2.z);
                        GrResult r = grTrace(ro, d);
                        vec3 bg = vec3(0.0);
                        if (r.status == 0 && r.trans > 0.0) {
                            bg = effectsBackground(grToWorld(r.dir));
                            bg = spectralShift(bg, r.gBg, uGr2.w);
                        }
                        acc += r.emission + r.trans * bg;
                    }
                    return acc / float(n);
                }
                """;
        }

        @Override public String stub() {
            return """
                vec3 grToBh(vec3 d) { return d; }
                vec3 grToWorld(vec3 d) { return d; }
                vec3 blackHoleRadiance(vec3 rdWorld, vec2 fragCoord) { return effectsBackground(rdWorld); }
                """;
        }
    }

// ============================================================================================================
//  6. GRAVITATIONAL LENSING
// ============================================================================================================

/**  
 * Real 3D lensing by massive bodies. Each lens is a point in space with a Schwarzschild radius, a physical radius and an  
 * optional spin; it moves and rotates with its body because the renderer updates it every frame.  
 *  
 * lensTrace(ro, rd) bends a camera ray at its closest approach to each lens, nearest first: deflection 4GM/(c^2 b) = 2rs/b  
 * plus the second-order term (15 pi/16)(rs/b)^2, minus a first-order spin term (prograde photons bend less). Anything that  
 * lies beyond the returned tSplit must be intersected with the returned (ro, rd); things nearer than tSplit use the original  
 * ray. A ray that hits the body itself is flagged blocked and is not bent (the body occludes it).  
 *  
 * THRESHOLD  Every mass bends light; the effect only runs for lenses whose deflection at their own surface, 2 rs / R, reaches  
 * minDeflection (default 1e-4 rad, about a tenth of a pixel at 1080p), and each lens only acts inside the impact parameter  
 * where its deflection is still above that floor. The lightest body that qualifies is Physics.minLensMass(R, minDeflection):  
 * the Sun and planets do not qualify (the Sun bends starlight at its limb by 1.75 arcsec = 8.5e-6 rad), white dwarfs, neutron stars and  
 * black holes do. For the strong field close to compact objects use GeneralRelativity instead.  
 * Point sources (stars drawn as sprites) use the two-image solution: see {@link #pointImages(double, double)}.  
 */  
public static final class GravitationalLensing extends Fx {  
    public static final int MAX_LENSES = 8;  

    public static final class Lens {  
        public final String id;  
        public double[] position;   // metres, relative to the camera  
        public double massKg;  
        public double radiusM;  
        public double spin;         // a*, 0 to 0.998  
        public double[] spinAxis = {0.0, 0.0, 1.0};  

        public Lens(String id, double[] position, double massKg, double radiusM) {  
            this.id = id;  
            this.position = position.clone();  
            this.massKg = massKg;  
            this.radiusM = radiusM;  
        }  

        public double schwarzschildRadius() { return Physics.schwarzschildRadius(massKg); }  
        /** Deflection of a ray grazing the surface. */  
        public double surfaceDeflection() { return 2.0 * schwarzschildRadius() / radiusM; }  
    }  

    private final List<Lens> lenses = new ArrayList<>();  
    private double minDeflection = 1.0e-4, maxDeflection = 1.0;  

    public GravitationalLensing() { super("Gravitational lensing", "FX_LENSING", ORDER_LENS); }  

    public GravitationalLensing clear() { lenses.clear(); return this; }  
    public GravitationalLensing add(Lens l) { lenses.add(l); return this; }  
    public GravitationalLensing minDeflection(double radians) { minDeflection = Math.max(1e-9, radians); return this; }  
    /** Threshold as a fraction of one pixel (pixelAngle in radians). */  
    public GravitationalLensing thresholdFromPixels(double pixelAngle, double fractionOfPixel) { return minDeflection(pixelAngle * fractionOfPixel); }  

    public boolean isPerceptible(Lens l) { return l.surfaceDeflection() >= minDeflection; }  

    /** Impact parameter (m) beyond which this lens bends light by less than the threshold. */  
    public double influenceRadiusM(Lens l) { return Math.max(2.0 * l.schwarzschildRadius() / minDeflection, l.radiusM); }  

    /**  
     * Two images of a point source: beta = angular offset of the source from the lens, thetaE = Einstein radius.  
     * Returns {theta+, magnification+, theta-, magnification-}, angles in radians (theta- is on the other side of the lens).  
     */  
    public static double[] pointImages(double beta, double thetaE) {  
        double u = Math.max(Math.abs(beta) / thetaE, 1e-6);  
        double root = Math.sqrt(u * u + 4.0);  
        double base = (u * u + 2.0) / (2.0 * u * root);  
        double tp = 0.5 * (Math.abs(beta) + thetaE * root);  
        double tm = 0.5 * (Math.abs(beta) - thetaE * root);  
        return new double[]{tp, base + 0.5, tm, Math.abs(base - 0.5)};  
    }  

    @Override public void upload(Uniforms u) {  
        List<Lens> active = new ArrayList<>();  
        for (Lens l : lenses) if (isPerceptible(l)) active.add(l);  
        Collections.sort(active, new Comparator<Lens>() {  
            @Override public int compare(Lens a, Lens b) { return Double.compare(b.surfaceDeflection(), a.surfaceDeflection()); }  
        });  
        int n = Math.min(MAX_LENSES, active.size());  
        u.i1("uLensCount", n);  
        u.f2("uLensCfg", minDeflection, maxDeflection);  
        if (n == 0) return;  
        float[] pos = new float[MAX_LENSES * 4], spin = new float[MAX_LENSES * 4], body = new float[MAX_LENSES * 4];  
        for (int i = 0; i < n; i++) {  
            Lens l = active.get(i);  
            double[] ax = V.norm(l.spinAxis);  
            pos[i * 4] = (float) (l.position[0] / 1000.0);  
            pos[i * 4 + 1] = (float) (l.position[1] / 1000.0);  
            pos[i * 4 + 2] = (float) (l.position[2] / 1000.0);  
            pos[i * 4 + 3] = (float) (l.schwarzschildRadius() / 1000.0);  
            spin[i * 4] = (float) ax[0];  
            spin[i * 4 + 1] = (float) ax[1];  
            spin[i * 4 + 2] = (float) ax[2];  
            spin[i * 4 + 3] = (float) clamp(l.spin, 0.0, 0.998);  
            body[i * 4] = (float) (l.radiusM / 1000.0);  
            body[i * 4 + 1] = (float) (influenceRadiusM(l) / 1000.0);  
        }  
        u.f4v("uLens", pos);  
        u.f4v("uLensSpin", spin);  
        u.f4v("uLensBody", body);  
    }  

    @Override public String glsl() {  
        return """  
            #define LENS_MAX 8  
            uniform int uLensCount;  
            uniform vec4 uLens[LENS_MAX];       // xyz position relative to the camera (km), w Schwarzschild radius (km)  
            uniform vec4 uLensSpin[LENS_MAX];   // xyz spin axis, w spin a*  
            uniform vec4 uLensBody[LENS_MAX];   // x body radius (km), y influence radius (km)  
            uniform vec2 uLensCfg;              // x minimum deflection (rad), y maximum deflection per lens (rad)  

            struct LensOut {  
                vec3 ro;        // origin of the bent ray (the last closest-approach point)  
                vec3 rd;        // bent direction  
                float tSplit;   // distance along the original ray where the bending happened  
                int bent;       // number of lenses that bent it  
                bool blocked;   // the ray hits a lensing body: let the body occlude it  
            };  

            LensOut lensTrace(vec3 ro, vec3 rd) {  
                LensOut o;  
                o.ro = ro;  
                o.rd = rd;  
                o.tSplit = 0.0;  
                o.bent = 0;  
                o.blocked = false;  
                int done = 0;  
                for (int iter = 0; iter < LENS_MAX; ++iter) {  
                    int best = -1;  
                    float bestT = 1e30;  
                    for (int i = 0; i < LENS_MAX; ++i) {  
                        if (i >= uLensCount) break;  
                        if ((done & (1 << i)) != 0) continue;  
                        float tc = dot(uLens[i].xyz - o.ro, o.rd);  
                        if (tc > 0.0 && tc < bestT) { bestT = tc; best = i; }  
                    }  
                    if (best < 0) break;  
                    done |= (1 << best);  
                    float rs = uLens[best].w;  
                    vec3 pc = o.ro + o.rd * bestT;  
                    vec3 bv = pc - uLens[best].xyz;  
                    float b = length(bv);  
                    if (b <= uLensBody[best].x) { o.blocked = true; break; }  
                    if (b > uLensBody[best].y) continue;  
                    float alpha = 2.0 * rs / b + 2.9452431 * rs * rs / (b * b);  
                    float a = uLensSpin[best].w;  
                    if (a > 0.0) {  
                        // physical photon moves along -rd; its orbital angular momentum about the lens is bv x (-rd)  
                        vec3 L = cross(bv, -o.rd);  
                        float lm = length(L);  
                        if (lm > 0.0) alpha -= a * rs * rs * dot(uLensSpin[best].xyz, L / lm) / (b * b);  
                    }  
                    if (alpha < uLensCfg.x) continue;  
                    alpha = min(alpha, uLensCfg.y);  
                    o.rd = normalize(o.rd * cos(alpha) - (bv / b) * sin(alpha));  
                    o.ro = pc;  
                    o.tSplit += bestT;  
                    o.bent += 1;  
                }  
                return o;  
            }  

            // total magnification of the two images of a point source at u = beta / thetaE  
            float lensPointMagnification(float u) {  
                u = max(u, 1e-4);  
                return (u * u + 2.0) / (u * sqrt(u * u + 4.0));  
            }  
            """;  
    }  

    @Override public String stub() {  
        return """  
            struct LensOut { vec3 ro; vec3 rd; float tSplit; int bent; bool blocked; };  
            LensOut lensTrace(vec3 ro, vec3 rd) { LensOut o; o.ro = ro; o.rd = rd; o.tSplit = 0.0; o.bent = 0; o.blocked = false; return o; }  
            float lensPointMagnification(float u) { return 1.0; }  
            """;  
    }  
}

// ============================================================================================================
//  7. AURORAS AND AIRGLOW
// ============================================================================================================

/**  
 * Raymarched aurora curtains and analytic airglow shells around a planet with a magnetic field.  
 *  
 * AURORA  Position is organised by the planet's dipole: an auroral oval at a magnetic latitude (poleward on the day side, lower  
 * at night, brightest after magnetic midnight). Curtains follow field lines, so the across-oval coordinate is the invariant latitude  
 * acos(sqrt(R/r) cos(lat)): a sheet leans exactly the way a real one does with height. Three sheets are folded by waves of different  
 * wavelength that drift in time (domain-warped), broken into patches, with fine vertical rays and altitude profiles per emission line:  
 * oxygen 557.7 nm (green: sharp lower edge near 105 km, 18 km scale height), oxygen 630.0 nm (red: broad, around 240 km) and  
 * N2+ 427.8 nm (blue-violet lower fringe). Detail smaller than a pixel footprint is blended out instead of aliasing.  
 * Emission is physical: brightness in kilorayleigh converted to cd/m^2 per line (Spectrum.kiloRayleighToLuminance), integrated along  
 * the ray (so slanted views brighten, the van Rhijn effect).  
 *  
 * AIRGLOW  Faint always-on shells (557.7 nm at 95 km, sodium 589.3 nm at 92 km, 630.0 nm at 250 km), integrated analytically at the  
 * crossings of the ray with each shell (limb brightening included), with gravity-wave bands.  
 *  
 * Everything is in km, relative to the camera. auroraAirglow(ro, rd, tScene) returns radiance to add to the pixel; pass the distance  
 * to the nearest opaque thing along the ray as tScene (or 1e30).  
 */  
public static final class Aurora extends Fx {  
    private double[] center = {0.0, 0.0, -1.0e4};  
    private double radiusKm = 6371.0;  
    private double[] axis = {0.0, 0.0, 1.0};  
    private double[] sun = {1.0, 0.0, 0.0};  
    private double ovalLat = Math.toRadians(67.0), dayShift = Math.toRadians(9.0);  
    private double kGreen = 8.0, kRed = 2.0, kBlue = 3.0, activity = 1.0;  
    private double airGreen = 0.25, airRed = 0.05, airSodium = 0.03, airWaves = 0.35;  
    private double time, pixelAngle = 1.0e-3;  

    public Aurora() { super("Aurora and airglow", "FX_AURORA", ORDER_AURORA); }  

    /** Earth-like defaults (a 6371 km planet). */  
    public static Aurora earthLike() { return new Aurora(); }  

    /** Planet centre relative to the camera (km), radius (km), magnetic axis, direction to the star (both unit vectors, world frame). */  
    public Aurora body(double[] centerKm, double radiusKm, double[] magneticAxis, double[] starDirection) {  
        this.center = centerKm.clone();  
        this.radiusKm = radiusKm;  
        this.axis = V.norm(magneticAxis);  
        this.sun = V.norm(starDirection);  
        return this;  
    }  

    /** Peak column brightness of each line in kilorayleigh (a bright display is 10 to 50 kR; green dominates). */  
    public Aurora brightness(double greenKR, double redKR, double blueKR) { kGreen = Math.max(0.0, greenKR); kRed = Math.max(0.0, redKR); kBlue = Math.max(0.0, blueKR); return this; }  
    /** Speed and strength of the geomagnetic activity (1 = quiet display). */  
    public Aurora activity(double a) { activity = clamp(a, 0.0, 6.0); return this; }  
    public Aurora airglow(double greenKR, double redKR, double sodiumKR, double waveStrength) {  
        airGreen = Math.max(0.0, greenKR); airRed = Math.max(0.0, redKR); airSodium = Math.max(0.0, sodiumKR); airWaves = clamp(waveStrength, 0.0, 1.0);  
        return this;  
    }  
    /** Oval magnetic latitude at midnight and how much it moves poleward at noon (degrees). */  
    public Aurora oval(double latitudeDeg, double dayShiftDeg) { ovalLat = Math.toRadians(latitudeDeg); dayShift = Math.toRadians(dayShiftDeg); return this; }  
    public Aurora time(double seconds) { time = seconds; return this; }  
    public Aurora pixelAngle(double radians) { pixelAngle = radians; return this; }  

    @Override public void upload(Uniforms u) {  
        u.f4("uAuBody", center[0], center[1], center[2], radiusKm);  
        u.f4("uAuAxis", axis[0], axis[1], axis[2], ovalLat);  
        u.f4("uAuSun", sun[0], sun[1], sun[2], dayShift);  
        u.f4("uAuKR", kGreen, kRed, kBlue, activity);  
        u.f4("uAuAir", airGreen, airRed, airSodium, airWaves);  
        double[] g = Spectrum.wavelengthRgb(557.7), r = Spectrum.wavelengthRgb(630.0), b = Spectrum.wavelengthRgb(427.8), na = Spectrum.wavelengthRgb(589.3);  
        u.f3("uAuColG", g[0], g[1], g[2]);  
        u.f3("uAuColR", r[0], r[1], r[2]);  
        u.f3("uAuColB", b[0], b[1], b[2]);  
        u.f3("uAuColNa", na[0], na[1], na[2]);  
        u.f4("uAuLum", Spectrum.kiloRayleighToLuminance(1.0, 557.7), Spectrum.kiloRayleighToLuminance(1.0, 630.0),  
                Spectrum.kiloRayleighToLuminance(1.0, 427.8), Spectrum.kiloRayleighToLuminance(1.0, 589.3));  
        u.f1("uAuTime", time);  
        u.f1("uAuPixel", pixelAngle);  
    }  

    @Override public String glsl() {  
        return """  
            uniform vec4 uAuBody;   // xyz planet centre relative to the camera (km), w radius (km)  
            uniform vec4 uAuAxis;   // xyz magnetic axis, w oval magnetic latitude at midnight (rad)  
            uniform vec4 uAuSun;    // xyz direction to the star, w poleward shift of the oval at noon (rad)  
            uniform vec4 uAuKR;     // x green 557.7, y red 630.0, z blue 427.8 (kR), w activity  
            uniform vec4 uAuAir;    // x green, y red, z sodium airglow (kR), w gravity-wave strength  
            uniform vec3 uAuColG;  
            uniform vec3 uAuColR;  
            uniform vec3 uAuColB;  
            uniform vec3 uAuColNa;  
            uniform vec4 uAuLum;    // cd/m^2 per kR for green, red, blue, sodium  
            uniform float uAuTime;  
            uniform float uAuPixel;  

            void auBasis(vec3 ax, out vec3 e1, out vec3 e2) {  
                vec3 t = abs(ax.y) < 0.99 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);  
                e1 = normalize(cross(t, ax));  
                e2 = cross(ax, e1);  
            }  

            // volume emission profiles, normalised to 1 per km of altitude  
            float auGreenP(float z) { return smoothstep(100.0, 108.0, z) * exp(-max(z - 108.0, 0.0) / 18.0) / 22.0; }  
            float auRedP(float z) { return exp(-0.5 * sq((z - 240.0) / 45.0)) / 112.8; }  
            float auBlueP(float z) { return smoothstep(88.0, 98.0, z) * exp(-max(z - 98.0, 0.0) / 14.0) / 19.0; }  

            // horizontal structure of the curtains at one point (0 to about 1.5). fp: pixel footprint in km at this distance  
            float auCurtains(vec3 up, float r, float R, vec3 ax, vec3 e1, vec3 e2, vec3 sunv, float tt, float fp) {  
                float sinLat = dot(up, ax);  
                float cosLat = sqrt(max(1.0 - sinLat * sinLat, 1e-8));  
                float invLat = acos(clamp(cosLat * sqrt(R / r), 0.0, 1.0));   // field-line footpoint latitude  
                float psi = atan(dot(up, e2), dot(up, e1)) - atan(dot(sunv, e2), dot(sunv, e1));   // 0 noon, pi midnight  
                float night = 0.5 - 0.5 * cos(psi);  
                float lat0 = uAuAxis.w + uAuSun.w * (1.0 - night);  
                float y = (invLat - lat0) * R;  
                if (abs(y) > 520.0) return 0.0;  
                float w = sqrt(16.0 + 0.5 * fp * fp);  
                float c = cos(psi);  
                float s = sin(psi);  
                float warp1 = fbm3(vec3(2.1 * c, 2.1 * s, 0.05 * tt), 3) - 0.5;  
                float warp2 = fbm3(vec3(5.3 * c + 7.0, 5.3 * s, 0.11 * tt), 3) - 0.5;  
                float fold = 55.0 * sin(60.0 * psi + 0.10 * tt + 3.2 * warp1)  
                           + 14.0 * sin(170.0 * psi - 0.34 * tt + 4.5 * warp2)  
                           + 3.0 * sin(520.0 * psi + 0.9 * tt);  
                float h = 0.0;  
                for (int k = -1; k <= 1; ++k) {  
                    float yk = y - (float(k) * 22.0 + fold * (1.0 - 0.2 * abs(float(k))));  
                    h += ((k == 0) ? 1.0 : 0.5) * exp(-sq(yk / w));  
                }  
                float rayLod = smoothstep(2.0 * fp, 6.0 * fp, 10.0);  
                float ray = mix(0.62, 0.25 + 0.75 * vnoise(vec3(250.0 * c, 250.0 * s, 0.35 * tt)), rayLod);  
                float patchy = smoothstep(0.30, 0.70, fbm3(vec3(3.0 * c + 1.3, 3.0 * s, 0.04 * tt), 3));  
                float dn = 0.12 + 0.88 * pow(night, 1.5);  
                return h * ray * (0.35 + 0.65 * patchy) * dn;  
            }  

            // thin emitting shell of Gaussian altitude profile, integrated analytically at both crossings (van Rhijn included)  
            vec3 auShell(vec3 ro, vec3 rd, vec3 cen, float R, float h, float sigma, vec3 rad, float tMax) {  
                float t0;  
                float t1;  
                if (!raySphere(ro, rd, cen, R + h, t0, t1)) return vec3(0.0);  
                vec3 sum = vec3(0.0);  
                for (int i = 0; i < 2; ++i) {  
                    float t = (i == 0) ? t0 : t1;  
                    if (t <= 0.0 || t >= tMax) continue;  
                    vec3 n = normalize(ro + rd * t - cen);  
                    float denom = max(abs(dot(rd, n)), 1.16 * sqrt(sigma / (2.0 * (R + h))));  
                    float fp = t * uAuPixel;  
                    float lod = smoothstep(2.0 * fp, 6.0 * fp, 40.0);  
                    float wave = 1.0 + uAuAir.w * 2.0 * (lod * (vnoise(n * (R / 40.0) + vec3(0.0, 0.0, uAuTime * 0.03)) - 0.5)  
                               + 0.5 * (vnoise(n * 6.0 + vec3(3.1, 0.0, uAuTime * 0.004)) - 0.5));  
                    sum += rad * max(wave, 0.0) / denom;  
                }  
                return sum;  
            }  

            vec3 auroraAirglow(vec3 ro, vec3 rd, float tScene) {  
                vec3 cen = uAuBody.xyz;  
                float R = uAuBody.w;  
                vec3 ax = normalize(uAuAxis.xyz);  
                vec3 sunv = normalize(uAuSun.xyz);  
                float p0;  
                float p1;  
                float tMax = tScene;  
                if (raySphere(ro, rd, cen, R, p0, p1) && p0 > 0.0) tMax = min(tMax, p0);  
                vec3 col = vec3(0.0);  
                col += auShell(ro, rd, cen, R, 95.0, 4.5, uAuColG * uAuLum.x * uAuAir.x, tMax);  
                col += auShell(ro, rd, cen, R, 92.0, 3.5, uAuColNa * uAuLum.w * uAuAir.z, tMax);  
                col += auShell(ro, rd, cen, R, 250.0, 40.0, uAuColR * uAuLum.y * uAuAir.y, tMax);  
                float a0;  
                float a1;  
                if (!raySphere(ro, rd, cen, R + 460.0, a0, a1)) return col;  
                float tS = max(a0, 0.0);  
                float tE = min(a1, tMax);  
                if (tE <= tS) return col;  
                vec3 e1;  
                vec3 e2;  
                auBasis(ax, e1, e2);  
                float tt = uAuTime * uAuKR.w;  
                const int N = 72;  
                float dt = (tE - tS) / float(N);  
                float jit = ign(gl_FragCoord.xy);  
                vec3 acc = vec3(0.0);  
                for (int i = 0; i < N; ++i) {  
                    float t = tS + (float(i) + jit) * dt;  
                    vec3 q = ro + rd * t - cen;  
                    float r = length(q);  
                    float z = r - R;  
                    if (z < 80.0 || z > 450.0) continue;  
                    float H = auCurtains(q / r, r, R, ax, e1, e2, sunv, tt, t * uAuPixel);  
                    if (H <= 0.001) continue;  
                    vec3 rad = uAuColG * uAuLum.x * uAuKR.x * auGreenP(z)  
                             + uAuColR * uAuLum.y * uAuKR.y * auRedP(z)  
                             + uAuColB * uAuLum.z * uAuKR.z * auBlueP(z);  
                    acc += rad * (H * dt);  
                }  
                return col + acc;  
            }  
            """;  
    }  

    @Override public String stub() {  
        return "vec3 auroraAirglow(vec3 ro, vec3 rd, float tScene) { return vec3(0.0); }\n";  
    }  
}

// ============================================================================================================
//  9. SPHERICAL FLAMES  (sphere in microgravity, teardrop under gravity)
// ============================================================================================================

/**  
 * Raymarched diffusion flame whose shape comes from buoyancy.  
 *  
 * With no gravity there is no buoyant flow and the flame sheet is a sphere (as in real microgravity experiments). As gravity grows  
 * the hot gas rises and the sheet stretches into a teardrop: hemispherical base, tapering tip, tip height from the local gravity.  
 * The flame puffs at the physical frequency f = 1.5 sqrt(g / D) (D = flame diameter), with a turbulent, upward-advected wobble.  
 *  
 * Layers, all evaluated per ray step:  
 *   reaction sheet  thin shell at the teardrop surface; blue chemiluminescence (CH, 431 nm), strongest at the base  
 *   soot            incandescent particles just inside the sheet, thicker and cooler toward the tip; each step adds  
 *                   B(T) * (1 - exp(-tau)) with B the absolute blackbody radiance at the soot temperature (Kirchhoff), and absorbs  
 *                   what is behind it, so the tip glows yellow-orange from real blackbody colour and the base stays blue  
 * The result is radiance in cd/m^2 and a transmittance, so it composites over anything.  
 */  
public static final class Flames extends Fx {  
    private double[] center = {0.0, 0.0, -1.0};  
    private double radiusM = 0.01;  
    private double[] gravity = {0.0, -9.81, 0.0};  
    private double sheetTemperature = 1900.0, tipTemperature = 1350.0, sootDepth = 1.5, chemiluminescence = 400.0, turbulence = 0.6;  
    private double time;  

    public Flames() { super("Flames", "FX_FLAMES", ORDER_FLAMES); }  

    /** Flame centre relative to the camera (m) and base radius (m). */  
    public Flames body(double[] centerM, double radiusMeters) { center = centerM.clone(); radiusM = Math.max(1e-6, radiusMeters); return this; }  
    /** Local gravity vector (m/s^2), pointing down. Zero gives a sphere. */  
    public Flames gravity(double[] g) { gravity = g.clone(); return this; }  
    public Flames temperatures(double sheetK, double tipK) { sheetTemperature = clamp(sheetK, 800.0, 3500.0); tipTemperature = clamp(tipK, 800.0, 3500.0); return this; }  
    /** Optical depth of the soot across one flame radius (0 gives a clean blue flame, around 1.5 a candle). */  
    public Flames soot(double depth) { sootDepth = clamp(depth, 0.0, 20.0); return this; }  
    /** Luminance of the blue chemiluminescent sheet in cd/m^2. */  
    public Flames chemiluminescence(double luminance) { chemiluminescence = Math.max(0.0, luminance); return this; }  
    public Flames turbulence(double t) { turbulence = clamp(t, 0.0, 2.0); return this; }  
    public Flames time(double seconds) { time = seconds; return this; }  

    /** Stretch of the teardrop: 0 sphere, 1 at 1 g, saturating near 1.6. */  
    public double elongation() { return clamp(1.6 * (1.0 - Math.exp(-V.len(gravity) / 9.81)), 0.0, 2.2); }  
    /** Puffing frequency in Hz. */  
    public double puffFrequency() {  
        double g = V.len(gravity);  
        return g > 1e-6 ? 1.5 * Math.sqrt(g / (2.0 * radiusM)) : 0.0;  
    }  

    @Override public void upload(Uniforms u) {  
        double[] up = V.len(gravity) > 1e-6 ? V.norm(V.scale(gravity, -1.0)) : new double[]{0.0, 1.0, 0.0};  
        double[] blue = Spectrum.wavelengthRgb(431.0);  
        u.f4("uFlBody", center[0], center[1], center[2], radiusM);  
        u.f4("uFlUp", up[0], up[1], up[2], elongation());  
        u.f4("uFlPhys", sheetTemperature, tipTemperature, sootDepth, chemiluminescence);  
        u.f4("uFlAnim", time, puffFrequency(), turbulence, 0.0);  
        u.f3("uFlBlue", blue[0], blue[1], blue[2]);  
    }  

    @Override public String glsl() {  
        return """  
            uniform vec4 uFlBody;   // xyz centre relative to the camera (m), w base radius (m)  
            uniform vec4 uFlUp;     // xyz buoyancy direction (up), w elongation (0 = sphere)  
            uniform vec4 uFlPhys;   // x sheet temperature (K), y tip temperature (K), z soot optical depth per radius, w chemiluminescence (cd/m^2)  
            uniform vec4 uFlAnim;   // x time (s), y puffing frequency (Hz), z turbulence  
            uniform vec3 uFlBlue;   // unit-luminance colour of the chemiluminescence  

            // radiance (cd/m^2) of the flame along the ray; transmittance is what is left for things behind it  
            vec3 flameRadiance(vec3 ro, vec3 rd, float tScene, out float transmittance) {  
                transmittance = 1.0;  
                vec3 c = uFlBody.xyz;  
                float R = uFlBody.w;  
                vec3 up = normalize(uFlUp.xyz);  
                float elong = uFlUp.w;  
                float tip = R * (1.0 + 2.4 * elong);  
                vec3 bc = c + up * (0.5 * (tip - R));  
                float br = 0.5 * (tip + R) + 0.6 * R;  
                float t0;  
                float t1;  
                if (!raySphere(ro, rd, bc, br, t0, t1)) return vec3(0.0);  
                t0 = max(t0, 0.0);  
                t1 = min(t1, tScene);  
                if (t1 <= t0) return vec3(0.0);  
                const int N = 64;  
                float ds = (t1 - t0) / float(N);  
                float jit = ign(gl_FragCoord.xy);  
                float tm = uFlAnim.x;  
                float L = tip * (1.0 + 0.07 * sin(TAU * uFlAnim.y * tm));  
                float kappa = uFlPhys.z / R;  
                float stretch = clamp(2.0 * elong, 0.0, 1.0);  
                vec3 acc = vec3(0.0);  
                float trans = 1.0;  
                for (int i = 0; i < N; ++i) {  
                    float t = t0 + (float(i) + jit) * ds;  
                    vec3 p = ro + rd * t - c;  
                    float s = dot(p, up);  
                    float rho = length(p - s * up);  
                    float u = clamp(s / L, 0.0, 1.0);  
                    float tur = fbm3(p / R * 1.7 - up * (tm * 1.4), 4) - 0.5;  
                    float disp = tur * uFlAnim.z * 0.35 * R * (0.25 + u);  
                    float sd = s + disp;  
                    float wSphere = sqrt(max(R * R - sd * sd, 0.0));  
                    float wTear = R * pow(max(1.0 - sd / L, 0.0), 0.75);  
                    float w = (sd <= 0.0) ? wSphere : mix(wSphere, wTear, stretch);  
                    float d = rho + 0.6 * disp - w;  
                    float th = 0.07 * R * (1.0 + 0.6 * u);  
                    float sheet = exp(-sq(d / th));  
                    float wsafe = max(w, 0.02 * R);  
                    float soot = exp(-sq((d + 0.18 * wsafe) / (0.28 * wsafe + 1e-6))) * smoothstep(0.0, 0.5, u + 0.15) * smoothstep(0.0, 0.3, elong);  
                    float Ts = mix(uFlPhys.x * 0.8, uFlPhys.y, u);  
                    float a = 1.0 - exp(-kappa * soot * ds);  
                    acc += trans * bbRgb(Ts) * a;  
                    trans *= 1.0 - a;  
                    float bw = mix(1.0, pow(1.0 - u, 1.5), clamp(elong, 0.0, 1.0));  
                    acc += trans * uFlBlue * (uFlPhys.w / (0.18 * R)) * sheet * bw * ds;  
                    if (trans < 0.01) break;  
                }  
                transmittance = trans;  
                return acc;  
            }  
            """;  
    }  

    @Override public String stub() {  
        return """  
            vec3 flameRadiance(vec3 ro, vec3 rd, float tScene, out float transmittance) { transmittance = 1.0; return vec3(0.0); }  
            """;  
    }  
}  

// ============================================================================================================  
//  10. CUSTOM  (the open slot: any effect not listed above, added without changing this file)  
// ============================================================================================================  

/**  
 * An effect defined by its caller: a name, a preprocessor symbol, the GLSL to include when on, a stub to include when off and an  
 * uploader for its uniforms. It is registered on construction and composes like any other effect.  
 */  
public static final class Custom extends Fx {  
    private final String glsl, stub;  
    private final Consumer<Uniforms> uploader;  

    public Custom(String name, String define, String glsl, String stub, Consumer<Uniforms> uploader) {  
        super(name, define, ORDER_CUSTOM);  
        this.glsl = glsl;  
        this.stub = stub;  
        this.uploader = uploader;  
        register(this);  
    }  

    @Override public String glsl() { return glsl; }  
    @Override public String stub() { return stub; }  
    @Override public void upload(Uniforms u) { if (uploader != null) uploader.accept(u); }  
}

// ============================================================================================================
//  11. CLOUDS  (raymarched, ray-traced, volume-dependent quadtree-LOD clouds, with wind.midi)
// ============================================================================================================

/**
 * Volumetric cloud layer for any planet: a shell between base and base + thickness (km above the planet radius), raymarched per pixel.
 *
 * RAY TRACING  The ray is intersected analytically with the top and base spheres (stable cross-product form, so it also works from
 * millions of km away), clipped by tScene (the opaque surface), and every cloud sample traces a secondary ray toward the star: a short
 * light march (multi-scatter, dual-lobe Henyey-Greenstein, Wrenninge-style octaves) plus an analytic shadow ray against the planet itself
 * (terminator, night side, penumbra).
 *
 * QUADTREE LOD  The shell is addressed as a cube-sphere quadtree: level L has 2^L cells per face edge, a cell edge of (pi/2) R / 2^L.
 *   - Detail: the level that matches the pixel footprint (cellPixels on screen) picks how many noise octaves are evaluated. Octave k lives
 *     on quadtree level L0 + k (L0 = the level whose cell is one featureKm), weights fade in per level (no popping) and the energy of
 *     the octaves that were dropped is replaced by their mean, so distant clouds keep their brightness.
 *   - Empty space: the weather map (coverage) is Lipschitz-bounded, so from any sample the coarsest quadtree node that is provably empty is
 *     found (level = ceil(log2(2.4 / r))) and the ray hops across that whole node in one step.
 *   - Volume dependence: step length shrinks in dense cloud and grows in thin cloud; light march is coarse; octaves fall with distance.
 *
 * CUSTOMISATION  Everything below can be set from Java (setters, presets) AND from GLSL (Shaders.java) per planet:
 *     CloudStyle st = cloudStyleDefault();            // what Java uploaded
 *     CloudStyle st = cloudStylePreset(1);            // 0 Earth, 1 Jupiter, 2 Saturn, 3 Venus, 4 Mars, 5 Titan
 *     st.tint = vec3(0.9, 0.7, 0.5); st.saturation = 1.4; st.brightness = 1.2;
 *     st.thickness = 60.0; st.base = 5.0; st.volume = 1.3; st.density = 120.0; st.coverage = 0.8;
 *     st.speed = 2.0; st.rotation = 1.5; st.shear = 1.0;                  // multipliers on what Java set
 *     float tc; vec3 cl = cloudsRadiance(rd, tHit, st, tc);               // radiance (cd/m^2), transmittance
 *     col = col * tc + cl;                                                // rd: unit view ray, camera at the origin of the km frame
 *   thickness = layer thickness in km, base = altitude of the layer bottom in km, density = optical depth through the layer at its
 *   densest (opacity), volume = how much of the layer volume the clouds fill (scales coverage and the vertical fill), coverage = sky
 *   fraction, contrast = edge sharpness, saturation / brightness / tint / tintB (belts) / absorption / ambient / anisotropy = look.
 *   Motion: speed (all animation), rotation (rigid drift), shear (jet streams by latitude, bands only), turbulence (domain warp).
 *
 * SOUND  Plays assets/sounds/wind.midi in a loop (file can be changed per planet, for example jupiter_atmosphere.midi). Level follows
 * altitude (full inside and below the layer, fading to silence above it), wind speed and camera speed. Never blocks rendering and never
 * throws: a missing file or MIDI device just means silence. Call stopSound() at shutdown if the JVM does not exit by itself.
 *
 * Units: km relative to the camera. Radiance in cd/m^2 (sun illuminance in lux). Written without compiling or running anything.
 */
public static final class Clouds extends Fx {
    public static final int EARTH = 0, JUPITER = 1, SATURN = 2, VENUS = 3, MARS = 4, TITAN = 5;
    private static final double SHEAR_SPAN = 0.8;
    private static final double TWO_PI = 2.0 * Math.PI;

    private double[] center = {0.0, 0.0, -1.0e4};
    private double radiusKm = 6371.0;
    private double[] axis = {0.0, 0.0, 1.0};
    private double[] sun = {1.0, 0.0, 0.0};
    private double sunLux = 1.27e5, sunTemperature = 5772.0;

    private double baseKm = 1.0, thicknessKm = 5.0, volume = 1.0, density = 30.0;
    private double coverage = 0.5, contrast = 3.0, featureKm = 45.0, erosion = 0.55, maxOctaves = 5.0, seed = 1.0, turbulence = 0.35;
    private double bands = 0.0, bandCycles = 0.0, stretch = 1.0;
    private double[] tint = {1.0, 1.0, 1.0}, tintB = {0.8, 0.82, 0.88};
    private double saturation = 1.0, brightness = 1.0, ambient = 0.28, anisotropy = 0.6, absorption = 0.0, sunset = 1.0;
    private double speed = 1.0, rotation = 2.0e-6, shear = 0.0, time;
    private double pixelAngle = 1.0e-3, cellPixels = 6.0, primarySteps = 56.0, lightSteps = 4.0;

    private double windSpeed = 12.0, cameraSpeed = 0.0, soundVolume = 0.6, soundLevel = 0.0;
    private boolean soundEnabled = true;
    private boolean mapCover;
    private double[] toBody = {1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0};
    private Path soundFile;
    private long lastSoundNs;
    private final WindMidi windMidi = new WindMidi();

    public Clouds() { super("Clouds", "FX_CLOUDS", ORDER_CLOUDS); }

    // ---- placement --------------------------------------------------------------------------------------------

    /** Planet centre relative to the camera (km), planet radius (km), spin axis and direction to the star (unit vectors, world frame). */
    public Clouds body(double[] centerKm, double radiusKm, double[] spinAxis, double[] starDirection) {
        this.center = centerKm.clone();
        this.radiusKm = Math.max(1.0, radiusKm);
        this.axis = V.norm(spinAxis);
        this.sun = V.norm(starDirection);
        return this;
    }
    /** Illuminance of the star at the planet in lux (Earth 1.27e5) and the star's temperature in K (colour of the light). */
    public Clouds sun(double lux, double kelvin) { sunLux = Math.max(0.0, lux); sunTemperature = clamp(kelvin, 1000.0, 40000.0); return this; }

    // ---- layer: thickness, volume, density ----------------------------------------------------------------------

    /** Altitude of the layer bottom above the planet radius and the layer thickness, both in km. */
    public Clouds layer(double baseKm, double thicknessKm) { this.baseKm = clamp(baseKm, 0.0, 5000.0); this.thicknessKm = clamp(thicknessKm, 0.01, 5000.0); return this; }
    public Clouds thickness(double km) { thicknessKm = clamp(km, 0.01, 5000.0); return this; }
    public Clouds base(double km) { baseKm = clamp(km, 0.0, 5000.0); return this; }
    /** How much of the layer volume the clouds fill, 0 to 3 (1 = as set by coverage). Scales coverage and the vertical fill. */
    public Clouds volume(double v) { volume = clamp(v, 0.0, 3.0); return this; }
    /** Optical depth through the layer at its densest (about 5 wispy, 30 cumulus, 150 opaque deck). */
    public Clouds density(double opticalDepth) { density = clamp(opticalDepth, 0.0, 5000.0); return this; }
    /** Fraction of the sky covered, 0 to 1. */
    public Clouds coverage(double c) { coverage = clamp(c, 0.0, 1.0); return this; }
    /** Sharpness of the cloud edges (1 soft, 3 normal, 10 hard). */
    public Clouds contrast(double c) { contrast = clamp(c, 0.5, 20.0); return this; }
    /** Size of the largest cloud structures in km. */
    public Clouds featureSize(double km) { featureKm = clamp(km, 1.0, 20000.0); return this; }
    /** Erosion by detail noise 0 to 1, most octaves (1 to 6), noise seed. */
    public Clouds detail(double erosion, double maxOctaves, double seed) { this.erosion = clamp(erosion, 0.0, 1.0); this.maxOctaves = clamp(maxOctaves, 1.0, 6.0); this.seed = seed; return this; }
    public Clouds turbulence(double t) { turbulence = clamp(t, 0.0, 3.0); return this; }

    // ---- bands (gas giants) -------------------------------------------------------------------------------------

    /** Zonal banding strength 0 to 1, number of belt/zone cycles pole to pole, east-west stretch of the features (1 = round). */
    public Clouds bands(double strength, double cyclesPoleToPole, double eastWestStretch) {
        bands = clamp(strength, 0.0, 1.0);
        bandCycles = clamp(cyclesPoleToPole, 0.0, 40.0);
        stretch = clamp(eastWestStretch, 0.2, 20.0);
        return this;
    }

    // ---- look ---------------------------------------------------------------------------------------------------

    /** Colour of the zones / the main material and of the belts (second band material), linear RGB. */
    public Clouds tint(double r, double g, double b) { tint = new double[]{Math.max(0.0, r), Math.max(0.0, g), Math.max(0.0, b)}; return this; }
    public Clouds tintB(double r, double g, double b) { tintB = new double[]{Math.max(0.0, r), Math.max(0.0, g), Math.max(0.0, b)}; return this; }
    public Clouds saturation(double s) { saturation = clamp(s, 0.0, 3.0); return this; }
    public Clouds brightness(double b) { brightness = clamp(b, 0.0, 20.0); return this; }
    /** Sky light as a fraction of the sun's radiance, forward scattering 0 to 0.95, absorption 0 (white) to 1 (dark), sunset reddening 0 to 1. */
    public Clouds light(double ambient, double anisotropy, double absorption, double sunsetReddening) {
        this.ambient = clamp(ambient, 0.0, 2.0);
        this.anisotropy = clamp(anisotropy, 0.0, 0.95);
        this.absorption = clamp(absorption, 0.0, 1.0);
        this.sunset = clamp(sunsetReddening, 0.0, 1.0);
        return this;
    }

    // ---- motion -------------------------------------------------------------------------------------------------

    /** Animation speed multiplier, rigid drift in rad/s (about the spin axis), peak jet shear in rad/s (needs bands). */
    public Clouds motion(double speed, double rotationRadPerSec, double shearRadPerSec) { this.speed = clamp(speed, 0.0, 1.0e6); this.rotation = rotationRadPerSec; this.shear = shearRadPerSec; return this; }
    public Clouds time(double seconds) { time = seconds; return this; }

    // ---- quality ------------------------------------------------------------------------------------------------

    public Clouds pixelAngle(double radians) { pixelAngle = Math.max(1.0e-7, radians); return this; }
    /** Primary raymarch steps (8 to 128), light-march steps (0 to 8), target size of a quadtree cell on screen in pixels (2 sharp, 12 fast). */
    public Clouds quality(int primarySteps, int lightSteps, double cellPixels) {
        this.primarySteps = clamp(primarySteps, 8.0, 128.0);
        this.lightSteps = clamp(lightSteps, 0.0, 8.0);
        this.cellPixels = clamp(cellPixels, 1.0, 64.0);
        return this;
    }

    // ---- cloud map (weather from a texture) ---------------------------------------------------------------------

    /** Copies the look of another Clouds (a preset or a tuned one): layer, shape, bands, colour, light, motion rates, wind. Placement, time, quality and sound settings stay. */
    public Clouds look(Clouds o) {
        baseKm = o.baseKm; thicknessKm = o.thicknessKm; volume = o.volume; density = o.density;
        coverage = o.coverage; contrast = o.contrast; featureKm = o.featureKm; erosion = o.erosion;
        maxOctaves = o.maxOctaves; seed = o.seed; turbulence = o.turbulence;
        bands = o.bands; bandCycles = o.bandCycles; stretch = o.stretch;
        tint = o.tint.clone(); tintB = o.tintB.clone();
        saturation = o.saturation; brightness = o.brightness; ambient = o.ambient; anisotropy = o.anisotropy;
        absorption = o.absorption; sunset = o.sunset;
        speed = o.speed; rotation = o.rotation; shear = o.shear; windSpeed = o.windSpeed;
        return this;
    }
    public double speed() { return speed; }
    public double rotation() { return rotation; }
    public double shear() { return shear; }

    /**
     * Take the cloud coverage from the body's cloud texture instead of procedural noise, so the volume matches the texture exactly at every
     * distance (far away the volumetric clouds ARE the texture, close up the detail octaves add the volume). The renderer's main shader must then
     * define  float cloudMapCover(vec3 dirBodyFixed, float pixelAngleRad)  (0 to 1),  float cloudMapEmpty(vec3 dirBodyFixed)  and  vec3 cloudMapTint(vec3 dirBodyFixed)  (Shaders.java does).
     * bodyToWorld = Universe.rotMat(i, t, m): body-fixed to world, row-major 3x3. With the map, coverage and volume scale the map (1 and 0.5 = as drawn).
     */
    public Clouds mapCover(boolean on, double[] bodyToWorld) {
        mapCover = on;
        if (bodyToWorld != null && bodyToWorld.length == 9) toBody = bodyToWorld.clone();
        return this;
    }
    public boolean mapCover() { return mapCover; }

    private String mapGlsl() {
        if (!mapCover) return "";
        return """
            #define CL_MAP
            uniform vec4 uClBodyX;   // rows of the world -> body-fixed rotation
            uniform vec4 uClBodyY;
            uniform vec4 uClBodyZ;
            float cloudMapCover(vec3 dirBF, float pixelAngle);   // defined by the renderer's main shader (Shaders.java): the cloud map, 0 to 1
            float cloudMapEmpty(vec3 dirBF);                     // radius in radians around dirBF that is certainly cloud free (0 = unknown)
            vec3 cloudMapTint(vec3 dirBF);                       // colour of the cloud material there (white for water clouds)
            float clPixAng = 0.0;
            vec3 clBodyDir(vec3 n, float ang) {
                vec3 nb = vec3(dot(uClBodyX.xyz, n), dot(uClBodyY.xyz, n), dot(uClBodyZ.xyz, n));
                float ca = cos(ang);
                float sa = sin(ang);
                return vec3(ca * nb.x + sa * nb.y, -sa * nb.x + ca * nb.y, nb.z);
            }
            """;
    }

    // ---- sound --------------------------------------------------------------------------------------------------

    /** Wind speed in m/s (drives loudness), camera speed through the air in m/s (adds rush), master volume 0 to 1. */
    public Clouds wind(double metersPerSecond) { windSpeed = Math.max(0.0, metersPerSecond); return this; }
    public Clouds cameraSpeed(double metersPerSecond) { cameraSpeed = Math.max(0.0, metersPerSecond); return this; }
    public Clouds soundVolume(double v) { soundVolume = clamp(v, 0.0, 1.0); return this; }
    public Clouds soundEnabled(boolean on) { soundEnabled = on; if (!on) windMidi.stop(); return this; }
    /** MIDI file to loop. Default: assets/sounds/wind.midi. Changing it restarts the sound. */
    public Clouds sound(Path midiFile) {
        if (midiFile == null ? soundFile != null : !midiFile.equals(soundFile)) windMidi.stop();
        soundFile = midiFile;
        return this;
    }
    public void stopSound() { windMidi.stop(); }

    @Override public void enabled(boolean on) { super.enabled(on); }   // the sound is driven by upload() and stopSound(); Look.configureClouds toggles this per body

    // ---- presets ------------------------------------------------------------------------------------------------

    /** A planet's cloud look: EARTH, JUPITER, SATURN, VENUS, MARS or TITAN. Placement (body, sun, time) is still yours to set. */
    public static Clouds preset(int kind) {
        Clouds c = new Clouds();
        switch (kind) {
            case JUPITER:
                c.tint(0.96, 0.90, 0.80).tintB(0.62, 0.36, 0.22).saturation(1.15).brightness(1.0);
                c.layer(5.0, 60.0).volume(1.0).density(120.0).coverage(1.0).contrast(2.5).featureSize(1800.0);
                c.detail(0.45, 6.0, 3.0).turbulence(0.9).bands(1.0, 7.0, 4.0).light(0.35, 0.35, 0.35, 0.0);
                c.motion(1.0, 1.0e-6, 1.5e-6).wind(100.0);
                break;
            case SATURN:
                c.tint(0.97, 0.88, 0.66).tintB(0.78, 0.62, 0.40).saturation(1.1).brightness(1.0);
                c.layer(5.0, 80.0).volume(1.0).density(90.0).coverage(1.0).contrast(2.0).featureSize(2500.0);
                c.detail(0.35, 5.0, 7.0).turbulence(0.5).bands(0.7, 6.0, 5.0).light(0.30, 0.40, 0.20, 0.0);
                c.motion(1.0, 2.0e-6, 5.0e-6).wind(150.0);
                break;
            case VENUS:
                c.tint(1.0, 0.93, 0.72).tintB(0.95, 0.82, 0.55).saturation(1.0).brightness(1.0);
                c.layer(48.0, 20.0).volume(1.0).density(150.0).coverage(1.0).contrast(1.8).featureSize(900.0);
                c.detail(0.25, 4.0, 11.0).turbulence(0.6).bands(0.25, 2.5, 2.0).light(0.45, 0.30, 0.15, 0.0);
                c.motion(1.0, 1.6e-5, 0.0).wind(60.0);
                break;
            case MARS:
                c.tint(0.95, 0.82, 0.68).tintB(0.90, 0.75, 0.62).saturation(1.0).brightness(1.0);
                c.layer(12.0, 8.0).volume(1.0).density(3.0).coverage(0.2).contrast(2.0).featureSize(150.0);
                c.detail(0.60, 5.0, 5.0).turbulence(0.4).bands(0.0, 0.0, 1.0).light(0.30, 0.50, 0.30, 0.0);
                c.motion(1.0, 1.0e-6, 0.0).wind(10.0);
                break;
            case TITAN:
                c.tint(1.0, 0.62, 0.25).tintB(0.80, 0.45, 0.15).saturation(1.1).brightness(1.0);
                c.layer(40.0, 60.0).volume(1.0).density(25.0).coverage(0.75).contrast(2.0).featureSize(400.0);
                c.detail(0.30, 5.0, 13.0).turbulence(0.4).bands(0.3, 2.0, 1.5).light(0.50, 0.60, 0.50, 0.0);
                c.motion(1.0, 3.0e-7, 0.0).wind(3.0);
                break;
            default:
                break;
        }
        return c;
    }

    // ---- upload -------------------------------------------------------------------------------------------------

    private static double wrap(double v, double period) { double r = v % period; return r < 0.0 ? r + period : r; }

    @Override public void upload(Uniforms u) {
        double[] sc = Spectrum.blackbodyRgb(sunTemperature);
        double lum = Math.max(1.0e-30, 0.2126 * sc[0] + 0.7152 * sc[1] + 0.0722 * sc[2]);
        double rigid = wrap(rotation * speed * time, TWO_PI);
        double flow = 0.0;
        if (shear != 0.0) flow = Math.max(1.0e-7, wrap(shear * speed * time / SHEAR_SPAN, 1.0));
        double evolve = wrap(speed * time * 0.0005, 1024.0);
        u.f4("uClBody", center[0], center[1], center[2], radiusKm);
        u.f4("uClLayer", baseKm, thicknessKm, volume, density);
        u.f4("uClAxis", axis[0], axis[1], axis[2], 0.0);
        u.f4("uClSun", sun[0], sun[1], sun[2], sunLux);
        u.f3("uClSunCol", sc[0] / lum, sc[1] / lum, sc[2] / lum);
        u.f4("uClView", pixelAngle, cellPixels, primarySteps, lightSteps);
        u.f4("uClShape", coverage, contrast, featureKm, turbulence);
        u.f4("uClPhase", rigid, flow, evolve, 0.0);
        u.f4("uClBands", bands, bandCycles, stretch, absorption);
        u.f4("uClLight", brightness, saturation, ambient, anisotropy);
        u.f4("uClDetail", erosion, maxOctaves, seed, sunset);
        u.f3("uClTint", tint[0], tint[1], tint[2]);
        u.f3("uClTintB", tintB[0], tintB[1], tintB[2]);
        if (mapCover) {
            // world -> body-fixed rows are the columns of the body -> world matrix
            u.f4("uClBodyX", toBody[0], toBody[3], toBody[6], 0.0);
            u.f4("uClBodyY", toBody[1], toBody[4], toBody[7], 0.0);
            u.f4("uClBodyZ", toBody[2], toBody[5], toBody[8], 0.0);
        }
        updateSound();
    }

    private void updateSound() {
        if (!soundEnabled) return;
        long now = System.nanoTime();
        double dt = lastSoundNs == 0L ? 0.016 : clamp((now - lastSoundNs) * 1.0e-9, 0.0, 0.5);
        lastSoundNs = now;
        double alt = V.len(center) - radiusKm;
        double top = baseKm + thicknessKm;
        double fade = Math.max(10.0, 2.0 * thicknessKm + baseKm);
        double amp;
        if (alt < -0.1) amp = 0.0;
        else if (alt <= baseKm) amp = 0.55 + 0.45 * (baseKm > 1.0e-6 ? clamp(alt / baseKm, 0.0, 1.0) : 1.0);
        else if (alt <= top) amp = 1.0;
        else if (alt < top + fade) amp = sq(1.0 - (alt - top) / fade);
        else amp = 0.0;
        double w = 0.25 + 0.75 * clamp(windSpeed / 90.0, 0.0, 1.0);
        double rush = 0.6 * clamp(cameraSpeed / 250.0, 0.0, 1.0);
        double target = clamp(soundVolume * (w + rush) * amp, 0.0, 1.0);
        soundLevel += (target - soundLevel) * (1.0 - Math.exp(-dt * 2.5));
        if (soundLevel < 0.002 && target <= 0.0) soundLevel = 0.0;
        if (soundLevel > 0.01 || target > 0.01) {
            Path file = soundFile;
            if (file == null) {
                try { file = Env.assets().resolve("sounds").resolve("wind.midi"); } catch (RuntimeException e) { file = null; }
            }
            windMidi.play(file);
        }
        windMidi.level(soundLevel);
    }

    // ---- GLSL ---------------------------------------------------------------------------------------------------

    private static final String STYLE_STRUCT = """
        struct CloudStyle {
            vec3 tint;          // colour of the main cloud material (zones), linear RGB
            vec3 tintB;         // colour of the second band material (belts, dark zones)
            float saturation;   // 1 as tinted, 0 grey, above 1 vivid
            float brightness;   // multiplies all cloud light
            float ambient;      // sky light, fraction of the sun's radiance
            float anisotropy;   // forward scattering 0 to 0.95
            float absorption;   // 0 white cloud, towards 1 dark absorbing deck
            float coverage;     // 0 clear to 1 overcast
            float volume;       // fraction of the layer volume that is cloud (scales coverage and vertical fill)
            float density;      // optical depth through the layer at its densest
            float contrast;     // edge sharpness
            float featureKm;    // size of the largest structures (km)
            float base;         // altitude of the layer bottom (km)
            float thickness;    // layer thickness (km)
            float bands;        // zonal banding 0 to 1
            float bandCycles;   // belt/zone cycles pole to pole
            float stretch;      // east-west stretch of features
            float erosion;      // detail erosion 0 to 1
            float maxOct;       // most noise octaves (1 to 6)
            float seed;
            float sunset;       // reddening of low sun 0 to 1
            float turbulence;   // domain warp strength
            float speed;        // multiplier on all animation (1 as set by Java)
            float rotation;     // multiplier on rigid drift
            float shear;        // multiplier on jet shear
        };
        """;

    private String styleGlsl(String ind) {
        StringBuilder s = new StringBuilder();
        s.append(ind).append("st.tint = vec3(").append(f(tint[0])).append(", ").append(f(tint[1])).append(", ").append(f(tint[2])).append(");\n");
        s.append(ind).append("st.tintB = vec3(").append(f(tintB[0])).append(", ").append(f(tintB[1])).append(", ").append(f(tintB[2])).append(");\n");
        s.append(ind).append("st.saturation = ").append(f(saturation)).append(";\n");
        s.append(ind).append("st.brightness = ").append(f(brightness)).append(";\n");
        s.append(ind).append("st.ambient = ").append(f(ambient)).append(";\n");
        s.append(ind).append("st.anisotropy = ").append(f(anisotropy)).append(";\n");
        s.append(ind).append("st.absorption = ").append(f(absorption)).append(";\n");
        s.append(ind).append("st.coverage = ").append(f(coverage)).append(";\n");
        s.append(ind).append("st.volume = ").append(f(volume)).append(";\n");
        s.append(ind).append("st.density = ").append(f(density)).append(";\n");
        s.append(ind).append("st.contrast = ").append(f(contrast)).append(";\n");
        s.append(ind).append("st.featureKm = ").append(f(featureKm)).append(";\n");
        s.append(ind).append("st.base = ").append(f(baseKm)).append(";\n");
        s.append(ind).append("st.thickness = ").append(f(thicknessKm)).append(";\n");
        s.append(ind).append("st.bands = ").append(f(bands)).append(";\n");
        s.append(ind).append("st.bandCycles = ").append(f(bandCycles)).append(";\n");
        s.append(ind).append("st.stretch = ").append(f(stretch)).append(";\n");
        s.append(ind).append("st.erosion = ").append(f(erosion)).append(";\n");
        s.append(ind).append("st.maxOct = ").append(f(maxOctaves)).append(";\n");
        s.append(ind).append("st.seed = ").append(f(seed)).append(";\n");
        s.append(ind).append("st.sunset = ").append(f(sunset)).append(";\n");
        s.append(ind).append("st.turbulence = ").append(f(turbulence)).append(";\n");
        return s.toString();
    }

    private static String presetGlsl() {
        StringBuilder s = new StringBuilder("CloudStyle cloudStylePreset(int kind) {\n    CloudStyle st = cloudStyleDefault();\n");
        for (int k = EARTH; k <= TITAN; ++k) {
            s.append("    if (kind == ").append(k).append(") {\n");
            s.append(preset(k).styleGlsl("        "));
            s.append("    }\n");
        }
        s.append("    return st;\n}\n");
        return s.toString();
    }

    @Override public String glsl() {
        return mapGlsl() + STYLE_STRUCT + """
            #define CL_OCT 6
            #define CL_OCTSUM 1.96875
            #define CL_MAXSTEPS 128
            #define CL_MAXLIGHT 8
            #define CL_SPAN 0.8

            uniform vec4 uClBody;    // xyz planet centre relative to the camera (km), w planet radius (km)
            uniform vec4 uClLayer;   // x base altitude (km), y thickness (km), z volume, w optical depth at the densest
            uniform vec4 uClAxis;    // xyz spin axis
            uniform vec4 uClSun;     // xyz direction to the star, w illuminance at the planet (lux)
            uniform vec3 uClSunCol;  // colour of the star's light, luminance 1
            uniform vec4 uClView;    // x pixel angle (rad), y target quadtree cell size (px), z primary steps, w light steps
            uniform vec4 uClShape;   // x coverage, y contrast, z feature size (km), w turbulence
            uniform vec4 uClPhase;   // x rigid drift angle (rad), y jet flow phase (0 = no jets), z evolution offset
            uniform vec4 uClBands;   // x band strength, y cycles pole to pole, z east-west stretch, w absorption
            uniform vec4 uClLight;   // x brightness, y saturation, z ambient, w anisotropy
            uniform vec4 uClDetail;  // x erosion, y most octaves, z seed, w sunset reddening
            uniform vec3 uClTint;
            uniform vec3 uClTintB;

            CloudStyle cloudStyleDefault() {
                CloudStyle st;
                st.tint = uClTint;
                st.tintB = uClTintB;
                st.saturation = uClLight.y;
                st.brightness = uClLight.x;
                st.ambient = uClLight.z;
                st.anisotropy = uClLight.w;
                st.absorption = uClBands.w;
                st.coverage = uClShape.x;
                st.volume = uClLayer.z;
                st.density = uClLayer.w;
                st.contrast = uClShape.y;
                st.featureKm = uClShape.z;
                st.base = uClLayer.x;
                st.thickness = uClLayer.y;
                st.bands = uClBands.x;
                st.bandCycles = uClBands.y;
                st.stretch = uClBands.z;
                st.erosion = uClDetail.x;
                st.maxOct = uClDetail.y;
                st.seed = uClDetail.z;
                st.sunset = uClDetail.w;
                st.turbulence = uClShape.w;
                st.speed = 1.0;
                st.rotation = 1.0;
                st.shear = 1.0;
                return st;
            }

            """ + presetGlsl() + """

            // stable sphere intersection (cross-product form): works from millions of km away
            bool clSphere(vec3 oc, vec3 rd, float r, out float tn, out float tf) {
                float b = dot(oc, rd);
                vec3 cr = cross(oc, rd);
                float d2 = r * r - dot(cr, cr);
                if (d2 < 0.0) { tn = -1.0; tf = -1.0; return false; }
                float s = sqrt(d2);
                tn = -b - s;
                tf = -b + s;
                return true;
            }

            vec3 clRot(vec3 v, vec3 ax, float a) {
                float c = cos(a);
                float s = sin(a);
                return v * c + cross(ax, v) * s + ax * (dot(ax, v) * (1.0 - c));
            }

            // layer frame: drift about the spin axis, features stretched east-west
            vec3 clFrame(vec3 v, vec3 ax, float ang, float stretch) {
                vec3 m = clRot(v, ax, -ang);
                float a = dot(m, ax);
                return ax * a + (m - ax * a) / max(stretch, 0.05);
            }

            float clBand(float lat, float cycles) { return 0.5 + 0.5 * cos(2.0 * cycles * lat); }

            float clHG(float c, float g) {
                float g2 = g * g;
                return (1.0 - g2) / (12.566370614 * pow(max(1.0 + g2 - 2.0 * g * c, 1e-4), 1.5));
            }

            // multi-scatter phase and light attenuation (Wrenninge): three octaves of weaker, rounder scattering
            float clScatter(float cosT, float tauL, float g) {
                float s = 0.0;
                float a = 1.0;
                float b = 1.0;
                float c = 1.0;
                for (int o = 0; o < 3; ++o) {
                    float ph = mix(clHG(cosT, g * c), clHG(cosT, -0.35 * c), 0.25);
                    s += b * ph * exp(-tauL * a);
                    a *= 0.5;
                    b *= 0.5;
                    c *= 0.5;
                }
                return 2.0 * s;
            }

            // weather map: low-frequency coverage field on the unit sphere (the level-0..5 nodes of the quadtree)
            float clCover(vec3 n, vec3 ax, CloudStyle st, float ang, float evolve, float f0) {
            #ifdef CL_MAP
                return cloudMapCover(clBodyDir(n, ang), clPixAng) * clamp(2.0 * st.coverage * st.volume, 0.0, 3.0);
            #else
                vec3 d = clFrame(n, ax, ang, st.stretch) * f0;
                d += vec3(st.seed * 7.13, st.seed * 3.71, st.seed * 5.29 + evolve);
                float c = fbm3(d, 3);
                if (st.bands > 0.0) {
                    float lat = asin(clamp(dot(n, ax), -1.0, 1.0));
                    c += st.bands * 0.35 * (clBand(lat, st.bandCycles) - 0.5);
                }
                return c;
            #endif
            }

            // Lipschitz bound of clCover per radian on the unit sphere: what makes whole quadtree nodes provably empty
            float clLip(CloudStyle st, float f0) {
                return (5.7 * f0 + 0.35 * st.bands * st.bandCycles) * max(1.0, 1.0 / max(st.stretch, 0.05)) * 1.15;
            }

            float clProfile(float h, float cv, float vol) {
                float bot = smoothstep(0.0, 0.12, h);
                float topStart = clamp(0.2 + 0.45 * saturate(cv) * vol, 0.15, 0.95);
                float top = 1.0 - smoothstep(topStart, 1.0, h);
                return bot * top;
            }

            // detail noise whose octave k lives on quadtree level L0 + k; octF = how many levels the pixel resolves.
            // Octaves beyond octF are replaced by their mean so the average density does not change with distance.
            float clDetail(vec3 q, float octF) {
                float s = 0.0;
                float wa = 0.0;
                float a = 1.0;
                for (int k = 0; k < CL_OCT; ++k) {
                    float w = saturate(octF - float(k));
                    if (w <= 0.0) break;
                    s += w * a * vnoise(q);
                    wa += w * a;
                    q = q * 2.0 + vec3(17.1, 5.3, 11.7);
                    a *= 0.5;
                }
                return (s + 0.5 * (CL_OCTSUM - wa)) / CL_OCTSUM;
            }

            float clDetailField(vec3 p, vec3 ax, float lat, float octF, CloudStyle st, float ang, float evolve) {
                float F = max(st.featureKm, 1.0);
                bool jets = uClPhase.y != 0.0 && st.bandCycles > 0.0 && st.shear != 0.0;
                float jet = sin(2.0 * st.bandCycles * lat);
                float fa = jets ? fract(uClPhase.y * st.shear * st.speed) : 0.0;
                float fb = fract(fa + 0.5);
                float da = jets ? (fa - 0.5) * CL_SPAN * jet : 0.0;
                float db = jets ? (fb - 0.5) * CL_SPAN * jet : 0.0;
                vec3 qa = clFrame(p, ax, ang + da, st.stretch) / F;
                qa += vec3(st.seed * 1.7, st.seed * 2.3, st.seed * 0.9 + evolve * 6.0);
                if (st.turbulence > 0.0) qa += st.turbulence * 1.5 * (vnoise(qa * 0.5 + vec3(3.7)) - 0.5) * vec3(1.0, 0.8, 1.2);
                float dA = clDetail(qa, octF);
                if (!jets) return dA;
                vec3 qb = clFrame(p, ax, ang + db, st.stretch) / F;
                qb += vec3(st.seed * 1.7, st.seed * 2.3, st.seed * 0.9 + evolve * 6.0);
                if (st.turbulence > 0.0) qb += st.turbulence * 1.5 * (vnoise(qb * 0.5 + vec3(3.7)) - 0.5) * vec3(1.0, 0.8, 1.2);
                float dB = clDetail(qb, octF);
                float wa = 1.0 - abs(2.0 * fa - 1.0);
                return mix(dB, dA, wa);
            }

            float clLightDensity(float h, float cv, float thr, CloudStyle st) {
                float core = saturate((cv - thr) * st.contrast);
                float base = core * clProfile(h, cv, st.volume);
                float lo = 0.5 * st.erosion;
                return saturate((base - lo) / max(1.0 - lo, 1e-3));
            }

            // the planet itself shadows the layer: analytic shadow ray with a soft edge (sun disc)
            float clPlanetShadow(vec3 p, vec3 L, float R) {
                float b = dot(p, L);
                if (b >= 0.0) return 1.0;
                float d = sqrt(max(dot(p, p) - b * b, 0.0));
                float w = max(-b * 0.0047, 0.002 * R);
                return smoothstep(R - w, R + w, d);
            }

            vec3 cloudsRadiance(vec3 rd, float tScene, CloudStyle st, out float transmittance) {
                transmittance = 1.0;
                vec3 oc = -uClBody.xyz;
                float R = uClBody.w;
                float rBot = R + max(st.base, 0.0);
                float thick = max(st.thickness, 0.01);
                float rTop = rBot + thick;
                float dist = length(oc);

                float tn;
                float tf;
                if (!clSphere(oc, rd, rTop, tn, tf)) return vec3(0.0);
                if (tf <= 0.0) return vec3(0.0);
                float bn;
                float bf;
                bool hitBase = clSphere(oc, rd, rBot, bn, bf);
                float tA;
                float tB;
                if (dist > rTop) {
                    tA = tn;
                    tB = (hitBase && bn > tn) ? bn : tf;
                } else if (dist > rBot) {
                    tA = 0.0;
                    tB = (hitBase && bn > 0.0) ? bn : tf;
                } else {
                    tA = hitBase ? max(bf, 0.0) : 0.0;
                    tB = tf;
                }
                tA = max(tA, 0.0);
                tB = min(tB, tScene);
                if (tB <= tA) return vec3(0.0);

                vec3 L = normalize(uClSun.xyz);
                vec3 ax = normalize(uClAxis.xyz);
                float E = uClSun.w;
                float pixAng = max(uClView.x, 1e-7);
                float cellPx = max(uClView.y, 1.0);
                float nStepsF = clamp(uClView.z, 8.0, float(CL_MAXSTEPS));
                int nIter = int(min(2.0 * nStepsF, float(CL_MAXSTEPS)));
                int nLight = int(clamp(uClView.w, 0.0, float(CL_MAXLIGHT)));
                float f0 = clamp(rTop / (6.0 * max(st.featureKm, 1.0)), 0.6, 24.0);
                float K = clLip(st, f0);
                float thr = 1.0 - saturate(st.coverage * st.volume);
            #ifdef CL_MAP
                thr = 0.05;
            #endif
                float ang = uClPhase.x * st.rotation * st.speed;
                float evolve = uClPhase.z * st.speed;
                float sigma0 = max(st.density, 0.0) / thick;
                float omega = 1.0 - 0.7 * saturate(st.absorption);
                float gAniso = clamp(st.anisotropy, 0.0, 0.95);
                float cosT = dot(rd, L);
                float L0 = log2(1.5707963 * rTop / max(st.featureKm, 1.0));

                float dt0 = (tB - tA) / nStepsF;
                float t = tA + ign(gl_FragCoord.xy) * dt0;
                vec3 acc = vec3(0.0);
                float trans = 1.0;

                for (int i = 0; i < CL_MAXSTEPS; ++i) {
                    if (i >= nIter || t >= tB || trans < 0.02) break;
                    vec3 p = oc + rd * t;
                    float r = length(p);
                    vec3 n = p / r;
                    float h = clamp((r - rBot) / thick, 0.0, 1.0);
                    float fp = max(t * pixAng, 1e-5);
            #ifdef CL_MAP
                    clPixAng = fp / rTop;
            #endif
                    float cv = clCover(n, ax, st, ang, evolve, f0);
                    float gap = thr - cv;
                    if (gap > 0.0) {
                        // quadtree empty-node skip: the coarsest node (level lvl) provably empty around this sample
                        float rs = max(gap / K, 1e-6);
            #ifdef CL_MAP
                        rs = max(cloudMapEmpty(clBodyDir(n, ang)), 1e-6);
            #endif
                        float lvl = max(ceil(log2(2.4 / rs)), 0.0);
                        float diam = 2.4 * exp2(-lvl);
                        t += max(diam * rBot * 0.9, dt0);
                        continue;
                    }

                    float lf = log2(1.5707963 * rTop / (fp * cellPx));
                    float octF = clamp(lf - L0 + 1.0, 0.0, max(st.maxOct, 1.0));
                    float lat = asin(clamp(dot(n, ax), -1.0, 1.0));

                    float core = saturate((cv - thr) * st.contrast);
                    float shape = core * clProfile(h, cv, st.volume);
                    float dens = 0.0;
                    if (shape > 0.0) {
                        float dd = 0.5;
                        if (octF > 0.0) dd = clDetailField(p, ax, lat, octF, st, ang, evolve);
                        float lo = (1.0 - dd) * st.erosion;
                        dens = saturate((shape - lo) / max(1.0 - lo, 1e-3));
                    }
                    float dt = dt0 * mix(1.5, 0.7, saturate(dens * 3.0));

                    if (dens > 0.002) {
                        float stepT = exp(-sigma0 * dens * dt);
                        float mu = dot(n, L);
                        float vis = clPlanetShadow(p, L, R);
                        float tauL = 0.0;
                        if (vis > 0.002 && nLight > 0) {
                            float sl = 0.0;
                            float dsl = thick * 0.15;
                            for (int j = 0; j < CL_MAXLIGHT; ++j) {
                                if (j >= nLight) break;
                                vec3 pj = p + L * (sl + 0.5 * dsl);
                                float hj = (length(pj) - rBot) / thick;
                                if (hj > 1.0) break;
                                tauL += sigma0 * clLightDensity(hj, cv, thr, st) * dsl;
                                sl += dsl;
                                dsl *= 1.8;
                            }
                        }
                        vec3 sunC = uClSunCol * mix(vec3(1.0), vec3(1.0, 0.5, 0.25), st.sunset * (1.0 - smoothstep(-0.05, 0.3, mu)));
                        float scat = clScatter(cosT, tauL, gAniso);
                        float bandMask = (st.bands > 0.0) ? clBand(lat, st.bandCycles) : 1.0;
                        vec3 albedo = mix(st.tint, st.tintB, saturate(st.bands) * (1.0 - bandMask));
            #ifdef CL_MAP
                        albedo *= cloudMapTint(clBodyDir(n, ang));
            #endif
                        float ambF = smoothstep(-0.3, 0.25, mu);
                        vec3 Lamb = sunC * (E / PI) * st.ambient * mix(0.35, 1.0, h) * ambF;
                        vec3 J = omega * albedo * (sunC * (E * scat * vis) + Lamb);
                        acc += trans * J * (1.0 - stepT);
                        trans *= stepT;
                    }
                    t += dt;
                }
                transmittance = trans;
                vec3 col = acc;
                col = mix(vec3(luminance(col)), col, max(st.saturation, 0.0));
                return col * max(st.brightness, 0.0);
            }

            vec3 cloudsRadiance(vec3 rd, float tScene, out float transmittance) {
                return cloudsRadiance(rd, tScene, cloudStyleDefault(), transmittance);
            }
            """;
    }

    @Override public String stub() {
        return STYLE_STRUCT + """
            CloudStyle cloudStyleDefault() {
                CloudStyle st;
                st.tint = vec3(1.0);
                st.tintB = vec3(1.0);
                st.saturation = 1.0;
                st.brightness = 1.0;
                st.ambient = 0.0;
                st.anisotropy = 0.0;
                st.absorption = 0.0;
                st.coverage = 0.0;
                st.volume = 0.0;
                st.density = 0.0;
                st.contrast = 1.0;
                st.featureKm = 1.0;
                st.base = 0.0;
                st.thickness = 1.0;
                st.bands = 0.0;
                st.bandCycles = 0.0;
                st.stretch = 1.0;
                st.erosion = 0.0;
                st.maxOct = 1.0;
                st.seed = 0.0;
                st.sunset = 0.0;
                st.turbulence = 0.0;
                st.speed = 1.0;
                st.rotation = 1.0;
                st.shear = 1.0;
                return st;
            }
            CloudStyle cloudStylePreset(int kind) { return cloudStyleDefault(); }
            vec3 cloudsRadiance(vec3 rd, float tScene, CloudStyle st, out float transmittance) { transmittance = 1.0; return vec3(0.0); }
            vec3 cloudsRadiance(vec3 rd, float tScene, out float transmittance) { transmittance = 1.0; return vec3(0.0); }
            """;
    }

    // ---- wind.midi ----------------------------------------------------------------------------------------------

    /** Loops a MIDI file through the Java synthesizer and scales its master volume. Everything is best effort: failures mean silence. */
    private static final class WindMidi {
        private Sequencer sequencer;
        private Synthesizer synth;
        private Receiver receiver;
        private Path playing;
        private boolean starting, failed, hooked;
        private int sent = -1;
        private double wanted;
        private long lastLevelNs;

        synchronized void play(Path file) {
            if (file == null || failed || starting || sequencer != null) return;
            starting = true;
            final Path f = file;
            Thread t = new Thread(new Runnable() { @Override public void run() { open(f); } }, "ue-clouds-wind");
            t.setDaemon(true);
            t.start();
        }

        private void open(Path file) {
            Synthesizer s = null;
            Sequencer q = null;
            try {
                if (!Files.isRegularFile(file)) throw new IllegalStateException("missing " + file);
                s = MidiSystem.getSynthesizer();
                s.open();
                q = MidiSystem.getSequencer(false);
                q.open();
                Receiver r = s.getReceiver();
                q.getTransmitter().setReceiver(r);
                q.setSequence(MidiSystem.getSequence(file.toFile()));
                q.setLoopCount(Sequencer.LOOP_CONTINUOUSLY);
                synchronized (this) {
                    synth = s;
                    sequencer = q;
                    receiver = r;
                    playing = file;
                    sent = -1;
                    starting = false;
                    if (!hooked) {
                        hooked = true;
                        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() { @Override public void run() { stop(); } }, "ue-clouds-wind-stop"));
                    }
                    lastLevelNs = System.nanoTime();
                    sendMaster(wanted);
                }
                q.start();
                // watchdog: if nobody updates the level any more (effect no longer uploaded), fade to silence
                while (true) {
                    Thread.sleep(250L);
                    synchronized (this) {
                        if (sequencer != q) return;
                        if (System.nanoTime() - lastLevelNs > 1_000_000_000L) { wanted = 0.0; sendMaster(0.0); }
                    }
                }
            } catch (Exception e) {
                synchronized (this) {
                    starting = false;
                    if (sequencer == null || sequencer == q) failed = !(e instanceof InterruptedException);
                }
                try { if (q != null) { q.stop(); q.close(); } } catch (Exception ignored) { }
                try { if (s != null) s.close(); } catch (Exception ignored) { }
                synchronized (this) { if (sequencer == q) { sequencer = null; synth = null; receiver = null; } }
            }
        }

        synchronized void level(double v) {
            wanted = clamp(v, 0.0, 1.0);
            lastLevelNs = System.nanoTime();
            if (sequencer != null) sendMaster(wanted);
        }

        /** Universal real-time SysEx master volume (14 bit). Only sends when the value moved enough to matter. */
        private void sendMaster(double v) {
            Receiver r = receiver;
            if (r == null) return;
            int val = (int) Math.round(clamp(v, 0.0, 1.0) * 16383.0);
            if (val == sent || (sent >= 0 && val != 0 && Math.abs(val - sent) < 60)) return;
            try {
                byte[] d = {(byte) 0xF0, 0x7F, 0x7F, 0x04, 0x01, (byte) (val & 0x7F), (byte) ((val >> 7) & 0x7F), (byte) 0xF7};
                r.send(new SysexMessage(d, d.length), -1L);
                sent = val;
            } catch (Exception ignored) { }
        }

        synchronized void stop() {
            Sequencer q = sequencer;
            Synthesizer s = synth;
            sequencer = null;
            synth = null;
            receiver = null;
            playing = null;
            starting = false;
            sent = -1;
            try { if (q != null) { q.stop(); q.close(); } } catch (Exception ignored) { }
            try { if (s != null) s.close(); } catch (Exception ignored) { }
        }
    }
}

}
