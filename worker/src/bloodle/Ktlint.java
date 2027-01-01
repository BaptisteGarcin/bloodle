package bloodle;

import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The project's own ktlint over edited files and those that had faults, called the way its Gradle plugin calls it, then
 * the reports and messages of the task that follows, through the plugin's own classes. For a version of the plugin not
 * tried here, or anything unexpected, the real tasks run and say what they have to say.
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
        Worker.aside(() -> { try { look(req, req.files("source")); } catch (Exception | LinkageError e) { /* only a head start */ } });
        return "ok";
    }

    static String run(Request req, Consumer<String> log) throws Exception {
        if (!req.all("warm").isEmpty()) return warm(req);
        // What the plugin found last time, as serialized Java objects. A fault anywhere names its class.
        if (req.all("found").size() != 1) return "failed";
        Path found = Path.of(req.get("found"));
        byte[] before = Files.readAllBytes(found);
        if (before.length < 4 || before[0] != (byte) 0xAC || before[1] != (byte) 0xED) return "failed";
        boolean faults = new String(before, StandardCharsets.ISO_8859_1).contains("SerializableLintError");
        List<Object> results = look(req, req.files("source"));
        boolean now = results.stream().anyMatch(r -> !errors(r).isEmpty());
        if (!faults && !now) return "ok";
        if (!known(req.all("tool"))) return "failed";
        ClassLoader tool = Ksp.loader(req.all("tool"), null);
        // ktlint may have read a file that the task's filter keeps out: a fault in one the task is not known to read is Gradle's to tell.
        Set<String> seen = new HashSet<>(), any = new HashSet<>();
        for (String s : req.all("set")) {
            if (s.startsWith("bloodle:seen=")) seen.add(s.substring(13));
            if (s.startsWith("bloodle:any=")) any.add(s.substring(12));
        }
        for (Object r : results)
            if (!errors(r).isEmpty() && !seen.contains(Host.path(file(r).getPath())) && any.stream().noneMatch(file(r).getName()::endsWith)) return "failed";
        // When none of its files changed, one only gone, the task does not look again: Gradle decides what that leaves.
        if (req.files("source").stream().noneMatch(f -> seen.contains(Host.path(f.getPath())) || any.stream().anyMatch(f.getName()::endsWith))) return "failed";
        // As the plugin does, what it found before in files still there stays: unchanged, they would say the same.
        Set<File> edited = new HashSet<>(req.files("source"));
        for (Object r : load(tool, found.toFile())) if (!edited.contains(file(r)) && file(r).exists()) results.add(r);
        Class<?> serializer = tool.loadClass(PLUGIN + "CurrentKtLintClassesSerializer");
        Method save = serializer.getMethod("saveErrors", List.class, File.class);
        save.setAccessible(true);
        var make = serializer.getDeclaredConstructor();
        make.setAccessible(true);
        save.invoke(make.newInstance(), results, found.toFile());
        return "ok";
    }

    /** Versions of the plugin whose classes are known to be used this way. */
    private static boolean known(List<String> jars) {
        return jars.stream().anyMatch(j -> new File(j).getName().matches("ktlint-gradle-14\\.(0\\.1|1\\.0|2\\.0)\\.jar"));
    }

    /** The plugin's own reader of them wants Gradle's classes around, to say what is wrong with a file it cannot read. */
    private static List<?> load(ClassLoader tool, File from) throws Exception { return (List<?>) read(tool, from); }

    private static Object call(Object on, String name) {
        try { return on.getClass().getMethod(name).invoke(on); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static File file(Object result) { return (File) call(result, "getLintedFile"); }

    private static List<?> errors(Object result) { return (List<?>) call(result, "getLintErrors"); }

    private static Object read(ClassLoader tool, File from) throws Exception {
        try (var in = new ObjectInputStream(new FileInputStream(from)) {
            @Override protected Class<?> resolveClass(ObjectStreamClass c) throws IOException, ClassNotFoundException {
                return Class.forName(c.getName(), false, tool);
            }
        }) {
            return in.readObject();
        }
    }

    /** What the task after a check does: a report in each format, the faults on the console, and the failure. */
    static String report(Request req, Consumer<String> log) throws Exception {
        if (!known(req.all("tool"))) return "failed";
        Map<String, String> set = new HashMap<>();
        for (String s : req.all("set")) { int e = s.indexOf('='); set.put(s.substring(0, e), s.substring(e + 1)); }
        ClassLoader tool = Ksp.loader(req.all("tool"), null);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(tool);
            List<?> results = load(tool, new File(req.get("found")));
            // Gradle's daemon may write other characters than ASCII in another way.
            for (Object r : results)
                if (!errors(r).isEmpty() && !ascii(file(r).getPath() + errors(r).stream().map(p -> String.valueOf(call(call(p, "getFirst"), "getDetail"))).reduce("", String::concat))) return "failed";
            // The loader for ktlint 1.x. The plugin's way to choose one wants Gradle's classes around.
            Class<?> loaderType = tool.loadClass("org.jlleitschuh.gradle.ktlint.reporter.ReportersProviderV2Loader");
            List<?> providers = (List<?>) loaderType.getMethod("loadReporterProviders", File.class).invoke(loaderType.getConstructor().newInstance(), new File(set.get("providers")));
            Method idOf = tool.loadClass("org.jlleitschuh.gradle.ktlint.reporter.GenericReporterProvider").getMethod("getId");
            Method get = tool.loadClass("org.jlleitschuh.gradle.ktlint.reporter.GenericReporterProvider").getMethod("get", PrintStream.class, Map.class);

            Class<?> errorType = tool.loadClass(PLUGIN + "SerializableLintError"), ext = tool.loadClass(PLUGIN + "CliKtLintErrorExtKt");
            Method asCli = ext.getMethod("toCliError", errorType);
            Method contains = ext.getMethod("containsLintError", List.class, tool.loadClass("com.pinterest.ktlint.cli.reporter.core.api.KtlintCliError"));
            Map<?, ?> baseline = null;
            if (!set.get("baseline").isEmpty() && new File(set.get("baseline")).exists()) {
                Object loaded = tool.loadClass("com.pinterest.ktlint.cli.reporter.baseline.BaselineKt").getMethod("loadBaseline", String.class).invoke(null, set.get("baseline"));
                baseline = (Map<?, ?>) call(loaded, "getLintErrorsPerFile");
            }
            File project = new File(set.get("project"));
            // The errors of each file that the baseline does not have.
            List<Object[]> shown = new ArrayList<>();
            for (Object r : results) {
                List<?> old = baseline == null ? null : (List<?>) baseline.get(Host.path(project.toPath().relativize(file(r).toPath()).toString()));
                List<Object> left = new ArrayList<>();
                for (Object pair : errors(r)) {
                    Object e = call(pair, "getFirst");
                    if (old == null || !(Boolean) contains.invoke(null, old, asCli.invoke(null, e))) left.add(pair);
                }
                shown.add(new Object[] {file(r), left});
            }

            // Reporters are made ready first: one that cannot be leaves every report to Gradle.
            List<?> reporters = (List<?>) read(tool, new File(set.get("loaded")));
            List<String> paths = new ArrayList<>();
            Class<?> reporterType = tool.loadClass("org.jlleitschuh.gradle.ktlint.reporter.GenericReporter");
            Method beforeAll = reporterType.getMethod("beforeAll"), afterAll = reporterType.getMethod("afterAll");
            Method first = reporterType.getMethod("before", String.class), last = reporterType.getMethod("after", String.class);
            Method on = reporterType.getMethod("onLintError", String.class, errorType, boolean.class);
            for (Object loaded : reporters) {
                String id = (String) call(loaded, "getReporterId");
                // SARIF writes paths as seen from the folder the process started in.
                if (!Set.of("plain", "plain_group_by_file", "checkstyle", "json", "html").contains(id)) return "failed";
            }
            for (Object loaded : reporters) {
                String id = (String) call(loaded, "getReporterId");
                Object provider = null;
                for (Object p : providers) if (id.equals(idOf.invoke(p))) provider = p;
                if (provider == null) return "failed";
                Map<String, String> options = new LinkedHashMap<>();
                options.put("verbose", set.get("verbose"));
                options.put("color", set.get("colored"));
                options.put("color_name", set.get("color").isBlank() ? "DARK_GRAY" : set.get("color"));
                for (var o : ((Map<?, ?>) call(loaded, "getReporterOptions")).entrySet()) options.put((String) o.getKey(), (String) o.getValue());
                File to = new File(set.get("dir"), set.get("name") + "." + call(loaded, "getFileExtension"));
                Files.createDirectories(to.toPath().getParent());
                try (PrintStream out = new PrintStream(to)) {
                    Object reporter = get.invoke(provider, out, options);
                    beforeAll.invoke(reporter);
                    for (Object[] f : shown) {
                        File source = (File) f[0];
                        String path = set.get("relative").isEmpty() ? source.getAbsolutePath() : new File(set.get("relative")).toPath().relativize(source.toPath()).toString();
                        first.invoke(reporter, path);
                        for (Object pair : (List<?>) f[1]) on.invoke(reporter, path, call(pair, "getFirst"), call(pair, "getSecond"));
                        last.invoke(reporter, path);
                    }
                    afterAll.invoke(reporter);
                }
                paths.add("- " + to.getAbsolutePath());
            }

            boolean any = false, verbose = set.get("verbose").equals("true"), console = set.get("console").equals("true");
            for (Object[] f : shown) {
                for (Object pair : (List<?>) f[1]) {
                    if ((Boolean) call(pair, "getSecond")) continue;
                    any = true;
                    if (!console) continue;
                    Object e = call(pair, "getFirst");
                    String detail = (String) call(e, "getDetail");
                    if (!(Boolean) call(e, "getCanBeAutoCorrected")) detail += " (cannot be auto-corrected)";
                    log.accept("say: " + ((File) f[0]).getAbsolutePath() + ":" + call(e, "getLine") + ":" + call(e, "getCol") + " " + detail + (verbose ? " (" + call(e, "getRuleId") + ")" : ""));
                }
            }
            if (!any || set.get("ignore").equals("true")) return "ok";
            log.accept("e: KtLint found code style violations. Please see the following reports:\n" + String.join("\n", paths));
            return "faults";
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    private static boolean ascii(String s) { return s.chars().allMatch(c -> c < 128); }

    /** What ktlint says about each of these files. */
    private static List<Object> look(Request req, Collection<File> files) throws Exception {
        ClassLoader tool = Ksp.loader(req.all("tool"), null);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            // Rule sets are looked up through it.
            thread.setContextClassLoader(tool);
            Map<String, String> config = new LinkedHashMap<>();
            for (String s : req.all("set")) { int e = s.indexOf('='); if (!s.startsWith("bloodle:")) config.put(s.substring(0, e), s.substring(e + 1)); }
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
                List<Object> results = new ArrayList<>();
                for (File f : files) results.add(lint.invoke(engine, f));
                return results;
            }
        } finally {
            thread.setContextClassLoader(before);
        }
    }
}
