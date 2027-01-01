package bloodle;

import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Runs a project's Java annotation processors over its sources and Kotlin stubs, with the kapt that comes with its Kotlin. */
final class Kapt {
    /** Kapt prints on standard output: each run gets its own. */
    private static final InheritableThreadLocal<PrintStream> OUT = new InheritableThreadLocal<>();
    private static final PrintStream REAL = System.out;
    private static boolean split;

    static String run(Request req, Consumer<String> log) throws Exception {
        Path mark = Path.of(req.get("abi"));
        String seen = around(req.files("library"));
        // Only code inside the modules this one uses changed: processors can't see that.
        if (req.get("same").equals("true") && Files.exists(mark) && Files.readString(mark).equals(seen)) return "ok";
        Files.deleteIfExists(mark);
        clean(req);
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        boolean good = here(req.get("java")) ? inside(req, text) : outside(req, text);
        for (String l : text.toString(StandardCharsets.UTF_8).lines().toList())
            log.accept(l.startsWith("warning: ") ? "w: [kapt] " + l.substring(9) : l.startsWith("error: ") ? "e: [kapt] " + l.substring(7) : l);
        if (!good) return "failed";
        note(mark, seen);
        return "ok";
    }

    /** Gradle ran them: remembers what they saw. */
    static void done(Request req) throws IOException { note(Path.of(req.get("abi")), around(req.files("library"))); }

    private static void note(Path mark, String seen) throws IOException {
        Files.createDirectories(mark.getParent());
        Files.writeString(mark, seen);
    }

    /** Processors read the JDK's own classes, and may write its version down: they get the one Gradle would give them. */
    private static boolean here(String java) throws IOException {
        return Path.of(java).toRealPath().equals(Path.of(System.getProperty("java.home")).toRealPath());
    }

    private static boolean inside(Request req, OutputStream text) throws Exception {
        synchronized (Kapt.class) {
            if (!split) {
                split = true;
                System.setOut(new PrintStream(new OutputStream() {
                    private PrintStream to() { PrintStream p = OUT.get(); return p == null ? REAL : p; }
                    @Override public void write(int b) { to().write(b); }
                    @Override public void write(byte[] b, int from, int n) { to().write(b, from, n); }
                    @Override public void flush() { to().flush(); }
                }, true));
            }
        }
        PrintStream mine = new PrintStream(text, true, StandardCharsets.UTF_8);
        OUT.set(mine);
        try { return process(req); } finally { mine.flush(); OUT.remove(); }
    }

