package bloodle.junit;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.*;

/** What every test JVM does, whatever runs its tests: takes its orders, keeps what tests print, and writes one XML report per class. In Java 8. */
abstract class Runner {
    private final Map<String, List<Page.Row>> suites = new TreeMap<>();
    private int failures;
    /** Tests may replace it. */
    private final PrintStream out = OUT;

    Path contexts;
    /** With JaCoCo and `--affected`: the folder for what each test class covers. */
    Path parts;
    private String ask = "";
    final Set<Path> roots = new LinkedHashSet<>();
    /** `again`: only these tests, which failed before. */
    final List<String> filters = new ArrayList<>(), again = new ArrayList<>();
    private final Set<String> skips = new HashSet<>(), only = new HashSet<>();
    /** With `--hot`. */
    final Set<String> evict = new HashSet<>();
    /** With several JVMs: whether the tests that belong to no class are for this one. */
    boolean rest = true;
    /** By kind, then `+` or `-`. */
    final Map<String, List<String>> options = new HashMap<>();
    private Pattern with, without;

    /** Whether there was any test to run. */
    abstract boolean run() throws Exception;

    /** What tests print, by class: standard output, then errors. */
    private final Map<String, StringBuilder[]> printed = new HashMap<>();
    private volatile String current;

    /** What `System.out` and `System.err` were, and what stands in for them: loggers keep hold of the first streams they see. */
    private static final PrintStream OUT = System.out, ERR = System.err;
    private static final OutputStream[] TARGETS = new OutputStream[2];
    private static PrintStream[] proxies;
    private static BufferedReader orders;

    private static final class Switch extends OutputStream {
        private final int kind;
        Switch(int kind) { this.kind = kind; }
        @Override public void write(int b) throws IOException { TARGETS[kind].write(b); }
        @Override public void write(byte[] b, int from, int count) throws IOException { TARGETS[kind].write(b, from, count); }
        @Override public void flush() throws IOException { TARGETS[kind].flush(); }
    }

    /** Passes everything on, and keeps what the running class prints for its report. */
    private final class Tee extends OutputStream {
        private final PrintStream to;
        private final int kind;
        /** The build has Gradle print these lines, whatever comes of the tests. */
        private final boolean shown;
        private String last;
        private final ByteArrayOutputStream part = new ByteArrayOutputStream();
        Tee(PrintStream to, int kind, boolean shown) { this.to = to; this.kind = kind; this.shown = shown; }

        @Override public synchronized void write(int b) { if (!shown) to.write(b); part.write(b); if (b == '\n') keep(); }

        @Override public synchronized void write(byte[] b, int from, int count) {
            if (!shown) to.write(b, from, count);
            part.write(b, from, count);
            if (count > 0 && b[from + count - 1] == '\n') keep();
        }

        @Override public void flush() { to.flush(); }

        synchronized void keep() {
            String type = current;
            if (part.size() == 0) return;
            String text = new String(part.toByteArray(), java.nio.charset.Charset.defaultCharset());
            if (type != null) synchronized (printed) { said(type)[kind].append(text); }
            if (shown) {
                List<String> lines = new ArrayList<>();
                if (type != null && !type.equals(last)) Collections.addAll(lines, "", brief(type) + (kind == 0 ? " STANDARD_OUT" : " STANDARD_ERROR"));
                last = type;
                for (String l : text.split("\r?\n")) lines.add("    " + l);
                say(lines);
            }
            part.reset();
        }
    }

    private StringBuilder[] said(String type) { return printed.computeIfAbsent(type, k -> new StringBuilder[] {new StringBuilder(), new StringBuilder()}); }

    private Tee[] tees;

    private void listen() throws UnsupportedEncodingException {
        tees = new Tee[] {new Tee(OUT, 0, logs("out")), new Tee(ERR, 1, logs("err"))};
        TARGETS[0] = tees[0];
        TARGETS[1] = tees[1];
        if (proxies == null) {
            String charset = java.nio.charset.Charset.defaultCharset().name();
            proxies = new PrintStream[] {new PrintStream(new Switch(0), true, charset), new PrintStream(new Switch(1), true, charset)};
        }
        System.setOut(proxies[0]);
        System.setErr(proxies[1]);
    }

