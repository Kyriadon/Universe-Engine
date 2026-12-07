package ue.Game.Solar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Catalog of the Solar System: the Sun, the planets, the dwarf planets, the largest asteroids and the moons.
 *
 * Every body has: id, name, type, size class, radius, diameter, mass, coords, system kind, distance, gravity flag,
 * gravitational strength and luminosity. Values that are not known are {@link #NA} (NaN) and print as "unknown". They are never guessed.
 *
 * UNITS: radius and diameter in km (mean radius), mass in kg, distance in km, gravitational strength in m/s^2,
 * luminosity in watts (bolometric, all wavelengths). The Sun is 1 L_sun = 3.828e26 W; quasars reach 1e38 to 1e41 W.
 *
 * LUMINOSITY is how much light a body makes itself. Stars, white dwarfs, neutron stars, quasars, gravastars, black-hole stars
 * and accreting black holes have a value (NA if unknown). Planets, moons, asteroids and comets make no light of their own and
 * have 0.0: what you see of them is reflected starlight.
 *
 * DISTANCE is measured from the body's parent: planets, dwarf planets and asteroids from the Sun (semi-major axis),
 * moons from their planet (semi-major axis). Use {@link Body#distanceFromStarKm()} for the distance from the star.
 *
 * COORDS are the Galactocentric position (light-years) of the star system the body belongs to. The Sun sits at
 * negative x (x points from the Sun toward the Galactic Centre). Every Solar System body shares this position; its place
 * inside the system comes from its parent and its distance.
 *
 * SOURCES
 *  - Planets and dwarf planets: JPL Solar System Dynamics, "Planetary Physical Parameters" (mean radius, mass,
 *    equatorial gravity). Their distance is the JPL approximate-position semi-major axis (planets), or derived from the
 *    JPL sidereal period with Kepler's third law (dwarf planets, accurate to about 0.1%).
 *  - Moons: JPL "Planetary Satellite Physical Parameters" (GM and mean radius; mass = GM / G, gravity = GM / r^2) and
 *    JPL "Planetary Satellite Mean Elements" (semi-major axis). Moons JPL lists without a measured radius or GM have
 *    unknown size, mass and gravity.
 *  - Asteroids: Dawn mission (Vesta) and published measurements (Pallas, Hygiea, Interamnia); masses of the last three
 *    are uncertain (see each note).
 *  - Sun: IAU 2015 nominal radius and the JPL DE440 GM.   G = 6.67430e-11 (CODATA 2018, the value JPL uses).
 *  - Galactic position: R0 = 8.122 kpc (GRAVITY Collaboration 2018), height above the plane 20.8 pc (Bennett and Bovy 2019).
 *
 * NOT INCLUDED: the roughly 1.4 million known asteroids and comets, and any moon discovered after the JPL tables
 * used here. Add more with the same helpers at the bottom of the static block.
 */
public final class Catalog {
    public static final double G = 6.67430e-11;
    public static final double AU_KM = 149_597_870.7;
    public static final double LY_PER_KPC = 3261.563777;
    /** Nominal solar luminosity in watts (IAU 2015 Resolution B3). */
    public static final double L_SUN = 3.828e26;
    /** Not known / not measured. */
    public static final double NA = Double.NaN;

    // ------------------------------------------------------------------ types
    public enum Type {
        STAR("star"), PLANET("planet"), GAS_GIANT("gas-giant"), ICE_GIANT("ice-giant"), DWARF_PLANET("dwarf-planet"),
        MOON("moon"), ASTEROID("asteroid"), COMET("comet"),
        WHITE_DWARF("white-dwarf"), NEUTRON_STAR("neutron-star"), BLACK_HOLE("black-hole"),
        GRAVASTAR("gravastar"), BLACK_HOLE_STAR("black-hole-star"), QUASAR("quasar");

        public final String label;

        Type(String label) { this.label = label; }

        /** Planet, gas giant or ice giant. */
        public boolean isPlanet() { return this == PLANET || this == GAS_GIANT || this == ICE_GIANT; }

        /** Types that make their own light and so have a luminosity. */
        public boolean isLuminous() {
            return this == STAR || this == WHITE_DWARF || this == NEUTRON_STAR || this == BLACK_HOLE
                || this == GRAVASTAR || this == BLACK_HOLE_STAR || this == QUASAR;
        }
    }

    /** Size class from the mean radius: tiny under 100 km, small under 2,000 km, medium under 10,000 km, large under 100,000 km, huge above. */
    public enum Size {
        UNKNOWN("unknown"), TINY("tiny"), SMALL("small"), MEDIUM("medium"), LARGE("large"), HUGE("huge");

        public final String label;

        Size(String label) { this.label = label; }

        static Size of(double radiusKm) {
            if (Double.isNaN(radiusKm)) return UNKNOWN;
            if (radiusKm < 100.0) return TINY;
            if (radiusKm < 2_000.0) return SMALL;
            if (radiusKm < 10_000.0) return MEDIUM;
            if (radiusKm < 100_000.0) return LARGE;
            return HUGE;
        }
    }

    public enum SystemKind {
        SINGLE_STAR("single-star"), BINARY("binary"), TRIPLE("triple"), MULTIPLE("multiple"), NO_STAR("no-star");

        public final String label;

        SystemKind(String label) { this.label = label; }
    }

    // ------------------------------------------------------------------ coordinates
    public static final class Coords {
        public final double x, y, z;

        Coords(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override public String toString() {
            return String.format(Locale.ROOT, "(%.1f, %.1f, %.1f) ly", x, y, z);
        }
    }

    /** Galactocentric position of the Sun (and so of the whole Solar System), in light-years. */
    public static final Coords SOLAR_SYSTEM = new Coords(-8.122 * LY_PER_KPC, 0.0, 0.0208 * LY_PER_KPC);

    // ------------------------------------------------------------------ body
    public static final class Body {
        public final String id, name, parent, note;
        public final Type type;
        public final Size size;
        public final double radiusKm, diameterKm, massKg, distanceKm, gravityMs2;
        /** Bolometric luminosity in watts: 0.0 for bodies that make no light of their own, NA if unknown. */
        public final double luminosityW;
        public final Coords coords;
        public final SystemKind system;
        /** True if the body has gravity of its own (all bodies in this catalog do). */
        public final boolean gravity;

        /** A body that makes no light of its own (planet, moon, asteroid): luminosity 0. */
        Body(String name, Type type, String parent, double radiusKm, double massKg, double distanceKm, double gravityMs2, String note) {
            this(name, type, parent, radiusKm, massKg, distanceKm, gravityMs2, 0.0, note);
        }

        Body(String name, Type type, String parent, double radiusKm, double massKg, double distanceKm, double gravityMs2, double luminosityW, String note) {
            this.id = idOf(name);
            this.name = name;
            this.type = type;
            this.parent = parent;
            this.radiusKm = radiusKm;
            this.diameterKm = radiusKm * 2.0;
            this.size = Size.of(radiusKm);
            this.massKg = massKg;
            this.distanceKm = distanceKm;
            this.gravityMs2 = gravityMs2;
            this.luminosityW = luminosityW;
            this.coords = SOLAR_SYSTEM;
            this.system = SystemKind.SINGLE_STAR;
            this.gravity = true;
            this.note = note;
        }

        /** Distance from the star: the planet's own distance for a planet, the host planet's distance for a moon. */
        public double distanceFromStarKm() {
            if (type == Type.STAR) return 0.0;
            Body b = this;
            for (int i = 0; i < 8; i++) {
                Body p = b.parent == null ? null : BODIES.get(b.parent);
                if (p == null) return NA;
                if (p.type == Type.STAR) return b.distanceKm;
                b = p;
            }
            return NA;
        }

        public double distanceFromStarAu() { return distanceFromStarKm() / AU_KM; }

        /** Standard gravitational parameter GM in km^3/s^2. */
        public double gmKm3s2() { return massKg * G / 1e9; }

        /** True if this body makes its own light (its luminosity is known and above zero, or unknown for a luminous type). */
        public boolean isLuminous() { return type.isLuminous() || luminosityW > 0.0; }

        /** Luminosity in solar luminosities (NA if unknown). */
        public double luminositySolar() { return luminosityW / L_SUN; }

        /** The body in the simple format: EARTH { type: "planet", ... } */
        public String toText() {
            StringBuilder s = new StringBuilder();
            s.append(id).append(" {\n");
            line(s, "type", type.label);
            line(s, "size", size.label);
            line(s, "radius", num(radiusKm, "km"));
            line(s, "diameter", num(diameterKm, "km"));
            line(s, "mass", num(massKg, "kg"));
            line(s, "coords", coords.toString());
            line(s, "system", system.label);
            line(s, "parent", parent == null ? "none" : parent);
            line(s, "distance", num(distanceKm, "km"));
            line(s, "distance-from-star", num(distanceFromStarKm(), "km"));
            line(s, "gravity", String.valueOf(gravity));
            line(s, "gravitational-strength", num(gravityMs2, "m/s^2"));
            if (isLuminous()) line(s, "luminosity", num(luminosityW, "W"));
            if (note != null) line(s, "note", note);
            s.append("}");
            return s.toString();
        }

        @Override public String toString() { return toText(); }

        private static void line(StringBuilder s, String key, String value) {
            s.append(key).append(": \"").append(value).append("\",\n");
        }

        private static String num(double v, String unit) {
            if (Double.isNaN(v)) return "unknown";
            return String.format(Locale.ROOT, "%.6g %s", v, unit);
        }
    }

    // ------------------------------------------------------------------ lookups
    private static final Map<String, Body> BODIES = new LinkedHashMap<>();
    private static final List<String> WARNINGS = new ArrayList<>();

    private Catalog() { }

    /** Looks a body up by id or name, e.g. "EARTH", "earth", "Hi'iaka". Returns null if it is not in the catalog. */
    public static Body get(String idOrName) {
        return idOrName == null ? null : BODIES.get(idOf(idOrName));
    }

    public static List<Body> all() {
        return Collections.unmodifiableList(new ArrayList<>(BODIES.values()));
    }

    public static List<Body> ofType(Type type) {
        List<Body> out = new ArrayList<>();
        for (Body b : BODIES.values()) if (b.type == type) out.add(b);
        return out;
    }

    /** Everything that orbits the given body (a star's planets, a planet's moons). */
    public static List<Body> childrenOf(String parentId) {
        String p = idOf(parentId);
        List<Body> out = new ArrayList<>();
        for (Body b : BODIES.values()) if (p.equals(b.parent)) out.add(b);
        return out;
    }

    public static int count() { return BODIES.size(); }

    /** Table lines that could not be read while loading (empty when everything loaded). */
    public static List<String> loadWarnings() { return Collections.unmodifiableList(WARNINGS); }

    /** Every body in the simple text format. */
    public static String dump() {
        StringBuilder s = new StringBuilder();
        for (Body b : BODIES.values()) s.append(b.toText()).append("\n\n");
        return s.toString();
    }

    static String idOf(String name) {
        String s = name.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        while (s.startsWith("_")) s = s.substring(1);
        while (s.endsWith("_")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** `java ue.Game.Solar.Catalog` prints a summary, `java ue.Game.Solar.Catalog EARTH MOON` prints those bodies. */
    public static void main(String[] args) {
        if (args.length == 0) {
            System.out.println("Catalog: " + count() + " bodies");
            for (Type t : Type.values()) {
                int n = ofType(t).size();
                if (n > 0) System.out.println("  " + t.label + ": " + n);
            }
            for (String w : WARNINGS) System.out.println("WARNING: " + w);
            return;
        }
        for (String a : args) {
            Body b = get(a);
            System.out.println(b == null ? a + " not found" : b.toText());
            System.out.println();
        }
    }

    // ------------------------------------------------------------------ helpers
    private static double massFromGm(double gmKm3s2) { return gmKm3s2 * 1e9 / G; }

    private static double gravityOf(double massKg, double radiusKm) {
        double r = radiusKm * 1e3;
        return G * massKg / (r * r);
    }

    private static void put(Body b) { BODIES.putIfAbsent(b.id, b); }

    /** A star: luminosity in watts (use L_SUN for the Sun, or e.g. 1.2 * L_SUN). */
    private static void star(String name, double radiusKm, double gmKm3s2, double luminosityW, String note) {
        double m = massFromGm(gmKm3s2);
        put(new Body(name, Type.STAR, null, radiusKm, m, 0.0, gravityOf(m, radiusKm), luminosityW, note));
    }

    /**
     * Any other light-making object: white dwarf, neutron star, quasar, gravastar, black-hole star or accreting black hole.
     * parent is the id of what it orbits (null for the centre of a system), distance is from the parent in km, luminosity in watts.
     */
    private static void luminous(String name, Type type, String parent, double radiusKm, double massKg, double distanceKm,
            double luminosityW, String note) {
        put(new Body(name, type, parent, radiusKm, massKg, distanceKm, gravityOf(massKg, radiusKm), luminosityW, note));
    }

    /** gravity is the JPL equatorial surface gravity (at the 1-bar level for the giant planets). */
    private static void planet(String name, Type type, double radiusKm, double massKg, double gravity, double aAu) {
        put(new Body(name, type, "SUN", radiusKm, massKg, aAu * AU_KM, gravity, null));
    }

    private static void dwarf(String name, double radiusKm, double massKg, double gravity, double periodYears, String note) {
        double aAu = Math.cbrt(periodYears * periodYears);
        put(new Body(name, Type.DWARF_PLANET, "SUN", radiusKm, massKg, aAu * AU_KM, gravity, note));
    }

    private static void asteroid(String name, double radiusKm, double massKg, double aAu, String note) {
        put(new Body(name, Type.ASTEROID, "SUN", radiusKm, massKg, aAu * AU_KM, gravityOf(massKg, radiusKm), note));
    }

    /** Moon with JPL GM (km^3/s^2) and mean radius. Pass NA for an unknown GM. */
    private static void moon(String name, String parent, double radiusKm, double gmKm3s2, double aKm) {
        double m = massFromGm(gmKm3s2);
        put(new Body(name, Type.MOON, parent, radiusKm, m, aKm, gravityOf(m, radiusKm), null));
    }

    /** Moon with a published mass instead of a JPL GM. */
    private static void moonM(String name, String parent, double radiusKm, double massKg, double aKm, String note) {
        put(new Body(name, Type.MOON, parent, radiusKm, massKg, aKm, gravityOf(massKg, radiusKm), note));
    }

    /** Moons with only an orbit known. Each line is "name,semi-major axis in km". Radius, mass and gravity are unknown. */
    private static void minor(String parent, String table) {
        for (String raw : table.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            try {
                int cut = line.lastIndexOf(',');
                String name = line.substring(0, cut).trim();
                double a = Double.parseDouble(line.substring(cut + 1).trim());
                put(new Body(name, Type.MOON, parent, NA, NA, a, NA, null));
            } catch (RuntimeException e) {
                WARNINGS.add(parent + ": could not read \"" + line + "\"");
            }
        }
    }

    // ------------------------------------------------------------------ data
    static {
        // ---------------- the Sun
        star("Sun", 695_700.0, 132_712_440_041.28, L_SUN, "G2V main-sequence star. Radius and luminosity are the IAU 2015 nominal values.");

        // ---------------- planets: radius km, mass kg, equatorial gravity m/s^2, semi-major axis AU
        planet("Mercury", Type.PLANET, 2439.4, 0.330103e24, 3.70, 0.38709927);
        planet("Venus", Type.PLANET, 6051.8, 4.86731e24, 8.87, 0.72333566);
        planet("Earth", Type.PLANET, 6371.0084, 5.97217e24, 9.80, 1.00000261);
        planet("Mars", Type.PLANET, 3389.50, 0.641691e24, 3.71, 1.52371034);
        planet("Jupiter", Type.GAS_GIANT, 69_911.0, 1898.125e24, 24.79, 5.20288700);
        planet("Saturn", Type.GAS_GIANT, 58_232.0, 568.317e24, 10.44, 9.53667594);
        planet("Uranus", Type.ICE_GIANT, 25_362.0, 86.8099e24, 8.87, 19.18916464);
        planet("Neptune", Type.ICE_GIANT, 24_622.0, 102.4092e24, 11.15, 30.06992276);

        // ---------------- dwarf planets: radius km, mass kg, gravity m/s^2, sidereal period in years
        String kepler = "Distance derived from the JPL sidereal period (Kepler's third law).";
        dwarf("Ceres", 469.7, 938.416e18, 0.27, 4.61, kepler);
        dwarf("Pluto", 1188.3, 13024.6e18, 0.62, 247.92065, kepler);
        dwarf("Haumea", 715.0, 4006e18, 0.35, 284.81, kepler + " Triaxial: equatorial radius 870 km.");
        dwarf("Makemake", 714.0, 3100e18, 0.40, 307.54, kepler + " Mass is an estimate.");
        dwarf("Eris", 1200.0, 16600e18, 0.77, 557.56, kepler + " Radius uncertain (+/- 50 km).");

        // ---------------- asteroids: radius km, mass kg, semi-major axis AU
        asteroid("Vesta", 262.7, 2.590271e20, 2.36, "Mass measured by the Dawn mission.");
        asteroid("Pallas", 256.0, 2.042e20, 2.77, "Mean diameter about 512 km. Mass uncertain (about 1.5%).");
        asteroid("Hygiea", 217.0, 8.7e19, 3.14, "Mean diameter about 434 km. Mass uncertain (about 8%).");
        asteroid("Interamnia", 166.0, 3.5e19, 3.06, "Mean diameter about 332 km. Mass uncertain (about 14%).");

        // ---------------- Earth
        moon("Moon", "EARTH", 1737.4, 4902.800, 384_400);

        // ---------------- Mars: radius km, GM km^3/s^2, semi-major axis km
        moon("Phobos", "MARS", 11.08, 0.0007087, 9_375);
        moon("Deimos", "MARS", 6.2, 0.0000962, 23_457);

        // ---------------- Jupiter
        moon("Io", "JUPITER", 1821.49, 5959.91547, 421_800);
        moon("Europa", "JUPITER", 1560.80, 3202.71210, 671_100);
        moon("Ganymede", "JUPITER", 2631.20, 9887.83275, 1_070_400);
        moon("Callisto", "JUPITER", 2410.30, 7179.28340, 1_882_700);
        moon("Amalthea", "JUPITER", 83.50, 0.16456, 181_400);
        moon("Thebe", "JUPITER", 49.30, 0.03015, 221_900);
        moon("Adrastea", "JUPITER", 8.20, 0.00014, 129_000);
        moon("Metis", "JUPITER", 21.50, 0.00250, 128_000);
        moon("Himalia", "JUPITER", 85.00, 0.15155, 11_439_000);

        // ---------------- Saturn
        moon("Mimas", "SATURN", 198.20, 2.50349, 186_000);
        moon("Enceladus", "SATURN", 252.10, 7.21037, 238_400);
        moon("Tethys", "SATURN", 531.10, 41.21353, 295_000);
        moon("Dione", "SATURN", 561.40, 73.11607, 377_700);
        moon("Rhea", "SATURN", 763.50, 153.94175, 527_200);
        moon("Titan", "SATURN", 2574.76, 8978.13710, 1_221_900);
        moon("Hyperion", "SATURN", 135.00, 0.37049, 1_481_500);
        moon("Iapetus", "SATURN", 734.30, 120.51511, 3_561_700);
        moon("Phoebe", "SATURN", 106.50, 0.55479, 12_929_400);
        moon("Janus", "SATURN", 89.2, 0.12662, 151_500);
        moon("Epimetheus", "SATURN", 58.2, 0.03514, 151_400);
        moon("Helene", "SATURN", 18.00, 0.00048, 377_600);
        moon("Atlas", "SATURN", 15.1, 0.00037, 137_700);
        moon("Prometheus", "SATURN", 43.1, 0.01071, 139_400);
        moon("Pandora", "SATURN", 40.6, 0.00926, 141_700);
        moon("Pan", "SATURN", 14.0, 0.00028, 133_600);

        // ---------------- Uranus
        moon("Ariel", "URANUS", 578.9, 83.5, 190_929);
        moon("Umbriel", "URANUS", 584.7, 85.1, 265_986);
        moon("Titania", "URANUS", 788.9, 226.9, 436_298);
        moon("Oberon", "URANUS", 761.4, 205.3, 583_511);
        moon("Miranda", "URANUS", 235.8, 4.3, 129_846);

        // ---------------- Neptune
        moon("Triton", "NEPTUNE", 1352.60, 1428.49546, 354_800);
        moon("Nereid", "NEPTUNE", 170.00, NA, 5_513_900);
        moon("Naiad", "NEPTUNE", 29.00, 0.00853, 48_300);
        moon("Thalassa", "NEPTUNE", 40.00, 0.02359, 50_100);
        moon("Despina", "NEPTUNE", 74.00, 0.11673, 52_600);
        moon("Galatea", "NEPTUNE", 79.00, 0.18990, 62_000);
        moon("Larissa", "NEPTUNE", 96.00, 0.25484, 73_600);
        moon("Proteus", "NEPTUNE", 208.00, 2.58342, 117_700);

        // ---------------- Pluto (Kerberos and Styx have only upper limits for GM)
        moon("Charon", "PLUTO", 606.0, 106.1, 19_600);
        moon("Nix", "PLUTO", 18.0, 0.0015, 49_300);
        moon("Hydra", "PLUTO", 18.5, 0.0020, 65_200);
        moon("Kerberos", "PLUTO", 6.0, NA, 58_300);
        moon("Styx", "PLUTO", 5.2, NA, 43_200);

        // ---------------- moons of the other dwarf planets (radius km, mass kg, semi-major axis km)
        moonM("Hi\u02bbiaka", "HAUMEA", 155.0, 17.9e18, 49_880, "Radius from a mean diameter of about 310 km.");
        moonM("Namaka", "HAUMEA", 85.0, 1.79e18, 25_657, "Radius from a mean diameter of about 170 km (uncertain). Mass uncertain.");
        moonM("Dysnomia", "ERIS", NA, NA, 37_400, "Distance approximate. Size and mass not reliably known.");
        moonM("S/2015 (136472) 1", "MAKEMAKE", 87.5, NA, 22_250, "Also called MK2. Radius assumes an albedo of 4%. Distance is a best-fit circular orbit (+/- 780 km).");

        // ---------------- moons with only an orbit known (semi-major axis in km, JPL mean elements)
        minor("JUPITER", """
            Elara,11710700
            Pasiphae,23463200
            Sinope,23679300
            Lysithea,11699100
            Carme,23139200
            Ananke,21029500
            Leda,11145200
            Callirrhoe,23789400
            Themisto,7397000
            Magaclite,23640100
            Taygete,23103400
            Chaldene,22926300
            Harpalyke,20887500
            Kalyke,23298000
            Iocaste,21062300
            Erinome,23027200
            Isonoe,22976300
            Praxidike,20931100
            Autonoe,23785200
            Thyone,20972700
            Hermippe,21103600
            Aitne,23059400
            Eurydome,22894500
            Euanthe,20822900
            Euporie,19261900
            Orthosie,20897800
            Sponde,23538700
            Kale,23047800
            Pasithee,22840800
            Hegemone,23342600
            Mneme,20815800
            Aoede,23773100
            Thelxinoe,20972300
            Arche,23093200
            Kallichore,23017100
            Helike,20911400
            Carpo,17039500
            Eukelade,23062400
            Cyllene,23650000
            Kore,24203300
            Herse,23146700
            S/2010 J 1,23185600
            S/2010 J 2,20786900
            Dia,12257900
            S/2016 J 1,20796700
            S/2003 J 18,20332800
            S/2011 J 2,22903400
            Eirene,23051300
            Philophrosyn,22600200
            S/2017 J 1,23739600
            Eupheme,20763400
            S/2003 J 19,23153100
            Valetudo,18690100
            S/2017 J 2,22949600
            S/2017 J 3,20936500
            Pandia,11479600
            S/2017 J 5,23202000
            S/2017 J 6,23251200
            S/2017 J 7,20960400
            S/2017 J 8,22819600
            S/2017 J 9,21764200
            Ersa,11399400
            S/2011 J 1,23120800
            S/2003 J 2,20992900
            S/2003 J 4,22922300
            S/2003 J 9,23195100
            S/2003 J 10,23384400
            S/2003 J 12,20959300
            S/2003 J 16,20877500
            S/2003 J 23,23824000
            S/2003 J 24,22882400
            S/2011 J 3,11716800
            S/2018 J 2,11419700
            S/2018 J 3,23400200
            S/2021 J 1,20954700
            S/2021 J 2,20926600
            S/2021 J 3,20776600
            S/2021 J 4,23019700
            S/2021 J 5,23414600
            S/2021 J 6,22870400
            S/2016 J 3,22719300
            S/2016 J 4,23113900
            S/2018 J 4,16328500
            S/2022 J 1,22744700
            S/2022 J 2,23073400
            S/2022 J 3,21015100
            S/2017 J 10,21075800
            S/2017 J 11,22991300
            S/2011 J 4,11104600
            S/2018 J 5,23269900
            S/2024 J 1,23462100
            S/2011 J 5,23527800
            S/2010 J 3,23862900
            S/2010 J 4,22793400
            S/2010 J 5,23581000
            S/2010 J 6,21489800
            S/2011 J 6,23238700
            S/2017 J 12,23270500
            S/2017 J 13,22842700
            S/2017 J 14,23412500
            S/2017 J 15,23170300
            S/2017 J 16,23007800
            S/2017 J 17,11776100
            S/2017 J 18,22923800
            S/2021 J 7,23305900
            S/2021 J 8,20978900
            """);

        minor("SATURN", """
            Telesto,295000
            Calypso,295000
            Methone,194700
            Polydeuces,377600
            Pallene,212300
            Daphnis,136500
            Anthe,198100
            Aegaeon,167500
            S/2009 S 2,117061
            Ymir,22955600
            Paaliaq,14997700
            Tarvos,18216600
            Ijiraq,11344700
            Suttungr,19391900
            Kiviuq,11307400
            Mundilfari,18588200
            Albiorix,16329200
            Skathi,15575400
            Erriapus,17506900
            Siarnaq,17881100
            Thrymr,20330500
            Narvi,19285000
            Aegir,20664400
            Bebhionn,17027300
            Bergelmir,19268100
            Bestla,20337800
            Farbauti,20290700
            Fenrir,22330800
            Fornjot,24936800
            Hati,19695000
            Hyrrokkin,18340900
            Kari,22032100
            Loge,22919200
            Skoll,17623400
            Surtur,22748000
            Jarnsaxa,19273500
            Greip,18380000
            Tarqeq,17751000
            Gridr,19250600
            Angrboda,20591500
            Skrymir,21447400
            Gerd,20947500
            S/2004 S 26,26097500
            Eggther,19844600
            S/2004 S 29,17063900
            Beli,20703700
            Gunnlod,21141800
            Thiazzi,23577500
            S/2004 S 34,24145800
            Alvaldi,21993800
            Geirrod,22259400
            S/2004 S 31,17497100
            S/2004 S 24,23338200
            S/2004 S 28,21865900
            S/2004 S 21,23160900
            S/2004 S 36,23390800
            S/2004 S 37,15956300
            S/2004 S 39,23192400
            S/2004 S 7,21327600
            S/2004 S 12,19801000
            S/2004 S 13,18453700
            S/2004 S 17,19699000
            S/2006 S 1,18746300
            S/2006 S 3,21353100
            S/2007 S 2,15939100
            S/2007 S 3,19614400
            S/2019 S 1,11245400
            S/2019 S 2,16560300
            S/2019 S 3,17077400
            S/2020 S 1,11338600
            S/2020 S 2,17869000
            S/2004 S 40,16075600
            S/2006 S 9,14406700
            S/2007 S 5,15835600
            S/2020 S 3,18056800
            S/2019 S 4,17951900
            S/2004 S 41,18095400
            S/2020 S 4,18236400
            S/2020 S 5,18391000
            S/2007 S 6,18545000
            S/2004 S 42,18240700
            S/2006 S 10,18979900
            S/2019 S 5,19090100
            S/2004 S 43,18935700
            S/2004 S 44,19515400
            S/2004 S 45,19693700
            S/2006 S 11,19711900
            S/2006 S 12,19570300
            S/2019 S 6,18205600
            S/2006 S 13,19953300
            S/2019 S 7,20185100
            S/2019 S 8,20287400
            S/2019 S 9,20359700
            S/2004 S 46,20513800
            S/2019 S 10,20700300
            S/2004 S 47,16050700
            S/2019 S 11,20664200
            S/2006 S 14,21062300
            S/2019 S 12,20895000
            S/2020 S 6,21253300
            S/2019 S 13,20964500
            S/2005 S 4,11324500
            S/2007 S 7,15931600
            S/2007 S 8,17048900
            S/2020 S 7,17394000
            S/2019 S 14,17852800
            S/2019 S 15,21191100
            S/2005 S 5,21364900
            S/2006 S 15,21799600
            S/2006 S 16,21721200
            S/2006 S 17,22384200
            S/2004 S 48,22137400
            S/2020 S 8,21967200
            S/2004 S 49,22399400
            S/2004 S 50,22345000
            S/2006 S 18,22760600
            S/2019 S 16,23265200
            S/2019 S 17,22722700
            S/2019 S 18,23139500
            S/2019 S 19,23044400
            S/2019 S 20,23677900
            S/2006 S 19,23800500
            S/2004 S 51,25207100
            S/2020 S 9,25408700
            S/2004 S 52,26446400
            S/2007 S 9,20174600
            S/2004 S 53,23279800
            S/2020 S 10,25315300
            S/2019 S 21,26439500
            S/2006 S 20,13193700
            S/2004 S 54,11277500
            S/2004 S 55,11294700
            S/2004 S 56,13670200
            S/2004 S 57,18150500
            S/2004 S 58,18254500
            S/2004 S 59,19170700
            S/2004 S 60,19517000
            S/2004 S 61,20986900
            S/2005 S 6,18107300
            S/2005 S 7,18502500
            S/2006 S 21,14976500
            S/2006 S 22,15109500
            S/2006 S 23,18269700
            S/2006 S 24,18210700
            S/2006 S 25,18572400
            S/2006 S 26,18619300
            S/2006 S 27,19205700
            S/2006 S 28,21955100
            S/2006 S 29,25212100
            S/2007 S 10,11364900
            S/2007 S 11,17434400
            S/2019 S 22,11305100
            S/2019 S 23,11310200
            S/2019 S 24,11360500
            S/2019 S 25,11329400
            S/2019 S 26,11390900
            S/2019 S 27,16267000
            S/2019 S 28,17496000
            S/2019 S 29,17353900
            S/2019 S 30,17709900
            S/2019 S 31,17739100
            S/2019 S 32,17960500
            S/2019 S 33,18696100
            S/2019 S 34,18446800
            S/2019 S 35,18557800
            S/2019 S 36,19903200
            S/2019 S 37,19996900
            S/2019 S 38,21998400
            S/2019 S 39,23784500
            S/2019 S 40,24087800
            S/2019 S 41,24493600
            S/2019 S 42,24111600
            S/2019 S 43,26664100
            S/2019 S 44,26796900
            S/2020 S 11,11295600
            S/2020 S 12,11314500
            S/2020 S 13,11415600
            S/2020 S 14,16186200
            S/2020 S 15,16729200
            S/2020 S 16,16963400
            S/2020 S 17,17094200
            S/2020 S 18,17777900
            S/2020 S 19,17726700
            S/2020 S 20,17997300
            S/2020 S 21,18862100
            S/2020 S 22,19443000
            S/2020 S 23,19801500
            S/2020 S 24,20618300
            S/2020 S 25,20763700
            S/2020 S 26,21264400
            S/2020 S 27,21802300
            S/2020 S 28,21993700
            S/2020 S 29,22301400
            S/2020 S 30,21790700
            S/2020 S 31,22457300
            S/2020 S 32,21884100
            S/2020 S 33,22922500
            S/2020 S 34,22435600
            S/2020 S 35,23030300
            S/2020 S 36,22806200
            S/2020 S 37,23751800
            S/2020 S 38,23583900
            S/2020 S 39,24262400
            S/2020 S 40,23785900
            S/2020 S 41,25876400
            S/2020 S 42,25329400
            S/2020 S 43,26657400
            S/2020 S 44,27259400
            S/2023 S 1,11205400
            S/2023 S 2,11309900
            S/2023 S 3,17646400
            S/2023 S 4,17764600
            S/2023 S 5,25583500
            S/2023 S 6,11953100
            S/2023 S 7,12133700
            S/2023 S 8,14018800
            S/2023 S 9,13167500
            S/2023 S 10,15500200
            S/2023 S 11,14046100
            S/2023 S 12,15805900
            S/2023 S 13,15193000
            S/2023 S 14,16853000
            S/2023 S 15,18241300
            S/2023 S 16,17005300
            S/2023 S 17,17385300
            S/2023 S 18,17381700
            S/2023 S 19,17590300
            S/2023 S 20,17261000
            S/2023 S 21,17755400
            S/2023 S 22,18577500
            S/2023 S 23,18783700
            S/2023 S 24,18351800
            S/2023 S 25,19136600
            S/2023 S 26,19894300
            S/2023 S 27,19820100
            S/2023 S 28,19881000
            S/2023 S 29,20042400
            S/2023 S 30,18238300
            S/2023 S 31,20729200
            S/2023 S 32,20454400
            S/2023 S 33,21621900
            S/2023 S 34,20803900
            S/2023 S 35,22269700
            S/2023 S 36,22230600
            S/2023 S 37,19889800
            S/2023 S 38,12823500
            S/2023 S 39,20824500
            S/2023 S 40,21065100
            S/2023 S 41,21286400
            S/2023 S 42,21837000
            S/2023 S 43,22563900
            S/2023 S 44,19292400
            S/2023 S 45,23438400
            S/2023 S 46,24708900
            S/2023 S 47,25102300
            S/2023 S 48,20029200
            S/2023 S 49,21766500
            S/2023 S 50,11656500
            S/2020 S 45,23507700
            S/2020 S 46,18892100
            S/2020 S 47,21397400
            S/2020 S 48,11355100
            S/2023 S 51,23431500
            S/2023 S 52,22528000
            S/2023 S 53,17181100
            S/2023 S 54,17485100
            S/2023 S 55,16875100
            S/2023 S 56,11287500
            S/2023 S 57,20536100
            S/2020 S 49,11305900
            S/2023 S 58,17206000
            S/2023 S 59,20064000
            S/2023 S 60,17493700
            S/2023 S 61,18067700
            S/2023 S 62,14025900
            S/2023 S 63,18482600
            """);

        minor("URANUS", """
            Cordelia,49755
            Ophelia,53765
            Bianca,59170
            Cressida,61770
            Desdemona,62663
            Juliet,64362
            Portia,66101
            Rosalind,69930
            Belinda,75258
            Puck,86004
            Perdita,76418
            Mab,97737
            Cupid,74396
            S/2025 U 1,57844
            Caliban,7167000
            Sycorax,12193200
            Prospero,16221000
            Setebos,17519800
            Stephano,7951400
            Trinculo,8502600
            Francisco,4275700
            Margaret,14425000
            Ferdinand,20421400
            S/2023 U 1,7976600
            """);

        minor("NEPTUNE", """
            Hippocamp,105300
            Halimede,16590500
            Psamathe,47646600
            Sao,22239900
            Laomedeia,23499900
            Neso,49897800
            S/2002 N 5,23414700
            S/2021 N 1,50700200
            """);
    }
}