    /** In a JVM of that JDK, kept for the next time: see Kept. */
    private static boolean outside(Request req, OutputStream text) throws Exception {
        Path file = Files.createTempFile("bloodle-kapt", ".txt");
        try {
            StringBuilder b = new StringBuilder();
            for (String k : List.of("tool", "processor", "library", "set", "source", "base", "sources", "classes", "stubs")) for (String v : req.all(k)) b.append(k).append('\t').append(v).append('\n');
            Files.writeString(file, b.append('\n'));
            List<String> jvm = new ArrayList<>(List.of(req.get("java") + "/bin/java", "-Xmx1g", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30", "-Dfile.encoding=UTF-8"));
            for (String p : List.of("api", "code", "comp", "file", "jvm", "main", "model", "parser", "processing", "tree", "util")) jvm.add("--add-opens=jdk.compiler/com.sun.tools.javac." + p + "=ALL-UNNAMED");
            List<String> tools = new ArrayList<>(req.all("tool"));
            tools.addAll(req.all("processor"));
            return Kept.run(jvm, tools, req.all("library"), List.of("kapt", file.toString()), text, () -> clean(req)) == 0;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void clean(Request req) throws IOException {
        for (String d : req.all("clean")) { JavaCompiler.deleteTree(Path.of(d)); Files.createDirectories(Path.of(d)); }
    }

    /** The other side of `outside`. */
    static int apart(String file) throws Exception {
        Request req;
        try (BufferedReader in = Files.newBufferedReader(Path.of(file))) { req = Request.read(in); }
        boolean good = process(req);
        System.out.flush();
        return good ? 0 : 1;
    }

    private static boolean process(Request req) throws Exception {
        ClassLoader tool = Ksp.loader(req.all("tool"), null);
        // Kotlin 2.2 renamed the package.
        String base = tool.getResource("org/jetbrains/kotlin/kapt/base/Kapt.class") != null ? "org.jetbrains.kotlin.kapt.base." : "org.jetbrains.kotlin.kapt3.base.";
        Class<?> type = tool.loadClass(base + "KaptOptions$Builder");
        Object b = type.getConstructor().newInstance();
        type.getMethod("setProjectBaseDir", File.class).invoke(b, new File(req.get("base")));
        type.getMethod("setSourcesOutputDir", File.class).invoke(b, new File(req.get("sources")));
        type.getMethod("setClassesOutputDir", File.class).invoke(b, new File(req.get("classes")));
        type.getMethod("setStubsOutputDir", File.class).invoke(b, new File(req.get("stubs")));
        type.getMethod("setIncrementalDataOutputDir", File.class).invoke(b, new File(req.get("stubs")));
        add(type, b, "getCompileClasspath", req.files("library"));
        add(type, b, "getJavaSourceRoots", req.files("source"));
        add(type, b, "getProcessingClasspath", req.files("processor"));
        Class<?> flag = tool.loadClass(base + "KaptFlag");
        List<Object> flags = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (String s : req.all("set")) {
            int at = s.indexOf(':');
            String kind = s.substring(0, at), rest = s.substring(at + 1);
            int e = rest.indexOf('=');
            switch (kind) {
                case "flag" -> flags.add(constant(flag, rest));
                case "processor" -> names.add(rest);
                case "option" -> put(type, b, "getProcessingOptions", rest.substring(0, e), rest.substring(e + 1));
                case "javac" -> put(type, b, "getJavacOptions", rest.substring(0, e), rest.substring(e + 1));
                default -> throw new IllegalArgumentException(s);
            }
        }
        add(type, b, "getProcessors", names);
        add(type, b, "getFlags", flags);
        Class<?> mode = tool.loadClass(base + "AptMode"), leaks = tool.loadClass(base + "DetectMemoryLeaksMode");
        type.getMethod("setMode", mode).invoke(b, constant(mode, "APT_ONLY"));
        type.getMethod("setDetectMemoryLeaks", leaks).invoke(b, constant(leaks, "NONE"));
        Object options = type.getMethod("build").invoke(b);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(tool);
            return (Boolean) tool.loadClass(base + "Kapt").getMethod("kapt", options.getClass()).invoke(null, options);
        } catch (InvocationTargetException e) {
            // Kapt's way to say that errors were found, already printed.
            e.getCause().printStackTrace(System.out);
            return false;
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    private static Object constant(Class<?> type, String name) throws ReflectiveOperationException { return type.getField(name).get(null); }

    @SuppressWarnings("unchecked")
    private static void add(Class<?> type, Object b, String list, Collection<?> values) throws ReflectiveOperationException {
        ((Collection<Object>) type.getMethod(list).invoke(b)).addAll(values);
    }

    @SuppressWarnings("unchecked")
    private static void put(Class<?> type, Object b, String map, String key, String value) throws ReflectiveOperationException {
        ((Map<String, String>) type.getMethod(map).invoke(b)).put(key, value);
    }

    /** What the modules on the classpath show to others, annotations included. */
    private static String around(List<File> classpath) throws IOException {
        List<String> parts = new ArrayList<>();
        for (File dir : classpath) {
            if (!dir.isDirectory()) continue;
            try (var walk = Files.walk(dir.toPath())) {
                for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    byte[] bytes = Files.readAllBytes(p);
                    if (p.toString().endsWith(".class")) { ClassInfo c = ClassInfo.read(bytes); parts.add(c.name + " " + c.abi); }
                    else if (!p.toString().endsWith(".kotlin_module")) parts.add(dir.toPath().relativize(p) + " " + Hash.of(new String(bytes, StandardCharsets.ISO_8859_1)));
                }
            }
        }
        Collections.sort(parts);
        return Hash.of(String.join("\n", parts));
    }
}