    /** Shown even if every test passes. In one piece, as tests may run side by side. */
    private void say(List<String> lines) {
        StringBuilder s = new StringBuilder();
        for (String l : lines) s.append("say: ").append(l).append(System.lineSeparator());
        synchronized (out) { out.print(s); out.flush(); }
    }

    private boolean logs(String what) { return options.getOrDefault("log\t+", Collections.emptyList()).contains(what); }

    /** What Kotlin's Multiplatform plugin puts behind the name of a test. */
    private String suffix() { return String.join("", options.getOrDefault("suffix\t+", Collections.emptyList())); }

    /** What Gradle prints before the name of a class. */
    String above() { return ""; }

    private static String brief(String type) { return type.substring(type.lastIndexOf('.') + 1); }

    /** What is printed from now on is this class's. */
    void now(String type) {
        if (type == null || type.equals(current)) return;
        for (Tee e : tees) e.keep();
        current = type;
    }

    void begin(String type, String test) {
        String name = test + suffix();
        now(type);
        if (logs("started")) say(Arrays.asList("", above() + brief(type) + " > " + name + " STARTED"));
    }

    /** What came of a test. `shown`: its name when printed. `state` as in `Page`; `id` names it for another try, and is empty if there is no way to. */
    void end(String type, String test, String said, double seconds, String state, Throwable t, String id) {
        String name = test + suffix(), shown = said + suffix();
        for (Tee e : tees) e.keep();
        boolean failed = state.equals("failed");
        StringWriter trace = new StringWriter();
        if (failed && t != null) t.printStackTrace(new PrintWriter(trace));
        synchronized (this) {
            suites.computeIfAbsent(type, k -> new ArrayList<>()).add(new Page.Row(name, seconds, state, trace.toString(), failed ? String.valueOf(t) : "", failed && t != null ? t.getClass().getName() : "", id));
            if (failed) failures++;
        }
        if (!failed && !logs(state)) return;
        List<String> lines = new ArrayList<>(Arrays.asList("", above() + brief(type) + " > " + shown + " " + state.toUpperCase(Locale.ROOT)));
        if (failed && t != null && logs("full")) for (String l : trace.toString().split("\r?\n")) lines.add("    " + l);
        else if (failed && t != null) {
            for (String l : String.valueOf(t).split("\r?\n")) lines.add("    " + l);
            for (StackTraceElement f : t.getStackTrace()) if (f.getClassName().equals(type)) { lines.add("        at " + f.getFileName() + ":" + f.getLineNumber()); break; }
        }
        say(lines);
    }

