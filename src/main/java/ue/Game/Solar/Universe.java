package ue.Game.Solar;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;

import ue.Env;

/** Solar system (J2000 Keplerian elements + IAU rotation), Sgr A*, and the HYG star catalogue. World frame: ecliptic J2000, metres. Body radius and GM come from {@link Catalog}. */
public final class Universe {
    public static final double C = 299792458.0, AU = 1.495978707e11, DEG = Math.PI / 180.0;
    public static final double EPS = 23.4392911 * DEG, GM_SUN = 1.32712440018e20, L_SUN = 3.828e26, R_SUN = 6.957e8;
    public static final double PC = 3.0856775814913673e16, SOLAR_CONST = 1361.0;
    public static final int SUN = 0, MERCURY = 1, VENUS = 2, EARTH = 3, MOON = 4, MARS = 5, JUPITER = 6, IO = 7, EUROPA = 8,
            GANYMEDE = 9, CALLISTO = 10, SATURN = 11, TITAN = 12, URANUS = 13, NEPTUNE = 14, TRITON = 15, PLUTO = 16,
            CHARON = 17, SGRA = 18;

    public static Path asset(String f) { return Env.assets().resolve("solar").resolve(f); }

    public static final class Body {
        public final String name; public final int parent; public final double gm, r; public final int type; // 0 airless, 1 atmosphere, 2 gas/cloud ball, 3 star, 4 black hole
        /** This body's entry in the Catalog, or null when the Catalog has none (Sagittarius A*). Radius and GM come from it. */
        public final Catalog.Body cat;
        public double flat, albedo = 0.3, target = 0.3, hScale = 5000, bump = 0, micro = 0;
        public int res = 1024;
        public String tex; public boolean aux; public int proc = 1;
        public double[] c0 = {0.5, 0.5, 0.5}, c1 = {0.3, 0.3, 0.3};
        public double raDeg, decDeg, w0, wd;
        public int omode; // 0 fixed/none, 1 ecliptic elements, 2 circle in parent's equatorial plane
        public double a, e, inc, node, peri, L0, Ldot, nodeRate, periRate, periodDays, phase0;
        public double soi = Double.MAX_VALUE;
        public double atmH, hR = 1, hM = 1, betaM, cloudH;
        public double[] betaR = {0, 0, 0}, betaO = {0, 0, 0};
        public double ringIn, ringOut;
        public double[] fixedPos, pole, planeU, planeV;

        public Body(String n, int p, double gm, double r, int type) {
            name = n; parent = p; this.type = type;
            cat = Catalog.get(n);
            // The Catalog is the source of truth for radius (km -> m) and GM (km^3/s^2 -> m^3/s^2); the values passed in are the fallback when it has none.
            this.gm = cat != null && !Double.isNaN(cat.massKg) ? cat.gmKm3s2() * 1e9 : gm;
            this.r = cat != null && !Double.isNaN(cat.radiusKm) ? cat.radiusKm * 1e3 : r;
        }
        public Body rot(double ra, double dec, double w0, double wd) { raDeg = ra; decDeg = dec; this.w0 = w0; this.wd = wd; return this; }
        public Body ecl(double a, double e, double i, double node, double peri, double L0, double Ldot) {
            omode = 1; this.a = a; this.e = e; inc = i; this.node = node; this.peri = peri; this.L0 = L0; this.Ldot = Ldot; return this; }
        public Body eq(double a, double e, double periodDays, double phase0) { omode = 2; this.a = a; this.e = e; this.periodDays = periodDays; this.phase0 = phase0; return this; }
        public Body map(String f, double target, double hScale, double bump, double micro, int res) {
            tex = f; this.target = target; this.hScale = hScale; this.bump = bump; this.micro = micro; this.res = res; return this; }
        public Body proc(int mode, double[] a, double[] b, double hScale, double bump, double micro, int res) {
            proc = mode; c0 = a; c1 = b; this.hScale = hScale; this.bump = bump; this.micro = micro; this.res = res; return this; }
        public Body alb(double geo) { albedo = geo; return this; }
        public Body oblate(double f) { flat = f; return this; }
    }

    public final Body[] bodies;
    public final int n;
    public double[] gcDir; public double rg;
    public double[] sx = new double[0], sy = new double[0], sz = new double[0]; public float[] slum = new float[0], stemp = new float[0]; public int nStars;

    public Universe() {
        List<Body> L = new ArrayList<>();
        L.add(new Body("Sun", -1, GM_SUN, R_SUN, 3).rot(286.13, 63.87, 84.176, 14.1844));
        L.add(new Body("Mercury", 0, 2.2032e13, 2.4397e6, 0).alb(0.142).map("mercury.jpg", 0.10, 5000, 1.0, 1.0, 1024)
                .rot(281.0097, 61.4143, 329.5988, 6.1385108)
                .ecl(0.38709927 * AU, 0.20563593, 7.00497902, 48.33076593, 77.45779628, 252.25032350, 149472.67411175));
        L.add(new Body("Venus", 0, 3.24859e14, 6.0518e6, 2).alb(0.689)
                .proc(3, new double[]{0.72, 0.62, 0.38}, new double[]{0.9, 0.82, 0.58}, 0, 0, 0, 1024)
                .rot(272.76, 67.16, 160.20, -1.4813688)
                .ecl(0.72333566 * AU, 0.00677672, 3.39467605, 76.67984255, 131.60246718, 181.97909950, 58517.81538729));
        Body earth = new Body("Earth", 0, 3.986004418e14, 6.371e6, 1).alb(0.434).map("earth.jpg", 0.14, 8000, 0.6, 1.0, 2048)
                .rot(0.0, 90.0, 190.46061837, 360.98564736629)
                .ecl(1.00000261 * AU, 0.01671123, -0.00001531, 0.0, 102.93768193, 100.46457166, 35999.37244981);
        earth.aux = true; earth.atmH = 100e3; earth.hR = 8000; earth.hM = 1200; earth.betaM = 21e-6; earth.cloudH = 4000;
        earth.betaR = new double[]{5.8e-6, 13.5e-6, 33.1e-6}; earth.betaO = new double[]{3.426e-7, 8.298e-7, 0.356e-7};
        L.add(earth);
        Body moon = new Body("Moon", EARTH, 4.9048695e12, 1.7374e6, 0).alb(0.12).map("moon.jpg", 0.11, 8000, 1.0, 1.0, 2048)
                .rot(269.9949, 66.5392, 38.3213, 13.17635815)
                .ecl(3.84399e8, 0.0549, 5.145, 125.08, 83.3532, 218.3165, 481267.88123421);
        moon.nodeRate = -0.0529539; moon.periRate = 0.1114041;
        L.add(moon);
        Body mars = new Body("Mars", 0, 4.282837e13, 3.3895e6, 1).alb(0.17).map("mars.jpg", 0.17, 15000, 0.8, 1.0, 2048)
                .rot(317.68143, 52.88650, 176.630, 350.89198226)
                .ecl(1.52371034 * AU, 0.09339410, 1.84969142, 49.55953891, -23.94362959, -4.55343205, 19140.30268499);
        mars.atmH = 60e3; mars.hR = 11100; mars.hM = 11100; mars.betaM = 1.5e-5;
        mars.betaR = new double[]{9.3e-8, 2.16e-7, 5.3e-7};
        L.add(mars);
        L.add(new Body("Jupiter", 0, 1.26686534e17, 6.9911e7, 2).alb(0.538).oblate(0.06487).map("jupiter.jpg", 0.5, 0, 0, 0, 1024)
                .rot(268.056595, 64.495303, 284.95, 870.5366420)
                .ecl(5.20288700 * AU, 0.04838624, 1.30439695, 100.47390909, 14.72847983, 34.39644051, 3034.74612775));
        L.add(new Body("Io", JUPITER, 5.959916e12, 1.8216e6, 0).alb(0.63)
                .proc(1, new double[]{0.55, 0.45, 0.12}, new double[]{0.9, 0.8, 0.35}, 5000, 0.5, 1.0, 1024)
                .rot(268.05, 64.50, 200.39, 203.4889538).eq(4.218e8, 0.0, 1.769138, 40));
        L.add(new Body("Europa", JUPITER, 3.202739e12, 1.5608e6, 0).alb(0.67)
                .proc(1, new double[]{0.7, 0.62, 0.5}, new double[]{0.9, 0.88, 0.82}, 2000, 0.5, 1.0, 1024)
                .rot(268.08, 64.51, 36.022, 101.3747235).eq(6.711e8, 0.0, 3.551181, 160));
        L.add(new Body("Ganymede", JUPITER, 9.887834e12, 2.6341e6, 0).alb(0.43)
                .proc(1, new double[]{0.35, 0.3, 0.25}, new double[]{0.6, 0.57, 0.52}, 4000, 0.5, 1.0, 1024)
                .rot(268.20, 64.57, 44.064, 50.3176081).eq(1.0704e9, 0.0, 7.154553, 280));
        L.add(new Body("Callisto", JUPITER, 7.179289e12, 2.4103e6, 0).alb(0.22)
                .proc(1, new double[]{0.12, 0.10, 0.09}, new double[]{0.32, 0.29, 0.26}, 4000, 0.5, 1.0, 1024)
                .rot(268.72, 64.83, 259.51, 21.5710715).eq(1.8827e9, 0.0, 16.689018, 100));
        Body saturn = new Body("Saturn", 0, 3.7931187e16, 5.8232e7, 2).alb(0.499).oblate(0.09796).map("saturn.jpg", 0.5, 0, 0, 0, 1024)
                .rot(40.589, 83.537, 38.90, 810.7939024)
                .ecl(9.53667594 * AU, 0.05386179, 2.48599187, 113.66242448, 92.59887831, 49.95424423, 1222.49362201);
        saturn.ringIn = 6.69e7; saturn.ringOut = 1.405e8;
        L.add(saturn);
        L.add(new Body("Titan", SATURN, 8.978138e12, 2.5747e6, 2).alb(0.22)
                .proc(3, new double[]{0.5, 0.32, 0.09}, new double[]{0.65, 0.42, 0.14}, 0, 0, 0, 1024)
                .rot(39.4827, 83.4279, 186.5855, 22.5769768).eq(1.22187e9, 0.0288, 15.945421, 0));
        L.add(new Body("Uranus", 0, 5.793939e15, 2.5362e7, 2).alb(0.488).oblate(0.02293).map("uranus.jpg", 0.49, 0, 0, 0, 1024)
                .rot(257.311, -15.175, 203.81, -501.1600928)
                .ecl(19.18916464 * AU, 0.04725744, 0.77263783, 74.01692503, 170.95427630, 313.23810451, 428.48202785));
        L.add(new Body("Neptune", 0, 6.836529e15, 2.4622e7, 2).alb(0.442).oblate(0.01708).map("neptune.jpg", 0.44, 0, 0, 0, 1024)
                .rot(299.36, 43.46, 249.978, 541.1397757)
                .ecl(30.06992276 * AU, 0.00859048, 1.77004347, 131.78422574, 44.96476227, -55.12002969, 218.45945325));
        L.add(new Body("Triton", NEPTUNE, 1.427598e12, 1.3534e6, 0).alb(0.76)
                .proc(1, new double[]{0.6, 0.52, 0.5}, new double[]{0.9, 0.85, 0.8}, 2000, 0.5, 1.0, 1024)
                .rot(299.36, 41.17, 296.53, -61.2572637).eq(3.54759e8, 0.0, -5.876854, 0));
        L.add(new Body("Pluto", 0, 8.71e11, 1.1883e6, 0).alb(0.52).map("pluto.jpg", 0.35, 3000, 0.6, 1.0, 1024)
                .rot(132.993, -6.163, 302.695, 56.3625225)
                .ecl(39.48211675 * AU, 0.24882730, 17.14001206, 110.30393684, 224.06891629, 238.92903833, 145.20780515));
        L.add(new Body("Charon", PLUTO, 1.058e11, 6.06e5, 0).alb(0.35)
                .proc(1, new double[]{0.3, 0.28, 0.27}, new double[]{0.5, 0.45, 0.42}, 2000, 0.5, 1.0, 1024)
                .rot(132.993, -6.163, 122.695, 56.3625225).eq(1.9591e7, 0.0, 6.38723, 0));
        double gmBh = 4.154e6 * GM_SUN;
        rg = gmBh / (C * C);
        L.add(new Body("Sagittarius A*", -1, gmBh, 2.0 * rg, 4));
        bodies = L.toArray(new Body[0]);
        n = bodies.length;
        double ra = 266.41684 * DEG, de = -29.00781 * DEG;
        gcDir = eqToEcl(new double[]{Math.cos(de) * Math.cos(ra), Math.cos(de) * Math.sin(ra), Math.sin(de)});
        bodies[SGRA].fixedPos = mul(gcDir, 8.178e3 * PC);
        for (Body b : bodies) {
            if (b.type == 4) { b.soi = 3e15; continue; }
            b.pole = eqToEcl(new double[]{Math.cos(b.decDeg * DEG) * Math.cos(b.raDeg * DEG), Math.cos(b.decDeg * DEG) * Math.sin(b.raDeg * DEG), Math.sin(b.decDeg * DEG)});
        }
        for (int i = 1; i < n; i++) {
            Body b = bodies[i];
            if (b.type == 4) continue;
            if (b.omode == 2) {
                double[] p = bodies[b.parent].pole;
                double[] u = cross(p, new double[]{0, 0, 1});
                if (len(u) < 1e-6) u = cross(p, new double[]{1, 0, 0});
                b.planeU = norm(u); b.planeV = cross(p, b.planeU);
            }
            if (b.parent >= 0) b.soi = b.a * Math.pow(b.gm / bodies[b.parent].gm, 0.4);
        }
    }

