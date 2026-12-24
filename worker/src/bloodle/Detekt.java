package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * The project's own detekt, started the way its Gradle plugin starts it: all files, the same options, so the same
 * reports. A clean result counts, and too many findings; for anything else the real task runs and says what it has to say.
 */
final class Detekt {
    private static final Set<List<String>> TOOLS = new HashSet<>();

    static String run(Request req, Consumer<String> log) throws Exception {
        if (!req.all("warm").isEmpty()) {
            Path to = Files.createTempDirectory("bloodle-detekt");
            Files.writeString(to.resolve("A.kt"), "package a\n\nclass A {\n    fun f(x: Int): Int = x\n}\n");
            Worker.aside(() -> {
                try { look(req.all("tool"), List.of("--input", to.toString()), l -> { }); JavaCompiler.deleteTree(to); } catch (Exception | LinkageError e) { /* only a head start */ }
            });
            return "ok";
        }
        List<Coverage.Tree> trees = new ArrayList<>();
        List<String> args = new ArrayList<>();
        for (String s : req.all("set")) {
            if (s.startsWith("root=")) trees.add(new Coverage.Tree(new File(s.substring(5)), new ArrayList<>(), new ArrayList<>()));
            else if (s.startsWith("in=")) trees.get(trees.size() - 1).in().add(s.substring(3));
            else if (s.startsWith("out=")) trees.get(trees.size() - 1).out().add(s.substring(4));
            else args.add(s.substring(4));
        }
        Set<String> files = new LinkedHashSet<>();
        for (Coverage.Tree t : trees) for (File f : t.files()) files.add(f.getPath());
        if (files.isEmpty()) return "failed";
        args.addAll(0, List.of("--input", String.join(",", files)));
        return look(req.all("tool"), args, log);
    }

    private static String look(List<String> jars, List<String> args, Consumer<String> log) throws Exception {
        synchronized (TOOLS) { TOOLS.add(jars); }
        ClassLoader tool = Ksp.loader(jars, null);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        var said = new ByteArrayOutputStream();
        try (var out = new PrintStream(said, true, StandardCharsets.UTF_8)) {
            thread.setContextClassLoader(tool);
            Object runner = tool.loadClass("io.gitlab.arturbosch.detekt.cli.Main").getMethod("buildRunner", String[].class, PrintStream.class, PrintStream.class).invoke(null, args.toArray(String[]::new), out, out);
            runner.getClass().getMethod("execute").invoke(runner);
        } catch (java.lang.reflect.InvocationTargetException e) {
            // Faults come as an exception too. By then the reports are written.
            Throwable why = e.getCause();
            if (why == null || !TOO_MANY.contains(why.getClass().getName())) return "failed";
            tell(said, log);
            log.accept("e: " + why.getMessage());
            return "faults";
        } finally {
            thread.setContextClassLoader(before);
        }
        // Findings within the allowed number, for one.
        tell(said, log);
        return "ok";
    }

    private static final Set<String> TOO_MANY = Set.of("io.github.detekt.tooling.api.MaxIssuesReached");

    private static void tell(ByteArrayOutputStream said, Consumer<String> log) {
        for (String l : said.toString(StandardCharsets.UTF_8).lines().toList()) if (!l.isBlank()) log.accept("w: " + l);
    }

    /** Nobody has built for a while: it holds a Kotlin compiler of its own. */
    static void rest() {
        synchronized (TOOLS) { TOOLS.forEach(Ksp::forget); TOOLS.clear(); }
    }
}
