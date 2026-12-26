package bloodle;

import java.io.*;
import java.lang.reflect.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Runs KSP 2 in this JVM. Everything goes through reflection: each project brings its own version. */
final class Ksp {
    private record Loaded(String stamp, ClassLoader loader) {}
    private static final Map<String, Loaded> LOADERS = new HashMap<>();
    private static final String API = "com.google.devtools.ksp.processing.";

    /** A processor of the same build gets a new jar with each edit: the classes of the one before are let go. */
    static synchronized ClassLoader loader(List<String> jars, ClassLoader parent) {
        String owner = parent == null ? "" : System.identityHashCode(parent) + "\n", paths = owner + String.join("\n", jars);
        StringBuilder stamp = new StringBuilder();
        for (String j : jars) { File f = new File(j); stamp.append(f.length()).append(' ').append(f.lastModified()).append('\n'); }
        Loaded had = LOADERS.get(paths);
        if (had != null && had.stamp.contentEquals(stamp)) return had.loader;
        URL[] urls = jars.stream().map(j -> { try { return Path.of(Host.held(j)).toUri().toURL(); } catch (IOException e) { throw new UncheckedIOException(e); } }).toArray(URL[]::new);
        ClassLoader made = new URLClassLoader(urls, parent == null ? ClassLoader.getPlatformClassLoader() : parent);
        LOADERS.put(paths, new Loaded(stamp.toString(), made));
        return made;
    }

    /** Lets go of a tool no longer used. */
    static synchronized void forget(List<String> jars) { LOADERS.remove(String.join("\n", jars)); }

    static String run(Request req, Consumer<String> log) throws Exception { return run(req, log, null); }