    public static double[] eqToEcl(double[] v) {
        double c = Math.cos(EPS), s = Math.sin(EPS);
        return new double[]{v[0], v[1] * c + v[2] * s, -v[1] * s + v[2] * c};
    }

    // ------------------------------------------------------------------ orbits
    public static double kepler(double M, double e) {
        M = M % (2 * Math.PI);
        if (M > Math.PI) M -= 2 * Math.PI;
        if (M < -Math.PI) M += 2 * Math.PI;
        double E = e < 0.8 ? M + e * Math.sin(M) : Math.PI;
        for (int i = 0; i < 12; i++) E -= (E - e * Math.sin(E) - M) / (1.0 - e * Math.cos(E));
        return E;
    }

    public void rel(int i, double t, double[] o) {
        Body b = bodies[i];
        double d = t / 86400.0;
        if (b.omode == 1) {
            double node = (b.node + b.nodeRate * d) * DEG, peri = (b.peri + b.periRate * d) * DEG;
            double w = peri - node;
            double M = (b.L0 + b.Ldot * d / 36525.0) * DEG - peri;
            double E = kepler(M, b.e);
            double x = b.a * (Math.cos(E) - b.e), y = b.a * Math.sqrt(1 - b.e * b.e) * Math.sin(E);
            double ci = Math.cos(b.inc * DEG), si = Math.sin(b.inc * DEG);
            double cn = Math.cos(node), sn = Math.sin(node), cw = Math.cos(w), sw = Math.sin(w);
            o[0] = (cn * cw - sn * sw * ci) * x + (-cn * sw - sn * cw * ci) * y;
            o[1] = (sn * cw + cn * sw * ci) * x + (-sn * sw + cn * cw * ci) * y;
            o[2] = (sw * si) * x + (cw * si) * y;
        } else if (b.omode == 2) {
            double M = (b.phase0 + 360.0 * d / b.periodDays) * DEG;
            double E = kepler(M, b.e);
            double x = b.a * (Math.cos(E) - b.e), y = b.a * Math.sqrt(1 - b.e * b.e) * Math.sin(E);
            for (int k = 0; k < 3; k++) o[k] = x * b.planeU[k] + y * b.planeV[k];
        } else { o[0] = o[1] = o[2] = 0; }
    }

    /** Absolute position (barycentre ~ Sun) in metres at time t (seconds since J2000). */
    public void pos(int i, double t, double[] out) {
        Body b = bodies[i];
        if (b.fixedPos != null) { System.arraycopy(b.fixedPos, 0, out, 0, 3); return; }
        if (b.parent < 0) { out[0] = out[1] = out[2] = 0; return; }
        pos(b.parent, t, out);
        double[] r = new double[3];
        rel(i, t, r);
        out[0] += r[0]; out[1] += r[1]; out[2] += r[2];
    }

    public void vel(int i, double t, double[] out) {
        double h = 30.0;
        double[] a = new double[3], b = new double[3];
        pos(i, t + h, a); pos(i, t - h, b);
        for (int k = 0; k < 3; k++) out[k] = (a[k] - b[k]) / (2 * h);
    }

    /** Body-fixed -> ecliptic rotation, row-major 3x3 (columns are the body axes in world coordinates). */
    public void rotMat(int i, double t, double[] m) {
        Body b = bodies[i];
        if (b.type == 4) { m[0] = 1; m[1] = 0; m[2] = 0; m[3] = 0; m[4] = 1; m[5] = 0; m[6] = 0; m[7] = 0; m[8] = 1; return; }
        double d = t / 86400.0;
        double al = b.raDeg * DEG, de = b.decDeg * DEG, W = ((b.w0 + b.wd * d) % 360.0) * DEG;
        double[] eq = mm(rz(al + Math.PI / 2), mm(rx(Math.PI / 2 - de), rz(W)));
        double c = Math.cos(EPS), s = Math.sin(EPS);
        double[] e = {1, 0, 0, 0, c, s, 0, -s, c};
        double[] r = mm(e, eq);
        System.arraycopy(r, 0, m, 0, 9);
    }

    // ------------------------------------------------------------------ physics read-outs
    /** Combined static potential-based proper-time rate (Schwarzschild-style, weak-field sum) with velocity term. */
    public double properTimeRate(double[] cw, double[][] P, double v2) {
        double phi = 0;
        for (int i = 0; i < n; i++) {
            Body b = bodies[i];
            double dx = cw[0] - P[i][0], dy = cw[1] - P[i][1], dz = cw[2] - P[i][2];
            double d = Math.max(Math.sqrt(dx * dx + dy * dy + dz * dz), b.r);
            phi += b.gm / d;
        }
        return Math.sqrt(Math.max(1.0 - 2.0 * phi / (C * C) - v2 / (C * C), 1e-12));
    }

