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

/** Runs a module's tests on the JUnit Platform and writes one XML report per class. */
public final class TestMain implements TestExecutionListener {
    private record Case(String name, String type, double seconds, TestExecutionResult result, String skipped) {}

    private final Map<String, List<Case>> suites = new TreeMap<>();
    private final Map<String, Long> started = new HashMap<>();
    private int failures;

    public static void main(String[] args) throws Exception {
        // Tests may replace it.
        PrintStream out = System.out;
        String token = "";
        prepare(Path.of(args[0]));
        Path reports = null;
        Set<Path> roots = new LinkedHashSet<>();
        List<String> filters = new ArrayList<>();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
        for (String line; ; ) {
            // The worker is gone, or no longer needs this JVM.
            if ((line = in.readLine()) == null) System.exit(0);
            if (line.equals("go")) break;
            String value = line.substring(line.indexOf('\t') + 1);
            if (line.startsWith("reports\t")) reports = Path.of(value);
            else if (line.startsWith("token\t")) token = value;
            else if (line.startsWith("root\t")) roots.add(Path.of(value));
            else filters.add(value);
        }
        TestMain main = new TestMain();
        var request = LauncherDiscoveryRequestBuilder.request().selectors(DiscoverySelectors.selectClasspathRoots(roots))
            .filters(ClassNameFilter.includeClassNamePatterns(".*"));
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
        TestPlan plan = launcher.discover(request.build());
        long count = plan.countTestIdentifiers(TestIdentifier::isTest);
        launcher.execute(plan, main);
        main.write(reports);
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

    private static String sourceName(TestSource s) {
        if (s instanceof MethodSource m) return m.getClassName() + "." + m.getMethodName();
        if (s instanceof ClassSource c) return c.getClassName();
        return null;
    }

    /** Gradle's --tests rules: `*` is a wildcard, a simple class name works, and a class selects its methods. */
    static boolean matches(String filter, String id) {
        String regex = Arrays.stream(filter.split("\\*", -1)).map(java.util.regex.Pattern::quote).collect(Collectors.joining(".*"));
        String prefix = !filter.isEmpty() && Character.isUpperCase(filter.charAt(0)) ? "(.*\\.)?" : "";
        return id.matches(prefix + regex + "([.$].*)?");
    }

    @Override public void executionStarted(TestIdentifier t) { synchronized (this) { started.put(t.getUniqueId(), System.nanoTime()); } }

    @Override public void executionSkipped(TestIdentifier t, String reason) { add(t, null, reason); }

    @Override public void executionFinished(TestIdentifier t, TestExecutionResult r) {
        if (t.isTest() || r.getStatus() == TestExecutionResult.Status.FAILED) add(t, r, null);
    }

    private synchronized void add(TestIdentifier t, TestExecutionResult r, String skipped) {
        String type = t.getSource().map(s -> s instanceof MethodSource m ? m.getClassName() : sourceName(s)).orElse("unknown");
        double seconds = (System.nanoTime() - started.getOrDefault(t.getUniqueId(), System.nanoTime())) / 1e9;
        suites.computeIfAbsent(type, k -> new ArrayList<>()).add(new Case(t.getDisplayName(), type, seconds, r, skipped));
        if (r != null && r.getStatus() == TestExecutionResult.Status.FAILED) {
            failures++;
            System.out.println("\n" + type.substring(type.lastIndexOf('.') + 1) + " > " + t.getDisplayName() + " FAILED");
            r.getThrowable().ifPresent(e -> {
                System.out.println("    " + e);
                for (StackTraceElement f : e.getStackTrace()) {
                    if (f.getClassName().equals(type)) { System.out.println("        at " + f.getFileName() + ":" + f.getLineNumber()); break; }
                }
            });
        }
    }

    private void write(Path dir) throws IOException {
        int total = suites.values().stream().mapToInt(List::size).sum();
        long skipped = suites.values().stream().flatMap(List::stream).filter(c -> c.skipped != null).count();
        System.out.println("tests: " + total + " run, " + failures + " failed, " + skipped + " skipped");
        String host = InetAddress.getLoopbackAddress().getHostName();
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString().replace("Z", "");
        for (var e : suites.entrySet()) {
            List<Case> cases = e.getValue();
            long failed = cases.stream().filter(c -> c.result != null && c.result.getStatus() == TestExecutionResult.Status.FAILED).count();
            StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            x.append(String.format(Locale.ROOT, "<testsuite name=\"%s\" tests=\"%d\" skipped=\"%d\" failures=\"%d\" errors=\"0\" timestamp=\"%s\" hostname=\"%s\" time=\"%.3f\">\n",
                escape(e.getKey()), cases.size(), cases.stream().filter(c -> c.skipped != null).count(), failed, now, host,
                cases.stream().mapToDouble(Case::seconds).sum()));
            for (Case c : cases) {
                x.append(String.format(Locale.ROOT, "  <testcase name=\"%s\" classname=\"%s\" time=\"%.3f\"", escape(c.name), escape(c.type), c.seconds));
                Throwable t = c.result == null ? null : c.result.getThrowable().orElse(null);
                if (c.skipped != null) x.append(">\n    <skipped/>\n  </testcase>\n");
                else if (c.result.getStatus() == TestExecutionResult.Status.FAILED && t != null) {
                    StringWriter trace = new StringWriter();
                    t.printStackTrace(new PrintWriter(trace));
                    x.append(">\n    <failure message=\"").append(escape(t.toString())).append("\" type=\"").append(escape(t.getClass().getName()))
                        .append("\">").append(escape(trace.toString())).append("</failure>\n  </testcase>\n");
                } else x.append("/>\n");
            }
            Files.writeString(dir.resolve("TEST-" + e.getKey() + ".xml"), x.append("</testsuite>\n"));
        }
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\n' -> b.append("&#10;");
                default -> { if (c >= 0x20 || c == '\t') b.append(c); }
            }
        }
        return b.toString();
    }
}
