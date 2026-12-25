package bloodle.junit;

import java.io.*;
import java.net.InetAddress;
import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.platform.engine.*;
import org.junit.platform.engine.discovery.*;
import org.junit.platform.engine.support.descriptor.*;
import org.junit.platform.launcher.*;
import org.junit.platform.launcher.core.*;

/** Runs a module's tests on the JUnit Platform and writes one XML report per class. In Java 8, as tests may run on it. */
public final class TestMain implements TestExecutionListener {
    private static final class Case {
        final String name, type, skipped;
        final double seconds;
        final TestExecutionResult result;
        Case(String name, String type, double seconds, TestExecutionResult result, String skipped) { this.name = name; this.type = type; this.seconds = seconds; this.result = result; this.skipped = skipped; }
        boolean failed() { return result != null && result.getStatus() == TestExecutionResult.Status.FAILED; }
    }

    private final Map<String, List<Case>> suites = new TreeMap<>();
    private final Map<String, Long> started = new HashMap<>();
    private int failures;

    /** What tests print, by class: standard output, then errors. */
    private final Map<String, StringBuilder[]> printed = new HashMap<>();
    private volatile String current;

    /** Passes everything on, and keeps what the running class prints for its report. */
    private final class Tee extends OutputStream {
        private final PrintStream to;
        private final int kind;
        private final ByteArrayOutputStream part = new ByteArrayOutputStream();
        Tee(PrintStream to, int kind) { this.to = to; this.kind = kind; }

        @Override public synchronized void write(int b) { to.write(b); part.write(b); if (b == '\n') keep(); }

        @Override public synchronized void write(byte[] b, int from, int count) {
            to.write(b, from, count);
            part.write(b, from, count);
            if (count > 0 && b[from + count - 1] == '\n') keep();
        }

        @Override public void flush() { to.flush(); }

        synchronized void keep() {
            String type = current;
            if (type != null && part.size() > 0) synchronized (printed) { said(type)[kind].append(new String(part.toByteArray(), java.nio.charset.Charset.defaultCharset())); }
            part.reset();
        }
    }

    private StringBuilder[] said(String type) { return printed.computeIfAbsent(type, k -> new StringBuilder[] {new StringBuilder(), new StringBuilder()}); }

    private Tee[] tees;

    private void listen() throws UnsupportedEncodingException {
        tees = new Tee[] {new Tee(System.out, 0), new Tee(System.err, 1)};
        System.setOut(new PrintStream(tees[0], true, java.nio.charset.Charset.defaultCharset().name()));
        System.setErr(new PrintStream(tees[1], true, java.nio.charset.Charset.defaultCharset().name()));
    }

    private void now(TestIdentifier t) {
        String type = t.getSource().map(s -> s instanceof MethodSource ? ((MethodSource) s).getClassName() : sourceName(s)).orElse(null);
        if (type == null || type.equals(current)) return;
        for (Tee e : tees) e.keep();
        current = type;
    }

