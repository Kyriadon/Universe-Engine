package ue.Game;

import ue.Game.Solar.Universe;

import static org.lwjgl.glfw.GLFW.*;
import static ue.Game.Solar.Universe.*;

/** Human-sized explorer. Landed = standing on a body (eye 1.7 m). Free = 6-DOF flight in the frame of the dominant body. */
final class Camera {
    static double SENS = 0.0022;
    final Universe U;
    int ref = EARTH;
    boolean landed = true;
    double[] rel = new double[3];          // free flight: position relative to ref body (world axes)
    double[] bf = new double[3];           // landed: body-fixed position
    double yaw = 0, pitch = 0.45;
    double[] R = {1, 0, 0}, Up = {0, 0, 1}, F = {0, 1, 0};
    double[] vel = new double[3];          // velocity relative to ref frame (world axes)
    double speedMul = 1.0, eta = 0.31;     // warp speed multiplier / rapidity for relativistic mode
    int mode = 0;                          // 0 = warp (auto speed, no SR visuals), 1 = relativistic (SR visuals on)
    // per-frame outputs
    double[] pos = new double[3], right = {1, 0, 0}, up = {0, 0, 1}, fwd = {0, 1, 0};
    double alt, speed;

    Camera(Universe u) {
        U = u;
        double lat = 19.82 * DEG, lon = -155.47 * DEG; // Mauna Kea
        bf = mul(new double[]{Math.cos(lat) * Math.cos(lon), Math.cos(lat) * Math.sin(lon), Math.sin(lat)}, U.bodies[EARTH].r + 1.7);
    }

    /** Stand at Mauna Kea's latitude, at the longitude where local solar time is `hours` right now. */
    void placeLocalTime(double t, double hours) {
        Universe.Body b = U.bodies[EARTH];
        double[] M = new double[9];
        U.rotMat(EARTH, t, M);
        double[] pe = new double[3];
        U.pos(EARTH, t, pe);
        double[] sun = mtv(M, mul(norm(pe), -1));
        double lat = 19.82 * DEG, lon = Math.atan2(sun[1], sun[0]) + (hours - 12.0) * 15.0 * DEG;
        bf = mul(new double[]{Math.cos(lat) * Math.cos(lon), Math.cos(lat) * Math.sin(lon), Math.sin(lat)}, b.r + 1.7);
        yaw = Math.PI / 2; pitch = 0.2;
    }

    static double eye(Universe.Body b) { return b.type == 4 ? 0.25 * b.r : 1.7; }
    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double[] rot(double[] v, double[] ax, double th) {
        double c = Math.cos(th), s = Math.sin(th);
        double[] cr = cross(ax, v);
        double d = dot(ax, v) * (1 - c);
        return new double[]{v[0] * c + cr[0] * s + ax[0] * d, v[1] * c + cr[1] * s + ax[1] * d, v[2] * c + cr[2] * s + ax[2] * d};
    }

