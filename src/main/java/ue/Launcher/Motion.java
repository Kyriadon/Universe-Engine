package ue.Launcher;

import java.util.Iterator;
import java.util.LinkedHashSet;
import javax.swing.Timer;

/**
 * Launcher animation scheduler.
 *
 * Uses the Kyriadon website's motion tokens.
 * Animations are registered only while they need frames.
 */
final class Motion {

    static boolean reduced;

    static final double FAST = 0.14;
    static final double BASE = 0.24;
    static final double SLOW = 0.42;
    static final double LAY = 0.62;
    static final double FLOW = 5.0;

    interface Animated {
        boolean tick(double now);
    }

    private static final LinkedHashSet<Animated> ACTIVE =
            new LinkedHashSet<>();

    private static Timer timer;

    private Motion() { }

    static double now() {
        return System.nanoTime() / 1e9;
    }

    /**
     * Register an animation.
     * Call this on Swing's Event Dispatch Thread.
     */
    static void run(Animated animation) {
        ACTIVE.add(animation);

        if (timer == null) {
            timer = new Timer(16, e -> step());
            timer.setCoalesce(true);
            timer.setRepeats(true);
        }

        if (!timer.isRunning()) {
            timer.start();
        }
    }

    /**
     * Advances only registered animations.
     *
     * Current tick implementations must not register or unregister
     * other animations while this iterator is running.
     */
    private static void step() {
        double time = now();

        Iterator<Animated> iterator = ACTIVE.iterator();

        while (iterator.hasNext()) {
            Animated animation = iterator.next();

            if (!animation.tick(time)) {
                iterator.remove();
            }
        }

        if (ACTIVE.isEmpty() && timer != null) {
            timer.stop();
        }
    }

    static void stop(Animated animation) {
        ACTIVE.remove(animation);

        if (ACTIVE.isEmpty() && timer != null) {
            timer.stop();
        }
    }

    // cubic-bezier(0.22, 0.9, 0.3, 1)
    static double ease(double x) {
        return bezier(0.22, 0.9, 0.3, 1.0, x);
    }

    // cubic-bezier(0.65, 0, 0.35, 1)
    static double easeInOut(double x) {
        return bezier(0.65, 0.0, 0.35, 1.0, x);
    }

    static double bezier(
            double x1,
            double y1,
            double x2,
            double y2,
            double x
    ) {
        if (x <= 0.0) return 0.0;
        if (x >= 1.0) return 1.0;

        double lo = 0.0;
        double hi = 1.0;
        double t = x;

        for (int i = 0; i < 28; i++) {
            double cx =
                    3 * (1 - t) * (1 - t) * t * x1
                    + 3 * (1 - t) * t * t * x2
                    + t * t * t;

            if (cx < x) {
                lo = t;
            } else {
                hi = t;
            }

            t = (lo + hi) / 2.0;
        }

        return 3 * (1 - t) * (1 - t) * t * y1
                + 3 * (1 - t) * t * t * y2
                + t * t * t;
    }

    static final class Tween {

        double value;
        double from;
        double to;
        double start;
        double dur;

        boolean linear;

        Tween(double initial) {
            value = initial;
            from = initial;
            to = initial;
        }

        void set(double v) {
            value = v;
            from = v;
            to = v;
        }

        boolean running() {
            return value != to;
        }

        void go(double target, double seconds, boolean useLinear) {
            if (target == to) return;

            if (reduced || seconds <= 0.0) {
                set(target);
                return;
            }

            from = value;
            to = target;
            start = now();
            dur = seconds;
            linear = useLinear;
        }

        boolean step(double now) {
            if (value == to) return false;

            double x = (now - start) / dur;

            if (x >= 1.0) {
                value = to;
                return false;
            }

            x = Math.max(0.0, x);

            value = from + (to - from)
                    * (linear ? x : ease(x));

            return true;
        }
    }
}

