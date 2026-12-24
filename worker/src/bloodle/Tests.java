package bloodle;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.*;

/**
 * Runs test JVMs. Every run gets a JVM that has never run any test, but a spare one is started ahead of time and has
 * already loaded the library classes the last run needed: with Spring that is most of a test run's time.
 */
final class Tests {
    private static final Pattern LOADED = Pattern.compile("\\] (\\S+) source: (?:file:\\S+\\.jar|jrt:|shared)");
    /** Above this many seconds, a run is worth the optimizing compiler. */
    private static final double LONG = 10;
    /** They change from one shell to the next and mean nothing to tests, so they don't make a spare unfit. */
    private static final Set<String> SHELL = Set.of("_", "SHLVL", "OLDPWD", "PWD");

    private record Plan(List<String> command, File cwd, Map<String, String> env, Path notes, String key) {}
    private record Spare(Plan plan, Process process) {}

    private static final Map<String, Spare> SPARES = new LinkedHashMap<>();
    private static final Map<String, Plan> WANTED = new LinkedHashMap<>();
    private static Path home;

    static void home(Path dir) { home = dir; }

    private static int limit() {
        long bytes = ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize();
        return (int) Math.max(1, Math.min(4, bytes >> 33));
    }

    static String run(Request req, Consumer<String> log) throws Exception {
        Path reports = Path.of(req.get("reports"));
        JavaCompiler.deleteTree(reports);
        Files.createDirectories(reports);
        List<String> classpath = req.all("classpath");
        // First line: `quick`, `full` or `slow`; then the classes to load ahead.
        Path notes = home.resolve("tests").resolve(Hash.of(req.get("cwd") + "\n" + String.join("\n", classpath)));
        List<String> known = Files.exists(notes) ? Files.readAllLines(notes) : List.of();
        String pace = known.isEmpty() ? "full" : known.get(0);
        Plan plan = plan(req, classpath, notes, pace);

        Process p = take(plan, classpath, known);
        Path loaded = null;
        if (p == null) {
            List<String> cmd = new ArrayList<>(plan.command);
            if (known.isEmpty()) {
                loaded = Files.createTempFile("bloodle", ".log");
                cmd.add(1, "-Xlog:class+load:file=" + loaded + "::filecount=0");
            }
            p = start(plan, cmd);
        }
        long from = System.nanoTime();
        try (Writer w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)) {
            w.write("reports\t" + reports + "\n");
            for (String r : req.all("root")) w.write("root\t" + r + "\n");
            for (String f : req.all("filter")) w.write("filter\t" + f + "\n");
            w.write("go\n");
        } catch (IOException gone) {
            // The JVM died at once; its output says why.
        }
        try (BufferedReader r = p.inputReader(StandardCharsets.UTF_8)) {
            for (String line; (line = r.readLine()) != null; ) log.accept(line.isEmpty() ? " " : line);
        }
        int code = p.waitFor();
        double seconds = (System.nanoTime() - from) / 1e9;
        // A suite that got long without the optimizing compiler keeps it from then on.
        String next = pace.equals("slow") || (pace.equals("quick") && seconds > LONG) ? "slow" : seconds > LONG ? "full" : "quick";
        if (loaded != null) {
            Set<String> names = new LinkedHashSet<>();
            try (BufferedReader r = Files.newBufferedReader(loaded)) {
                for (String line; (line = r.readLine()) != null; ) {
                    Matcher m = LOADED.matcher(line);
                    if (m.find() && !m.group(1).contains("$$") && !m.group(1).contains("0x") && !m.group(1).contains("$Proxy")) names.add(m.group(1));
                }
            } finally {
                Files.deleteIfExists(loaded);
            }
            known = new ArrayList<>(names);
            known.add(0, next);
            if (code == 0) write(notes, known);
        } else if (!known.isEmpty() && !next.equals(pace)) {
            known = new ArrayList<>(known);
            known.set(0, next);
            write(notes, known);
        }
        if (Files.exists(notes)) synchronized (SPARES) { Plan again = plan(req, classpath, notes, next); WANTED.put(again.key, again); }
        return switch (code) { case 0 -> "ok"; case 3 -> "nomatch"; default -> "failed"; };
    }

    private static void write(Path to, List<String> lines) throws IOException {
        Files.createDirectories(to.getParent());
        Path part = Files.createTempFile(to.getParent(), "part", "");
        Files.write(part, lines);
        Files.move(part, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static Plan plan(Request req, List<String> classpath, Path notes, String pace) {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(req.get("java"), "bin", "java").toString());
        if (pace.equals("quick")) cmd.add("-XX:TieredStopAtLevel=1");
        cmd.addAll(req.all("jvmarg"));
        cmd.addAll(List.of("-cp", String.join(File.pathSeparator, classpath), "bloodle.junit.TestMain", notes.toString()));
        Map<String, String> env = environment(req);
        StringBuilder key = new StringBuilder(String.join("\n", cmd)).append('\n').append(req.get("cwd"));
        env.forEach((k, v) -> { if (!SHELL.contains(k)) key.append('\n').append(k).append('=').append(v); });
        for (String c : classpath) if (c.endsWith(".jar")) { File f = new File(c); key.append('\n').append(f.length()).append(' ').append(f.lastModified()); }
        return new Plan(cmd, new File(req.get("cwd")), env, notes, Hash.of(key.toString()));
    }

    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) { b.append(c); continue; }
            char n = s.charAt(++i);
            b.append(n == 'n' ? '\n' : n == 'r' ? '\r' : n);
        }
        return b.toString();
    }

    private static Process start(Plan plan, List<String> cmd) throws IOException {
        ProcessBuilder b = new ProcessBuilder(cmd).directory(plan.cwd).redirectErrorStream(true);
        b.environment().clear();
        b.environment().putAll(plan.env);
        return b.start();
    }

    private static Process take(Plan plan, List<String> classpath, List<String> known) throws IOException {
        Spare s;
        synchronized (SPARES) { s = SPARES.remove(plan.key); }
        if (s == null || !s.process.isAlive()) return null;
        // A project class now hides a library class the spare already holds.
        Set<String> names = new HashSet<>(known);
        for (String c : classpath) {
            Path dir = Path.of(c);
            if (!Files.isDirectory(dir)) continue;
            try (var walk = Files.walk(dir)) {
                for (Path f : (Iterable<Path>) walk::iterator) {
                    String n = dir.relativize(f).toString();
                    if (n.endsWith(".class") && names.contains(n.substring(0, n.length() - 6).replace(File.separatorChar, '.'))) {
                        s.process.destroyForcibly();
                        return null;
                    }
                }
            }
        }
        return s.process;
    }

    /** Called when no build is running, so that spares never slow one down. */
    static void refill() {
        synchronized (SPARES) {
            for (Plan plan : WANTED.values()) {
                // A debugger or an agent must see a JVM started for it.
                if (plan.command.stream().anyMatch(a -> a.startsWith("-agent") || a.startsWith("-javaagent") || a.startsWith("-Xrunjdwp") || a.startsWith("-Xdebug"))) continue;
                Spare old = SPARES.remove(plan.key);
                if (old != null && old.process.isAlive()) { SPARES.put(plan.key, old); continue; }
                // Another classpath or setting for the same module: the older spare is no use any more.
                SPARES.values().removeIf(s -> { if (!s.plan.cwd.equals(plan.cwd)) return false; s.process.destroyForcibly(); return true; });
                try { SPARES.put(plan.key, new Spare(plan, start(plan, plan.command))); } catch (IOException e) { System.err.println("spare: " + e); }
            }
            WANTED.clear();
            var it = SPARES.values().iterator();
            for (int extra = SPARES.size() - limit(); extra > 0; extra--) { it.next().process.destroyForcibly(); it.remove(); }
        }
    }

    /** The environment of the command being served. */
    static Map<String, String> environment(Request req) {
        Map<String, String> env = new TreeMap<>();
        for (String e : req.all("env")) {
            int eq = e.indexOf('=');
            if (eq > 0) env.put(e.substring(0, eq), unescape(e.substring(eq + 1)));
        }
        return env;
    }
}