    public static void main(String[] args) throws Exception {
        // Tests may replace it.
        PrintStream out = System.out;
        String token = "";
        prepare(Paths.get(args[0]));
        Path reports = null, html = null, part = null, contexts = null;
        Set<Path> roots = new LinkedHashSet<>();
        List<String> filters = new ArrayList<>();
        Set<String> skips = new HashSet<>(), only = new HashSet<>();
        Map<String, List<String>> options = new HashMap<>();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
        for (String line; ; ) {
            // The worker is gone, or no longer needs this JVM.
            if ((line = in.readLine()) == null) System.exit(0);
            if (line.equals("go")) break;
            String value = line.substring(line.indexOf('\t') + 1);
            if (line.startsWith("reports\t")) reports = Paths.get(value);
            else if (line.startsWith("html\t")) html = Paths.get(value);
            else if (line.startsWith("part\t")) part = Paths.get(value);
            else if (line.startsWith("only\t")) only.add(value);
            else if (line.startsWith("token\t")) token = value;
            else if (line.startsWith("root\t")) roots.add(Paths.get(value));
            else if (line.startsWith("filter\t")) filters.add(value);
            else if (line.startsWith("skip\t")) skips.add(value);
            else if (line.startsWith("contexts\t")) contexts = Paths.get(value);
            // tag or engine, then + or - and its name.
            else options.computeIfAbsent(line.substring(0, line.indexOf('\t') + 2), k -> new ArrayList<>()).add(value.substring(1));
        }
        TestMain main = new TestMain();
        LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request().selectors(DiscoverySelectors.selectClasspathRoots(roots))
            .filters(ClassNameFilter.includeClassNamePatterns(".*"));
        options.forEach((kind, names) -> {
            switch (kind) {
                case "tag\t+": request.filters(TagFilter.includeTags(names)); break;
                case "tag\t-": request.filters(TagFilter.excludeTags(names)); break;
                case "engine\t+": request.filters(EngineFilter.includeEngines(names)); break;
                case "engine\t-": request.filters(EngineFilter.excludeEngines(names)); break;
                // Gradle's `include` and `exclude`, which pick class files.
                case "file\t+": case "file\t-":
                    java.util.regex.Pattern files = files(names);
                    boolean wanted = kind.endsWith("+");
                    request.filters((ClassNameFilter) n -> FilterResult.includedIf(files.matcher(n.replace('.', '/') + ".class").matches() == wanted));
                    break;
                default: throw new IllegalArgumentException(kind);
            }
        });
        if (!skips.isEmpty()) request.filters((ClassNameFilter) n -> FilterResult.includedIf(!skips.contains(outermost(n))));
        // The rest is for the other JVMs of this task.
        if (!only.isEmpty()) request.filters((ClassNameFilter) n -> FilterResult.includedIf(only.contains(outermost(n))));
        if (!filters.isEmpty()) {
            request.filters((PostDiscoveryFilter) d -> {
                String id = d.getSource().map(TestMain::sourceName).orElse(null);
                // A container without a source stays; its children decide.
                if (id == null || !d.isTest()) return FilterResult.included("container");
                for (String f : filters) if (matches(f, id)) return FilterResult.included(f);
                return FilterResult.excluded("no filter matches");
            });
        }
        Launcher launcher = LauncherFactory.create();
        // Spring may not be there: only its own code loads the class that uses it.
        if (contexts != null) try { Contexts.found = new TreeMap<>(); } catch (NoClassDefFoundError e) { contexts = null; }
        TestPlan plan = launcher.discover(request.build());
        long count = plan.countTestIdentifiers(TestIdentifier::isTest);
        PrintStream err = System.err;
        main.listen();
        launcher.execute(plan, main);
        for (Tee e : main.tees) e.keep();
        // What exit hooks print belongs to no class.
        main.current = null;
        main.write(out, reports);
        if (contexts != null) {
            List<String> lines = new ArrayList<>();
            synchronized (Contexts.found) { Contexts.found.forEach((test, names) -> lines.add(test + "\t" + String.join(" ", names))); }
            Files.write(contexts, lines);
        }
        if (part != null) Page.part(part, main.pages);
        else if (html != null) Page.write(html, main.pages);
        int code = !filters.isEmpty() && count == 0 && main.suites.isEmpty() ? 3 : main.failures > 0 ? 1 : 0;
        // The result is final here. Exit hooks can take long: Spring Boot stops each test's web server in turn, 2 s each.
        System.out.flush();
        if (!token.isEmpty()) { out.println(token + code); out.flush(); }
        System.exit(code);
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

    private static String outermost(String name) {
        int at = name.indexOf('$', name.lastIndexOf('.') + 2);
        return at < 0 ? name : name.substring(0, at);
    }

    private static String sourceName(TestSource s) {
        if (s instanceof MethodSource) return ((MethodSource) s).getClassName() + "." + ((MethodSource) s).getMethodName();
        if (s instanceof ClassSource) return ((ClassSource) s).getClassName();
        return null;
    }

    /** Ant's patterns as one expression: `**` is any number of folders, `*` anything within one. */
    static java.util.regex.Pattern files(List<String> patterns) {
        StringBuilder all = new StringBuilder();
        for (String p : patterns) {
            if (all.length() > 0) all.append('|');
            String[] parts = (p.endsWith("/") ? p + "**" : p).replace('\\', '/').split("/", -1);
            for (int i = 0; i < parts.length; i++) {
                boolean last = i == parts.length - 1;
                if (parts[i].equals("**")) { all.append(last ? ".*" : "(?:.*/)?"); continue; }
                for (char c : parts[i].toCharArray()) all.append(c == '*' ? "[^/]*" : c == '?' ? "[^/]" : java.util.regex.Pattern.quote(String.valueOf(c)));
                // `a/**` is also `a` itself.
                if (!last) all.append(i == parts.length - 2 && parts[i + 1].equals("**") ? "(?:/|$)" : "/");
            }
        }
        return java.util.regex.Pattern.compile(all.toString());
    }

    /** Gradle's --tests rules: `*` is a wildcard, a simple class name works, and a class selects its methods. */
    static boolean matches(String filter, String id) {
        String regex = Arrays.stream(filter.split("\\*", -1)).map(java.util.regex.Pattern::quote).collect(Collectors.joining(".*"));
        String prefix = !filter.isEmpty() && Character.isUpperCase(filter.charAt(0)) ? "(.*\\.)?" : "";
        return id.matches(prefix + regex + "([.$].*)?");
    }

    @Override public void executionStarted(TestIdentifier t) { now(t); synchronized (this) { started.put(t.getUniqueId(), System.nanoTime()); } }

    private volatile TestPlan plan;

    @Override public void testPlanExecutionStarted(TestPlan p) { plan = p; }

    /** A class left out as a whole counts by its tests, as in Gradle. */
    @Override public void executionSkipped(TestIdentifier t, String reason) {
        Set<TestIdentifier> below = t.isTest() ? Collections.emptySet() : plan.getChildren(t);
        if (below.isEmpty()) { add(t, null, reason); return; }
        for (TestIdentifier c : below) executionSkipped(c, reason);
    }

    @Override public void executionFinished(TestIdentifier t, TestExecutionResult r) {
        if (t.isTest()) add(t, r, null);
        // A class that failed outside its tests, under Gradle's names for it.
        else if (r.getStatus() == TestExecutionResult.Status.FAILED) add(t, plan.getDescendants(t).stream().anyMatch(this::begun) ? "executionError" : "initializationError", r, null);
        // An assumption that failed before the first test, say in @BeforeAll.
        else if (r.getStatus() == TestExecutionResult.Status.ABORTED)
            for (TestIdentifier c : plan.getChildren(t)) if (!begun(c)) executionSkipped(c, r.getThrowable().map(Throwable::getMessage).orElse(""));
    }

    private synchronized boolean begun(TestIdentifier t) { return started.containsKey(t.getUniqueId()); }

    private void add(TestIdentifier t, TestExecutionResult r, String skipped) { add(t, t.getDisplayName(), r, skipped); }

    private synchronized void add(TestIdentifier t, String name, TestExecutionResult r, String skipped) {
        String type = t.getSource().map(s -> s instanceof MethodSource ? ((MethodSource) s).getClassName() : sourceName(s)).orElse("unknown");
        double seconds = (System.nanoTime() - started.getOrDefault(t.getUniqueId(), System.nanoTime())) / 1e9;
        suites.computeIfAbsent(type, k -> new ArrayList<>()).add(new Case(name, type, seconds, r, skipped));
        if (r != null && r.getStatus() == TestExecutionResult.Status.FAILED) {
            failures++;
            System.out.println("\n" + type.substring(type.lastIndexOf('.') + 1) + " > " + name + " FAILED");
            r.getThrowable().ifPresent(e -> {
                System.out.println("    " + e);
                for (StackTraceElement f : e.getStackTrace()) {
                    if (f.getClassName().equals(type)) { System.out.println("        at " + f.getFileName() + ":" + f.getLineNumber()); break; }
                }
            });
        }
    }

    private final List<Page.Suite> pages = new ArrayList<>();

    private void write(PrintStream out, Path dir) throws IOException {
        int total = suites.values().stream().mapToInt(List::size).sum();
        long skipped = suites.values().stream().flatMap(List::stream).filter(c -> c.skipped != null).count();
        out.println("tests: " + total + " run, " + failures + " failed, " + skipped + " skipped");
        String host = InetAddress.getLoopbackAddress().getHostName();
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString().replace("Z", "");
        for (Map.Entry<String, List<Case>> e : suites.entrySet()) {
            List<Case> cases = e.getValue();
            long failed = cases.stream().filter(Case::failed).count();
            StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            x.append(String.format(Locale.ROOT, "<testsuite name=\"%s\" tests=\"%d\" skipped=\"%d\" failures=\"%d\" errors=\"0\" timestamp=\"%s\" hostname=\"%s\" time=\"%.3f\">\n",
                Page.escape(e.getKey()), cases.size(), cases.stream().filter(c -> c.skipped != null).count(), failed, now, host,
                cases.stream().mapToDouble(c -> c.seconds).sum()));
            x.append("  <properties/>\n");
            List<Page.Row> rows = new ArrayList<>();
            for (Case c : cases) {
                x.append(String.format(Locale.ROOT, "  <testcase name=\"%s\" classname=\"%s\" time=\"%.3f\"", Page.escape(c.name), Page.escape(c.type), c.seconds));
                Throwable t = c.result == null ? null : c.result.getThrowable().orElse(null);
                String shown = "";
                if (c.skipped != null) x.append(">\n    <skipped/>\n  </testcase>\n");
                else if (c.failed() && t != null) {
                    StringWriter trace = new StringWriter();
                    t.printStackTrace(new PrintWriter(trace));
                    shown = trace.toString();
                    x.append(">\n    <failure message=\"").append(Page.escape(t.toString())).append("\" type=\"").append(Page.escape(t.getClass().getName()))
                        .append("\">").append(Page.escape(trace.toString())).append("</failure>\n  </testcase>\n");
                } else x.append("/>\n");
                rows.add(new Page.Row(c.name, c.seconds, c.skipped != null ? "skipped" : shown.isEmpty() ? "passed" : "failed", shown));
            }
            StringBuilder[] said = said(e.getKey());
            x.append("  <system-out><![CDATA[").append(cdata(said[0])).append("]]></system-out>\n  <system-err><![CDATA[").append(cdata(said[1])).append("]]></system-err>\n");
            pages.add(new Page.Suite(e.getKey(), rows, cases.stream().mapToDouble(c -> c.seconds).sum(), said[0].toString(), said[1].toString()));
            Files.write(dir.resolve("TEST-" + e.getKey() + ".xml"), x.append("</testsuite>\n").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    /** Characters XML does not allow become `?`, as in Gradle's files. */
    private static String cdata(CharSequence s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean pair = Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1));
            if (pair) b.append(c).append(s.charAt(++i));
            else b.append(c == '\n' || c == '\r' || c == '\t' || (c >= 0x20 && !Character.isSurrogate(c) && c < 0xFFFE) ? c : '?');
        }
        return b.toString().replace("]]>", "]]]]><![CDATA[>");
    }
}
