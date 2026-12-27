package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.*;
import bloodle.junit.Page;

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

    private record Plan(String java, List<String> command, File cwd, Map<String, String> env, Path notes, String key, boolean learn, Archive archive) {
        /** For the second JVM of a task and on. Tests tell them apart by this property. */
        Plan another(int number) { return new Plan(java, command.stream().map(a -> a.equals(WORKER + 1) ? WORKER + number : a).toList(), cwd, env, notes, key + "#" + number, false, archive); }
        boolean first() { return key.indexOf('#') < 0; }
        boolean shared() { return command.stream().anyMatch(a -> a.startsWith("-XX:SharedArchiveFile=")); }
    }
    private static final String WORKER = "-Dorg.gradle.test.worker=";

    /** `cover`: where this JVM writes its coverage, until its results are wanted. */
    private record Spare(Plan plan, Process process, Path cover, Path loaded, Path list) {}

    /** A class archive of the jars on a test classpath that is still to be made. */
    private record Archive(Path to, List<String> jars) {}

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

    /** Once the build has chosen any of these, what JaCoCo writes is what it asked for. */
    private static final Pattern CHOSEN = Pattern.compile("[=,](includes|excludes|classdumpdir)=");

    /** Longer than this, and a command line may not take it. */
    private static final int LONGEST = 6000;

    /**
     * JaCoCo's agent told to instrument the packages the build made and no library: a report only reads those, instrumenting
     * the rest takes seconds, and with it the JVM can use the class archive.
     */
    private static List<String> narrowed(List<String> args, List<String> classpath) throws IOException {
        List<String> narrow = new ArrayList<>(args);
        for (int i = 0; i < narrow.size(); i++) {
            String a = narrow.get(i);
            if (!COVER.matcher(a).matches() || CHOSEN.matcher(a).find()) continue;
            String in = packages(classpath);
            if (in != null) narrow.set(i, a + ",includes=" + in);
        }
        return narrow;
    }

    /** JaCoCo's patterns for the classes of the build, sorted. Null if they can't be listed. */
    private static String packages(List<String> classpath) throws IOException {
        Set<String> found = new TreeSet<>();
        for (String entry : classpath) {
            if (!own(entry) || !Files.exists(Path.of(entry))) continue;
            List<String> files = new ArrayList<>();
            if (entry.endsWith(".jar")) {
                try (var jar = new java.util.zip.ZipFile(entry)) { jar.stream().forEach(e -> files.add(e.getName())); }
            } else if (Files.isDirectory(Path.of(entry))) {
                Path dir = Path.of(entry);
                try (var walk = Files.walk(dir)) { walk.forEach(f -> files.add(dir.relativize(f).toString().replace(File.separatorChar, '/'))); }
            }
            for (String f : files) {
                if (!f.endsWith(".class")) continue;
                String name = f.replaceFirst("^META-INF/versions/\\d+/", "");
                if (name.startsWith("META-INF/")) continue;
                name = name.substring(0, name.length() - 6);
                if (name.matches(".*[:,*?].*")) return null;
                // Spring's AOT processing writes classes into its libraries' own packages: taking those in would take in Spring.
                if (name.contains("__")) { found.add("*__*"); continue; }
                int at = name.lastIndexOf('/');
                // A class of no package goes by its own name.
                found.add(at < 0 ? name : name.substring(0, at).replace('/', '.') + ".*");
            }
        }
        // `a.*` covers `a.b.*` too.
        List<String> patterns = new ArrayList<>();
        for (String p : found) {
            boolean covered = false;
            for (int at = p.lastIndexOf('.', p.length() - 3); at > 0 && p.endsWith(".*") && !covered; at = p.lastIndexOf('.', at - 1))
                covered = found.contains(p.substring(0, at) + ".*");
            if (!covered) patterns.add(p);
        }
        String all = String.join(":", patterns);
        return all.isEmpty() || all.length() > LONGEST ? null : all;
    }

    /** A debugger or an agent, which must see a JVM started for it. */
    private static boolean spied(Plan plan) {
        return plan.command.stream().anyMatch(Tests::spies);
    }

    private static boolean spies(String option) {
        return option.startsWith("-agent") || (option.startsWith("-javaagent") && !QUIET_AGENT.matcher(option).matches() && !COVER.matcher(option).matches()) || option.startsWith("-Xrun") || option.startsWith("-Xdebug") || option.startsWith("@");
    }

    /** Whether options a JVM takes from the environment bring one. CI and proxies set these for other things. */
    static boolean spies(Map<String, String> env) {
        for (String name : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"))
            for (String option : env.getOrDefault(name, "").split("\\s+"))
                if (spies(option.replace("\"", "").replace("'", ""))) return true;
        return false;
    }

    /** An agent may write its report on exit, for a later task to read. */
    private static boolean watched(Plan plan) {
        return spied(plan) || spies(plan.env);
    }

    /**
     * JaCoCo's agent writes its data as soon as the JVM starts to exit, beside the other exit hooks, which can take much longer. It
     * holds a lock on the file until all is there.
     */
    private static void written(Path cover, Process p) throws InterruptedException {
        while (p.isAlive()) {
            try (var file = java.nio.channels.FileChannel.open(cover, StandardOpenOption.WRITE)) {
                if (file.size() > 0) try (var lock = file.tryLock()) { if (lock != null) return; }
            } catch (IOException e) { /* not to be opened while it is written */ }
            Thread.sleep(2);
        }
    }

    /** Set, at most this many JVMs wait, whatever the machine. */
    private static final Integer LIMIT = Integer.getInteger("bloodle.spares");

    /** How many may wait: as many as the last build used. */
    private static int most = 1;

    /**
     * As many as this machine can spare: one for each core, and 512 MB of what is left above 2 GB for each, on top of those
     * waiting already. One is always worth its memory.
     */
    private static int fitting(int waiting) {
        if (LIMIT != null) return LIMIT;
        long free = (Memory.available() - (2L << 30)) / (512L << 20);
        return (int) Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), free + waiting));
    }

    /** Nobody has built for a while. */
    static void rest() {
        synchronized (SPARES) { SPARES.values().forEach(Tests::drop); SPARES.clear(); }
        expire();
    }

    /** Ends the `--hot` JVMs that were not asked to stay longer. */
    static void expire() {
        synchronized (KEPT) {
            KEPT.values().removeIf(k -> {
                if (k.until > System.currentTimeMillis()) return false;
                k.spare.process.destroyForcibly();
                return true;
            });
        }
    }

    /** Whether a JVM still has to be held, which the worker stays for. */
    static boolean holding() {
        synchronized (KEPT) { return KEPT.values().stream().anyMatch(k -> k.until > System.currentTimeMillis() && k.spare.process.isAlive()); }
    }

    private static final Pattern HOLD = Pattern.compile("([1-9][0-9]{0,3})([mh])");

    /** `8h` or `90m`, a day at most; 0 if it is neither. */
    private static long hold(String said) {
        Matcher m = HOLD.matcher(said);
        return !m.matches() ? 0 : Math.min(Long.parseLong(m.group(1)) * (m.group(2).equals("h") ? 3_600_000 : 60_000), 86_400_000);
    }

    /** With `--hot`: a JVM that has run tests and waits for the next run, with what its classes were. By module. */
    private static final class Kept {
        Spare spare;
        Writer orders;
        BufferedReader said;
        String key;
        Map<String, byte[]> files;
        boolean used;
        /** Until when it stays, if asked to beyond the usual rest. */
        long until;
    }
    private static final Map<String, Kept> KEPT = new LinkedHashMap<>();

    /** Whether this JDK can write a JVM to disk without privileges: CRaC with its warp engine, which is for Linux. */
    private static boolean crac(Request req) throws IOException {
        if (!System.getProperty("os.name").startsWith("Linux")) return false;
        Path release = Path.of(req.get("java"), "release");
        // The warp engine is Azul's: others need privileges.
        if (!Files.exists(release)) return false;
        String said = Files.readString(release);
        return said.contains("jdk.crac") && said.contains("Azul");
    }

    /** What the classes of a snapshot were, or null if there is none. */
    @SuppressWarnings("unchecked")
    private static Map<String, byte[]> snapshot(Path image, String key) {
        if (!Files.exists(image.resolve("img").resolve("core.img"))) return null;
        try (var in = new ObjectInputStream(new BufferedInputStream(Files.newInputStream(image.resolve("state"))))) {
            return in.readUTF().equals(key) ? (Map<String, byte[]>) in.readObject() : null;
        } catch (IOException | ClassNotFoundException e) {
            return null;
        }
    }

    /** Only the last few are kept: each is a few hundred megabytes. */
    private static void prune(Path snapshots) throws IOException {
        File[] all = snapshots.toFile().listFiles(File::isDirectory);
        if (all == null || all.length <= 3) return;
        Arrays.sort(all, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = 3; i < all.length; i++) JavaCompiler.deleteTree(all[i].toPath());
    }

    /** Null if the run has to be done the usual way. `suspects` gets the classes that only may have failed for running twice. */
    private static Integer hot(Request req, Plan plan, String html, Path contexts, Set<String> skip, List<String> options, Consumer<String> log, Set<String> suspects) throws Exception {
        String module = req.get("cwd") + "\n" + req.get("reports");
        // Classes whose tests find what an earlier run of theirs left behind.
        Path dirtyFile = home.resolve("tests").resolve(Hash.of(module) + ".dirty");
        Set<String> dirty = new TreeSet<>(Files.exists(dirtyFile) ? Files.readAllLines(dirtyFile) : List.of());
        // `!name`: closing its context was not enough.
        Set<String> alone = new TreeSet<>();
        for (String d : dirty) if (d.startsWith("!")) alone.add(d.substring(1));
        for (String s : skip) alone.remove(s.replace('/', '.'));
        List<String> classpath = req.all("classpath");
        // With `--crac`, the JVM does not stay: it is on disk between two runs.
        boolean crac = !req.all("crac").isEmpty() && crac(req);
        Path image = home.resolve("crac").resolve(Hash.of(module));
        boolean restored = false;
        Kept kept;
        synchronized (KEPT) { kept = KEPT.remove(module); }
        List<String> changed = List.of();
        Map<String, byte[]> files = HotTests.files(classpath);
        if (crac) {
            if (kept != null) kept.spare.process.destroyForcibly();
            kept = null;
            Map<String, byte[]> before = snapshot(image, plan.key);
            if (before != null) {
                List<String> why = new ArrayList<>();
                changed = HotTests.changes(before, files, why);
                if (changed == null) {
                    log.accept("say: --crac: a new snapshot, as " + why.get(why.size() - 1));
                    changed = List.of();
                } else {
                    restored = true;
                    image.toFile().setLastModified(System.currentTimeMillis());
                    ProcessBuilder b = new ProcessBuilder(plan.java + "/bin/java", "-XX:CRaCEngine=warp", "-XX:CRaCRestoreFrom=" + image.resolve("img")).directory(plan.cwd).redirectErrorStream(true);
                    b.environment().clear();
                    b.environment().putAll(plan.env);
                    kept = new Kept();
                    kept.spare = new Spare(plan, b.start(), null, null, null);
                    kept.orders = new OutputStreamWriter(kept.spare.process.getOutputStream(), StandardCharsets.UTF_8);
                    kept.said = kept.spare.process.inputReader(Host.printed(req.get("java"), plan.command));
                    kept.key = plan.key;
                }
            }
        }
        if (kept != null && !restored) {
            List<String> why = new ArrayList<>(List.of(kept.spare.process.isAlive() ? "the settings changed" : "the JVM is gone"));
            changed = kept.spare.process.isAlive() && kept.key.equals(plan.key) ? HotTests.changes(kept.files, files, why) : null;
            if (changed == null) {
                log.accept("say: --hot: a new JVM, as " + why.get(why.size() - 1));
                kept.spare.process.destroyForcibly();
                kept = null;
                changed = List.of();
            }
        }
        if (kept == null) {
            String agent = classpath.stream().filter(c -> new File(c).getName().equals("junit.jar")).findFirst().orElse(null);
            if (agent == null) return null;
            List<String> command = new ArrayList<>(plan.command);
            command.removeIf(a -> COVER.matcher(a).matches());
            command.add(1, "-javaagent:" + agent);
            if (crac) {
                JavaCompiler.deleteTree(image);
                Files.createDirectories(image);
                // Web servers of test contexts listen: their ports are closed for the snapshot, and opened again.
                Path sockets = Files.writeString(image.resolve("sockets.yaml"), "type: socket\nfamily: ip\nlistening: true\naction: reopen\n");
                command.removeIf(a -> a.startsWith("-XX:SharedArchiveFile=") || a.startsWith("-Xlog:cds"));
                command.addAll(1, List.of("-XX:CRaCEngine=warp", "-XX:CRaCCheckpointTo=" + image.resolve("img"), "-Djdk.crac.resource-policies=" + sockets));
            }
            kept = new Kept();
            kept.spare = start(new Plan(plan.java, command, plan.cwd, plan.env, plan.notes, plan.key, false, plan.archive), false);
            kept.orders = new OutputStreamWriter(kept.spare.process.getOutputStream(), StandardCharsets.UTF_8);
            kept.said = kept.spare.process.inputReader(Host.printed(req.get("java"), command));
            kept.key = plan.key;
        }
        kept.files = files;
        String token = "bloodle-" + UUID.randomUUID() + ":";
        Path dir = Files.createTempDirectory("bloodle");
        List<String> heard = new ArrayList<>();
        Integer code = null;
        Path found = dir.resolve("contexts");
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.FutureTask<Integer> other = null;
        Spare apart = null;
        try {
            if (!alone.isEmpty()) {
                Spare s = take(plan, classpath, List.of());
                apart = s != null ? s : start(plan, false);
                Spare use = apart;
                other = new java.util.concurrent.FutureTask<>(() -> Math.abs(talk(req, use, req.get("build", ""), w -> {
                    w.write("part\t" + dir.resolve("alone") + "\n");
                    if (contexts != null) w.write("contexts\t" + found + "\n");
                    for (String c : alone) w.write("only\t" + c + "\n");
                    w.write("rest\tno\n");
                    for (String o : options) w.write(o + "\n");
                }, line -> { if (!COUNTS.matcher(line).matches()) said.add(line); })));
                new Thread(other, "tests apart").start();
            }
            try {
                Writer w = kept.orders;
                w.write("hot\tyes\ntoken\t" + token + "\nreports\t" + req.get("reports") + "\n");
                for (String r : req.all("root")) w.write("root\t" + r + "\n");
                for (String f : req.all("filter")) w.write("filter\t" + f + "\n");
                if (!alone.isEmpty()) w.write("part\t" + dir.resolve("kept") + "\n");
                else if (!html.isEmpty()) w.write("html\t" + html + "\n");
                if (contexts != null) w.write("contexts\t" + contexts + "\n");
                for (String c : skip) w.write("skip\t" + c.replace('/', '.') + "\n");
                for (String c : dirty) w.write(c.startsWith("!") ? "skip\t" + c.substring(1) + "\n" : "evict\t" + c + "\n");
                for (String o : options) w.write(o + "\n");
                for (String c : changed) w.write("redefine\t" + c + "\n");
                if (crac && !restored) w.write("snapshot\tyes\n");
                w.write("go\n");
                w.flush();
                for (String line; code == null && (line = kept.said.readLine()) != null; ) {
                    int at = line.indexOf(token);
                    if (at >= 0) code = Integer.valueOf(line.substring(at + token.length()));
                    String text = at < 0 ? line : line.substring(0, at);
                    if (at != 0) heard.add(text.isEmpty() ? " " : text);
                }
            } catch (IOException gone) {
                // It died.
            }
            boolean reused = kept.used || restored;
            if (crac && !restored && code != null && code == 0) {
                // It writes itself to disk now, and ends. What it says is why it could not.
                for (String line; (line = kept.said.readLine()) != null; ) if (line.startsWith("say: --crac:")) heard.add(line);
                kept.spare.process.waitFor();
                if (Files.exists(image.resolve("img").resolve("core.img"))) {
                    try (var out = new ObjectOutputStream(new BufferedOutputStream(Files.newOutputStream(image.resolve("state"))))) {
                        out.writeUTF(plan.key);
                        out.writeObject(new LinkedHashMap<>(files));
                    }
                    heard.add("say: --crac: snapshot taken");
                    prune(image.getParent());
                }
            }
            // Only a JVM that ran nothing before has the last word on a failure.
            if (code == null || code == 2000 || (reused && code == 1)) {
                kept.spare.process.destroyForcibly();
                if (code != null && code == 1) suspects.addAll(failed(Path.of(req.get("reports"))));
                // What the tests found there is in the snapshot: the next one starts over.
                if (crac) JavaCompiler.deleteTree(image);
                log.accept("say: --hot: " + (code == null ? "the JVM died" : code == 2000 ? "the JVM refused the change" : "failed in the kept JVM, " + String.join(", ", suspects)) + "; running again in a new one");
                return null;
            }
            kept.used = true;
            // Killed rather than ended: exit hooks would delete files the snapshot needs.
            if (code == 1 || crac) kept.spare.process.destroyForcibly();
            else synchronized (KEPT) {
                long held = hold(req.get("hold", ""));
                if (held == 0 && !req.get("hold", "").isEmpty()) heard.add("say: --hot: " + req.get("hold", "") + " is not a time such as 8h or 90m");
                kept.until = held == 0 ? 0 : System.currentTimeMillis() + held;
                KEPT.put(module, kept);
                var it = KEPT.values().iterator();
                for (int extra = KEPT.size() - 2; extra > 0; extra--) { it.next().spare.process.destroyForcibly(); it.remove(); }
            }
            if (plan.command.stream().anyMatch(a -> COVER.matcher(a).matches())) heard.add("say: --hot: no coverage was taken");
            if (restored) heard.add("say: --crac: restored from the snapshot, " + changed.size() + (changed.size() == 1 ? " class" : " classes") + " reloaded");
            else if (reused) heard.add("say: --hot: ran in the JVM of the last run, " + changed.size() + (changed.size() == 1 ? " class" : " classes") + " reloaded");
            if (other == null) {
                heard.forEach(log);
                return code;
            }
            int second = other.get();
            heard.removeIf(l -> COUNTS.matcher(l).matches());
            heard.addAll(said);
            heard.forEach(log);
            List<Page.Suite> suites = Page.read(List.of(dir.resolve("kept"), dir.resolve("alone")));
            if (!html.isEmpty()) Page.write(Path.of(html), suites);
            if (contexts != null && Files.exists(found)) Files.write(contexts, Files.readAllBytes(found), StandardOpenOption.APPEND);
            log.accept("tests: " + suites.stream().mapToLong(x -> x.count("passed") + x.count("failed") + x.count("skipped")).sum() + " run, " + suites.stream().mapToLong(x -> x.failed().size()).sum() + " failed, " + suites.stream().mapToLong(x -> x.count("skipped")).sum() + " skipped");
            return second == 3 ? code : code == 3 ? second : Math.max(code, second);
        } finally {
            if (other != null) {
                if (!other.isDone()) apart.process.destroyForcibly();
                try { other.get(); } catch (Exception e) { /* its run no longer counts */ }
            }
            JavaCompiler.deleteTree(dir);
        }
    }

    /** The classes whose reports have a failure. */
    private static Set<String> failed(Path reports) throws IOException {
        Set<String> failed = new TreeSet<>();
        try (var files = Files.list(reports)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String n = f.getFileName().toString();
                if (n.startsWith("TEST-") && n.endsWith(".xml") && Files.readString(f).contains("<failure ")) failed.add(outermost(n.substring(5, n.length() - 4)));
            }
        }
        return failed;
    }

    static String run(Request req, Consumer<String> log) throws Exception {
        Path reports = Path.of(req.get("reports"));
        // With `--affected`, or after it was used once: what this run is about to test.
        Path record = req.all("record").isEmpty() ? null : Path.of(req.get("record"));
        boolean wanted = !req.all("affected").isEmpty();
        boolean aot = req.all("jvmarg").stream().anyMatch(a -> a.contains("spring.aot")) || req.all("classpath").stream().anyMatch(c -> Files.exists(Path.of(c, "spring.properties")));
        Settings set = Settings.of(req);
        // A coverage agent bloodle does not know writes one file for all tests, and the classes in a module's own jar are not
        // followed one by one. Nor are the tests of several JVMs, or JUnit 4's own runs. All tests run then.
        List<String> covering = req.all("jvmarg").stream().filter(a -> a.startsWith("-javaagent:") && a.contains("destfile=")).toList();
        boolean whole = !covering.isEmpty() && (covering.size() > 1 || !COVER.matcher(covering.get(0)).matches()
            || set.every > 0 || set.retries > 0 || req.all("option").contains("main\told") || req.all("option").contains("main\tng")
            || req.all("classpath").stream().anyMatch(c -> c.endsWith(".jar") && c.replace('\\', '/').contains("/build/libs/")));
        Affected reach = record != null && !whole && (wanted || Files.exists(record)) ? Affected.read(req.get("key"), req.all("classpath"), aot) : null;
        Set<String> settled = req.get("affected", "").equals("yes") && reach != null ? reach.settled(record, reports) : Set.of();
        // The reports only have the last run, which may have been a part, or nothing after a `clean`.
        Path clock = home.resolve("tests").resolve(Hash.of(reports.toString()) + ".times");
        Map<String, Double> times = clock(clock);
        times.putAll(times(reports));
        // With `--hot`, no coverage is taken: what one JVM gathers over several runs says nothing about the last one.
        if (!req.all("crac").isEmpty() && !crac(req)) log.accept("say: --crac: not used, it takes Linux and a JDK with CRaC, such as Azul Zulu's `crac` build");
        boolean wantsHot = (!req.all("hot").isEmpty() || !req.all("crac").isEmpty() && crac(req)) && !whole && set.retries == 0 && set.every == 0 && set.forks == 1
            && !req.all("option").contains("main\told") && !req.all("option").contains("main\tng");
        Path possible = whole || set.retries != 0 || set.every != 0 || set.forks != 1 ? null : aotCache(req, plan(req, req.all("classpath"), notes(req), "full").command, environment(req), req.all("classpath"));
        Path cache = possible;
        if (!req.all("aot").isEmpty() && cache == null) log.accept("say: --aot-cache: not used, it takes a JDK 27 or later and a single ordinary test JVM");
        String unfit = cache == null ? null : Files.exists(Path.of(cache + ".no")) ? "the JVM could not make one for these libraries"
            : hidden(Files.exists(cache) ? Set.copyOf(Files.readAllLines(Path.of(cache + ".names"))) : Archives.names(req.all("classpath").stream().filter(c -> !own(c) && Files.exists(Path.of(c))).toList()),
                req.all("classpath").stream().filter(Tests::own).toList()) ? "the project has classes or files in a package of a library, which have to come first" : null;
        if (unfit != null) {
            log.accept("say: --aot-cache: not used, " + unfit);
            cache = null;
        }
        Covered cover = wantsHot || cache != null || reach == null || covering.isEmpty() ? null : new Covered(reach, record.resolveSibling(record.getFileName() + ".cover"));
        if (cover != null) {
            Set<String> kept = cover.kept(settled), others = new TreeSet<>(settled);
            others.removeAll(kept);
            reach.again(others);
            settled = kept;
        }
        Set<String> skip = settled;
        Affected.clear(reports, skip);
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
        for (String a : plan.command) {
            Matcher m = COVER.matcher(a);
            if (m.matches()) Files.deleteIfExists(Path.of(req.get("cwd")).resolve(m.group(2)));
        }
        List<String> options = req.all("option").stream().filter(o -> !Settings.mine(o)).toList();
        boolean filtered = !req.all("filter").isEmpty() || options.stream().anyMatch(o -> o.startsWith("name\t"));
        List<List<String>> shares = set.every == 0 && (set.forks == 1 || !req.all("filter").isEmpty() || cover != null || !covering.isEmpty() && (covering.size() > 1 || !COVER.matcher(covering.get(0)).matches()) || watched(plan)) ? List.of(List.of()) : shares(req.all("root"), skip, times, set, req.all("filter"));
        long from = System.nanoTime();
        Set<String> suspects = new TreeSet<>();
        Integer kept = null;
        if (wantsHot && !watched(plan) && !Host.locks(classpath)) {
            kept = hot(req, plan, html, contexts, skip, options, log, suspects);
            if (kept == null) {
                // What it wrote does not count.
                Affected.clear(reports, skip);
                if (!html.isEmpty()) JavaCompiler.deleteTree(Path.of(html));
                if (contexts != null) Files.write(contexts, new byte[0]);
            }
        }
        if (cache != null && !Files.exists(cache) && !watched(plan)) {
            kept = record(req, plan, cache, html, contexts, skip, options, log);
            if (kept == null) {
                Affected.clear(reports, skip);
                if (!html.isEmpty()) JavaCompiler.deleteTree(Path.of(html));
                if (contexts != null) Files.write(contexts, new byte[0]);
            }
        }
        if (cache != null && req.all("jvmarg").stream().anyMatch(a -> COVER.matcher(a).matches())) log.accept("say: --aot-cache: no coverage was taken");
        boolean stayed = kept != null;
        Spare first = stayed ? null : take(plan, classpath, known);
        // A JVM that was ready: what it takes says how long the tests are, and not how long a JVM takes to get going.
        boolean warm = first != null;
        if (!stayed && first == null) first = start(plan, true);
        Path list = stayed ? null : first.list;
        Path loaded = stayed ? null : first.loaded;
        Process p = stayed ? null : first.process;
        int code = stayed ? kept : 0;
        // Tests may end their JVM with the code that says some failed.
        boolean[] counted = {false};
        if (stayed) {
            counted[0] = code == 1;
        } else if (shares.size() == 1 && set.retries == 0) {
            Asked asked = cover == null ? null : () -> {
                reach.learn(contexts);
                Set<String> also = cover.missing(skip);
                skip.removeAll(also);
                reach.again(also);
                Affected.clear(reports, skip);
                return also;
            };
            code = talk(req, first, build, w -> {
                if (!html.isEmpty()) w.write("html\t" + html + "\n");
                if (contexts != null) w.write("contexts\t" + contexts + "\n");
                if (cover != null) w.write("ask\t" + cover.ask + "\nparts\t" + cover.folder + "\n");
                for (String c : skip) w.write("skip\t" + c.replace('/', '.') + "\n");
                for (String o : options) w.write(o + "\n");
            }, line -> { if (COUNTS.matcher(line).matches()) counted[0] = true; log.accept(line); }, cover, asked);
        } else {
            Consumer<String> uncounted = line -> { if (!COUNTS.matcher(line).matches()) synchronized (set) { log.accept(line); } };
            Path dir = Files.createTempDirectory("bloodle");
            List<Path> pages = new ArrayList<>(), found = new ArrayList<>();
            for (int i = 0; i < shares.size(); i++) { pages.add(dir.resolve(i + ".page")); found.add(dir.resolve(i + ".contexts")); }
            List<java.util.concurrent.FutureTask<Integer>> lanes = new ArrayList<>();
            var next = new java.util.concurrent.atomic.AtomicInteger();
            Set<Process> all = java.util.concurrent.ConcurrentHashMap.newKeySet();
            all.add(p);
            Spare ready = first;
            List<String> last = known;
            try {
                for (int lane = 0; lane < Math.min(set.forks, shares.size()); lane++) {
                    // Each takes the next share once it is done with one. There is only more than one for each with `forkEvery`.
                    var task = new java.util.concurrent.FutureTask<>(() -> {
                        int worst = 0, none = 0, had = 0;
                        for (int i; (i = next.getAndIncrement()) < shares.size(); had++) {
                            int n = i;
                            Spare s = i == 0 ? ready : null;
                            if (s == null) {
                                Plan more = plan.another(i + 1);
                                // With `forkEvery`, later JVMs have numbers that none waits under.
                                s = take(more, classpath, last);
                                if (s == null) s = start(more, false);
                            }
                            all.add(s.process);
                            int c = Math.abs(talk(req, s, build, w -> {
                                w.write("part\t" + pages.get(n) + "\n");
                                if (contexts != null) w.write("contexts\t" + found.get(n) + "\n");
                                if (shares.size() == 1) for (String x : skip) w.write("skip\t" + x.replace('/', '.') + "\n");
                                for (String x : shares.get(n)) w.write("only\t" + x + "\n");
                                // Tests that belong to no class run once.
                                if (n > 0) w.write("rest\tno\n");
                                for (String o : options) w.write(o + "\n");
                            }, uncounted));
                            if (c == 3) none++; else worst = Math.max(worst, c);
                        }
                        return worst == 0 && none == had ? 3 : worst;
                    });
                    lanes.add(task);
                    new Thread(task, "tests " + lane).start();
                }
                List<Integer> codes = new ArrayList<>();
                for (var t : lanes) codes.add(t.get());
                code = codes.stream().allMatch(c -> c == 3) ? 3 : codes.stream().filter(c -> c != 3).max(Comparator.naturalOrder()).get();
                List<Page.Suite> suites = Page.read(pages);
                List<String> failed = suites.stream().flatMap(s -> s.failed().stream()).toList();
                long failures = failed.size();
                for (int round = 1; code == 1 && round <= set.retries && (set.enough == 0 || failed.size() < set.enough); round++) {
                    // Some can't be named for another try. Gradle's plugin finds a way of its own.
                    if (failed.contains("")) return "retry";
                    // What the JVMs before still hold has to be free.
                    settle("");
                    Set<String> again = new LinkedHashSet<>(failed);
                    Path page = dir.resolve("again" + round);
                    Spare s = start(plan.another(shares.size() + round), false);
                    all.add(s.process);
                    code = Math.abs(talk(req, s, build, w -> {
                        w.write("part\t" + page + "\n");
                        for (String id : again) w.write("again\t" + id + "\n");
                        for (String o : options) if (o.startsWith("log\t")) w.write(o + "\n");
                    }, uncounted));
                    List<Page.Suite> more = Page.read(List.of(page));
                    // Gone, or skipped this time: the plugin has rules for that.
                    if (code == 3 || more.stream().anyMatch(x -> x.count("skipped") > 0)) return "retry";
                    failed = more.stream().flatMap(x -> x.failed().stream()).toList();
                    failures = failed.size();
                    pages.add(page);
                }
                if (pages.size() > shares.size()) {
                    // Every try is in the reports.
                    suites = Page.read(pages);
                    Page.xml(reports, suites);
                }
                counted[0] = failures > 0;
                if (!html.isEmpty()) Page.write(Path.of(html), suites);
                if (contexts != null) for (Path f : found) if (Files.exists(f)) Files.write(contexts, Files.readAllBytes(f), StandardOpenOption.APPEND);
                log.accept("tests: " + suites.stream().mapToLong(s -> s.count("passed") + s.count("failed") + s.count("skipped")).sum() + " run, " + failures + " failed, " + suites.stream().mapToLong(s -> s.count("skipped")).sum() + " skipped");
            } finally {
                next.set(shares.size());
                for (Process x : all) if (!CLOSING.containsKey(x)) x.destroyForcibly();
                JavaCompiler.deleteTree(dir);
            }
        }
        // Which classes share a JVM is not Gradle's choice here, and a test may depend on it. Those that failed have one to
        // themselves once more: if they pass there, Gradle has the last word.
        if (code == 1 && set.forks > 1 && set.retries == 0 && !filtered && passAlone(req, plan.another(shares.size() + 1), build, reports, options)) {
            if (loaded != null) Host.delete(loaded, p);
            return "retry";
        }
        if (list != null) {
            // The plan of the JVM that wrote the list: a spare's is the one it was started with.
            if (code == 0) Archives.later(list, first.plan.archive.to, plan.java, first.plan.archive.jars, p);
            else Host.delete(list, p);
        }
        if (!suspects.isEmpty() && code == 0) {
            // They pass alone: from now on they get a JVM of their own.
            Path dirtyFile = home.resolve("tests").resolve(Hash.of(req.get("cwd") + "\n" + req.get("reports")) + ".dirty");
            // First only their context is closed after each run. One that fails all the same gets a JVM of its own.
            Set<String> dirty = new TreeSet<>(Files.exists(dirtyFile) ? Files.readAllLines(dirtyFile) : List.of());
            for (String s : suspects) {
                if (dirty.remove(s)) dirty.add("!" + s);
                else if (!dirty.contains("!" + s)) dirty.add(s);
            }
            write(dirtyFile, List.copyOf(dirty));
        }
        if (code == 3 && (!filtered || set.lenient)) code = 0;
        double seconds = (System.nanoTime() - from) / 1e9;
        times.putAll(times(reports));
        // Only after a run of all of them is it known how much there is to do.
        if (req.all("filter").isEmpty()) times.put(ALL, 0.);
        if (!times.isEmpty()) write(clock, times.entrySet().stream().map(e -> e.getKey() + "\t" + e.getValue()).sorted().toList());
        if (reach != null) reach.record(record, reports, contexts);
        if (contexts != null) Files.deleteIfExists(contexts);
        if (cover != null) {
            Matcher m = COVER.matcher(covering.get(0));
            m.matches();
            boolean good = cover.finish(skip, first.cover, Path.of(req.get("cwd")).resolve(m.group(2)));
            if (!good || !cover.told()) Files.deleteIfExists(record);
            Files.deleteIfExists(first.cover);
            JavaCompiler.deleteTree(cover.folder);
            // Nothing is known of the last run any more: this time, all of them run.
            if (!good) { if (loaded != null) Host.delete(loaded, p); return run(req, log); }
        }
        if (!skip.isEmpty()) log.accept("--affected: " + skip.size() + (skip.size() == 1 ? " test class" : " test classes") + " not run again, as nothing they use has changed");
        // A suite that got long without the optimizing compiler keeps it from then on. A cold start, or an archive being made
        // beside the run, says nothing of that.
        boolean quick = pace.equals("quick") || pace.equals("guess-quick"), fair = !quick || warm && !Archives.busy();
        String next = pace.equals("slow") ? "slow" : seconds <= LONG || !fair ? "quick" : pace.equals("quick") ? "slow" : "full";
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
        if ((!stayed || Files.exists(home.resolve("tests").resolve(Hash.of(req.get("cwd") + "\n" + req.get("reports")) + ".dirty"))) && Files.exists(notes) && !Host.locks(classpath)) synchronized (SPARES) {
            Plan again = plan(req, classpath, notes, next);
            WANTED.put(again.key, again);
            // The JVMs beside the first one, told apart by their number.
            for (int i = 2; i <= Math.min(set.forks, shares.size()); i++) { Plan more = again.another(i); WANTED.put(more.key, more); }
        }
        if (code == 1 && set.ignore && counted[0]) {
            for (String l : List.of("", "There were failing tests. See the reports at: " + (html.isEmpty() ? reports : Path.of(html, "index.html")).toUri())) log.accept("say: " + l);
            return "ok";
        }
        return switch (code) { case 0 -> "ok"; case 3 -> "nomatch"; default -> "failed"; };
    }

    /** What a build says about its tests as a whole. The rest of the options is for each test JVM. */
    private record Settings(int forks, int every, boolean ignore, boolean lenient, int retries, int enough) {
        private static final Set<String> KINDS = Set.of("forks", "every", "ignore", "lenient", "retry", "main", "module");

        static boolean mine(String option) { return KINDS.contains(option.substring(0, option.indexOf('\t'))); }

        static Settings of(Request req) {
            Map<String, String> of = new HashMap<>();
            for (String o : req.all("option")) if (mine(o)) of.put(o.substring(0, o.indexOf('\t')), o.substring(o.indexOf('\t') + 1));
            String[] retry = of.getOrDefault("retry", "0 0").split(" ");
            // `--max-workers`.
            int most = Integer.parseInt(req.get("workers", "0"));
            int forks = Math.min(Integer.parseInt(of.getOrDefault("forks", "1")), Runtime.getRuntime().availableProcessors());
            return new Settings(most > 0 ? Math.min(forks, most) : forks, Integer.parseInt(of.getOrDefault("every", "0")), of.containsKey("ignore"), of.containsKey("lenient"),
                Integer.parseInt(retry[0]), Integer.parseInt(retry[1]));
        }
    }

    private static Path jars(Path notes) { return notes.resolveSibling(notes.getFileName() + ".jars"); }

    /** The names of a classpath's jars, without their versions. */
    private static List<String> parts(List<String> classpath) {
        return classpath.stream().filter(c -> c.endsWith(".jar")).map(c -> new File(c).getName().replaceFirst("-\\d.*", "")).distinct().toList();
    }

    /**
     * Gradle has just run these tests, so an edit may be next: gets a JVM ready. If they never ran here, it loads what the
     * tests with the most similar classpath needed, if any did. Names that don't exist here do no harm. Gradle's reports tell
     * whether the tests are short enough to do without the optimizing compiler from the first run on.
     */
    static String expect(Request req) throws IOException {
        List<String> classpath = req.all("classpath");
        if (Host.locks(classpath)) return "ok";
        Path notes = notes(req);
        if (!Files.exists(notes)) {
            List<String> known = similar(notes.getParent(), classpath);
            double tests = methods(Path.of(req.get("reports")));
            String guess = tests > 0 && tests < LONG ? "guess-quick" : "guess";
            if (known.isEmpty()) known.add(guess);
            else known.set(0, guess);
            write(notes, known);
        }
        String pace;
        try (BufferedReader r = Files.newBufferedReader(notes)) { pace = r.readLine(); }
        Plan plan = plan(req, classpath, notes, pace);
        synchronized (SPARES) { WANTED.put(plan.key, plan); }
        return "ok";
    }

    private static final Pattern CASE = Pattern.compile("<testcase [^>]*\\btime=\"([0-9.]+)\"");

    /** The seconds the test methods took, which leaves out what Spring's contexts take to start. */
    private static double methods(Path reports) throws IOException {
        double total = 0;
        if (!Files.isDirectory(reports)) return total;
        try (var all = Files.newDirectoryStream(reports, "TEST-*.xml")) {
            for (Path f : all) {
                try (BufferedReader r = Files.newBufferedReader(f)) {
                    for (String line; (line = r.readLine()) != null; ) {
                        Matcher m = CASE.matcher(line);
                        if (m.find()) total += Double.parseDouble(m.group(1));
                    }
                } catch (java.nio.charset.CharacterCodingException e) { /* another tool's */ }
            }
        }
        return total;
    }

    /** The notes of the tests with the classpath most like this one, or nothing. */
    private static List<String> similar(Path dir, List<String> classpath) throws IOException {
        Set<String> mine = new HashSet<>(parts(classpath));
        Path best = null;
        double most = .5;
        if (!Files.isDirectory(dir)) return new ArrayList<>();
        try (var all = Files.newDirectoryStream(dir, "*.jars")) {
            for (Path f : all) {
                List<String> other = Files.readAllLines(f);
                long both = other.stream().filter(mine::contains).count();
                double like = (double) both / (mine.size() + other.size() - both);
                if (like > most) { most = like; best = f; }
            }
        }
        if (best == null) return new ArrayList<>();
        String name = best.getFileName().toString();
        Path from = best.resolveSibling(name.substring(0, name.length() - 5));
        return Files.exists(from) ? new ArrayList<>(Files.readAllLines(from)) : new ArrayList<>();
    }

    /**
     * A build that will run these tests has begun: if no JVM that is ready fits them, one starts now, beside the compilers,
     * instead of once all is compiled. Only for tests that ran here before, and never at the risk of the build.
     */
    static String early(Request req) {
        List<String> classpath = req.all("classpath");
        Path notes = notes(req);
        // A jar of the build may be written again before the tests run, under the JVM.
        if (!Files.exists(notes) || Host.locks(classpath) || classpath.stream().anyMatch(c -> c.endsWith(".jar") && own(c)) || !room()) return "ok";
        try {
            String pace;
            try (BufferedReader r = Files.newBufferedReader(notes)) { pace = r.readLine(); }
            Plan plan = plan(req, classpath, notes, pace);
            if (spied(plan)) return "ok";
            synchronized (SPARES) {
                Spare old = SPARES.get(plan.key);
                if (old != null && old.process.isAlive()) return "ok";
                SPARES.values().removeIf(s -> { if (!s.plan.cwd.equals(plan.cwd)) return false; drop(s); return true; });
                SPARES.put(plan.key, start(plan, true));
                trim();
            }
        } catch (IOException | UncheckedIOException e) {
            // The compilers are at work in these folders. The tests start their JVM themselves then.
            System.err.println("spare: " + e);
        }
        return "ok";
    }

    /** Whether a JVM started beside the compilers takes nothing from them. */
    private static boolean room() {
        return Runtime.getRuntime().availableProcessors() >= 4 && Memory.available() >= 2L << 30;
    }

    private static void trim() {
        var it = SPARES.values().iterator();
        for (int extra = SPARES.size() - most; extra > 0; extra--) { drop(it.next()); it.remove(); }
    }

    private interface Talk { void to(Writer w) throws IOException; }

    private static final Pattern COUNTS = Pattern.compile("tests: (\\d+) run, (\\d+) failed, (\\d+) skipped");

    /** Has a JVM run tests, and returns its exit code. */
    private static boolean passAlone(Request req, Plan plan, String build, Path reports, List<String> options) throws IOException, InterruptedException {
        List<String> failed = new ArrayList<>();
        try (var files = Files.list(reports)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String n = f.getFileName().toString();
                if (n.startsWith("TEST-") && n.endsWith(".xml") && Files.readString(f).contains("<failure ")) failed.add(outermost(n.substring(5, n.length() - 4)));
            }
        }
        if (failed.isEmpty()) return false;
        Path dir = Files.createTempDirectory("bloodle");
        Files.createDirectories(dir.resolve("reports"));
        Spare s = start(plan, false);
        try {
            return talk(req, s, build, w -> {
                w.write("part\t" + dir.resolve("page") + "\n");
                w.write("reports\t" + dir.resolve("reports") + "\n");
                for (String c : failed) w.write("only\t" + c + "\n");
                w.write("rest\tno\n");
                for (String o : options) if (!o.startsWith("log\t")) w.write(o + "\n");
            }, line -> { }) == 0;
        } finally {
            s.process.destroyForcibly();
            JavaCompiler.deleteTree(dir);
        }
    }

    private static int talk(Request req, Spare s, String build, Talk more, Consumer<String> log) throws IOException, InterruptedException {
        return talk(req, s, build, more, log, null, null);
    }

    private interface Asked { Set<String> also() throws IOException; }

    /** With `cover`, the JVM asks before it ends which other test classes have to run too, and its coverage stays where it is. */
    private static int talk(Request req, Spare s, String build, Talk more, Consumer<String> log, Covered cover, Asked which) throws IOException, InterruptedException {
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
        int asked = 0;
        BufferedReader said = p.inputReader(Host.printed(req.get("java"), plan.command));
        for (String line; done == null && (line = said.readLine()) != null; ) {
            if (cover != null && line.endsWith(cover.ask)) {
                if (line.length() > cover.ask.length()) log.accept(line.substring(0, line.length() - cover.ask.length()));
                cover.answer(asked++, which.also());
                continue;
            }
            int at = line.indexOf(token);
            if (at >= 0) done = Integer.valueOf(line.substring(at + token.length()));
            String text = at < 0 ? line : line.substring(0, at);
            if (at != 0) log.accept(text.isEmpty() ? " " : text);
        }
        if (done != null && s.cover != null) written(s.cover, p);
        if (done == null) said.close(); else close(p, build, said);
        int code = done == null ? p.waitFor() : done;
        if (cover == null && s.cover != null && Files.exists(s.cover)) {
            for (String a : plan.command) {
                Matcher m = COVER.matcher(a);
                if (!m.matches()) continue;
                Path to = Path.of(req.get("cwd")).resolve(m.group(2));
                Files.createDirectories(to.getParent());
                // Such files may follow one another in one.
                synchronized (COVER) {
                    if (!Files.exists(to)) { Files.move(s.cover, to, StandardCopyOption.REPLACE_EXISTING); continue; }
                    try (OutputStream all = Files.newOutputStream(to, StandardOpenOption.APPEND)) { Files.copy(s.cover, all); }
                    Files.delete(s.cover);
                }
            }
        }
        return code;
    }

    private static final Pattern SUITE = Pattern.compile("<testsuite name=\"([^\"]*)\".* time=\"([0-9.]+)\"");

    /** Among the times: every class has run. */
    private static final String ALL = "*";

    private static Map<String, Double> clock(Path file) throws IOException {
        Map<String, Double> times = new HashMap<>();
        if (Files.exists(file)) for (String l : Files.readAllLines(file)) { int at = l.indexOf('\t'); times.put(l.substring(0, at), Double.valueOf(l.substring(at + 1))); }
        return times;
    }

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

    /** Whether `--tests` may pick something in a class: only one that names another for certain leaves it out. */
    private static boolean may(String filter, String name) {
        return filter.contains("*") || ("." + filter + ".").contains("." + name.substring(name.lastIndexOf('.') + 1) + ".") || filter.contains("$");
    }

    /** Test classes for each JVM, so that all take about as long. Not more JVMs than are worth starting, unless the build says how many classes each may have. */
    private static List<List<String>> shares(List<String> roots, Set<String> settled, Map<String, Double> times, Settings set, List<String> filters) throws IOException {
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
        if (!filters.isEmpty()) names.removeIf(n -> filters.stream().noneMatch(f -> may(f, n)));
        double total = names.stream().mapToDouble(n -> times.getOrDefault(n, 0.)).sum();
        int count = set.every > 0 ? (names.size() + set.every - 1) / set.every : Math.min(!times.containsKey(ALL) ? set.forks : Math.min(set.forks, 1 + (int) (total / WORTH)), names.size());
        if (count < 2) return List.of(List.of());
        // One not seen before, or that has no tests, goes where there is room.
        List<String> order = new ArrayList<>(names);
        order.sort(Comparator.comparing((String n) -> -times.getOrDefault(n, 0.)));
        double[] load = new double[count];
        List<List<String>> shares = new ArrayList<>();
        for (int i = 0; i < count; i++) shares.add(new ArrayList<>());
        for (String n : order) {
            int to = -1;
            for (int i = 0; i < count; i++) if ((set.every == 0 || shares.get(i).size() < set.every) && (to < 0 || load[i] < load[to])) to = i;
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

    private static Plan plan(Request req, List<String> classpath, Path notes, String pace) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(req.get("java"), "bin", "java").toString());
        if (pace.equals("quick") || pace.equals("guess-quick")) cmd.add("-XX:TieredStopAtLevel=1");
        cmd.add(WORKER + 1);
        // Each time class data outgrows a threshold that starts at 21 MB, the whole heap is marked: Spring passes it many times. A project's own value wins.
        cmd.add("-XX:MetaspaceSize=256m");
        cmd.addAll(narrowed(req.all("jvmarg"), classpath));
        List<String> plain = classpath;
        if (req.all("option").contains("module\t+")) {
            // As Gradle does for tests that are a module.
            List<String> modules = classpath.stream().filter(JavaCompiler::isModule).toList();
            plain = classpath.stream().filter(c -> !modules.contains(c)).toList();
            cmd.addAll(List.of("--module-path", String.join(File.pathSeparator, modules), "--add-modules", "ALL-MODULE-PATH"));
        }
        cmd.addAll(List.of("-cp", String.join(File.pathSeparator, plain), req.all("option").contains("main\told") ? "bloodle.junit.Old" : req.all("option").contains("main\tng") ? "bloodle.junit.Ng" : "bloodle.junit.TestMain", notes.toString()));
        Map<String, String> env = environment(req);
        // The archive is not part of the key: a JVM that is ready without one is still the quickest.
        StringBuilder key = new StringBuilder(String.join("\n", cmd)).append('\n').append(req.get("cwd"));
        env.forEach((k, v) -> { if (!SHELL.contains(k)) key.append('\n').append(k).append('=').append(v); });
        for (String c : classpath) if (c.endsWith(".jar")) { File f = new File(c); key.append('\n').append(f.length()).append(' ').append(f.lastModified()); }
        Archive archive = null;
        List<String> jars = classpath.stream().filter(c -> c.endsWith(".jar")).toList();
        Path to = archivable(req, cmd, env, jars);
        if (to != null && Files.exists(to)) {
            List<String> folders = classpath.stream().filter(c -> !c.endsWith(".jar")).toList();
            if (!hidden(Path.of(to + ".names"), folders)) {
                // A JVM only takes the archive if its jars come first, as none of the folders before them had anything of theirs.
                List<String> order = new ArrayList<>(jars);
                order.addAll(folders);
                cmd.set(cmd.indexOf("-cp") + 1, String.join(File.pathSeparator, order));
                cmd.addAll(1, List.of("-XX:SharedArchiveFile=" + to, "-Xlog:cds=off"));
                to.toFile().setLastModified(System.currentTimeMillis());
            }
        } else if (to != null && !Files.exists(Path.of(to + ".no"))) {
            archive = new Archive(to, jars);
        }
        Path cache = aotCache(req, cmd, env, classpath);
        if (cache != null && Files.exists(cache) && !hidden(Path.of(cache + ".names"), classpath.stream().filter(Tests::own).toList())) {
            cmd = withCache(cmd, classpath, false, "-XX:AOTCache=" + cache);
            cache.toFile().setLastModified(System.currentTimeMillis());
            archive = null;
            key.append('\n').append(cache);
        }
        return new Plan(req.get("java"), cmd, new File(req.get("cwd")), env, notes, Hash.of(key.toString()), Host.level(req.get("java")) >= 9 && (pace.startsWith("guess") || !Files.exists(notes)), archive);
    }

    /** Where the class archive for a test JVM is, or null if it is better without one. */
    private static Path archivable(Request req, List<String> command, Map<String, String> env, List<String> jars) throws IOException {
        if (jars.isEmpty() || Host.level(req.get("java")) < 17 || env.containsKey("JAVA_TOOL_OPTIONS") || env.containsKey("JDK_JAVA_OPTIONS")) return null;
        for (String a : command) {
            // JaCoCo's, once `narrowed` has told it to leave the libraries alone.
            if (COVER.matcher(a).matches() && !req.all("jvmarg").contains(a)) continue;
            if ((a.startsWith("-javaagent") && !QUIET_AGENT.matcher(a).matches()) || a.startsWith("-agent") || a.startsWith("-Xrun") || a.startsWith("-Xdebug") || a.startsWith("@")
                || a.startsWith("-Xshare") || a.contains("SharedArchive") || a.startsWith("-Xbootclasspath") || a.startsWith("--patch-module") || a.startsWith("--module") || a.startsWith("--add-modules")) return null;
        }
        // A JDK updated where it was would refuse the old archive.
        StringBuilder key = new StringBuilder("tests 1 ").append(req.get("java")).append(' ').append(new File(req.get("java"), "release").lastModified());
        for (String j : jars) { File f = new File(j); key.append('\n').append(j).append(' ').append(f.length()).append(' ').append(f.lastModified()); }
        return home.resolve("archives").resolve(Hash.of(key.toString()) + ".jsa");
    }

    /** What changes with the project, as opposed to a library. */
    private static boolean own(String entry) {
        return !entry.endsWith(".jar") || entry.replace('\\', '/').contains("/build/libs/");
    }

    /**
     * With `--aot-cache`: where the AOT cache of this run's libraries is, or null if it can't have one. JDK 24 to 26 refused
     * to make one for tests with Mockito.
     */
    private static Path aotCache(Request req, List<String> command, Map<String, String> env, List<String> classpath) throws IOException {
        if (req.all("aot").isEmpty() || !req.all("hot").isEmpty() || !req.all("crac").isEmpty() || Host.level(req.get("java")) < 27 || command.contains("--module-path")
            || req.all("option").contains("main\told") || req.all("option").contains("main\tng")) return null;
        List<String> flags = command.subList(1, command.indexOf("-cp")).stream()
            .filter(a -> !COVER.matcher(a).matches() && !a.startsWith("-XX:SharedArchiveFile=") && !a.startsWith("-XX:AOT") && !a.startsWith("-Xlog:")).toList();
        Path to = archivable(req, flags, env, classpath.stream().filter(c -> !own(c)).toList());
        return to == null ? null : to.resolveSibling(Hash.of(to.getFileName() + "\n" + String.join("\n", flags)) + ".aot");
    }

    /** The libraries first, then the project's own unless it is to be loaded apart. No coverage: its agent rewrites classes. */
    private static List<String> withCache(List<String> command, List<String> classpath, boolean apart, String... flags) {
        List<String> cmd = new ArrayList<>(command);
        cmd.removeIf(a -> COVER.matcher(a).matches() || a.startsWith("-XX:SharedArchiveFile=") || a.startsWith("-Xlog:cds") || a.startsWith("-XX:AOT"));
        int at = cmd.indexOf("-cp") + 1;
        List<String> entries = Arrays.asList(cmd.get(at).split(Pattern.quote(File.pathSeparator)));
        List<String> order = new ArrayList<>(entries.stream().filter(c -> !classpath.contains(c) || !own(c)).toList());
        if (!apart) order.addAll(entries.stream().filter(c -> classpath.contains(c) && own(c)).toList());
        cmd.set(at, String.join(File.pathSeparator, order));
        cmd.addAll(1, List.of(flags));
        cmd.addAll(1, List.of("-Xlog:cds=off", "-Xlog:aot=off"));
        return cmd;
    }

    /**
     * The first run with `--aot-cache` for some libraries: the project is loaded apart while the JVM records, and the cache is
     * made once that JVM is gone. Null if the run has to be done as usual, which a failure also asks for.
     */
    private static Integer record(Request req, Plan plan, Path cache, String html, Path contexts, Set<String> skip, List<String> options, Consumer<String> log)
            throws IOException, InterruptedException {
        List<String> classpath = req.all("classpath");
        Files.createDirectories(cache.getParent());
        Path config = Files.createTempFile(cache.getParent(), "", ".aotconf");
        List<String> command = withCache(plan.command, classpath, true, "-XX:AOTMode=record", "-XX:AOTConfiguration=" + config);
        String cp = command.get(command.indexOf("-cp") + 1);
        Spare s = start(new Plan(plan.java, command, plan.cwd, plan.env, plan.notes, plan.key, false, null), false);
        List<String> heard = new ArrayList<>();
        int code = talk(req, s, req.get("build", ""), w -> {
            if (!html.isEmpty()) w.write("html\t" + html + "\n");
            if (contexts != null) w.write("contexts\t" + contexts + "\n");
            for (String c : classpath) if (own(c) && Files.exists(Path.of(c))) w.write("own\t" + c + "\n");
            for (String c : skip) w.write("skip\t" + c.replace('/', '.') + "\n");
            for (String o : options) w.write(o + "\n");
        }, line -> { synchronized (heard) { heard.add(line); } });
        Archives.aotLater(s.process, config, cache, plan.java, List.of(cp.split(Pattern.quote(File.pathSeparator))));
        if (code != 0) {
            log.accept("say: --aot-cache: a test failed while the cache was recorded; running again as usual");
            return null;
        }
        heard.forEach(log);
        return code;
    }

    /** Whether a folder has a file a jar also has, or a class in a package of a jar: then their order matters. */
    private static boolean hidden(Path names, List<String> folders) throws IOException {
        return !Files.exists(names) || hidden(new HashSet<>(Files.readAllLines(names)), folders);
    }

    private static boolean hidden(Set<String> known, List<String> folders) throws IOException {
        for (String folder : folders) {
            Path dir = Path.of(folder);
            if (folder.endsWith(".jar") && Files.exists(dir)) {
                for (String n : Archives.names(List.of(folder))) if (!n.endsWith("/") && !n.startsWith("META-INF/") && known.contains(n)) return true;
                continue;
            }
            if (!Files.isDirectory(dir)) continue;
            try (var walk = Files.walk(dir)) {
                for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    String n = dir.relativize(f).toString().replace(File.separatorChar, '/');
                    if (known.contains(n) || (n.endsWith(".class") && known.contains(n.substring(0, n.lastIndexOf('/') + 1)))) return true;
                }
            }
        }
        return false;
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

    /** `record`: this JVM may be the one that notes the classes for the archive. */
    private static Spare start(Plan plan, boolean record) throws IOException {
        Path cover = null, loaded = null, list = null;
        List<String> cmd = new ArrayList<>(plan.command);
        // Not one list more while an archive is being made of another.
        if (record && plan.archive != null && !Archives.making(plan.archive.to)) {
            Files.createDirectories(plan.archive.to.getParent());
            list = Files.createTempFile(plan.archive.to.getParent(), "", ".list");
            cmd.add(1, "-XX:DumpLoadedClassList=" + list);
        }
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
        return new Spare(plan, b.start(), cover, loaded, list);
    }

    private static void drop(Spare s) {
        s.process.destroyForcibly();
        for (Path f : new Path[] {s.cover, s.loaded, s.list})
            if (f != null) s.process.onExit().thenRun(() -> { try { Files.deleteIfExists(f); } catch (IOException e) { /* a stray file */ } });
    }

    private static Spare take(Plan plan, List<String> classpath, List<String> known) throws IOException {
        Spare s;
        synchronized (SPARES) { s = SPARES.remove(plan.key); }
        if (s == null || !s.process.isAlive()) return null;
        // Its jars come first, and a folder now has something of theirs.
        if (s.plan.shared() && !plan.shared()) {
            drop(s);
            return null;
        }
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
        if (!sound(s)) { drop(s); return null; }
        return s;
    }

    /** Whether it finds its class path as it is now: it may have started while a folder of it was being written again. */
    private static boolean sound(Spare s) throws IOException {
        Path answer = Files.createTempFile("bloodle", ".probe");
        try {
            try {
                s.process.getOutputStream().write(("probe\t" + answer + "\n").getBytes(StandardCharsets.UTF_8));
                s.process.getOutputStream().flush();
            } catch (IOException gone) {
                return false;
            }
            // It may still be starting.
            for (long until = System.nanoTime() + 20_000_000_000L; s.process.isAlive() && System.nanoTime() < until; ) {
                String said = Files.readString(answer);
                if (said.endsWith("\n")) return said.equals("ok\n");
                try { Thread.sleep(1); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            return false;
        } finally {
            Files.deleteIfExists(answer);
        }
    }

    /** Called when no build is running, so that spares never slow one down. */
    static void refill() {
        synchronized (SPARES) {
            // Only the last ones asked for: starting others just to stop them helps nobody. A build with no tests leaves them.
            var plans = WANTED.values().stream().filter(p -> !spied(p)).toList();
            WANTED.clear();
            if (plans.isEmpty()) return;
            most = Math.min(plans.size(), fitting(SPARES.size()));
            plans = plans.subList(plans.size() - most, plans.size());
            // Another classpath or setting for the same module: the older spare is no use any more.
            Set<String> keys = new HashSet<>();
            Set<File> modules = new HashSet<>();
            for (Plan plan : plans) { keys.add(plan.key); modules.add(plan.cwd); }
            SPARES.values().removeIf(s -> { if (keys.contains(s.plan.key) || !modules.contains(s.plan.cwd)) return false; drop(s); return true; });
            for (Plan plan : plans) {
                Spare old = SPARES.remove(plan.key);
                if (old != null && old.process.isAlive()) { SPARES.put(plan.key, old); continue; }
                try { SPARES.put(plan.key, start(plan, plan.first())); } catch (IOException e) { System.err.println("spare: " + e); }
            }
            trim();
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