    /**
     * A folder that was not there as this JVM started, say while a build wrote it again, is taken for a jar for good: nothing in
     * it is ever found, and no test would run.
     */
    private static boolean stale() {
        try {
            Set<java.io.File> folders = new HashSet<>();
            for (java.net.URL u : Collections.list(ClassLoader.getSystemClassLoader().getResources("")))
                if (u.getProtocol().equals("file")) folders.add(new java.io.File(u.toURI()).getCanonicalFile());
            for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
                java.io.File f = new java.io.File(entry);
                if (f.isDirectory() && !folders.contains(f.getCanonicalFile())) return true;
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    void serve(String[] args) throws Exception {
        String token = "";
        boolean hot = false, snapshot = false;
        List<String> changed = new ArrayList<>(), own = new ArrayList<>();
        if (orders == null) {
            prepare(Paths.get(args[0]));
            orders = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
        }
        Path reports = null, html = null, part = null;
        for (String line; ; ) {
            // The worker is gone, or no longer needs this JVM.
            if ((line = orders.readLine()) == null) System.exit(0);
            if (line.equals("go")) break;
            String value = line.substring(line.indexOf('\t') + 1);
            switch (line.substring(0, line.indexOf('\t'))) {
                case "hot": hot = true; break;
                case "snapshot": snapshot = true; break;
                case "evict": evict.add(value); break;
                case "redefine": changed.add(value); break;
                case "own": own.add(value); break;
                case "reports": reports = Paths.get(value); break;
                case "html": html = Paths.get(value); break;
                case "part": part = Paths.get(value); break;
                case "only": only.add(value); break;
                case "rest": rest = value.equals("yes"); break;
                case "again": again.add(value); break;
                case "token": token = value; break;
                case "root": roots.add(Paths.get(value)); break;
                case "probe": java.nio.file.Files.write(Paths.get(value), (stale() ? "no\n" : "ok\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)); break;
                case "filter": filters.add(value); break;
                case "skip": skips.add(value); break;
                case "contexts": contexts = Paths.get(value); break;
                case "ask": ask = value; break;
                case "parts": parts = Paths.get(value); break;
                // tag or engine, say, then + or - and its name.
                default: options.computeIfAbsent(line.substring(0, line.indexOf('\t') + 2), k -> new ArrayList<>()).add(value.substring(1));
            }
        }
        // Gradle's `include` and `exclude`, which pick class files.
        if (options.containsKey("file\t+")) with = files(options.get("file\t+"));
        if (options.containsKey("file\t-")) without = files(options.get("file\t-"));
        if (!changed.isEmpty()) try { Hot.redefine(changed); } catch (Throwable e) {
            // A change of shape, say: only a new JVM can have it.
            out.println(token + 2000);
            out.flush();
            System.exit(0);
        }
        Project project = null;
        if (!own.isEmpty()) {
            java.net.URL[] urls = new java.net.URL[own.size()];
            for (int i = 0; i < urls.length; i++) urls[i] = Paths.get(own.get(i)).toUri().toURL();
            project = new Project(urls);
        }
        listen();
        // Gradle's name for the thread that runs tests, which is not the main one.
        java.util.concurrent.FutureTask<Boolean> work = new java.util.concurrent.FutureTask<>(this::run);
        Thread worker = new Thread(work, "Test worker");
        if (project != null) worker.setContextClassLoader(project);
        worker.start();
        boolean any;
        try { any = work.get(); } catch (java.util.concurrent.ExecutionException e) { if (e.getCause() instanceof Error) throw (Error) e.getCause(); throw (Exception) e.getCause(); }
        for (Tee e : tees) e.keep();
        // What exit hooks print belongs to no class.
        current = null;
        List<Page.Suite> pages = new ArrayList<>();
        suites.forEach((type, rows) -> { StringBuilder[] said = said(type); pages.add(new Page.Suite(type, rows, said[0].toString(), said[1].toString())); });
        long total = pages.stream().mapToLong(s -> s.rows.size()).sum(), skipped = pages.stream().mapToLong(s -> s.count("skipped")).sum();
        out.println("tests: " + total + " run, " + failures + " failed, " + skipped + " skipped");
        Page.xml(reports, pages);
        if (part != null) Page.part(part, pages);
        else if (html != null) Page.write(html, pages);
        int code = !any && suites.isEmpty() ? 3 : failures > 0 ? 1 : 0;
        // The result is final here. Exit hooks can take long: Spring Boot stops each test's web server in turn, 2 s each.
        System.out.flush();
        if (!token.isEmpty()) { out.println(token + code); out.flush(); }
        if (!hot || snapshot && code != 0) System.exit(code);
        if (snapshot) snapshot();
    }

    /**
     * With `--crac`: the JVM is written to disk here, and ends. One restored from there goes on from this line, and reads the
     * orders of its own run.
     */
    private void snapshot() {
        try {
            System.gc();
            Class.forName("jdk.crac.Core").getMethod("checkpointRestore").invoke(null);
        } catch (ReflectiveOperationException e) {
            Throwable t = e.getCause() != null ? e.getCause() : e;
            Throwable why = t.getSuppressed().length > 0 ? t.getSuppressed()[0] : t;
            out.println("say: --crac: no snapshot, " + why);
            out.flush();
            System.exit(0);
        }
    }

    /** Whether what the tests covered shows that others have to run too, which the worker knows. If so, only these are left to run. */
    boolean others(Parts covered) throws Exception {
        Set<String> more = covered.ask(out, ask);
        skips.clear();
        only.clear();
        only.addAll(more);
        rest = false;
        return !more.isEmpty();
    }

    /** Every class in the test folders, in order. */
    List<String> names() throws IOException {
        List<String> names = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path f : (Iterable<Path>) walk::iterator) {
                    String n = root.relativize(f).toString().replace(java.io.File.separatorChar, '.');
                    if (n.endsWith(".class") && !n.endsWith("-info.class")) names.add(n.substring(0, n.length() - 6));
                }
            }
        }
        Collections.sort(names);
        return names;
    }

    /** Whether this JVM is to look for tests in a class. */
    boolean takes(String name) {
        String top = outermost(name), file = name.replace('.', '/') + ".class";
        return !skips.contains(top) && (only.isEmpty() || only.contains(top)) && (with == null || with.matcher(file).matches()) && (without == null || !without.matcher(file).matches());
    }

    /** Whether JUnit 4's Enclosed runs a class with the one it is in. Gradle doesn't run those by themselves. */
    static boolean enclosed(Class<?> c) throws ClassNotFoundException {
        if (c.getEnclosingClass() == null) return false;
        while (c.getEnclosingClass() != null) c = c.getEnclosingClass();
        for (java.lang.annotation.Annotation a : c.getAnnotations()) if (a.annotationType().getName().equals("org.junit.runner.RunWith"))
            try { return ((Class<?>) a.annotationType().getMethod("value").invoke(a)).getName().equals("org.junit.experimental.runners.Enclosed"); } catch (ReflectiveOperationException e) { return false; }
        return false;
    }

    boolean filtered() { return !filters.isEmpty() || options.containsKey("name\t+") || options.containsKey("name\t-"); }

    /** Whether both the command line and the build want a test, `Class.method`. */
    boolean wants(String id) { return wants(Collections.singletonList(id), true); }

    /** By any of the names a test goes by. `inside`: a class also selects the classes within it. */
    boolean wants(List<String> ids, boolean inside) {
        List<String> own = options.getOrDefault("name\t+", Collections.emptyList());
        Predicate<String> hit = f -> ids.stream().anyMatch(id -> matches(f, id, inside));
        return (filters.isEmpty() || filters.stream().anyMatch(hit)) && (own.isEmpty() || own.stream().anyMatch(hit))
            && options.getOrDefault("name\t-", Collections.emptyList()).stream().noneMatch(hit);
    }

    /** Loads and verifies, without initializing, the library classes of the last run, until there is work to do. */
    private static void prepare(Path notes) throws IOException {
        if (!Files.exists(notes)) return;
        List<String> names = Files.readAllLines(notes);
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        for (int i = 1; i < names.size(); i++) {
            if (i % 64 == 0 && System.in.available() > 0) return;
            // A class whose optional parts are missing fails here as it would later, when nobody may ask for it.
            try { Class.forName(names.get(i), false, loader).getDeclaredMethods(); } catch (Throwable ignored) { }
        }
    }

    static String outermost(String name) {
        int at = name.indexOf('$', name.lastIndexOf('.') + 2);
        return at < 0 ? name : name.substring(0, at);
    }

    /** Ant's patterns as one expression: `**` is any number of folders, `*` anything within one. */
    static Pattern files(List<String> patterns) {
        StringBuilder all = new StringBuilder();
        for (String p : patterns) {
            if (all.length() > 0) all.append('|');
            String[] parts = (p.endsWith("/") ? p + "**" : p).replace('\\', '/').split("/", -1);
            for (int i = 0; i < parts.length; i++) {
                boolean last = i == parts.length - 1;
                if (parts[i].equals("**")) { all.append(last ? ".*" : "(?:.*/)?"); continue; }
                for (char c : parts[i].toCharArray()) all.append(c == '*' ? "[^/]*" : c == '?' ? "[^/]" : Pattern.quote(String.valueOf(c)));
                // `a/**` is also `a` itself.
                if (!last) all.append(i == parts.length - 2 && parts[i + 1].equals("**") ? "(?:/|$)" : "/");
            }
        }
        return Pattern.compile(all.toString());
    }

    /** Gradle's --tests rules: `*` is a wildcard, a simple class name works, and a class selects its methods. */
    static boolean matches(String filter, String id, boolean inside) {
        String regex = Arrays.stream(filter.split("\\*", -1)).map(Pattern::quote).collect(Collectors.joining(".*"));
        String prefix = !filter.isEmpty() && Character.isUpperCase(filter.charAt(0)) ? "(.*\\.)?" : "";
        return id.matches(prefix + regex + (inside ? "([.$].*)?" : "([.].*)?"));
    }
}
