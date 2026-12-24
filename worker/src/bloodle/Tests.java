package bloodle;

import java.io.*;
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

    private record Plan(String java, List<String> command, File cwd, Map<String, String> env, Path notes, String key) {}
    /** `cover`: where this JVM writes its coverage, until its results are wanted. */
    private record Spare(Plan plan, Process process, Path cover) {}

    private static final Map<String, Spare> SPARES = new LinkedHashMap<>();
    private static final Map<String, Plan> WANTED = new LinkedHashMap<>();
    private static Path home;

    /** Test JVMs whose results are in and which are still closing down, with the build they belong to. */
    private static final Map<Process, String> CLOSING = new java.util.concurrent.ConcurrentHashMap<>();

    static void home(Path dir) {
        home = dir;
        // Left by a worker that is gone.
        try { JavaCompiler.deleteTree(dir.resolve("closing")); } catch (IOException e) { /* they expire */ }
    }

    /** Waits until no JVM of another test task holds a port or a database any more. */
    private static void settle(String build) throws InterruptedException {
        long until = System.nanoTime() + 30_000_000_000L;
        for (var e : CLOSING.entrySet())
            if (!e.getValue().equals(build)) e.getKey().waitFor(Math.max(0, until - System.nanoTime()), java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    /** Lets a JVM finish its exit hooks. The engine sees the file and holds back what must come after them. */
    private static void close(Process p, String build, BufferedReader rest) throws IOException {
        Path mark = home.resolve("closing").resolve(Long.toString(p.pid()));
        Files.createDirectories(mark.getParent());
        Files.writeString(mark, "");
        CLOSING.put(p, build);
        Thread t = new Thread(() -> {
            try (rest) {
                while (rest.readLine() != null) { /* nobody is listening any more */ }
                p.waitFor();
            } catch (IOException | InterruptedException e) {
                // Gone all the same.
            } finally {
                CLOSING.remove(p);
                try { Files.deleteIfExists(mark); } catch (IOException e) { /* expires */ }
            }
        }, "closing");
        t.setDaemon(true);
        t.start();
    }

    /** Mockito's agent only keeps a reference for later: it reads and writes nothing on its own. */
    private static final Pattern QUIET_AGENT = Pattern.compile("-javaagent:(?:.*[/\\\\])?(?:mockito-core|byte-buddy-agent)-[^/\\\\=]*\\.jar");

    /** The JaCoCo agent the exporter keeps. It touches its file as soon as it starts, so each JVM gets one of its own. */
    private static final Pattern COVER = Pattern.compile("(-javaagent:.*/agents/[0-9a-f]{64}\\.jar=destfile=)([^,]*)(,.*\\boutput=file\\b.*)");

    /** A debugger or an agent, which must see a JVM started for it. */
    private static boolean spied(Plan plan) {
        return plan.command.stream().anyMatch(a -> a.startsWith("-agent") || (a.startsWith("-javaagent") && !QUIET_AGENT.matcher(a).matches() && !COVER.matcher(a).matches()) || a.startsWith("-Xrun") || a.startsWith("-Xdebug") || a.startsWith("@"));
    }

    /** An agent may write its report on exit, for a later task to read. */
    private static boolean watched(Plan plan) {
        return spied(plan) || plan.command.stream().anyMatch(a -> COVER.matcher(a).matches())
            || plan.env.containsKey("JAVA_TOOL_OPTIONS") || plan.env.containsKey("JDK_JAVA_OPTIONS");
    }

    /** One waiting JVM is worth its memory, more are not. */
    private static final int LIMIT = Integer.getInteger("bloodle.spares", 1);

    /** Nobody has built for a while. */
    static void rest() {
        synchronized (SPARES) { SPARES.values().forEach(Tests::drop); SPARES.clear(); }
    }

    static String run(Request req, Consumer<String> log) throws Exception {
        Path reports = Path.of(req.get("reports"));
        JavaCompiler.deleteTree(reports);
        Files.createDirectories(reports);
        String html = req.get("html", "");
        if (!html.isEmpty()) JavaCompiler.deleteTree(Path.of(html));
        for (String f : req.all("extra")) Files.deleteIfExists(Path.of(f));
        List<String> classpath = req.all("classpath");
        // First line: `quick`, `full` or `slow`; then the classes to load ahead.
        Path notes = home.resolve("tests").resolve(Hash.of(req.get("cwd") + "\n" + String.join("\n", classpath)));
        List<String> known = Files.exists(notes) ? Files.readAllLines(notes) : List.of();
        String pace = known.isEmpty() ? "full" : known.get(0);
        Plan plan = plan(req, classpath, notes, pace);

        String build = req.get("build", "");
        settle(build);
        Spare s = take(plan, classpath, known);
        Path loaded = null;
        if (s == null) {
            List<String> cmd = new ArrayList<>(plan.command);
            if (known.isEmpty()) {
                loaded = Files.createTempFile("bloodle", ".log");
                cmd.add(1, "-Xlog:class+load:file=" + loaded + "::filecount=0");
            }
            s = start(plan, cmd);
        }
        Process p = s.process;
        long from = System.nanoTime();
        String token = "bloodle-" + UUID.randomUUID() + ":";
        try (Writer w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)) {
            if (!watched(plan)) w.write("token\t" + token + "\n");
            w.write("reports\t" + reports + "\n");
            if (!html.isEmpty()) w.write("html\t" + html + "\n");
            for (String r : req.all("root")) w.write("root\t" + r + "\n");
            for (String f : req.all("filter")) w.write("filter\t" + f + "\n");
            for (String o : req.all("option")) w.write(o + "\n");
            w.write("go\n");
        } catch (IOException gone) {
            // The JVM died at once; its output says why.
        }
        Integer done = null;
        BufferedReader said = p.inputReader(Host.printed(req.get("java"), plan.command));
        for (String line; done == null && (line = said.readLine()) != null; ) {
            int at = line.indexOf(token);
            if (at >= 0) done = Integer.valueOf(line.substring(at + token.length()));
            String text = at < 0 ? line : line.substring(0, at);
            if (at != 0) log.accept(text.isEmpty() ? " " : text);
        }
        if (done == null) said.close(); else close(p, build, said);
        int code = done == null ? p.waitFor() : done;
        if (s.cover != null && Files.exists(s.cover)) {
            for (String a : plan.command) {
                Matcher m = COVER.matcher(a);
                if (!m.matches()) continue;
                Path to = Path.of(req.get("cwd")).resolve(m.group(2));
                Files.createDirectories(to.getParent());
                Files.move(s.cover, to, StandardCopyOption.REPLACE_EXISTING);
            }
        }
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
                Host.delete(loaded, p);
            }
            known = new ArrayList<>(names);
            known.add(0, next);
            if (code == 0) write(notes, known);
        } else if (!known.isEmpty() && !next.equals(pace)) {
            known = new ArrayList<>(known);
            known.set(0, next);
            write(notes, known);
        }
        if (Files.exists(notes) && !Host.locks(classpath)) synchronized (SPARES) { Plan again = plan(req, classpath, notes, next); WANTED.put(again.key, again); }
        return switch (code) { case 0 -> "ok"; case 3 -> "nomatch"; default -> "failed"; };
    }

    private static void write(Path to, List<String> lines) throws IOException {
        Files.createDirectories(to.getParent());
        Path part = Files.createTempFile(to.getParent(), "part", "");
        Files.write(part, lines);
        Host.replace(part, to);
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
        return new Plan(req.get("java"), cmd, new File(req.get("cwd")), env, notes, Hash.of(key.toString()));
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

    private static Spare start(Plan plan, List<String> wanted) throws IOException {
        Path cover = null;
        List<String> cmd = new ArrayList<>(wanted);
        for (int i = 0; i < cmd.size(); i++) {
            Matcher m = COVER.matcher(cmd.get(i));
            if (!m.matches()) continue;
            Files.createDirectories(home.resolve("cover"));
            cover = Files.createTempFile(home.resolve("cover"), "", ".exec");
            cmd.set(i, m.group(1) + cover + m.group(3));
        }
        ProcessBuilder b = new ProcessBuilder(Host.fit(plan.java, cmd, home.resolve("args"))).directory(plan.cwd).redirectErrorStream(true);
        b.environment().clear();
        b.environment().putAll(plan.env);
        return new Spare(plan, b.start(), cover);
    }

    private static void drop(Spare s) {
        s.process.destroyForcibly();
        if (s.cover != null) s.process.onExit().thenRun(() -> { try { Files.deleteIfExists(s.cover); } catch (IOException e) { /* a stray empty file */ } });
    }

    private static Spare take(Plan plan, List<String> classpath, List<String> known) throws IOException {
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
                        drop(s);
                        return null;
                    }
                }
            }
        }
        return s;
    }

    /** Called when no build is running, so that spares never slow one down. */
    static void refill() {
        synchronized (SPARES) {
            // Only the last ones asked for: starting others just to stop them helps nobody.
            var plans = WANTED.values().stream().filter(p -> !spied(p)).toList();
            for (Plan plan : plans.subList(Math.max(0, plans.size() - LIMIT), plans.size())) {
                Spare old = SPARES.remove(plan.key);
                if (old != null && old.process.isAlive()) { SPARES.put(plan.key, old); continue; }
                // Another classpath or setting for the same module: the older spare is no use any more.
                SPARES.values().removeIf(s -> { if (!s.plan.cwd.equals(plan.cwd)) return false; drop(s); return true; });
                try { SPARES.put(plan.key, start(plan, plan.command)); } catch (IOException e) { System.err.println("spare: " + e); }
            }
            WANTED.clear();
            var it = SPARES.values().iterator();
            for (int extra = SPARES.size() - LIMIT; extra > 0; extra--) { drop(it.next()); it.remove(); }
        }
    }

    /** The environment of the command being served. */
    static Map<String, String> environment(Request req) {
        Map<String, String> env = Host.variables();
        for (String e : req.all("env")) {
            int eq = e.indexOf('=');
            if (eq > 0) env.put(e.substring(0, eq), unescape(e.substring(eq + 1)));
        }
        return env;
    }
}