    // ------------------------------------------------------------------ small vector / matrix helpers
    public static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
    public static double len(double[] a) { return Math.sqrt(dot(a, a)); }
    public static double[] sub(double[] a, double[] b) { return new double[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]}; }
    public static double[] add(double[] a, double[] b) { return new double[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]}; }
    public static double[] mul(double[] a, double s) { return new double[]{a[0] * s, a[1] * s, a[2] * s}; }
    public static double[] cross(double[] a, double[] b) { return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]}; }
    public static double[] norm(double[] a) { double l = len(a); return l > 0 ? mul(a, 1.0 / l) : new double[]{1, 0, 0}; }
    public static double[] mv(double[] m, double[] v) { return new double[]{m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[3] * v[0] + m[4] * v[1] + m[5] * v[2], m[6] * v[0] + m[7] * v[1] + m[8] * v[2]}; }
    public static double[] mtv(double[] m, double[] v) { return new double[]{m[0] * v[0] + m[3] * v[1] + m[6] * v[2], m[1] * v[0] + m[4] * v[1] + m[7] * v[2], m[2] * v[0] + m[5] * v[1] + m[8] * v[2]}; }
    public static double[] mm(double[] a, double[] b) {
        double[] r = new double[9];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) r[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j];
        return r;
    }
    public static double[] rz(double a) { double c = Math.cos(a), s = Math.sin(a); return new double[]{c, -s, 0, s, c, 0, 0, 0, 1}; }
    public static double[] rx(double a) { double c = Math.cos(a), s = Math.sin(a); return new double[]{1, 0, 0, 0, c, -s, 0, s, c}; }

    // ==================================================================================================
    //  TERRAIN (added): cube-sphere quadtree, tiles, LOD selection, async generation. Nothing above this line was changed.
    // ==================================================================================================
    private final Map<Integer, Terrain> terrainMap = new HashMap<>();

    /** Terrain of body i, created on first use. Null for stars and black holes (no terrain). Gas and ice giants get a Terrain whose heights are a cloud-top swirl field. */
    public synchronized Terrain terrain(int i) {
        if (i < 0 || i >= n) return null;
        Body b = bodies[i];
        if (b.type == 3 || b.type == 4) return null;
        Terrain t = terrainMap.get(i);
        if (t == null) { t = new Terrain(b, i); terrainMap.put(i, t); }
        return t;
    }

    /**
     * Cube-sphere quadtree terrain of ONE body: 6 faces, one quadtree each, equal-angle mapping (a = tan(s * pi / 4)), node id = (face, level, x, y).
     * Everything is in the BODY-FIXED frame, metres, relative to the body centre (convert world vectors with {@link Universe#mtv} and {@link Universe#rotMat}).
     * Direction convention (same as Camera): dir = (cos lat cos lon, cos lat sin lon, sin lat), +z = rotation pole, texture u = lon / 2pi + 0.5, v = 0.5 - lat / pi.
     *
     * HOW Renderer.java SHOULD CALL IT (render thread, once per body per frame; nothing here ever blocks):
     * <pre>
     *   Terrain T = U.terrain(i);                                          // null for stars / black holes
     *   fr.set(right, up, fwd, fovY, aspect, near);                        // optional frustum, body-fixed axes (pass null to skip)
     *   Selection s = T.select(camX, camY, camZ, fovY, screenH, fr);       // camera position relative to the body centre, body-fixed, metres
     *   for (int k = 0; k &lt; s.count; k++) {                                // sorted near to far
     *       Node n = s.nodes[k];
     *       Tile t = n.tile != null ? n.tile : n.fallback;                 // fallback = nearest ready (coarser) ancestor while the real tile is still generating; null = draw nothing yet
     *       if (t == null) continue;
     *       T.positions(t, buf);        // once per tile (cache the VBO): GRID*GRID float xyz, relative to (t.ox, t.oy, t.oz), index j * GRID + i, i along +s, j along +t
     *       // per frame, in double: offset = (t.ox - camX, t.oy - camY, t.oz - camZ), cast to float after the subtraction (camera-relative rendering)
     *       // t.normal: 3 floats per vertex (body-fixed, unit); t.slope: 0..255 = 0..90 deg; t.water: 0..255 coverage (null if the body has no liquid water); t.waterLevel: surface height in m
     *       // n.nb[0..3] = neighbour level minus n.level across the -u, +u, -v, +v edges (-1 coarser, 0 equal, +1 finer): hang skirts or snap edge vertices where it is -1
     *       // fallback tile: the node covers the sub-rectangle ((n.s0 - t.s0) / t.ds, (n.t0 - t.t0) / t.ds) of size n.ds / t.ds in the tile's [0,1] range
     *       // n.virtualDepth &gt; 0 (only on the deepest real level): colour or detail may be refined that many more levels in the shader; heights and normals stay those of the real tile
     *   }
     * </pre>
     * T.heightAt(x, y, z, out) gives the exact ground height under a unit direction (camera landing, collisions). Tile data is cached in an LRU (setCacheSize) and generated on a daemon worker pool.
     *
     * SEAMS: heights are a pure function of the unit direction. Tile sample positions are integer-exact (the step 1/64 of a cell is a power of two), the cube edge samples use tan(+-pi/4) = +-1 exactly,
     * so the two faces compute the SAME direction bit for bit and heights on a face edge or corner match exactly. Each tile samples a 1-sample border beyond its edge (also past the cube edge, where the
     * mapping continues analytically), and normals are the cross product of the central differences of 3D positions, so inside a face the normals of neighbouring tiles are identical.
     * Across a cube edge the two stencils are differently oriented (equal-angle skew), so the normals there agree to second order only (far below one 8-bit normal step on smooth terrain).
     */
    public static final class Terrain {
        public static final int GRID = 65, BORDER = 1, SAMPLES = GRID + 2 * BORDER, TILE_TEXELS = 256, MAX_VIRTUAL = 12, MAX_LEVEL = 20;
        /** Metres per texel at the deepest real level: Earth (R = 6371 km) then ends at level 12 with 256 x 256 tiles, like SpaceEngine. */
        public static final double TEXEL_M = 9.55;
        private static final double LN2 = Math.log(2.0), MERGE = 0.6, QPI = 0.7853981633974483;
        // face frames: right-handed, U x V = N (outward). Faces: +X, -X, +Y, -Y, +Z, -Z
        private static final double[][] FN = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        private static final double[][] FU = {{0, 1, 0}, {0, -1, 0}, {-1, 0, 0}, {1, 0, 0}, {1, 0, 0}, {0, 1, 0}};
        private static final double[][] FV = {{0, 0, 1}, {0, 0, 1}, {0, 0, 1}, {0, 0, 1}, {0, 1, 0}, {1, 0, 0}};
        private static final Comparator<Node> BY_DIST = (p, q) -> Double.compare(p.dist, q.dist);
        private static final AtomicLong SEQ = new AtomicLong();
        private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);
        private static ThreadPoolExecutor pool;

        public final Body body;
        public final int index;
        public final Profile profile;
        /** Mean radius, equatorial radius and polar radius in metres (equal unless the body is oblate). */
        public final double radius, equatorial, polar;
        /** Deepest level with real height data; deeper detail is virtual (see {@link Node#virtualDepth}). */
        public final int maxRealLevel;
        /** Screen-space error budget in pixels: a node splits when its error is larger than this. Smaller = finer. */
        public volatile double pixelTolerance = 1.0;
        private volatile int capacity = 640;

        private final Map<Long, Tile> cache = new LinkedHashMap<Long, Tile>(512, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Long, Tile> e) { return size() > capacity; }
        };
        private final Set<Long> pending = ConcurrentHashMap.newKeySet(), failed = ConcurrentHashMap.newKeySet();

        // selection state (select() is synchronized)
        private final Selection sel = new Selection();
        private final Map<Long, Node> leaves = new HashMap<>();
        private Set<Long> splitPrev = new HashSet<>(), splitNow = new HashSet<>();
        private double camX, camY, camZ, camD, pixAng, tol;
        private Frustum fr;
        private final double[] qa = new double[3], qb = new double[3], qs = new double[2];
        private double bpx, bpy, bpz, bpr, bdist, berr, bedge, btexel;
        private boolean bcull;

        private Terrain(Body b, int idx) {
            body = b; index = idx; radius = b.r;
            equatorial = b.flat > 0.0 ? b.r / (1.0 - b.flat / 3.0) : b.r;
            polar = equatorial * (1.0 - b.flat);
            profile = new Profile(b);
            int lv = (int) Math.round(Math.log(Math.PI * 0.5 * radius / (TILE_TEXELS * TEXEL_M)) / LN2);
            lv = Math.max(2, Math.min(MAX_LEVEL, lv));
            if (profile.kind == Profile.K_GIANT) lv = Math.min(lv, 8); // no solid surface: a smooth swirl field needs no deep real levels
            maxRealLevel = lv;
        }

        /** Number of tiles kept in the LRU cache (default 640, about 60 MB). Keep it above twice the node count you expect on screen. */
        public void setCacheSize(int tiles) { capacity = Math.max(64, tiles); }

        /** Drops every cached tile (tiles being generated will still arrive). */
        public void clearCache() { synchronized (cache) { cache.clear(); } }

        // ------------------------------------------------------------------ cube mapping
        /** Unique id of a node. */
        public static long key(int face, int level, int x, int y) {
            return ((long) (face * 32 + level) << 48) | ((long) x << 24) | (long) y;
        }

        /** Equal-angle map s in [-1,1] -> tan(s pi / 4); exactly +-1 at +-1 so cube edges match bit for bit between faces. */
        static double tanMap(double s) {
            double a = Math.abs(s);
            if (a == 1.0) return s > 0.0 ? 1.0 : -1.0;
            return Math.tan(QPI * s);
        }

        private static void dirAB(int f, double a, double b, double[] o) {
            double[] nn = FN[f], uu = FU[f], vv = FV[f];
            double x = nn[0] + a * uu[0] + b * vv[0], y = nn[1] + a * uu[1] + b * vv[1], z = nn[2] + a * uu[2] + b * vv[2];
            double l = 1.0 / Math.sqrt(x * x + y * y + z * z);
            o[0] = x * l; o[1] = y * l; o[2] = z * l;
        }

        /** Unit direction of the cube-face point (s, t), both in [-1, 1] (values slightly outside continue analytically onto the neighbour face). */
        public static void direction(int face, double s, double t, double[] out) { dirAB(face, tanMap(s), tanMap(t), out); }

        /** Face containing the direction; writes its cube coordinates (s, t) in [-1, 1] to st. */
        public static int faceOf(double x, double y, double z, double[] st) {
            double ax = Math.abs(x), ay = Math.abs(y), az = Math.abs(z);
            int f;
            if (ax >= ay && ax >= az) f = x >= 0.0 ? 0 : 1;
            else if (ay >= az) f = y >= 0.0 ? 2 : 3;
            else f = z >= 0.0 ? 4 : 5;
            double[] nn = FN[f], uu = FU[f], vv = FV[f];
            double dn = x * nn[0] + y * nn[1] + z * nn[2];
            st[0] = Math.atan((x * uu[0] + y * uu[1] + z * uu[2]) / dn) / QPI;
            st[1] = Math.atan((x * vv[0] + y * vv[1] + z * vv[2]) / dn) / QPI;
            return f;
        }

        /** Radius of the reference surface (sphere, or the oblate ellipsoid for giants) along a unit direction, in metres. */
        public double radiusAt(double x, double y, double z) {
            if (polar == equatorial) return radius;
            return equatorial * polar / Math.sqrt(polar * polar * (x * x + y * y) + equatorial * equatorial * z * z);
        }

        /** Exact ground height (m) and water coverage (0..1) under a unit direction, out = {height, water}. False while the body's maps are still loading (a load is started). */
        public boolean heightAt(double x, double y, double z, double[] out) {
            if (!profile.ready) { request(0, 0, 0, 0); return false; }
            double l = Math.sqrt(x * x + y * y + z * z);
            if (l == 0.0) return false;
            Profile.Out o = WORK.get().out;
            profile.eval(x / l, y / l, z / l, 1.0, o);
            out[0] = o.h;
            if (out.length > 1) out[1] = o.water;
            return true;
        }

        // ------------------------------------------------------------------ LOD selection
        /**
         * Chooses the nodes to draw. Split when the screen-space error (max of mesh error and texel size, over distance) exceeds pixelTolerance; merge with hysteresis.
         * Culls below the horizon (radius plus relief) and outside the frustum, keeps neighbours within one level, and fills Node.nb. Returns a Selection owned by this Terrain
         * (valid until the next call). Camera position is relative to the body centre, body-fixed, metres. Never blocks: Node.tile is null until its tile is generated.
         */
        public synchronized Selection select(double cx, double cy, double cz, double fovY, int screenH, Frustum frustum) {
            camX = cx; camY = cy; camZ = cz;
            camD = Math.sqrt(cx * cx + cy * cy + cz * cz);
            pixAng = 2.0 * Math.tan(0.5 * fovY) / Math.max(1, screenH);
            tol = Math.max(0.05, pixelTolerance);
            fr = frustum;
            leaves.clear();
            splitNow.clear();
            for (int f = 0; f < 6; f++) visit(f, 0, 0, 0);
            balance();
            int cnt = leaves.size();
            if (sel.nodes.length < cnt) sel.nodes = new Node[Math.max(cnt, sel.nodes.length * 2)];
            int k = 0, deepest = 0, wait = 0;
            for (Node m : leaves.values()) {
                for (int d = 0; d < 4; d++) {
                    long nk = neighbour(m.face, m.level, m.x, m.y, d);
                    Node c = covering(nk);
                    m.nb[d] = c != null ? c.level - m.level : (hasFiner(nk) ? 1 : 0);
                }
                Tile t = request(m.face, m.level, m.x, m.y);
                m.tile = t;
                m.fallback = null;
                if (t == null) {
                    wait++;
                    m.fallback = ancestorTile(m.face, m.level, m.x, m.y);
                    int ax = m.x, ay = m.y;
                    for (int al = m.level - 1; al >= 0; al--) { ax >>= 1; ay >>= 1; request(m.face, al, ax, ay); } // coarse tiles first, they become the fallbacks
                }
                sel.nodes[k++] = m;
                if (m.level > deepest) deepest = m.level;
            }
            Arrays.fill(sel.nodes, k, sel.nodes.length, null);
            Arrays.sort(sel.nodes, 0, k, BY_DIST);
            sel.count = k; sel.deepest = deepest; sel.notReady = wait;
            Set<Long> tmp = splitPrev; splitPrev = splitNow; splitNow = tmp;
            return sel;
        }

        private void visit(int f, int l, int x, int y) {
            eval(f, l, x, y);
            if (bcull) return;
            long k = key(f, l, x, y);
            if (l < maxRealLevel && (berr > tol || (berr > tol * MERGE && splitPrev.contains(k)))) {
                splitNow.add(k);
                int x2 = x * 2, y2 = y * 2;
                visit(f, l + 1, x2, y2); visit(f, l + 1, x2 + 1, y2); visit(f, l + 1, x2, y2 + 1); visit(f, l + 1, x2 + 1, y2 + 1);
                return;
            }
            leaves.put(k, makeNode(f, l, x, y));
        }

        /** Bounds, culling and error of one node; results go to the b* fields. */
        private void eval(int f, int l, int x, int y) {
            double span = 2.0 / (1 << l);
            double s0 = -1.0 + x * span, t0 = -1.0 + y * span;
            double h0 = -profile.down, h1 = profile.up;
            Tile bt = ancestorOrSelf(f, l, x, y);
            if (bt != null) { // a cached ancestor bounds the relief of everything inside it
                double slack = 0.5 * (Math.PI * 0.5 * radius / (1 << bt.level) / (GRID - 1)) + 0.1 * (bt.maxH - bt.minH);
                h0 = Math.max(h0, bt.minH - slack); h1 = Math.min(h1, bt.maxH + slack);
            }
            direction(f, s0 + 0.5 * span, t0 + 0.5 * span, qa);
            double rc = radiusAt(qa[0], qa[1], qa[2]), hm = 0.5 * (h0 + h1);
            bpx = qa[0] * (rc + hm); bpy = qa[1] * (rc + hm); bpz = qa[2] * (rc + hm);
            double r = 0.5 * (h1 - h0), rmax = rc + h1;
            for (int k = 0; k < 4; k++) {
                direction(f, s0 + ((k & 1) != 0 ? span : 0.0), t0 + ((k & 2) != 0 ? span : 0.0), qb);
                double rr = radiusAt(qb[0], qb[1], qb[2]);
                for (int m = 0; m < 2; m++) {
                    double hh = m == 0 ? h0 : h1;
                    double ex = qb[0] * (rr + hh) - bpx, ey = qb[1] * (rr + hh) - bpy, ez = qb[2] * (rr + hh) - bpz;
                    double dd = Math.sqrt(ex * ex + ey * ey + ez * ez);
                    if (dd > r) r = dd;
                }
                if (rr + h1 > rmax) rmax = rr + h1;
            }
            bpr = r * 1.001 + 1.0;
            bcull = false;
            if (camD > equatorial) { // below the horizon: the node's angular distance from the camera direction exceeds horizon + node radius + relief
                double cp = (qa[0] * camX + qa[1] * camY + qa[2] * camZ) / camD;
                double phi = Math.acos(cp > 1.0 ? 1.0 : cp < -1.0 ? -1.0 : cp);
                double alpha = 2.0 * Math.asin(Math.min(1.0, bpr / (2.0 * rc)));
                double hor = Math.acos(Math.min(1.0, polar / camD)) + Math.acos(polar / (polar + Math.max(h1, 0.0)));
                if (phi - alpha > hor) bcull = true;
            }
            if (!bcull && fr != null && !fr.sphere(bpx - camX, bpy - camY, bpz - camZ, bpr)) bcull = true;
            double ddx = bpx - camX, ddy = bpy - camY, ddz = bpz - camZ;
            double dc = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
            bdist = Math.max(1.0, Math.max(dc - bpr, camD - rmax));
            bedge = Math.PI * 0.5 * radius / (1 << l);
            btexel = bedge / TILE_TEXELS;
            double geo = l < maxRealLevel ? bedge / (GRID - 1) * profile.rough : 0.0;
            berr = Math.max(geo, btexel) / (bdist * pixAng);
        }

        /** Node from the last eval(). Only the deepest real level can carry virtual detail levels. */
        private Node makeNode(int f, int l, int x, int y) {
            int vd = 0;
            if (l >= maxRealLevel) {
                double e = btexel / (bdist * pixAng) / tol;
                if (e > 1.0) vd = (int) Math.min(MAX_VIRTUAL, Math.ceil(Math.log(e) / LN2));
            }
            return new Node(f, l, x, y, bdist, bedge, btexel, vd);
        }

        /** Restricted quadtree: any leaf more than one level coarser than a neighbouring leaf is split, until nothing changes. */
        private void balance() {
            boolean changed = true;
            for (int guard = 0; changed && guard < 32; guard++) {
                changed = false;
                List<Node> snap = new ArrayList<>(leaves.values());
                for (Node m : snap) {
                    if (m.level < 2 || leaves.get(m.key) != m) continue;
                    for (int d = 0; d < 4; d++) {
                        Node c = covering(neighbour(m.face, m.level, m.x, m.y, d));
                        if (c != null && c.level < m.level - 1) { splitLeaf(c); changed = true; }
                    }
                }
            }
        }

        private void splitLeaf(Node c) {
            leaves.remove(c.key);
            int l = c.level + 1;
            for (int k = 0; k < 4; k++) {
                int x = c.x * 2 + (k & 1), y = c.y * 2 + (k >> 1);
                eval(c.face, l, x, y);
                if (!bcull) leaves.put(key(c.face, l, x, y), makeNode(c.face, l, x, y));
            }
        }

        /** The leaf that contains the cell with this key (the cell itself or the nearest coarser ancestor), or null. */
        private Node covering(long k) {
            int fl = (int) (k >>> 48), f = fl >> 5, l = fl & 31, x = (int) ((k >>> 24) & 0xFFFFFF), y = (int) (k & 0xFFFFFF);
            for (int a = l; a >= 0; a--) {
                Node nd = leaves.get(key(f, a, x >> (l - a), y >> (l - a)));
                if (nd != null) return nd;
            }
            return null;
        }

        private boolean hasFiner(long k) {
            int fl = (int) (k >>> 48), f = fl >> 5, l = fl & 31, x = (int) ((k >>> 24) & 0xFFFFFF), y = (int) (k & 0xFFFFFF);
            for (int c = 0; c < 4; c++) if (leaves.containsKey(key(f, l + 1, x * 2 + (c & 1), y * 2 + (c >> 1)))) return true;
            return false;
        }

        /** Same-level neighbour cell across edge d (0 = -u, 1 = +u, 2 = -v, 3 = +v), across cube edges too: probe a point just past the shared edge, at the middle of this cell's edge. */
        private long neighbour(int f, int l, int x, int y, int d) {
            int n = 1 << l;
            int nx = d == 0 ? x - 1 : d == 1 ? x + 1 : x, ny = d == 2 ? y - 1 : d == 3 ? y + 1 : y;
            if (nx >= 0 && nx < n && ny >= 0 && ny < n) return key(f, l, nx, ny);
            double span = 2.0 / n;
            double s = -1.0 + (x + 0.5) * span, t = -1.0 + (y + 0.5) * span;
            if (nx < 0) s = -1.0 - 1.0e-7; else if (nx >= n) s = 1.0 + 1.0e-7; else if (ny < 0) t = -1.0 - 1.0e-7; else t = 1.0 + 1.0e-7;
            direction(f, s, t, qb);
            int f2 = faceOf(qb[0], qb[1], qb[2], qs);
            int cx = (int) Math.floor((qs[0] + 1.0) * 0.5 * n), cy = (int) Math.floor((qs[1] + 1.0) * 0.5 * n);
            cx = cx < 0 ? 0 : cx >= n ? n - 1 : cx;
            cy = cy < 0 ? 0 : cy >= n ? n - 1 : cy;
            return key(f2, l, cx, cy);
        }

        private Tile ancestorTile(int f, int l, int x, int y) {
            for (int a = l - 1; a >= 0; a--) {
                Tile t = cacheGet(key(f, a, x >> (l - a), y >> (l - a)));
                if (t != null) return t;
            }
            return null;
        }

        private Tile ancestorOrSelf(int f, int l, int x, int y) {
            for (int a = l; a >= 0; a--) {
                Tile t = cacheGet(key(f, a, x >> (l - a), y >> (l - a)));
                if (t != null) return t;
            }
            return null;
        }

        // ------------------------------------------------------------------ cache, request, worker pool
        private Tile cacheGet(long k) { synchronized (cache) { return cache.get(k); } }

        private void cachePut(Tile t) { synchronized (cache) { cache.put(t.key, t); } }

        /** Non-blocking: the tile if it is ready, else null and it is queued (coarse levels first). Safe from any thread. */
        public Tile request(int face, int level, int x, int y) {
            long k = key(face, level, x, y);
            Tile t = cacheGet(k);
            if (t != null || failed.contains(k)) return t;
            if (pending.add(k)) {
                t = cacheGet(k);
                if (t != null) { pending.remove(k); return t; }
                pool().execute(new Job(this, face, level, x, y, k));
            }
            return null;
        }

        /** Same as request(face, level, x, y) for a node. */
        public Tile tile(Node n) { return request(n.face, n.level, n.x, n.y); }

        private static synchronized ThreadPoolExecutor pool() {
            if (pool == null) {
                int w = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
                pool = new ThreadPoolExecutor(w, w, 30L, TimeUnit.SECONDS, new PriorityBlockingQueue<Runnable>(), r -> {
                    Thread th = new Thread(r, "ue-terrain");
                    th.setDaemon(true);
                    th.setPriority(Thread.NORM_PRIORITY - 1);
                    return th;
                });
                pool.allowCoreThreadTimeOut(true);
            }
            return pool;
        }

        private static final class Job implements Runnable, Comparable<Job> {
            final Terrain t; final int face, level, x, y; final long key, seq;
            Job(Terrain t, int face, int level, int x, int y, long key) {
                this.t = t; this.face = face; this.level = level; this.x = x; this.y = y; this.key = key; seq = SEQ.incrementAndGet();
            }
            @Override public void run() { t.runJob(this); }
            @Override public int compareTo(Job o) { return level != o.level ? Integer.compare(level, o.level) : Long.compare(seq, o.seq); }
        }

        private void runJob(Job j) {
            try {
                cachePut(generate(j.face, j.level, j.x, j.y));
            } catch (Throwable e) {
                failed.add(j.key);
                System.err.println("Terrain tile failed (" + body.name + " face " + j.face + " level " + j.level + " " + j.x + "," + j.y + "): " + e);
            } finally {
                pending.remove(j.key);
            }
        }

        private static final class Work {
            final double[] a = new double[SAMPLES], b = new double[SAMPLES], d = new double[3];
            final double[] dx = new double[SAMPLES * SAMPLES], dy = new double[SAMPLES * SAMPLES], dz = new double[SAMPLES * SAMPLES], rad = new double[SAMPLES * SAMPLES];
            final Profile.Out out = new Profile.Out();
        }

        // ------------------------------------------------------------------ tile generation (worker threads)
        private Tile generate(int face, int level, int x, int y) {
            profile.ensure();
            Work w = WORK.get();
            final int G = GRID, N = SAMPLES;
            long den = (long) (1 << level) * (G - 1);
            for (int i = -1; i <= G; i++) { // integer-exact sample coordinates: a vertex on a cube edge gets s = +-1 exactly
                w.a[i + 1] = tanMap(2.0 * ((long) x * (G - 1) + i) / den - 1.0);
                w.b[i + 1] = tanMap(2.0 * ((long) y * (G - 1) + i) / den - 1.0);
            }
            double cut = 2.0 * (Math.PI * 0.5 * radius / (double) (1 << level) / (G - 1)); // shortest wavelength worth keeping: two vertex spacings
            boolean wet = profile.hasWater;
            float[] h = new float[N * N], nrm = new float[G * G * 3];
            byte[] slope = new byte[G * G], water = wet ? new byte[G * G] : null;
            float[] wlev = wet ? new float[G * G] : null;
            double[] d = w.d;
            Profile.Out o = w.out;
            for (int j = 0; j < N; j++) {
                double bj = w.b[j];
                for (int i = 0; i < N; i++) {
                    dirAB(face, w.a[i], bj, d);
                    int c = j * N + i;
                    w.dx[c] = d[0]; w.dy[c] = d[1]; w.dz[c] = d[2];
                    profile.eval(d[0], d[1], d[2], cut, o);
                    h[c] = (float) o.h;
                    w.rad[c] = radiusAt(d[0], d[1], d[2]) + h[c];
                    if (wet && i >= 1 && i <= G && j >= 1 && j <= G) {
                        int q = (j - 1) * G + (i - 1);
                        water[q] = (byte) Math.round(o.water * 255.0);
                        wlev[q] = (float) o.level;
                    }
                }
            }
            float minH = Float.MAX_VALUE, maxH = -Float.MAX_VALUE;
            double sSum = 0.0, sMax = 0.0, wSum = 0.0;
            for (int j = 1; j <= G; j++) {
                for (int i = 1; i <= G; i++) {
                    int c = j * N + i, l = c - 1, r = c + 1, dn = c - N, upi = c + N;
                    double tux = w.dx[r] * w.rad[r] - w.dx[l] * w.rad[l], tuy = w.dy[r] * w.rad[r] - w.dy[l] * w.rad[l], tuz = w.dz[r] * w.rad[r] - w.dz[l] * w.rad[l];
                    double tvx = w.dx[upi] * w.rad[upi] - w.dx[dn] * w.rad[dn], tvy = w.dy[upi] * w.rad[upi] - w.dy[dn] * w.rad[dn], tvz = w.dz[upi] * w.rad[upi] - w.dz[dn] * w.rad[dn];
                    double nx = tuy * tvz - tuz * tvy, ny = tuz * tvx - tux * tvz, nz = tux * tvy - tuy * tvx;
                    double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
                    if (nl > 0.0) { nx /= nl; ny /= nl; nz /= nl; } else { nx = w.dx[c]; ny = w.dy[c]; nz = w.dz[c]; }
                    double cs = nx * w.dx[c] + ny * w.dy[c] + nz * w.dz[c];
                    if (cs < 0.0) { nx = -nx; ny = -ny; nz = -nz; cs = -cs; }
                    int q = (j - 1) * G + (i - 1);
                    nrm[q * 3] = (float) nx; nrm[q * 3 + 1] = (float) ny; nrm[q * 3 + 2] = (float) nz;
                    double ang = Math.acos(cs > 1.0 ? 1.0 : cs);
                    slope[q] = (byte) Math.min(255, (int) (ang * (255.0 / (Math.PI * 0.5))));
                    sSum += ang; if (ang > sMax) sMax = ang;
                    if (h[c] < minH) minH = h[c];
                    if (h[c] > maxH) maxH = h[c];
                    if (wet) wSum += (water[q] & 0xFF);
                }
            }
            double ds = 2.0 / (1 << level), s0 = -1.0 + x * ds, t0 = -1.0 + y * ds;
            direction(face, s0 + 0.5 * ds, t0 + 0.5 * ds, d);
            double rc = radiusAt(d[0], d[1], d[2]);
            double inv = 1.0 / (G * G);
            return new Tile(key(face, level, x, y), face, level, x, y, s0, t0, ds, h, nrm, slope, water, wlev, minH, maxH,
                    (float) (sSum * inv / DEG), (float) (sMax / DEG), (float) (wSum * inv / 255.0), d[0] * rc, d[1] * rc, d[2] * rc);
        }

        /**
         * Fills out (length at least GRID * GRID * 3) with the tile's vertex positions as floats relative to the tile origin (t.ox, t.oy, t.oz), row-major j * GRID + i.
         * Same directions and heights as the normals were made from. Call once per tile on any thread, then keep the buffer.
         */
        public void positions(Tile t, float[] out) {
            double[] a = new double[GRID], b = new double[GRID], d = new double[3];
            long den = (long) (1 << t.level) * (GRID - 1);
            for (int i = 0; i < GRID; i++) {
                a[i] = tanMap(2.0 * ((long) t.x * (GRID - 1) + i) / den - 1.0);
                b[i] = tanMap(2.0 * ((long) t.y * (GRID - 1) + i) / den - 1.0);
            }
            int k = 0;
            for (int j = 0; j < GRID; j++) {
                for (int i = 0; i < GRID; i++) {
                    dirAB(t.face, a[i], b[j], d);
                    double r = radiusAt(d[0], d[1], d[2]) + t.height[(j + 1) * SAMPLES + i + 1];
                    out[k++] = (float) (d[0] * r - t.ox); out[k++] = (float) (d[1] * r - t.oy); out[k++] = (float) (d[2] * r - t.oz);
                }
            }
        }
    }

    /** One quadtree cell chosen for drawing. Immutable apart from tile, fallback and nb, which select() fills. */
    public static final class Node {
        public final long key;
        public final int face, level, x, y;
        /** Cube coordinates of the lower (-s, -t) corner and the edge length; vertex (i, j) of the node is direction(face, s0 + ds * i / 64, t0 + ds * j / 64). */
        public final double s0, t0, ds;
        /** Unit direction of the node centre (body-fixed). */
        public final double cx, cy, cz;
        /** Metres from the camera to the nearest bound of the node when it was selected. */
        public final double dist;
        /** Edge length at the datum and texel size (edge / 256), metres. */
        public final double edgeM, texelM;
        /** On the deepest real level: how many further virtual levels would still be sharper than a pixel (0 .. MAX_VIRTUAL). Colour/detail only; heights and normals stay those of the real tile. */
        public final int virtualDepth;
        /** Neighbour level minus this level across the -u, +u, -v, +v edges: -1 coarser, 0 equal, +1 finer. Read only. */
        public final int[] nb = new int[4];
        /** The node's own tile, or null while it is being generated. */
        public Tile tile;
        /** Nearest ready ancestor (coarser) while tile is null, else null. */
        public Tile fallback;

        private Node(int f, int l, int x, int y, double dist, double edge, double texel, int vd) {
            face = f; level = l; this.x = x; this.y = y; key = Terrain.key(f, l, x, y);
            ds = 2.0 / (1 << l); s0 = -1.0 + x * ds; t0 = -1.0 + y * ds;
            double[] c = new double[3];
            Terrain.direction(f, s0 + 0.5 * ds, t0 + 0.5 * ds, c);
            cx = c[0]; cy = c[1]; cz = c[2];
            this.dist = dist; edgeM = edge; texelM = texel; virtualDepth = vd;
        }
    }

    /**
     * Generated data of one node: GRID x GRID vertices plus a 1-sample border (SAMPLES x SAMPLES heights). Read only. Index of vertex (i, j), 0 &lt;= i, j &lt; GRID:
     * height[(j + 1) * SAMPLES + (i + 1)] (the border is i or j = -1 and GRID), everything else [j * GRID + i].
     */
    public static final class Tile {
        public final long key;
        public final int face, level, x, y;
        public final double s0, t0, ds;
        /** Heights in metres above the datum (the body radius) for (GRID + 2)^2 samples including the border. */
        public final float[] height;
        /** Unit normals, 3 floats per vertex, body-fixed, from central differences of 3D positions (uses the border, so no seams). */
        public final float[] normal;
        /** Slope angle per vertex, 0..255 = 0..90 degrees (unsigned byte). */
        public final byte[] slope;
        /** Liquid water coverage per vertex, 0..255 (unsigned byte), or null when the body has none. */
        public final byte[] water;
        /** Height of the water surface per vertex in metres (0 for the ocean, the lake level for lakes); meaningful where water &gt; 0. Null when the body has no water. */
        public final float[] waterLevel;
        public final float minH, maxH;
        public final float meanSlope, maxSlope;
        /** Fraction of the tile covered by water, 0..1. */
        public final float waterFraction;
        /** Tile origin: surface point under the tile centre at height 0 (positions() are relative to it). */
        public final double ox, oy, oz;

        private Tile(long key, int face, int level, int x, int y, double s0, double t0, double ds, float[] height, float[] normal, byte[] slope, byte[] water,
                     float[] waterLevel, float minH, float maxH, float meanSlope, float maxSlope, float waterFraction, double ox, double oy, double oz) {
            this.key = key; this.face = face; this.level = level; this.x = x; this.y = y; this.s0 = s0; this.t0 = t0; this.ds = ds;
            this.height = height; this.normal = normal; this.slope = slope; this.water = water; this.waterLevel = waterLevel;
            this.minH = minH; this.maxH = maxH; this.meanSlope = meanSlope; this.maxSlope = maxSlope; this.waterFraction = waterFraction;
            this.ox = ox; this.oy = oy; this.oz = oz;
        }

        /** True when the whole tile is under water. */
        public boolean isOcean() { return waterFraction > 0.999f; }

        /** Bilinear height (m) at tile coordinates u, v in [0, 1]; the border makes the tile edges exact. */
        public double heightAt(double u, double v) {
            double fx = Math.max(-1.0, Math.min(Terrain.GRID, u * (Terrain.GRID - 1))), fy = Math.max(-1.0, Math.min(Terrain.GRID, v * (Terrain.GRID - 1)));
            int i = Math.min(Terrain.GRID - 1, (int) Math.floor(fx)), j = Math.min(Terrain.GRID - 1, (int) Math.floor(fy));
            double ax = fx - i, ay = fy - j;
            int r0 = (j + 1) * Terrain.SAMPLES + (i + 1), r1 = r0 + Terrain.SAMPLES;
            double a = height[r0] * (1.0 - ax) + height[r0 + 1] * ax, b = height[r1] * (1.0 - ax) + height[r1 + 1] * ax;
            return a * (1.0 - ay) + b * ay;
        }
    }

    /** Result of Terrain.select(): nodes[0 .. count), sorted near to far. Reused by the Terrain, valid until its next select(). */
    public static final class Selection {
        public Node[] nodes = new Node[256];
        public int count, deepest, notReady;
    }

    /** View frustum (5 planes through the camera, inward normals) in the same body-fixed frame and camera-relative convention as Terrain.select(). */
    public static final class Frustum {
        private final double[] pl = new double[20];

        /** right, up, fwd: unit camera axes in the body-fixed frame; fovY radians; aspect = width / height; near in metres. Returns this. */
        public Frustum set(double[] right, double[] up, double[] fwd, double fovY, double aspect, double near) {
            double ty = Math.tan(0.5 * fovY) * 1.02, tx = ty * aspect;
            double lx = 1.0 / Math.sqrt(1.0 + tx * tx), ly = 1.0 / Math.sqrt(1.0 + ty * ty);
            for (int k = 0; k < 3; k++) {
                pl[k] = (right[k] + fwd[k] * tx) * lx;
                pl[4 + k] = (-right[k] + fwd[k] * tx) * lx;
                pl[8 + k] = (up[k] + fwd[k] * ty) * ly;
                pl[12 + k] = (-up[k] + fwd[k] * ty) * ly;
                pl[16 + k] = fwd[k];
            }
            pl[3] = 0.0; pl[7] = 0.0; pl[11] = 0.0; pl[15] = 0.0; pl[19] = -near;
            return this;
        }

        /** False only when the sphere (centre relative to the camera, radius r) is completely outside a plane. */
        public boolean sphere(double x, double y, double z, double r) {
            for (int i = 0; i < 20; i += 4) if (pl[i] * x + pl[i + 1] * y + pl[i + 2] * z + pl[i + 3] < -r) return false;
            return true;
        }
    }

    /**
     * Relief model of one body. height(direction) is a PURE function of the unit direction (and of the shortest wavelength kept), never of face-local uv.
     * Sources in order: (a) assets/solar/&lt;name&gt;_height.png if present (8 or 16 bit grey, equirectangular, 0 = lowest (-down), 1 = highest (+up), linear in metres), as base relief;
     * (b) otherwise relief derived from the albedo (&lt;name&gt;.jpg) and the ocean mask (&lt;name&gt;_spec.jpg): ocean mask, land ruggedness from local brightness variation, maxima and basins
     * at their real positions (Mars, Moon, Mercury, Venus); (c) always fractal detail on top (seeded by the body name): ridged noise on rugged ground, smooth noise on plains, ocean trenches and
     * ridges, lakes and river valleys, crater fields (airless bodies, Mars), shallow relief (Venus). Gas and ice giants have no solid terrain: a swirl field (zonal bands, vortices, turbulence)
     * of cloud-top height offsets. Maximum relief values are the real extremes (approximate where only rough figures exist); the Catalog has no relief data.
     */
    public static final class Profile {
        public static final int K_NONE = 0, K_AIRLESS = 1, K_EARTH = 2, K_MARS = 3, K_VENUS = 4, K_ICE = 5, K_GIANT = 6;
        public final String name;
        public final int kind;
        /** Maximum relief above and below the datum, metres (for giants: the swirl amplitude). Read only. */
        public double up = 1500.0, down = 1500.0;
        /** Mesh error of a cell as a fraction of its size (0.5 rugged rock, small for smooth bodies). */
        public double rough = 0.5;
        public boolean hasWater;
        private final double radius;
        private final int seed;
        private final String albedo, heightFile, specFile;
        private double lumAmp, baseAmp, baseWave = 1.5e6, ridgeAmp, ridgeWave = 1.2e5, craterProb, craterDepth = 1.0, craterMare = 1.0, craterR0 = 0.55, craterMinR;
        private double bandAmp, vortAmp, turbAmp;
        private final double[][] mk;
        // loaded data, written once under lock, published through ready
        volatile boolean ready;
        private final Object lock = new Object();
        private Grid lum, hmap, waterHi, wShelf, wBasin, rug;
        private double rugRef = 1.0, rowMu, rowSd = 1.0;
        private float[] rowMeans;
        // Mars crust dichotomy axis (approximate: lat 62 N, lon 190 E)
        private static final double MX = -0.4624, MY = -0.0815, MZ = 0.8829;

        private static final double[][] MK_MARS = {{18.65, 226.2, 300, 21000, 0}, {-8.35, 239.9, 230, 9500, 0}, {1.48, 247.0, 200, 8200, 0}, {11.8, 255.5, 230, 9500, 0},
            {25.0, 147.2, 170, 12000, 0}, {40.5, 250.4, 520, 5500, 0}, {-42.4, 70.5, 1000, 7500, 1}, {-49.7, 316.0, 380, 3800, 1}, {12.9, 87.0, 600, 3300, 1},
            {1.0, 248.0, 1300, 5500, 2}, {-8.0, 272.0, 110, 6500, 3, -14.5, 327.0}};
        private static final double[][] MK_MOON = {{-53.0, -169.0, 1250, 6200, 1}, {-19.4, -92.8, 480, 3000, 1}, {32.8, -15.6, 600, 3200, 1}, {28.0, 17.5, 340, 2300, 1},
            {17.0, 59.1, 280, 2500, 1}, {-15.2, 35.5, 170, 2200, 1}, {-24.4, -38.6, 200, 1700, 1}, {8.5, 31.4, 420, 1300, 1}, {18.0, -57.0, 1400, -1300, 2}};
        private static final double[][] MK_MERCURY = {{30.5, 189.8, 770, 2200, 1}, {-32.8, 88.1, 360, 2000, 1}, {-16.3, -164.8, 180, 2200, 1}, {-20.8, -123.8, 320, 2000, 1}};
        private static final double[][] MK_VENUS = {{65.2, 3.3, 330, 7500, 0}, {70.0, 25.0, 900, 3200, 2}, {-7.0, 80.0, 1200, 2000, 2}, {-10.0, 135.0, 1300, 2000, 2},
            {25.0, -77.2, 800, 3500, 2}, {-25.0, 3.0, 600, 1500, 2}};
        private static final double[][] MK_PLUTO = {{25.0, 178.0, 500, 3000, 1}};

        Profile(Body b) {
            name = b.name; radius = b.r;
            String lo = b.name.toLowerCase(Locale.ROOT);
            albedo = lo + ".jpg"; heightFile = lo + "_height.png"; specFile = lo + "_spec.jpg";
            seed = b.name.hashCode() * 31 + 12345;
            int k = K_AIRLESS;
            double[][] raw = new double[0][];
            switch (b.name) {
                case "Earth": k = K_EARTH; up = 8848.0; down = 10994.0; hasWater = true; break;       // Everest / Challenger Deep
                case "Mercury": up = 4480.0; down = 5380.0; rock(600, 500, 1.2e6, 350, 1.5e5, 0.55, 0.85, 0.55); raw = MK_MERCURY; break; // MESSENGER range
                case "Venus": k = K_VENUS; up = 11000.0; down = 2900.0; rough = 0.3; rock(1100, 900, 2.5e6, 1200, 8.0e4, 0.05, 0.6, 1.0); craterMinR = 1500.0; raw = MK_VENUS; break; // Maxwell Montes; thick air removes small craters
                case "Moon": up = 10786.0; down = 9060.0; rock(1500, 600, 1.5e6, 450, 1.2e5, 0.6, 1.0, 0.3); raw = MK_MOON; break;           // LRO range
                case "Mars": k = K_MARS; up = 21900.0; down = 8200.0; rock(400, 700, 1.5e6, 700, 1.2e5, 0.5, 0.7, 0.25); raw = MK_MARS; break; // Olympus Mons / Hellas (MOLA)
                case "Io": k = K_ICE; up = 17500.0; down = 2500.0; rock(0, 1500, 3.0e5, 4500, 1.5e5, 0.08, 0.4, 1.0); break;          // Bosaule Montes; paterae
                case "Europa": k = K_ICE; up = 700.0; down = 700.0; rough = 0.3; rock(0, 150, 4.0e5, 220, 3.0e4, 0.05, 0.6, 1.0); break; // approximate: very flat, ridges
                case "Ganymede": k = K_ICE; up = 3000.0; down = 3000.0; rock(0, 700, 6.0e5, 500, 6.0e4, 0.45, 0.7, 0.6); break;        // approximate
                case "Callisto": k = K_ICE; up = 2500.0; down = 2500.0; rock(0, 300, 5.0e5, 150, 6.0e4, 0.7, 0.7, 1.0); break;        // approximate
                case "Titan": k = K_ICE; up = 1500.0; down = 1700.0; rough = 0.2; rock(0, 500, 5.0e5, 120, 2.0e4, 0.03, 0.5, 1.0); break; // approximate (Cassini RADAR): smooth, dunes
                case "Triton": k = K_ICE; up = 1200.0; down = 1200.0; rock(0, 350, 3.0e5, 250, 4.0e4, 0.1, 0.5, 1.0); break;          // approximate (cantaloupe terrain)
                case "Pluto": k = K_ICE; up = 5000.0; down = 4000.0; rock(900, 900, 6.0e5, 700, 8.0e4, 0.25, 0.6, 1.0); raw = MK_PLUTO; break; // approximate (New Horizons)
                case "Charon": k = K_ICE; up = 4500.0; down = 6000.0; rock(0, 800, 4.0e5, 500, 6.0e4, 0.3, 0.7, 1.0); break;         // approximate
                case "Jupiter": k = K_GIANT; rough = 0.05; bandAmp = 4000.0; vortAmp = 8000.0; turbAmp = 1500.0; break; // approximate cloud-top offsets (zones high, belts low, Great Red Spot ~8 km high)
                case "Saturn": k = K_GIANT; rough = 0.05; bandAmp = 3000.0; vortAmp = 5000.0; turbAmp = 1000.0; break;
                case "Uranus": k = K_GIANT; rough = 0.05; bandAmp = 400.0; vortAmp = 1000.0; turbAmp = 200.0; break;
                case "Neptune": k = K_GIANT; rough = 0.05; bandAmp = 1000.0; vortAmp = 3000.0; turbAmp = 600.0; break;
                default: rock(0, 600, 5.0e5, 300, 6.0e4, 0.3, 0.8, 1.0); break;
            }
            if (k == K_GIANT) { up = 2.2 * bandAmp + vortAmp + turbAmp; down = up; }
            kind = k;
            mk = build(raw);
        }

        private void rock(double la, double ba, double bw, double ra, double rw, double cp, double cd, double cm) {
            lumAmp = la; baseAmp = ba; baseWave = bw; ridgeAmp = ra; ridgeWave = rw; craterProb = cp; craterDepth = cd; craterMare = cm;
        }

        /** Landmark rows {lat, lon east, radius km, amplitude m, shape (0 cone, 1 basin, 2 gaussian, 3 trench arc), [lat2, lon2]} -> unit vectors and angles. */
        private double[][] build(double[][] raw) {
            double[][] r = new double[raw.length][];
            for (int i = 0; i < raw.length; i++) {
                double[] q = raw[i], m = new double[13];
                double la = q[0] * DEG, lo = q[1] * DEG;
                m[0] = Math.cos(la) * Math.cos(lo); m[1] = Math.cos(la) * Math.sin(lo); m[2] = Math.sin(la);
                m[3] = q[2] * 1.0e3 / radius; m[4] = q[3]; m[5] = q[4];
                m[9] = Math.cos(Math.min(Math.PI, (q[4] == 2.0 ? 3.0 : 1.7) * m[3]));
                if (q[4] == 3.0) {
                    double l2 = q[5] * DEG, o2 = q[6] * DEG;
                    m[6] = Math.cos(l2) * Math.cos(o2); m[7] = Math.cos(l2) * Math.sin(o2); m[8] = Math.sin(l2);
                    double nx = m[1] * m[8] - m[2] * m[7], ny = m[2] * m[6] - m[0] * m[8], nz = m[0] * m[7] - m[1] * m[6];
                    double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
                    m[10] = nx / nl; m[11] = ny / nl; m[12] = nz / nl;
                }
                r[i] = m;
            }
            return r;
        }

        /** Largest relief magnitude in metres. */
        public double maxRelief() { return Math.max(up, down); }

        /** True when the maps have been loaded (done on the first tile job, off the render thread). */
        public boolean isReady() { return ready; }

        // ------------------------------------------------------------------ map loading (worker thread, once)
        void ensure() {
            if (ready) return;
            synchronized (lock) {
                if (ready) return;
                try { load(); } catch (RuntimeException | OutOfMemoryError e) { System.err.println("Terrain: loading maps of " + name + " failed: " + e); }
                ready = true;
            }
        }

        private void load() {
            lum = Grid.load(albedo, 2048);
            if (kind == K_GIANT) {
                if (lum != null) {
                    rowMeans = lum.rowMeans();
                    double s = 0.0, s2 = 0.0;
                    for (float f : rowMeans) { s += f; s2 += (double) f * f; }
                    rowMu = s / rowMeans.length;
                    rowSd = Math.max(1.0e-3, Math.sqrt(Math.max(0.0, s2 / rowMeans.length - rowMu * rowMu)));
                }
                return;
            }
            hmap = Grid.load(heightFile, 4096);
            if (kind == K_EARTH) {
                Grid spec = Grid.load(specFile, 4096);
                if (spec != null) {
                    if (spec.fracAbove(0.5f) < 0.5) for (int i = 0; i < spec.v.length; i++) spec.v[i] = 1.0f - spec.v[i]; // oceans are the majority: make them 1
                    waterHi = spec;
                } else if (hmap != null) { // no ocean mask: everything below the datum is water
                    float sea = (float) (down / (up + down));
                    float[] wv = new float[hmap.v.length];
                    for (int i = 0; i < wv.length; i++) wv[i] = hmap.v[i] < sea ? 1.0f : 0.0f;
                    waterHi = new Grid(hmap.w, hmap.h, wv);
                }
                if (waterHi != null) {
                    Grid lo = waterHi;
                    while (lo.w > 2048) lo = lo.halve();
                    wShelf = lo.blur(Math.max(2, lo.w / 400));
                    wBasin = lo.blur(Math.max(6, lo.w / 50));
                }
            }
            if (lum != null) { // ruggedness = local standard deviation of the albedo, smoothed
                int n = lum.v.length;
                float[] m1 = Grid.boxBlur(lum.v, lum.w, lum.h, 2), sq = new float[n], sd = new float[n];
                for (int i = 0; i < n; i++) sq[i] = lum.v[i] * lum.v[i];
                float[] m2 = Grid.boxBlur(sq, lum.w, lum.h, 2);
                for (int i = 0; i < n; i++) sd[i] = (float) Math.sqrt(Math.max(0.0, m2[i] - m1[i] * m1[i]));
                rug = new Grid(lum.w, lum.h, Grid.boxBlur(sd, lum.w, lum.h, 3));
                rugRef = Math.max(1.0e-4, rug.percentile(0.97));
            }
        }

        /** Output of one evaluation. */
        static final class Out { double h, water, level; }

        /**
         * Height (m) and water coverage / water surface level at a unit direction. cut = shortest feature wavelength to keep (metres): octaves below it are skipped,
         * so deeper tiles add detail on top of the same low-frequency shape. Thread safe; call only after ensure().
         */
        void eval(double x, double y, double z, double cut, Out o) {
            o.water = 0.0; o.level = 0.0;
            if (kind == K_EARTH) earth(x, y, z, cut, o);
            else if (kind == K_GIANT) giant(x, y, z, cut, o);
            else rocky(x, y, z, cut, o);
        }

        // ------------------------------------------------------------------ airless / icy / Mars / Venus
        private void rocky(double x, double y, double z, double cut, Out o) {
            double lon = Math.atan2(y, x), lat = Math.asin(clamp(z, -1.0, 1.0));
            double u = lon * (0.5 / Math.PI) + 0.5, v = 0.5 - lat / Math.PI;
            double h = 0.0, hi = 1.0;
            double ln = lum != null ? clamp((lum.at(u, v) - lum.mean) / Math.max(1.0e-3, lum.std), -2.2, 2.2) : 0.0;
            if (lum != null) hi = sstep(-0.8, 0.8, ln); // bright = highlands (Moon, Mercury)
            if (kind == K_MARS) {
                double dich = x * MX + y * MY + z * MZ; // northern lowlands vs southern highlands
                hi = 1.0 - sstep(-0.05, 0.25, dich);
                if (hmap == null) h += -700.0 - 2300.0 * Math.tanh(3.0 * (dich - 0.1));
            }
            if (hmap != null) h += hmap.at(u, v) * (up + down) - down;
            else {
                h += ln * lumAmp + landmarks(x, y, z);
                if (baseAmp > 0.0) h += fbm(x, y, z, radius / baseWave, oct(baseWave, cut), 0.55, seed + 1) * baseAmp;
            }
            if (ridgeAmp > 0.0) h += (ridged(x, y, z, radius / ridgeWave, oct(ridgeWave, cut), 0.5, seed + 2) - 0.4) * ridgeAmp * (0.25 + 0.75 * hi);
            if (craterProb > 0.0) h += craters(x, y, z, cut, hi);
            o.h = clamp(h, -down, up);
        }

        private double landmarks(double x, double y, double z) {
            double h = 0.0;
            for (double[] m : mk) {
                int shape = (int) m[5];
                if (shape == 3) { h += arcTrench(x, y, z, m); continue; }
                double c = x * m[0] + y * m[1] + z * m[2];
                if (c < m[9]) continue; // beyond the influence radius
                double d = Math.acos(c > 1.0 ? 1.0 : c) / m[3]; // distance in landmark radii
                if (shape == 0) {
                    if (d < 1.0) h += m[4] * Math.pow(1.0 - d, 1.25) - 0.09 * m[4] * sstep(0.10, 0.0, d); // shield volcano with a summit caldera
                } else if (shape == 1) {
                    if (d < 1.6) { // impact basin: flat floor, steep wall, raised rim
                        double tt = (1.0 - d * d) * 1.6;
                        tt = tt >= 1.0 ? 1.0 : tt <= 0.0 ? 0.0 : tt * (2.0 - tt);
                        double e = (d - 1.0) / 0.22;
                        h += -m[4] * tt + 0.12 * m[4] * Math.exp(-e * e);
                    }
                } else if (d < 3.0) h += m[4] * Math.exp(-d * d);
            }
            return h;
        }

        /** Canyon along the great-circle arc A -> B (rows 0..2 and 6..8, plane normal 10..12), flat floor and steep walls. */
        private static double arcTrench(double x, double y, double z, double[] m) {
            double sn = x * m[10] + y * m[11] + z * m[12], w = m[3];
            if (sn > 1.6 * w || sn < -1.6 * w) return 0.0;
            double px = x - sn * m[10], py = y - sn * m[11], pz = z - sn * m[12];
            // p between A and B  <=>  (A x p).n >= 0 and (p x B).n >= 0
            double ca = (m[1] * pz - m[2] * py) * m[10] + (m[2] * px - m[0] * pz) * m[11] + (m[0] * py - m[1] * px) * m[12];
            double cb = (py * m[8] - pz * m[7]) * m[10] + (pz * m[6] - px * m[8]) * m[11] + (px * m[7] - py * m[6]) * m[12];
            double dd;
            if (ca >= 0.0 && cb >= 0.0) dd = Math.abs(Math.asin(clamp(sn, -1.0, 1.0)));
            else dd = Math.acos(clamp(Math.max(x * m[0] + y * m[1] + z * m[2], x * m[6] + y * m[7] + z * m[8]), -1.0, 1.0));
            double q = dd / w;
            if (q >= 1.6) return 0.0;
            double tt = (1.0 - q * q) * 2.2;
            tt = tt >= 1.0 ? 1.0 : tt <= 0.0 ? 0.0 : tt * (2.0 - tt);
            double e = (q - 1.0) / 0.2;
            return -m[4] * tt + 0.04 * m[4] * Math.exp(-e * e);
        }

        /** Crater field: per octave a jittered 3D cell grid (one crater per cell at most, 2x2x2 cells cover every crater that can reach the point). Size law about N ~ D^-2, depth by Pike's law. */
        private double craters(double x, double y, double z, double cut, double hi) {
            double sum = 0.0, cell = craterR0 * radius, rmin = Math.max(0.75 * cut, craterMinR);
            double wgt = craterMare + (1.0 - craterMare) * hi; // large craters are flooded in the maria
            for (int k = 0; k < 24; k++, cell *= 0.5) {
                if (cell * 0.33 < rmin) break;
                double pk = craterProb * (cell > 4.0e4 ? wgt : 0.6 + 0.4 * wgt);
                double s = radius / cell, px = x * s, py = y * s, pz = z * s;
                int ix = (int) Math.floor(px - 0.5), iy = (int) Math.floor(py - 0.5), iz = (int) Math.floor(pz - 0.5);
                int sd = seed + 31 * k + 5;
                for (int dz = 0; dz < 2; dz++) {
                    for (int dy = 0; dy < 2; dy++) {
                        for (int dx = 0; dx < 2; dx++) {
                            int cx = ix + dx, cy = iy + dy, cz = iz + dz;
                            if (rnd(hash3(cx, cy, cz, sd)) > pk) continue;
                            double f = rnd(hash3(cx, cy, cz, sd + 3));
                            f = 0.07 + 0.26 * f * f; // crater radius as a fraction of the cell
                            double ex = px - cx - rnd(hash3(cx, cy, cz, sd + 1)), ey = py - cy - rnd(hash3(cx, cy, cz, sd + 2)), ez = pz - cz - rnd(hash3(cx, cy, cz, sd + 4));
                            double q2 = (ex * ex + ey * ey + ez * ez) / (f * f);
                            if (q2 >= 2.25) continue;
                            double dia = 2.0 * f * cell;
                            double depth = dia < 15000.0 ? 0.2 * dia : Math.min(0.2 * dia, 1044.0 * Math.pow(dia / 1000.0, 0.301));
                            depth *= craterDepth * (0.3 + 0.7 * rnd(hash3(cx, cy, cz, sd + 5))); // old craters are shallower
                            double hh = 0.0;
                            if (q2 < 1.0) {
                                double tt = (1.0 - q2) * 1.8;
                                tt = tt >= 1.0 ? 1.0 : tt * (2.0 - tt);
                                hh -= depth * tt;
                                if (dia > 20000.0) hh += 0.10 * depth * Math.exp(-q2 / 0.02); // central peak
                            }
                            double e = (Math.sqrt(q2) - 1.0) / 0.2;
                            hh += 0.14 * depth * Math.exp(-e * e); // rim
                            sum += hh;
                        }
                    }
                }
            }
            return sum;
        }

        // ------------------------------------------------------------------ Earth
        private void earth(double x, double y, double z, double cut, Out o) {
            double R = radius;
            double lon = Math.atan2(y, x), lat = Math.asin(clamp(z, -1.0, 1.0));
            double u = lon * (0.5 / Math.PI) + 0.5, v = 0.5 - lat / Math.PI;
            double w01 = 0.0, wb = 0.0, ws = 0.0, wRaw = 0.0;
            if (waterHi != null) { // ocean mask, coast lookup warped a little so the texels do not show as blobs up close
                double wu = 4.0e-4 * noise(x * 900.0, y * 900.0, z * 900.0, seed + 91) + 6.0e-5 * noise(x * 7000.0, y * 7000.0, z * 7000.0, seed + 93);
                double wv = 4.0e-4 * noise(x * 900.0 + 7.7, y * 900.0 - 3.1, z * 900.0 + 1.9, seed + 92) + 6.0e-5 * noise(x * 7000.0 + 2.3, y * 7000.0 + 5.1, z * 7000.0 - 4.4, seed + 94);
                wRaw = waterHi.at(u + wu, v + wv);
                w01 = sstep(0.42, 0.58, wRaw);
                wb = wBasin.at(u, v); ws = wShelf.at(u, v); // water fraction around the point: basin scale (about 7 deg) and shelf scale (about 1 deg)
            }
            double rg = rug != null ? clamp(rug.at(u, v) / rugRef, 0.0, 1.0) : 0.4; // ruggedness from albedo contrast
            double lm = lum != null ? lum.at(u, v) : 0.0;
            boolean hm = hmap != null;
            double hb = hm ? hmap.at(u, v) * (up + down) - down : 0.0;
            // land
            double base = hm ? Math.max(hb, 0.0) : 60.0 + 500.0 * sstep(0.25, 1.0, 1.0 - wb);
            double mount = 0.0, plateau = 0.0;
            if (!hm) {
                double rid = ridged(x, y, z, R / 90000.0, oct(90000.0, cut), 0.5, seed + 3);
                mount = Math.pow(rg, 1.3) * 7600.0 * (0.30 + 0.70 * rid);
                plateau = sstep(0.74, 0.88, lm) * 2400.0 * (0.8 + 0.4 * fbm(x, y, z, R / 8.0e5, 2, 0.5, seed + 4)); // ice sheets
            }
            double hills = fbm(x, y, z, R / 12000.0, oct(12000.0, cut), 0.5, seed + 5) * (90.0 + 600.0 * rg);
            double plains = fbm(x, y, z, R / 60000.0, oct(60000.0, cut), 0.5, seed + 6) * 70.0;
            double rn = fbm(x, y, z, R / 350000.0, 3, 0.5, seed + 7) * 2.0; // river valleys along the zero set of a low-frequency noise
            double hl = base + mount + plateau + hills + plains - Math.exp(-(rn * rn) / 0.0012) * (30.0 + 420.0 * rg);
            // ocean floor: shelf, slope, abyssal plain, mid-ocean ridges, carved trenches
            double t1 = sstep(0.60, 0.98, ws), t2 = sstep(0.78, 1.0, wb);
            double abyss = fbm(x, y, z, R / 40000.0, oct(40000.0, cut), 0.55, seed + 8) * 520.0 * t2;
            double ho;
            if (hm) ho = Math.min(hb, -2.0) + abyss;
            else {
                double mor = ridged(x, y, z, R / 1.8e6, 2, 0.5, seed + 9);
                double tr = ridged(x, y, z, R / 2.6e6, 2, 0.5, seed + 10);
                double trench = Math.pow(sstep(0.50, 0.70, tr), 1.5) * 6800.0 * sstep(0.9, 1.0, wb);
                ho = -(40.0 + 160.0 * t1 + 3900.0 * Math.pow(t2, 0.9)) + abyss + Math.pow(mor, 3.0) * 4000.0 * t2 - trench;
            }
            // lakes: water inside land, surface at the smooth land level, floor below it
            double ocean = w01 * sstep(0.25, 0.45, wb), lake = w01 - ocean;
            double surf = base + plains;
            double hLake = surf - (15.0 + 120.0 * sstep(0.7, 1.0, wRaw));
            o.h = clamp(hl * (1.0 - w01) + ho * ocean + hLake * lake, -down, up);
            o.water = w01;
            o.level = w01 > 1.0e-6 ? surf * (lake / w01) : 0.0;
        }

        // ------------------------------------------------------------------ gas and ice giants: cloud-top swirl field
        private void giant(double x, double y, double z, double cut, Out o) {
            double lat = Math.asin(clamp(z, -1.0, 1.0)), lon = Math.atan2(y, x);
            double h;
            if (rowMeans != null) h = clamp(bandAt(0.5 - lat / Math.PI), -2.2, 2.2) * bandAmp; // bright zones sit high, dark belts low
            else h = bandAmp * (0.7 * Math.sin(9.0 * lat + 0.6) + 0.5 * Math.sin(17.0 * lat + 2.1));
            double tb = 0.0, amp = 1.0;
            for (int k = 0; k < 7; k++, amp *= 0.55) { // turbulence stretched along the flow: 7 cycles around, 38 across the latitude
                int s = 1 << k;
                if (2.0 * Math.PI * radius / (38.0 * s) < cut) break;
                tb += amp * noise(x * 7.0 * s + 11.0 * k, y * 7.0 * s - 5.0 * k, z * 38.0 * s + 3.0 * k, seed + 17 * k);
            }
            h += tb * 0.45 * turbAmp + vortices(lon, lat, cut);
            o.h = clamp(h, -down, up);
        }

        private double bandAt(double v) {
            int n = rowMeans.length;
            double f = v * n - 0.5, fl = Math.floor(f), a = f - fl;
            int i0 = Math.max(0, Math.min(n - 1, (int) fl)), i1 = Math.max(0, Math.min(n - 1, (int) fl + 1));
            return (rowMeans[i0] * (1.0 - a) + rowMeans[i1] * a - rowMu) / rowSd;
        }

        /** Anticyclones (high) and cyclones (low): oval cells on a longitude/latitude grid, compact support so cell borders are smooth, three scales. */
        private double vortices(double lon, double lat, double cut) {
            double sum = 0.0, amp = vortAmp, fade = Math.cos(lat);
            fade *= fade;
            double cu0 = lon * (0.5 / Math.PI) + 0.5, cv0 = lat / Math.PI + 0.5;
            for (int k = 0; k < 3; k++, amp *= 0.6) {
                int nr = 12 << k, nc = 2 * nr;
                if (Math.PI * radius / nr * 0.2 < cut) break;
                double cu = cu0 * nc, cv = cv0 * nr;
                int i0 = (int) Math.floor(cu - 0.5), j0 = (int) Math.floor(cv - 0.5);
                for (int dj = 0; dj < 2; dj++) {
                    int j = j0 + dj;
                    if (j < 0 || j >= nr) continue;
                    for (int di = 0; di < 2; di++) {
                        int i = i0 + di, iw = Math.floorMod(i, nc);
                        if (rnd(hash3(iw, j, k, seed + 701)) > 0.55) continue;
                        double px = cu - (i + 0.15 + 0.7 * rnd(hash3(iw, j, k, seed + 702)));
                        double py = cv - (j + 0.15 + 0.7 * rnd(hash3(iw, j, k, seed + 703)));
                        double rx = 0.30 + 0.18 * rnd(hash3(iw, j, k, seed + 704)), ry = 0.14 + 0.10 * rnd(hash3(iw, j, k, seed + 705));
                        double r2 = px * px / (rx * rx) + py * py / (ry * ry);
                        if (r2 >= 1.0) continue;
                        double g = 1.0 - r2;
                        sum += (rnd(hash3(iw, j, k, seed + 706)) < 0.5 ? -1.0 : 1.0) * g * g * amp;
                    }
                }
            }
            return sum * fade;
        }

        // ------------------------------------------------------------------ noise (gradient noise, deterministic)
        private static final double LN2P = Math.log(2.0);

        private static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }

        private static double sstep(double a, double b, double x) {
            double t = clamp((x - a) / (b - a), 0.0, 1.0);
            return t * t * (3.0 - 2.0 * t);
        }

        private static double lerp(double t, double a, double b) { return a + t * (b - a); }

        /** Octaves whose wavelength (w0, w0 / 2, ...) is not below cut. */
        private static int oct(double w0, double cut) {
            if (w0 < cut) return 0;
            int n = (int) (Math.log(w0 / cut) / LN2P) + 1;
            return n > 16 ? 16 : n;
        }

        private static int hash3(int x, int y, int z, int sd) {
            int h = sd * 0x9E3779B1 + x * 0x27D4EB2D + y * 0x165667B1 + z * 0x85EBCA6B;
            h ^= h >>> 15; h *= 0x2C1B3C6D; h ^= h >>> 12; h *= 0x297A2D39; h ^= h >>> 15;
            return h;
        }

        private static double rnd(int h) { return (h >>> 8) * (1.0 / 16777216.0); }

        private static double fade(double t) { return t * t * t * (t * (t * 6.0 - 15.0) + 10.0); }

        private static double grad(int hash, double x, double y, double z) {
            int h = hash & 15;
            double u = h < 8 ? x : y, v = h < 4 ? y : (h == 12 || h == 14 ? x : z);
            return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
        }

        private static double noise(double x, double y, double z, int sd) {
            double fx = Math.floor(x), fy = Math.floor(y), fz = Math.floor(z);
            int ix = (int) fx, iy = (int) fy, iz = (int) fz;
            x -= fx; y -= fy; z -= fz;
            double u = fade(x), v = fade(y), w = fade(z), x1 = x - 1.0, y1 = y - 1.0, z1 = z - 1.0;
            double a = lerp(u, grad(hash3(ix, iy, iz, sd), x, y, z), grad(hash3(ix + 1, iy, iz, sd), x1, y, z));
            double b = lerp(u, grad(hash3(ix, iy + 1, iz, sd), x, y1, z), grad(hash3(ix + 1, iy + 1, iz, sd), x1, y1, z));
            double c = lerp(u, grad(hash3(ix, iy, iz + 1, sd), x, y, z1), grad(hash3(ix + 1, iy, iz + 1, sd), x1, y, z1));
            double d = lerp(u, grad(hash3(ix, iy + 1, iz + 1, sd), x, y1, z1), grad(hash3(ix + 1, iy + 1, iz + 1, sd), x1, y1, z1));
            return lerp(w, lerp(v, a, b), lerp(v, c, d));
        }

        /** Fractal sum of o octaves, unit direction scaled by f (features of wavelength radius / f). Normalised by the INFINITE series, so the low octaves do not change with the octave count (consistent between levels). */
        private static double fbm(double x, double y, double z, double f, int o, double gain, int sd) {
            if (o <= 0) return 0.0;
            double s = 0.0, a = 1.0;
            x *= f; y *= f; z *= f;
            for (int k = 0; k < o; k++) {
                s += a * noise(x + 17.31 * k, y - 9.17 * k, z + 5.73 * k, sd + 131 * k);
                a *= gain; x *= 2.0; y *= 2.0; z *= 2.0;
            }
            return s * (1.0 - gain);
        }

        /** Ridged multifractal, about 0 .. 0.75 (same normalisation as fbm). */
        private static double ridged(double x, double y, double z, double f, int o, double gain, int sd) {
            if (o <= 0) return 0.0;
            double s = 0.0, a = 1.0, wt = 1.0;
            x *= f; y *= f; z *= f;
            for (int k = 0; k < o; k++) {
                double n = 1.0 - Math.abs(noise(x + 17.31 * k, y - 9.17 * k, z + 5.73 * k, sd + 131 * k));
                n *= n; n *= wt;
                wt = clamp(n * 2.0, 0.0, 1.0);
                s += n * a; a *= gain;
                x *= 2.0; y *= 2.0; z *= 2.0;
            }
            return s * (1.0 - gain);
        }
    }

    /** Equirectangular scalar map (luminance 0..1), bilinear, wraps in longitude, clamps at the poles. */
    private static final class Grid {
        final int w, h;
        final float[] v;
        final float mean, std;

        Grid(int w, int h, float[] v) {
            this.w = w; this.h = h; this.v = v;
            double s = 0.0, s2 = 0.0;
            for (float f : v) { s += f; s2 += (double) f * f; }
            double m = s / Math.max(1, v.length);
            mean = (float) m;
            std = (float) Math.sqrt(Math.max(0.0, s2 / Math.max(1, v.length) - m * m));
        }

        /** Loads assets/solar/file as luminance, box-downsampled to at most maxW wide. 8 and 16 bit grey go through the raster (no gamma). Null if missing or unreadable. */
        static Grid load(String file, int maxW) {
            Path p = asset(file);
            if (!Files.isRegularFile(p)) return null;
            try {
                BufferedImage img = ImageIO.read(p.toFile());
                if (img == null) return null;
                int iw = img.getWidth(), ih = img.getHeight();
                int step = Math.max(1, (iw + maxW - 1) / maxW);
                int w = iw / step, h = ih / step;
                if (w < 2 || h < 2) return null;
                Raster ras = img.getRaster();
                boolean gray = ras.getNumBands() == 1 && !(img.getColorModel() instanceof IndexColorModel);
                double mx = gray ? (double) ((1 << img.getSampleModel().getSampleSize(0)) - 1) : 255.0;
                float[] v = new float[w * h];
                double inv = 1.0 / (step * step);
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        double s = 0.0;
                        for (int dy = 0; dy < step; dy++) {
                            for (int dx = 0; dx < step; dx++) {
                                int px = x * step + dx, py = y * step + dy;
                                if (gray) s += ras.getSample(px, py, 0) / mx;
                                else {
                                    int c = img.getRGB(px, py);
                                    s += (0.2126 * ((c >> 16) & 255) + 0.7152 * ((c >> 8) & 255) + 0.0722 * (c & 255)) / 255.0;
                                }
                            }
                        }
                        v[y * w + x] = (float) (s * inv);
                    }
                }
                return new Grid(w, h, v);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        double at(double u, double t) {
            double fx = u * w - 0.5, fy = t * h - 0.5, flx = Math.floor(fx), fly = Math.floor(fy);
            double ax = fx - flx, ay = fy - fly;
            int x0 = Math.floorMod((int) flx, w), x1 = Math.floorMod((int) flx + 1, w);
            int y0 = (int) fly, y1 = y0 + 1;
            y0 = y0 < 0 ? 0 : y0 >= h ? h - 1 : y0;
            y1 = y1 < 0 ? 0 : y1 >= h ? h - 1 : y1;
            double a = v[y0 * w + x0] * (1.0 - ax) + v[y0 * w + x1] * ax;
            double b = v[y1 * w + x0] * (1.0 - ax) + v[y1 * w + x1] * ax;
            return a * (1.0 - ay) + b * ay;
        }

        Grid halve() {
            int nw = w / 2, nh = h / 2;
            float[] o = new float[nw * nh];
            for (int y = 0; y < nh; y++) {
                for (int x = 0; x < nw; x++) {
                    int i = 2 * y * w + 2 * x;
                    o[y * nw + x] = 0.25f * (v[i] + v[i + 1] + v[i + w] + v[i + w + 1]);
                }
            }
            return new Grid(nw, nh, o);
        }

        Grid blur(int r) { return new Grid(w, h, boxBlur(v, w, h, r)); }

        /** Separable box blur of radius r: wraps in x, clamps in y, running sums. */
        static float[] boxBlur(float[] src, int w, int h, int r) {
            r = Math.max(1, Math.min(r, w / 2 - 1));
            float[] tmp = new float[w * h], dst = new float[w * h];
            double inv = 1.0 / (2 * r + 1);
            for (int y = 0; y < h; y++) {
                int row = y * w;
                double s = 0.0;
                for (int k = -r; k <= r; k++) s += src[row + Math.floorMod(k, w)];
                for (int x = 0; x < w; x++) {
                    tmp[row + x] = (float) (s * inv);
                    s += src[row + Math.floorMod(x + r + 1, w)] - src[row + Math.floorMod(x - r, w)];
                }
            }
            for (int x = 0; x < w; x++) {
                double s = 0.0;
                for (int k = -r; k <= r; k++) s += tmp[Math.max(0, Math.min(h - 1, k)) * w + x];
                for (int y = 0; y < h; y++) {
                    dst[y * w + x] = (float) (s * inv);
                    s += tmp[Math.min(h - 1, y + r + 1) * w + x] - tmp[Math.max(0, y - r) * w + x];
                }
            }
            return dst;
        }

        float[] rowMeans() {
            float[] m = new float[h];
            for (int y = 0; y < h; y++) {
                double s = 0.0;
                for (int x = 0; x < w; x++) s += v[y * w + x];
                m[y] = (float) (s / w);
            }
            return m;
        }

        double fracAbove(float t) {
            long c = 0;
            for (float f : v) if (f > t) c++;
            return (double) c / Math.max(1, v.length);
        }

        /** Value below which the fraction p of the samples lie (1024-bin histogram). */
        double percentile(double p) {
            float mx = 0.0f;
            for (float f : v) if (f > mx) mx = f;
            if (mx <= 0.0f) return 1.0;
            int[] bin = new int[1024];
            for (float f : v) bin[Math.min(1023, (int) (f / mx * 1023.999f))]++;
            long target = (long) (p * v.length), acc = 0;
            for (int i = 0; i < 1024; i++) {
                acc += bin[i];
                if (acc >= target) return (i + 1) * (double) mx / 1024.0;
            }
            return mx;
        }
    }
}
