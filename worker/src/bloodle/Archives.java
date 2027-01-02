package bloodle;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;

/** Makes the JVM class archives that let `bootRun` and test JVMs start without parsing their libraries again. */
final class Archives {
    private static final int KEPT = 8;

    /** Waits for a running application to finish loading classes, then archives those of its jars. */
    static String later(Request req) {
        return later(Path.of(req.get("list")), Path.of(req.get("to")), req.get("java"), req.all("classpath"));
    }

    static String later(Path list, Path to, String java, List<String> jars) {
        return later(list, to, java, jars, null);
    }

    private static final Set<Path> MAKING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static boolean making(Path to) { return MAKING.contains(to); }

    /** Whether an archive is being made, which takes a core for a while. */
    static boolean busy() { return !MAKING.isEmpty(); }

    /** `writer`: the JVM that records the list, if it ends by itself. */
    static String later(Path list, Path to, String java, List<String> jars, Process writer) {
        if (!MAKING.add(to)) {
            if (writer != null) Host.delete(list, writer);
            return "ok";
        }
        Thread t = new Thread(() -> {
            try { make(list, to, java, jars, writer); }
            catch (Exception e) { System.err.println("archive: " + e); }
            finally { MAKING.remove(to); }
        });
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        return "ok";
    }

    /** Waits for the JVM that records to be gone, then makes the cache of its libraries. */
    static void aotLater(Process recording, Path config, Path to, String java, List<String> jars) {
        Thread t = new Thread(() -> {
            try {
                recording.waitFor();
                makeAot(config, to, java, jars);
            } catch (Exception e) { System.err.println("aot cache: " + e); }
        });
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void makeAot(Path config, Path to, String java, List<String> jars) throws Exception {
        Path dir = Files.createTempDirectory(to.getParent(), "part");
        try {
            if (Files.exists(to) || Files.size(config) == 0) return;
            Process p = new ProcessBuilder(Host.fit(java, List.of(java + "/bin/java", "-Xlog:aot=off", "-Xlog:cds=off", "-XX:AOTMode=create", "-XX:AOTConfiguration=" + config,
                "-XX:AOTCache=" + dir.resolve("aot"), "-cp", String.join(File.pathSeparator, jars)), dir))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(300, TimeUnit.SECONDS)) { p.destroyForcibly(); return; }
            if (p.exitValue() != 0 || !Files.exists(dir.resolve("aot"))) {
                Files.writeString(Path.of(to + ".no"), "");
                return;
            }
            Files.write(Path.of(to + ".names"), names(jars));
            Files.move(dir.resolve("aot"), to, StandardCopyOption.ATOMIC_MOVE);
            prune(to.getParent());
        } finally {
            Files.deleteIfExists(config);
            JavaCompiler.deleteTree(dir);
        }
    }

    /** The files and packages of some jars: a folder with one of them must not move behind them. */
    static Set<String> names(List<String> jars) throws IOException {
        Set<String> names = new TreeSet<>();
        for (String j : jars) {
            try (ZipFile z = new ZipFile(j)) {
                z.stream().map(ZipEntry::getName).filter(n -> !n.endsWith("/")).forEach(n -> {
                    names.add(n);
                    if (n.endsWith(".class") && n.lastIndexOf('/') > 0) names.add(n.substring(0, n.lastIndexOf('/') + 1));
                });
            }
        }
        return names;
    }

    private static void make(Path list, Path to, String java, List<String> jars, Process writer) throws Exception {
        long size = -1;
        // Until that JVM is gone, or has not loaded a class for 3 seconds.
        for (int i = 0, still = 0; ; i++, still++) {
            Thread.sleep(200);
            boolean gone = writer != null && !writer.isAlive();
            long now = Files.exists(list) ? Files.size(list) : 0;
            if (now != size) still = 0;
            if (now > 0 && (gone || still >= 15)) break;
            if (gone || i > 1500) return;
            size = now;
        }
        if (Files.exists(to)) return;
        Path dir = Files.createTempDirectory(to.getParent(), "part");
        try {
            // The last line may be half written.
            String text = Files.readString(list);
            // JaCoCo's agent is in no jar of the classpath, and on JDK 21 naming its classes fails the dump. On Windows, lines end with CR LF.
            Files.writeString(dir.resolve("list"), text.substring(0, text.lastIndexOf('\n') + 1).replaceAll("(?m)^org/jacoco/agent/[^\n]*\n", ""));
            Process p = new ProcessBuilder(Host.fit(java, List.of(java + "/bin/java", "-Xshare:dump", "-XX:TieredStopAtLevel=1", "-XX:SharedClassListFile=" + dir.resolve("list"),
                "-XX:SharedArchiveFile=" + dir.resolve("jsa"), "-cp", String.join(File.pathSeparator, jars)), dir))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(120, TimeUnit.SECONDS)) { p.destroyForcibly(); return; }
            if (p.exitValue() != 0 || !Files.exists(dir.resolve("jsa"))) {
                // Not to be tried at every run.
                Files.writeString(Path.of(to + ".no"), "");
                Files.deleteIfExists(list);
                return;
            }
            Files.write(Path.of(to + ".names"), names(jars));
            Files.move(dir.resolve("jsa"), to, StandardCopyOption.ATOMIC_MOVE);
            Files.deleteIfExists(list);
            prune(to.getParent());
        } finally {
            JavaCompiler.deleteTree(dir);
        }
    }

    private static void prune(Path dir) throws IOException {
        // Lists of JVMs that were started ahead of time and never ran tests.
        File[] lists = dir.toFile().listFiles((d, n) -> n.endsWith(".list") && new File(d, n).lastModified() < System.currentTimeMillis() - 3_600_000);
        if (lists != null) for (File f : lists) f.delete();
        prune(dir, ".jsa", KEPT);
        // Each is a few hundred megabytes.
        prune(dir, ".aot", 3);
    }

    private static void prune(Path dir, String kind, int kept) {
        File[] all = dir.toFile().listFiles((d, n) -> n.endsWith(kind));
        if (all == null || all.length <= kept) return;
        Arrays.sort(all, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = kept; i < all.length; i++) { all[i].delete(); new File(all[i] + ".names").delete(); }
    }
}
