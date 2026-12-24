package bloodle;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * A first look at edited files with the project's own ktlint, called the way its Gradle plugin calls it. Only "nothing
 * to report" counts: for a fault, or anything unexpected, the real task runs and says what it has to say.
 */
final class Ktlint {
    private static final String PLUGIN = "org.jlleitschuh.gradle.ktlint.worker.";
    private record Engine(ClassLoader tool, Object it) {}
    private static final Map<String, Engine> ENGINES = new ConcurrentHashMap<>();

    /** Left alone, its logging library writes down every step. */
    private static void hush(ClassLoader tool) {
        try {
            Object root = tool.loadClass("org.slf4j.LoggerFactory").getMethod("getLogger", String.class).invoke(null, "ROOT");
            Class<?> level = tool.loadClass("ch.qos.logback.classic.Level");
            root.getClass().getMethod("setLevel", level).invoke(root, level.getField("ERROR").get(null));
        } catch (ReflectiveOperationException | LinkageError e) {
            // Another library, or none.
        }
    }

    /** After a build Gradle did: loads ktlint and has it read one file, so that the first edit meets a warm one. */
    private static String warm(Request req) {
        Worker.aside(() -> { try { look(req); } catch (Exception | LinkageError e) { /* only a head start */ } });
        return "ok";
    }

    static String run(Request req, Consumer<String> log) throws Exception {
        if (!req.all("warm").isEmpty()) return warm(req);
        // What the plugin found last time, as serialized Java objects. A fault anywhere names its class.
        for (String f : req.all("found")) {
            byte[] found = Files.readAllBytes(Path.of(f));
            if (found.length < 4 || found[0] != (byte) 0xAC || found[1] != (byte) 0xED) return "failed";
            if (new String(found, StandardCharsets.ISO_8859_1).contains("SerializableLintError")) return "failed";
        }
        return look(req) ? "ok" : "failed";
    }

    /** Whether ktlint has nothing to say. */
    private static boolean look(Request req) throws Exception {
        ClassLoader tool = Ksp.loader(req.all("tool"), null);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            // Rule sets are looked up through it.
            thread.setContextClassLoader(tool);
            Map<String, String> config = new LinkedHashMap<>();
            for (String s : req.all("set")) { int e = s.indexOf('='); config.put(s.substring(0, e), s.substring(e + 1)); }
            // Rules of the same build come in a new jar with each edit.
            Object engine = ENGINES.compute(req.all("tool") + "\n" + config, (k, had) -> {
                if (had != null && had.tool == tool) return had;
                hush(tool);
                try {
                    Object factory = tool.loadClass(PLUGIN + "KtLintInvocation100").getField("Factory").get(null);
                    return new Engine(tool, factory.getClass().getMethod("initialize", Map.class).invoke(factory, config));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }).it;
            Method lint = engine.getClass().getMethod("invokeLint", File.class);
            synchronized (engine) {
                // It remembers every .editorconfig it has read.
                engine.getClass().getMethod("trimMemory").invoke(engine);
                for (File f : req.files("source")) {
                    Object result = lint.invoke(engine, f);
                    if (!((List<?>) result.getClass().getMethod("getLintErrors").invoke(result)).isEmpty()) return false;
                }
            }
            return true;
        } finally {
            thread.setContextClassLoader(before);
        }
    }
}