    void update(double dt, double t, boolean[] k, double dx, double dy) {
        Universe.Body b = U.bodies[ref];
        double[] M = new double[9];
        U.rotMat(ref, t, M);
        double[] pr = new double[3];
        U.pos(ref, t, pr);
        int fw = (k[GLFW_KEY_W] ? 1 : 0) - (k[GLFW_KEY_S] ? 1 : 0);
        int rt = (k[GLFW_KEY_D] ? 1 : 0) - (k[GLFW_KEY_A] ? 1 : 0);
        int ud = (k[GLFW_KEY_SPACE] ? 1 : 0) - (k[GLFW_KEY_LEFT_CONTROL] ? 1 : 0);
        boolean shift = k[GLFW_KEY_LEFT_SHIFT];
        double eye = eye(b);
        if (landed) {
            yaw += dx * SENS;
            pitch = clamp(pitch - dy * SENS, -1.55, 1.55);
            double[] u = norm(bf);
            double[] e = cross(new double[]{0, 0, 1}, u);
            if (len(e) < 1e-6) e = new double[]{0, 1, 0};
            e = norm(e);
            double[] nn = cross(u, e);
            double[] h = add(mul(nn, Math.cos(yaw)), mul(e, Math.sin(yaw)));
            double[] f = add(mul(h, Math.cos(pitch)), mul(u, Math.sin(pitch)));
            double[] r = norm(cross(f, u));
            double[] upv = cross(r, f);
            speed = (shift ? 6.0 : 1.4) * speedMul;
            double[] mvv = add(mul(h, fw), mul(cross(h, u), rt));
            if (len(mvv) > 0) bf = add(bf, mul(norm(mvv), speed * dt));
            bf = mul(norm(bf), b.r + eye);
            right = mv(M, r); up = mv(M, upv); fwd = mv(M, f);
            pos = add(pr, mv(M, bf));
            vel = new double[3];
            alt = eye;
            return;
        }
        double yawA = -dx * SENS, pitA = -dy * SENS, rollA = ((k[GLFW_KEY_Q] ? 1 : 0) - (k[GLFW_KEY_E] ? 1 : 0)) * 1.2 * dt;
        R = rot(R, Up, yawA); F = rot(F, Up, yawA);
        Up = rot(Up, R, pitA); F = rot(F, R, pitA);
        R = rot(R, F, rollA); Up = rot(Up, F, rollA);
        F = norm(F);
        R = norm(sub(R, mul(F, dot(R, F))));
        Up = cross(R, F);

        double dist = len(rel);
        double a0 = Math.max(dist - b.r, 0);
        if (mode == 0) speed = speedMul * Math.max(1.4, 0.5 * a0);
        else speed = C * Math.tanh(eta);
        if (shift) speed *= 5;
        if (mode == 1) speed = Math.min(speed, 0.9999999 * C);
        double[] dir = add(add(mul(F, fw), mul(R, rt)), mul(Up, ud));
        double[] target = len(dir) > 0 ? mul(norm(dir), speed) : new double[3];
        double a = Math.min(1.0, dt * 8.0);
        for (int i = 0; i < 3; i++) { vel[i] += (target[i] - vel[i]) * a; rel[i] += vel[i] * dt; }
        dist = len(rel);
        double minD = b.r + eye;
        if (dist < 1.0) { rel = new double[]{minD, 0, 0}; dist = minD; }
        if (dist < minD) rel = mul(rel, minD / dist);
        autoRef(t, add(pr, rel));
        U.pos(ref, t, pr);
        pos = add(pr, rel);
        right = R.clone(); up = Up.clone(); fwd = F.clone();
        alt = len(rel) - U.bodies[ref].r;
    }

    /** Choose the deepest sphere of influence containing the camera; keep world position continuous. */
    private void autoRef(double t, double[] w) {
        int best = 0;
        double bestSoi = Double.MAX_VALUE;
        double[] p = new double[3];
        for (int i = 1; i < U.n; i++) {
            Universe.Body bb = U.bodies[i];
            U.pos(i, t, p);
            double d = len(sub(w, p));
            if (d < bb.soi && bb.soi < bestSoi) { best = i; bestSoi = bb.soi; }
        }
        if (best != ref) {
            U.pos(best, t, p);
            rel = sub(w, p);
            ref = best;
        }
    }

    void goTo(int tg, double t) {
        Universe.Body b = U.bodies[tg];
        landed = false; ref = tg;
        double[] p = new double[3];
        U.pos(tg, t, p);
        double[] dir = b.type == 4 ? norm(new double[]{0.5, 0.7, 0.5}) : (len(p) > 0 ? mul(norm(p), -1) : new double[]{1, 0, 0});
        double dist = b.type == 4 ? 100.0 * U.rg : b.r * 3.5;
        rel = mul(dir, dist);
        F = mul(dir, -1);
        double[] z = {0, 0, 1};
        if (Math.abs(dot(F, z)) > 0.99) z = new double[]{0, 1, 0};
        Up = norm(sub(z, mul(F, dot(z, F))));
        R = cross(F, Up);
        vel = new double[3];
    }

    void land(double t) {
        if (landed) return;
        Universe.Body b = U.bodies[ref];
        double[] M = new double[9];
        U.rotMat(ref, t, M);
        bf = mul(norm(mtv(M, rel)), b.r + eye(b));
        landed = true; yaw = 0; pitch = 0.2;
    }

    void lift(double t) {
        if (!landed) return;
        double[] M = new double[9];
        U.rotMat(ref, t, M);
        rel = mv(M, bf);
        R = right.clone(); Up = up.clone(); F = fwd.clone();
        vel = new double[3];
        landed = false;
    }
}
