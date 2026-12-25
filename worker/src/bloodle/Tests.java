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

    private record Plan(String java, List<String> command, File cwd, Map<String, String> env, Path notes, String key, boolean learn) {
        /** For the second JVM of a task and on. Tests tell them apart by this property. */
        Plan another(int number) { return new Plan(java, command.stream().map(a -> a.equals(WORKER + 1) ? WORKER + number : a).toList(), cwd, env, notes, key, false); }
    }
    private static final String WORKER = "-Dorg.gradle.test.worker=";

    /** `cover`: where this JVM writes its coverage, until its results are wanted. */
    private record Spare(Plan plan, Process process, Path cover, Path loaded) {}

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
        // With `--affected`, or after it was used once: what this run is about to test.
        Path record = req.all("record").isEmpty() ? null : Path.of(req.get("record"));
        boolean wanted = !req.all("affected").isEmpty();
        boolean aot = req.all("jvmarg").stream().anyMatch(a -> a.contains("spring.aot")) || req.all("classpath").stream().anyMatch(c -> Files.exists(Path.of(c, "spring.properties")));
        Affected reach = record != null && (wanted || Files.exists(record)) ? Affected.read(req.get("key"), req.all("classpath"), aot) : null;
        Set<String> settled = req.get("affected", "").equals("yes") && reach != null ? reach.settled(record, reports) : Set.of();
        Map<String, Double> times = times(reports);
        Affected.clear(reports, settled);
        Path contexts = reach == null ? null : Files.createTempFile("bloodle", ".contexts");
        if (record != null) Files.deleteIfExists(record);
        Files.createDirectories(reports);
        String html = req.get("html", "");
        if (!html.isEmpty()) JavaCompiler.deleteTree(Path.of(html));
        for (String f : req.all("extra")) Files.deleteIfExists(Path.of(f));
        List<String> classpath = req.all("classpath");
        // First line: `quick`, `full`, `slow`, or `guess` if another project's; then the classes to load ahead.
        Path notes = notes(req);
        List<String> known = Files.exists(notes) ? Files.readAllLines(notes) : List.of();
        String pace = known.isEmpty() ? "full" : known.get(0);
        Plan plan = plan(req, classpath, notes, pace);

        String build = req.get("build", "");
        settle(build);
        int forks = 1;
        List<String> options = new ArrayList<>();
        for (String o : req.all("option")) if (o.startsWith("forks\t")) forks = Integer.parseInt(o.substring(6)); else options.add(o);
        List<List<String>> shares = forks == 1 || !req.all("filter").isEmpty() || watched(plan) ? List.of(List.of()) : shares(req.all("root"), settled, times, Math.min(forks, Runtime.getRuntime().availableProcessors()));
        Spare first = take(plan, classpath, known);
        if (first == null) first = start(plan);
        Path loaded = first.loaded;
        Process p = first.process;
        long from = System.nanoTime();
        int code;
        if (shares.size() == 1) {
            code = talk(req, first, build, w -> {
                if (!html.isEmpty()) w.write("html\t" + html + "\n");
                if (contexts != null) w.write("contexts\t" + contexts + "\n");
                for (String c : settled) w.write("skip\t" + c.replace('/', '.') + "\n");
                for (String o : options) w.write(o + "\n");
            }, log);
        } else {
            code = 0;
            int[] sums = new int[3];
            Consumer<String> counted = line -> {
                synchronized (sums) {
                    Matcher m = COUNTS.matcher(line);
                    if (m.matches()) for (int i = 0; i < 3; i++) sums[i] += Integer.parseInt(m.group(i + 1));
                    else log.accept(line);
                }
            };
            Path dir = Files.createTempDirectory("bloodle");
            List<Path> pages = new ArrayList<>(), found = new ArrayList<>();
            List<java.util.concurrent.FutureTask<Integer>> running = new ArrayList<>();
            List<Spare> all = new ArrayList<>();
            try {
                for (int i = 0; i < shares.size(); i++) {
                    List<String> own = shares.get(i);
                    Path page = dir.resolve(i + ".page"), context = dir.resolve(i + ".contexts");
                    pages.add(page);
                    found.add(context);
                    Spare s = i == 0 ? first : start(plan.another(i + 1));
                    all.add(s);
                    var task = new java.util.concurrent.FutureTask<>(() -> talk(req, s, build, w -> {
                        w.write("part\t" + page + "\n");
                        if (contexts != null) w.write("contexts\t" + context + "\n");
                        for (String c : own) w.write("only\t" + c + "\n");
                        for (String o : options) w.write(o + "\n");
                    }, counted));
                    running.add(task);
                    new Thread(task, "tests " + i).start();
                }
                for (var t : running) code = Math.max(code, Math.abs(t.get()));
                if (!html.isEmpty()) bloodle.junit.Page.merge(Path.of(html), pages);
                if (contexts != null) for (Path f : found) if (Files.exists(f)) Files.write(contexts, Files.readAllBytes(f), StandardOpenOption.APPEND);
            } finally {
                for (Spare s : all) if (!CLOSING.containsKey(s.process)) s.process.destroyForcibly();
                JavaCompiler.deleteTree(dir);
            }
            log.accept("tests: " + sums[0] + " run, " + sums[1] + " failed, " + sums[2] + " skipped");
        }
        double seconds = (System.nanoTime() - from) / 1e9;
        if (reach != null) reach.record(record, reports, contexts);
        if (contexts != null) Files.deleteIfExists(contexts);
        if (!settled.isEmpty()) log.accept("--affected: " + settled.size() + (settled.size() == 1 ? " test class" : " test classes") + " not run again, as nothing they use has changed");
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
            if (code == 0) { write(notes, known); write(jars(notes), parts(classpath)); }
        } else if (!known.isEmpty() && !next.equals(pace)) {
            known = new ArrayList<>(known);
            known.set(0, next);
            write(notes, known);
        }
        if (Files.exists(notes) && !Host.locks(classpath)) synchronized (SPARES) { Plan again = plan(req, classpath, notes, next); WANTED.put(again.key, again); }
        return switch (code) { case 0 -> "ok"; case 3 -> shares.size() == 1 ? "nomatch" : "failed"; default -> "failed"; };
    }

    private static Path jars(Path notes) { return notes.resolveSibling(notes.getFileName() + ".jars"); }

    /** The names of a classpath's jars, without their versions. */
    private static List<String> parts(List<String> classpath) {
        return classpath.stream().filter(c -> c.endsWith(".jar")).map(c -> new File(c).getName().replaceFirst("-\\d.*", "")).distinct().toList();
    }

    /**
     * Gradle has just run these tests, so an edit may be next: gets a JVM ready. If they never ran here, it loads what the
     * tests with the most similar classpath needed. Names that don't exist here do no harm.
     */
    static String expect(Request req) throws IOException {
        List<String> classpath = req.all("classpath");
        if (Host.locks(classpath)) return "ok";
        Path notes = notes(req);
        if (!Files.exists(notes)) {
            Set<String> mine = new HashSet<>(parts(classpath));
            Path best = null;
            double most = .5;
            if (!Files.isDirectory(notes.getParent())) return "ok";
            try (var all = Files.newDirectoryStream(notes.getParent(), "*.jars")) {
                for (Path f : all) {
                    List<String> other = Files.readAllLines(f);
                    long both = other.stream().filter(mine::contains).count();
                    double like = (double) both / (mine.size() + other.size() - both);
                    if (like > most) { most = like; best = f; }
                }
            }
            if (best == null) return "ok";
            String name = best.getFileName().toString();
            Path from = best.resolveSibling(name.substring(0, name.length() - 5));
            if (!Files.exists(from)) return "ok";
            List<String> known = new ArrayList<>(Files.readAllLines(from));
            known.set(0, "guess");
            write(notes, known);
        }
        String pace;
        try (BufferedReader r = Files.newBufferedReader(notes)) { pace = r.readLine(); }
        Plan plan = plan(req, classpath, notes, pace);
        synchronized (SPARES) { WANTED.put(plan.key, plan); }
        return "ok";
    }

    private interface Talk { void to(Writer w) throws IOException; }

    private static final Pattern COUNTS = Pattern.compile("tests: (\\d+) run, (\\d+) failed, (\\d+) skipped");

    /** Has a JVM run tests, and returns its exit code. */
    private static int talk(Request req, Spare s, String build, Talk more, Consumer<String> log) throws IOException, InterruptedException {
        Plan plan = s.plan;
        Process p = s.process;
        String token = "bloodle-" + UUID.randomUUID() + ":";
        try (Writer w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)) {
            if (!watched(plan)) w.write("token\t" + token + "\n");
            w.write("reports\t" + req.get("reports") + "\n");
            for (String r : req.all("root")) w.write("root\t" + r + "\n");
            for (String f : req.all("filter")) w.write("filter\t" + f + "\n");
            more.to(w);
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
        return code;
    }

    private static final Pattern SUITE = Pattern.compile("<testsuite name=\"([^\"]*)\".* time=\"([0-9.]+)\"");

    /** How long each class took the last time, with those inside it. */
    private static Map<String, Double> times(Path reports) throws IOException {
        Map<String, Double> times = new HashMap<>();
        if (!Files.isDirectory(reports)) return times;
        try (var all = Files.newDirectoryStream(reports, "TEST-*.xml")) {
            for (Path f : all) {
                try (BufferedReader r = Files.newBufferedReader(f)) {
                    for (String line; (line = r.readLine()) != null; ) {
                        Matcher m = SUITE.matcher(line);
                        if (m.find()) { times.merge(outermost(m.group(1)), Double.valueOf(m.group(2)), Double::sum); break; }
                    }
                } catch (java.nio.charset.CharacterCodingException e) { /* another tool's */ }
            }
        }
        return times;
    }

    /** As TestMain has it. */
    private static String outermost(String name) {
        int at = name.indexOf('$', name.lastIndexOf('.') + 2);
        return at < 0 ? name : name.substring(0, at);
    }

    /** Test classes for each JVM, so that all take about as long. Not more JVMs than are worth starting. */
    private static List<List<String>> shares(List<String> roots, Set<String> settled, Map<String, Double> times, int most) throws IOException {
        Set<String> names = new TreeSet<>();
        for (String root : roots) {
            Path dir = Path.of(root);
            try (var walk = Files.walk(dir)) {
                for (Path f : (Iterable<Path>) walk::iterator) {
                    String n = dir.relativize(f).toString();
                    if (n.endsWith(".class")) names.add(outermost(n.substring(0, n.length() - 6).replace(File.separatorChar, '.')));
                }
            }
        }
        for (String s : settled) names.remove(s.replace('/', '.'));
        double total = names.stream().mapToDouble(n -> times.getOrDefault(n, 0.)).sum();
        int count = Math.min(times.isEmpty() ? most : Math.min(most, 1 + (int) (total / WORTH)), names.size());
        if (count < 2) return List.of(List.of());
        // One not seen before, or that has no tests, goes where there is room.
        List<String> order = new ArrayList<>(names);
        order.sort(Comparator.comparing((String n) -> -times.getOrDefault(n, 0.)));
        double[] load = new double[count];
        List<List<String>> shares = new ArrayList<>();
        for (int i = 0; i < count; i++) shares.add(new ArrayList<>());
        for (String n : order) {
            int to = 0;
            for (int i = 1; i < count; i++) if (load[i] < load[to]) to = i;
            shares.get(to).add(n);
            load[to] += Math.max(times.getOrDefault(n, 0.), .01);
        }
        return shares;
    }

    /** Seconds of tests that make up for starting one more JVM. */
    private static final double WORTH = 2;

    private static Path notes(Request req) { return home.resolve("tests").resolve(Hash.of(req.get("cwd") + "\n" + String.join("\n", req.all("classpath")))); }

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
        cmd.add(WORKER + 1);
        // Each time class data outgrows a threshold that starts at 21 MB, the whole heap is marked: Spring passes it many times. A project's own value wins.
        cmd.add("-XX:MetaspaceSize=256m");
        cmd.addAll(req.all("jvmarg"));
        cmd.addAll(List.of("-cp", String.join(File.pathSeparator, classpath), "bloodle.junit.TestMain", notes.toString()));
        Map<String, String> env = environment(req);
        StringBuilder key = new StringBuilder(String.join("\n", cmd)).append('\n').append(req.get("cwd"));
        env.forEach((k, v) -> { if (!SHELL.contains(k)) key.append('\n').append(k).append('=').append(v); });
        for (String c : classpath) if (c.endsWith(".jar")) { File f = new File(c); key.append('\n').append(f.length()).append(' ').append(f.lastModified()); }
        return new Plan(req.get("java"), cmd, new File(req.get("cwd")), env, notes, Hash.of(key.toString()), Host.level(req.get("java")) >= 9 && (pace.equals("guess") || !Files.exists(notes)));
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

    private static Spare start(Plan plan) throws IOException {
        Path cover = null, loaded = null;
        List<String> cmd = new ArrayList<>(plan.command);
        if (plan.learn) {
            loaded = Files.createTempFile("bloodle", ".log");
            cmd.add(1, "-Xlog:class+load:file=" + loaded + "::filecount=0");
        }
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
        return new Spare(plan, b.start(), cover, loaded);
    }

    private static void drop(Spare s) {
        s.process.destroyForcibly();
        for (Path f : new Path[] {s.cover, s.loaded})
            if (f != null) s.process.onExit().thenRun(() -> { try { Files.deleteIfExists(f); } catch (IOException e) { /* a stray file */ } });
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
                try { SPARES.put(plan.key, start(plan)); } catch (IOException e) { System.err.println("spare: " + e); }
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