    private static final Set<List<String>> USED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** After a build Gradle did: reads the sources for nothing, without the project's processors, so that the next run is fast. */
    static void warm(Request req) {
        if (USED.contains(req.all("tool"))) return;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("bloodle-ksp");
            run(req, l -> { }, dir);
        } catch (Exception | LinkageError e) {
            // Only a head start.
        } finally {
            try { if (dir != null) JavaCompiler.deleteTree(dir); } catch (IOException e) { /* a temporary folder */ }
        }
    }

    /** A processor that looks for an annotation nobody uses. */
    private static Object idle(ClassLoader tool) throws ReflectiveOperationException {
        Class<?> provider = tool.loadClass(API + "SymbolProcessorProvider"), processor = tool.loadClass(API + "SymbolProcessor"), resolver = tool.loadClass(API + "Resolver");
        Method find = resolver.getMethod("getSymbolsWithAnnotation", String.class, boolean.class);
        Object it = Proxy.newProxyInstance(tool, new Class<?>[] {processor}, (proxy, m, args) -> {
            if (!m.getName().equals("process")) return null;
            Object found = find.invoke(args[0], "bloodle.Nothing", false);
            Iterator<?> i = (Iterator<?>) tool.loadClass("kotlin.sequences.Sequence").getMethod("iterator").invoke(found);
            while (i.hasNext()) i.next();
            return List.of();
        });
        return Proxy.newProxyInstance(tool, new Class<?>[] {provider}, (proxy, m, args) -> m.getName().equals("create") ? it : null);
    }

    /** `aside`: a folder to write to instead of the project's, for a run without its processors. */
    private static String run(Request req, Consumer<String> log, Path aside) throws Exception {
        USED.add(req.all("tool"));
        ClassLoader tool = loader(req.all("tool"), null), processors = loader(req.all("processor"), tool);
        Class<?> builderType = tool.loadClass(API + "KSPJvmConfig$Builder");
        Object builder = builderType.getConstructor().newInstance();
        Map<String, List<String>> given = new LinkedHashMap<>();
        for (String s : req.all("set")) { int t = s.indexOf('='); given.computeIfAbsent(s.substring(0, t), k -> new ArrayList<>()).add(s.substring(t + 1)); }
        // KSP keeps the jars it reads open: on Windows those of this build have to be copies.
        given.put("libraries", req.all("library").stream().map(Host::held).toList());
        if (aside != null) given.replaceAll((k, v) -> k.endsWith("OutputDir") || k.equals("outputBaseDir") || k.equals("cachesDir") ? List.of(aside.resolve(k).toString()) : v);
        for (Method m : builderType.getMethods()) {
            if (!m.getName().startsWith("set") || m.getParameterCount() != 1) continue;
            String name = Character.toLowerCase(m.getName().charAt(3)) + m.getName().substring(4);
            List<String> v = given.get(name);
            Class<?> type = m.getParameterTypes()[0];
            if (type == Map.class) {
                Map<String, String> options = new LinkedHashMap<>();
                if (v != null) for (String o : v) { int e = o.indexOf('='); options.put(e < 0 ? o : o.substring(0, e), e < 0 ? "" : o.substring(e + 1)); }
                m.invoke(builder, options);
            } else if (type == List.class) {
                // Lists of class names stay empty: they only serve incremental runs.
                boolean names = name.equals("changedClasses");
                m.invoke(builder, v == null || names ? List.of() : v.stream().map(File::new).toList());
            } else if (v != null) {
                m.invoke(builder, type == File.class ? new File(v.get(0)) : type == boolean.class ? Boolean.valueOf(v.get(0)) : v.get(0));
            }
        }
        if (aside == null) for (String d : req.all("clean")) { JavaCompiler.deleteTree(Path.of(d)); Files.createDirectories(Path.of(d)); }
        Object config = builderType.getMethod("build").invoke(builder);

        boolean[] failed = {false};
        Class<?> loggerType = tool.loadClass(API + "KSPLogger");
        Object logger = Proxy.newProxyInstance(tool, new Class<?>[] {loggerType}, (proxy, m, args) -> {
            switch (m.getName()) {
                case "warn" -> log.accept("w: [ksp] " + place(args) + args[0]);
                case "error" -> { failed[0] = true; log.accept("e: [ksp] " + place(args) + args[0]); }
                case "exception" -> { failed[0] = true; StringWriter w = new StringWriter(); ((Throwable) args[0]).printStackTrace(new PrintWriter(w)); log.accept("e: [ksp] " + w); }
                case "hashCode" -> { return System.identityHashCode(proxy); }
                case "equals" -> { return proxy == args[0]; }
                case "toString" -> { return "bloodle"; }
                default -> { }
            }
            return null;
        });
        List<Object> found = new ArrayList<>();
        if (aside != null) found.add(idle(tool));
        else for (Object p : ServiceLoader.load(tool.loadClass(API + "SymbolProcessorProvider"), processors)) found.add(p);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(processors);
            Class<?> ksp = tool.loadClass("com.google.devtools.ksp.impl.KotlinSymbolProcessing");
            Object engine = ksp.getConstructor(tool.loadClass(API + "KSPConfig"), List.class, loggerType).newInstance(config, found, logger);
            Object code = ksp.getMethod("execute").invoke(engine);
            if (failed[0] || !code.toString().equals("OK")) return "failed";
        } finally {
            thread.setContextClassLoader(before);
        }
        if (aside != null) return "ok";
        // Generated class files would have to join every classpath; Gradle knows how, bloodle doesn't.
        try (var walk = Files.walk(Path.of(req.get("classes")))) {
            if (walk.anyMatch(Files::isRegularFile)) { log.accept("e: [ksp] class files were generated"); return "failed"; }
        }
        return "ok";
    }

    /** `file.kt:12: ` for the symbol a message is about. */
    private static String place(Object[] args) {
        if (args.length < 2 || args[1] == null) return "";
        try {
            Method where = args[1].getClass().getMethod("getLocation");
            where.setAccessible(true);
            Object at = where.invoke(args[1]);
            Method file = at.getClass().getMethod("getFilePath"), line = at.getClass().getMethod("getLineNumber");
            file.setAccessible(true);
            line.setAccessible(true);
            return file.invoke(at) + ":" + line.invoke(at) + ": ";
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "";
        }
    }
}
