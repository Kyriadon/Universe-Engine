package ue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Where things live: the app root (the folder that contains assets/) and a writable data folder for settings + logs. */
public final class Env {
    private static Path root, data;

    private Env() { }

    private static boolean hasAssets(Path p) {
        return p != null && Files.isRegularFile(p.resolve("assets").resolve("stars.csv"));
    }

    private static Path codeDir() {
        try {
            Path loc = Paths.get(Env.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(loc) ? loc : loc.getParent();
        } catch (Exception e) {
            return null;
        }
    }

    /** App root. Works from the packaged .exe (root/app/*.jar), from `gradlew run` and from an IDE. */
    public static synchronized Path root() {
        if (root != null) return root;
        Path found = null;
        String prop = System.getProperty("ue.home");
        if (prop != null && !prop.isEmpty() && hasAssets(Paths.get(prop))) found = Paths.get(prop).toAbsolutePath();
        Path p = codeDir();
        for (int i = 0; i < 6 && p != null && found == null; i++) {
            if (hasAssets(p)) found = p;
            p = p.getParent();
        }
        if (found == null) {
            Path cwd = Paths.get("").toAbsolutePath();
            found = cwd;
        }
        root = found;
        return root;
    }

    public static Path assets() {
        String o = System.getProperty("ue.assets");
        if (o != null && !o.isEmpty()) return Paths.get(o);
        return root().resolve("assets");
    }

    /** Folder for settings.properties and logs/. The app root if it is writable, otherwise ~/.universe-engine. */
    public static synchronized Path dataDir() {
        if (data != null) return data;
        Path d = root();
        if (!Files.isWritable(d)) d = Paths.get(System.getProperty("user.home"), ".universe-engine");
        try { Files.createDirectories(d); } catch (Exception ignored) { }
        data = d;
        return data;
    }

    public static Path settingsFile() { return dataDir().resolve("settings.properties"); }

    public static Path logsDir() {
        Path d = dataDir().resolve("logs");
        try { Files.createDirectories(d); } catch (Exception ignored) { }
        return d;
    }

    public static Path logFile() { return logsDir().resolve("latest.log"); }
}
