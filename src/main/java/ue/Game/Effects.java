package ue.Game;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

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
 *   10. Custom                  your own effect, registered the same way (the only open slot; no other effects exist)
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
            ORDER_AURORA = 60, ORDER_FLAMES = 70, ORDER_EXPOSURE = 80, ORDER_MOTION_BLUR = 90, ORDER_CUSTOM = 100;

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

        public Effect[] all() {
            return new Effect[]{disk, doppler, shift, relativity, lensing, aurora, flames, exposure, motionBlur};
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

