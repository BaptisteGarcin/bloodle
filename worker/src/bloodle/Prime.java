package bloodle;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gradle's Kotlin compiler leaves no caches bloodle can read, so the first edit of a module would compile all of it.
 * After a build Gradle did, each module is compiled again while nobody builds, in a folder of its own in bloodle's home:
 * in the project, its copies of sources would be found by whatever looks through the build folder. The caches are
 * put in place only if the classes are byte for byte those Gradle wrote, no source changed and no build compiled the
 * module meanwhile. Otherwise the first edit compiles the module in full.
 */
final class Prime {
    /** The latest module asked for, by its cache. A compile by a build takes it out. */
    private static final Map<String, Job> WAITING = new LinkedHashMap<>();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static Path work;

    private record Job(Request req, Path root, Path cache, Path out, List<Path> sources, List<Path> javaRoots, Map<Path, String> marks) {}

    static boolean running() { return RUNNING.get(); }

    /** Where to compile. A folder is named after the worker that writes in it. */
    static void home(Path home) {
        work = home.resolve("prime");
        // Left by a worker that is gone.
        try (var left = Files.list(work)) {
            for (Path p : (Iterable<Path>) left::iterator) {
                String pid = p.getFileName().toString().split("-")[0];
                if (ProcessHandle.of(Long.parseLong(pid)).isEmpty()) JavaCompiler.deleteTree(p);
            }
        } catch (IOException | RuntimeException e) { /* only takes room */ }
    }

    /** A build compiles this module itself: nothing made here may take the place of its caches. */
    static synchronized void claim(Request req) {
        if (!req.all("cache").isEmpty()) WAITING.remove(req.get("cache"));
    }

    /** Takes the module in, or says no: it is one whose caches bloodle would not use, or could not be moved. */
    static boolean later(Request req) {
        // kc leaves no caches, woven classes differ, and these two always compile in full.
        if (!req.get("kc", "").isEmpty() || req.get("modular", "").equals("true") || Weave.wanted(req)) return false;
        for (String o : req.all("option")) if (o.startsWith("-Xfragment-sources=")) return false;
        try {
            Path root = Path.of(req.get("root")), cache = Path.of(req.get("cache")), out = Path.of(req.get("out"));
            List<Path> sources = req.all("source").stream().map(Path::of).toList();
            List<Path> javaRoots = new ArrayList<>();
            for (String o : req.all("option"))
                if (o.startsWith("-Xjava-source-roots="))
                    for (String r : o.substring(o.indexOf('=') + 1).split(",")) javaRoots.add(Path.of(r));
            for (List<Path> under : List.of(List.of(cache, out), sources, javaRoots))
                for (Path p : under) if (!p.startsWith(root) || !p.equals(p.normalize())) return false;
            Job job = new Job(req, root, cache, out, sources, javaRoots, marks(sources, javaRoots));
            synchronized (Prime.class) {
                WAITING.put(req.get("cache"), job);
                if (RUNNING.compareAndSet(false, true)) {
                    Thread t = new Thread(Prime::work, "prime");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    t.start();
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void work() {
        while (true) {
            // Builds come first.
            while (Worker.building()) {
                try { Thread.sleep(100); } catch (InterruptedException e) { RUNNING.set(false); return; }
            }
            Job job;
            synchronized (Prime.class) {
                var next = WAITING.values().iterator();
                if (!next.hasNext()) { RUNNING.set(false); break; }
                job = next.next();
            }
            try {
                compile(job);
            } catch (Exception | LinkageError e) {
                System.err.println("prime: " + e);
            }
            synchronized (Prime.class) { WAITING.remove(job.req.get("cache"), job); }
        }
        Worker.used();
    }

    private static void compile(Job job) throws IOException {
        Path shadow = work.resolve(ProcessHandle.current().pid() + "-" + Hash.of(job.cache.toString()));
        try {
            JavaCompiler.deleteTree(shadow);
            // The same layout under another root: the caches name files by their place under it.
            Path root = shadow.resolve("root");
            List<String> sources = new ArrayList<>();
            for (Path s : job.sources) sources.add(copy(s, job, root).toString());
            List<String> javaRoots = new ArrayList<>();
            for (Path r : job.javaRoots) {
                for (Path f : javaFiles(r)) copy(f, job, root);
                javaRoots.add(shadow(r, job, root).toString());
            }
            Path out = shadow(job.out, job, root), cache = shadow(job.cache, job, root);
            Files.createDirectories(out);
            List<String> options = new ArrayList<>(job.req.all("option"));
            options.set(options.indexOf("-d") + 1, out.toString());
            options.replaceAll(o -> o.startsWith("-Xjava-source-roots=") ? "-Xjava-source-roots=" + String.join(",", javaRoots) : o);
            String result = Worker.kotlin(job.req, l -> { }, "kotlinc", Map.of("source", sources, "option", options,
                "out", List.of(out.toString()), "cache", List.of(cache.toString()), "root", List.of(root.toString()),
                "changed", List.of(), "removed", List.of(), "full", List.of("true")));
            if (!result.equals("ok")) return;
            synchronized (Prime.class) {
                // Nobody compiled it since, nothing moved, and these are the classes Gradle made.
                if (WAITING.get(job.req.get("cache")) != job || Files.exists(job.cache)) return;
                if (!job.marks.equals(marks(job.sources, job.javaRoots)) || !same(out, job.out)) return;
                install(cache, job.cache);
            }
        } finally {
            try { JavaCompiler.deleteTree(shadow); } catch (IOException e) { /* the next one clears it */ }
        }
    }

    /** Home may be on another disk: copied beside its place, then renamed into it at once. */
    private static void install(Path made, Path cache) throws IOException {
        Path beside = cache.resolveSibling(cache.getFileName() + ".new");
        JavaCompiler.deleteTree(beside);
        Files.createDirectories(beside.getParent());
        try (var walk = Files.walk(made)) {
            for (Path p : (Iterable<Path>) walk::iterator)
                Files.copy(p, beside.resolve(made.relativize(p)), StandardCopyOption.COPY_ATTRIBUTES);
        }
        Files.move(beside, cache, StandardCopyOption.ATOMIC_MOVE);
    }

    private static Path shadow(Path real, Job job, Path root) { return root.resolve(job.root.relativize(real)); }

    private static Path copy(Path file, Job job, Path root) throws IOException {
        Path to = shadow(file, job, root);
        Files.createDirectories(to.getParent());
        Files.copy(file, to, StandardCopyOption.REPLACE_EXISTING);
        return to;
    }

    private static List<Path> javaFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (var walk = Files.walk(dir)) {
            return walk.filter(f -> f.toString().endsWith(".java") && Files.isRegularFile(f)).toList();
        }
    }

    private static Map<Path, String> marks(List<Path> sources, List<Path> javaRoots) throws IOException {
        List<Path> all = new ArrayList<>(sources);
        for (Path r : javaRoots) all.addAll(javaFiles(r));
        Map<Path, String> marks = new HashMap<>();
        for (Path f : all) {
            var a = Files.readAttributes(f, BasicFileAttributes.class);
            marks.put(f, a.size() + " " + a.lastModifiedTime().toInstant());
        }
        return marks;
    }

    private static List<Path> files(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).map(dir::relativize).sorted().toList();
        }
    }

    private static boolean same(Path made, Path theirs) throws IOException {
        if (!Files.isDirectory(theirs)) return false;
        List<Path> names = files(made);
        if (!names.equals(files(theirs))) return false;
        for (Path n : names) if (Files.mismatch(made.resolve(n), theirs.resolve(n)) != -1) return false;
        return true;
    }
}
