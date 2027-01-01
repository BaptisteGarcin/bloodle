package bloodle;

import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import javax.tools.*;

/**
 * Gradle's `GroovyCompile`, with the build's own Groovy, set up as Gradle's `ApiGroovyCompiler` sets it up. Every
 * compile is a full one. Whatever fails, Gradle runs the task again and says why, so nothing here is reported.
 */
final class Groovy {
    /** Groovy's classes and what they learned, by the jars they came from: a new compiler for each build would start cold. */
    private static final Map<String, ClassLoader> COMPILERS = new HashMap<>();

    /** Gives transforms the compiler's own Groovy, and nothing else of its classpath. */
    private static final class Groovies extends ClassLoader {
        private final ClassLoader groovy;
        Groovies(ClassLoader groovy) { super(ClassLoader.getPlatformClassLoader()); this.groovy = groovy; }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            boolean shared = (name.startsWith("org.codehaus.groovy.") || name.startsWith("groovy.") || name.startsWith("groovyjarjarasm."))
                && !name.startsWith("groovy.servlet.") && !name.equals("groovy.util.GroovyTestCase") && !name.equals("groovy.test.GroovyTestCase")
                && !name.equals("org.codehaus.groovy.transform.NotYetImplementedASTTransformation");
            return shared ? groovy.loadClass(name) : super.loadClass(name, resolve);
        }
    }

    // One at a time: Groovy keeps what it knows of classes for the whole program.
    static synchronized boolean run(Request req, Consumer<String> log) throws Exception {
        // Groovy compiles against the JDK it runs on: another one than the task's could give other classes.
        if (!Files.isSameFile(Path.of(req.get("java")), Path.of(System.getProperty("java.home")))) return false;
        Path out = Path.of(req.get("out")), stubs = Path.of(req.get("stubs"));
        JavaCompiler.deleteTree(out);
        JavaCompiler.deleteTree(stubs);
        Files.createDirectories(out);
        File[] sources = req.files("source").toArray(File[]::new);
        Arrays.sort(sources);
        // Grape fetches libraries of its own while compiling.
        for (File f : sources) if (new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).contains("@Grab")) return false;
        Files.createDirectories(stubs);
        ClassLoader groovy = compiler(req.all("tool"));
        List<URL> classpath = new ArrayList<>();
        for (File f : req.files("classpath")) classpath.add(f.toURI().toURL());
        Class<?> configured = groovy.loadClass("org.codehaus.groovy.control.CompilerConfiguration");
        Class<?> loaders = groovy.loadClass("groovy.lang.GroovyClassLoader");
        Constructor<?> loader = loaders.getConstructor(ClassLoader.class, configured);
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader libraries = new URLClassLoader("bloodle-groovy-classpath", classpath.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
             Closeable seen = (Closeable) loader.newInstance(libraries, null);
             Closeable transforms = (Closeable) loader.newInstance(new Groovies(groovy), null)) {
            for (File f : req.files("classpath")) loaders.getMethod("addClasspath", String.class).invoke(transforms, f.getPath());
            Object config = configured.getConstructor().newInstance();
            set(config, "setSourceEncoding", String.class, "UTF-8");
            set(config, "setTargetBytecode", String.class, req.get("target"));
            set(config, "setTargetDirectory", File.class, out.toFile());
            if (req.get("parameters").equals("true")) set(config, "setParameters", boolean.class, true);
            Map<String, Boolean> optimize = new HashMap<>();
            for (String o : req.all("optimize")) {
                int at = o.lastIndexOf('=');
                optimize.put(o.substring(0, at), Boolean.valueOf(o.substring(at + 1)));
            }
            set(config, "setOptimizationOptions", Map.class, optimize);
            set(config, "setDisabledGlobalASTTransformations", Set.class, new HashSet<>(req.all("disabled")));
            set(config, "setJointCompilationOptions", Map.class, new HashMap<>(Map.of("stubDir", stubs.toFile(), "keepStubs", false)));
            Thread.currentThread().setContextClassLoader(groovy);
            Class<?> units = groovy.loadClass("org.codehaus.groovy.tools.javac.JavaAwareCompilationUnit");
            Object unit = units.getConstructor(configured, loaders, loaders).newInstance(config, seen, transforms);
            units.getMethod("addSources", File[].class).invoke(unit, (Object) sources);
            boolean[] java = {true};
            Class<?> javacs = groovy.loadClass("org.codehaus.groovy.tools.javac.JavaCompiler");
            Object javac = proxy(groovy, javacs, args -> {
                List<String> files = Arrays.stream(sources).map(File::getPath).filter(f -> f.endsWith(".java")).toList();
                java[0] = javac(req, files, stubs, out, log);
                // Groovy stops here by itself when its own compiler fails.
                if (!java[0]) throw new IllegalStateException("javac failed");
                return null;
            });
            Class<?> factories = groovy.loadClass("org.codehaus.groovy.tools.javac.JavaCompilerFactory");
            units.getMethod("setCompilerFactory", factories).invoke(unit, proxy(groovy, factories, args -> javac));
            units.getMethod("compile").invoke(unit);
            return java[0];
        } catch (InvocationTargetException e) {
            log.accept("groovy: " + e.getCause());
            return false;
        } finally {
            Thread.currentThread().setContextClassLoader(before);
            forget(groovy);
        }
    }

    private static ClassLoader compiler(List<String> jars) throws IOException {
        StringBuilder key = new StringBuilder();
        List<URL> urls = new ArrayList<>();
        for (String j : jars) {
            File f = new File(j);
            key.append(j).append(' ').append(f.length()).append(' ').append(f.lastModified()).append('\n');
            urls.add(f.toURI().toURL());
        }
        ClassLoader known = COMPILERS.get(key.toString());
        if (known == null) {
            // One Groovy is enough to keep: each holds a lot of memory.
            COMPILERS.clear();
            known = new URLClassLoader("bloodle-groovy", urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
            COMPILERS.put(key.toString(), known);
        }
        return known;
    }

    private static void set(Object of, String name, Class<?> type, Object value) throws ReflectiveOperationException {
        of.getClass().getMethod(name, type).invoke(of, value);
    }

    private interface Call { Object with(Object[] args) throws Exception; }

    private static Object proxy(ClassLoader loader, Class<?> type, Call call) {
        return java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] {type}, (self, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(self);
            case "equals" -> self == args[0];
            case "toString" -> type.getSimpleName();
            default -> call.with(args);
        });
    }

    /** The Java sources of a joint compilation, which find the Groovy classes through their stubs. */
    private static boolean javac(Request req, List<String> sources, Path stubs, Path out, Consumer<String> log) throws IOException {
        List<String> options = new ArrayList<>(req.all("option"));
        options.addAll(List.of("-sourcepath", stubs.toString(), "-d", out.toString(), "-classpath", String.join(File.pathSeparator, req.all("classpath")), "-proc:none"));
        var javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticListener<JavaFileObject> diags = d -> {
            if (d.getKind() != Diagnostic.Kind.OTHER) log.accept(d.toString());
        };
        try (StandardJavaFileManager files = javac.getStandardFileManager(diags, Locale.ROOT, StandardCharsets.UTF_8)) {
            StringWriter extra = new StringWriter();
            boolean ok = javac.getTask(extra, files, diags, options, null, files.getJavaFileObjectsFromStrings(sources)).call();
            if (!extra.toString().isBlank()) log.accept(extra.toString().strip());
            return ok;
        }
    }

    /** As Gradle does: Groovy would otherwise keep every class it looked at, and with them their loaders. */
    private static void forget(ClassLoader groovy) {
        try {
            Class<?> infos = groovy.loadClass("org.codehaus.groovy.reflection.ClassInfo");
            Method remove = infos.getMethod("remove", Class.class), of = infos.getMethod("getTheClass");
            for (Object info : (Collection<?>) infos.getMethod("getAllClassInfo").invoke(null)) {
                Class<?> c = (Class<?>) of.invoke(info);
                if (c != null && c.getClassLoader() != null && c.getClassLoader() != groovy) remove.invoke(null, c);
            }
            java.beans.Introspector.flushCaches();
        } catch (ReflectiveOperationException e) {
            // Only memory.
        }
    }
}
