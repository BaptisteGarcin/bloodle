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
        Thread t = new Thread(() -> {
            try { make(list, to, java, jars); }
            catch (Exception e) { System.err.println("archive: " + e); }
        });
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        return "ok";
    }

    private static void make(Path list, Path to, String java, List<String> jars) throws Exception {
        long size = -1;
        for (int i = 0; ; i++) {
            Thread.sleep(3000);
            long now = Files.exists(list) ? Files.size(list) : 0;
            if (now > 0 && now == size) break;
            if (i > 100) return;
            size = now;
        }
        if (Files.exists(to)) return;
        Path dir = Files.createTempDirectory(to.getParent(), "part");
        try {
            // The last line may be half written.
            String text = Files.readString(list);
            Files.writeString(dir.resolve("list"), text.substring(0, text.lastIndexOf('\n') + 1));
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
            Set<String> names = new TreeSet<>();
            for (String j : jars) {
                try (ZipFile z = new ZipFile(j)) {
                    z.stream().map(ZipEntry::getName).filter(n -> !n.endsWith("/")).forEach(n -> {
                        names.add(n);
                        if (n.endsWith(".class") && n.lastIndexOf('/') > 0) names.add(n.substring(0, n.lastIndexOf('/') + 1));
                    });
                }
            }
            Files.write(Path.of(to + ".names"), names);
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
        File[] all = dir.toFile().listFiles((d, n) -> n.endsWith(".jsa"));
        if (all == null || all.length <= KEPT) return;
        Arrays.sort(all, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = KEPT; i < all.length; i++) { all[i].delete(); new File(all[i] + ".names").delete(); }
    }
}
