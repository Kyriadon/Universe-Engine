package ue.Game.Solar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import ue.Env;

/** Solar system (J2000 Keplerian elements + IAU rotation), Sgr A*, and the HYG star catalogue. World frame: ecliptic J2000, metres. Body radius and GM come from {@link Catalog}. */
public final class Universe {
    public static final double C = 299792458.0, AU = 1.495978707e11, DEG = Math.PI / 180.0;
    public static final double EPS = 23.4392911 * DEG, GM_SUN = 1.32712440018e20, L_SUN = 3.828e26, R_SUN = 6.957e8;
    public static final double PC = 3.0856775814913673e16, SOLAR_CONST = 1361.0;
    public static final int SUN = 0, MERCURY = 1, VENUS = 2, EARTH = 3, MOON = 4, MARS = 5, JUPITER = 6, IO = 7, EUROPA = 8,
            GANYMEDE = 9, CALLISTO = 10, SATURN = 11, TITAN = 12, URANUS = 13, NEPTUNE = 14, TRITON = 15, PLUTO = 16,
            CHARON = 17, SGRA = 18;

    public static Path asset(String f) { return Env.assets().resolve(f); }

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
        loadStars();
    }

    public static double[] eqToEcl(double[] v) {
        double c = Math.cos(EPS), s = Math.sin(EPS);
        return new double[]{v[0], v[1] * c + v[2] * s, -v[1] * s + v[2] * c};
    }

    private void loadStars() {
        try {
            List<String> ls = Files.readAllLines(asset("stars.csv"));
            int cap = ls.size();
            sx = new double[cap]; sy = new double[cap]; sz = new double[cap]; slum = new float[cap]; stemp = new float[cap];
            int k = 0;
            for (String s : ls) {
                if (s.isEmpty() || s.charAt(0) == '#') continue;
                String[] f = s.split(",");
                if (f.length < 5) continue;
                sx[k] = Double.parseDouble(f[0]) * PC; sy[k] = Double.parseDouble(f[1]) * PC; sz[k] = Double.parseDouble(f[2]) * PC;
                double am = Double.parseDouble(f[3]), bv = Double.parseDouble(f[4]);
                slum[k] = (float) (3.0128e28 * Math.pow(10.0, -0.4 * am));
                double T = 4600.0 * (1.0 / (0.92 * bv + 1.7) + 1.0 / (0.92 * bv + 0.62));
                stemp[k] = (float) Math.max(2500.0, Math.min(40000.0, T));
                k++;
            }
            nStars = k;
            System.out.println("Stars loaded: " + nStars);
        } catch (Exception e) {
            System.err.println("assets/stars.csv not loaded (" + e + ") - sky will have no catalogue stars.");
            nStars = 0;
        }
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
}
