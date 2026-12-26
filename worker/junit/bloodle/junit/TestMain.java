package bloodle.junit;

import java.io.File;
import java.nio.file.*;
import java.util.*;
import org.junit.platform.engine.*;
import org.junit.platform.engine.discovery.*;
import org.junit.platform.engine.support.descriptor.*;
import org.junit.platform.launcher.*;
import org.junit.platform.launcher.core.*;

/** Runs a module's tests on the JUnit Platform. */
public final class TestMain extends Runner implements TestExecutionListener {
    private final Map<String, Long> started = new HashMap<>();
    private volatile TestPlan plan;

    /** Each round of orders gets a runner of its own. `serve` only comes back with `--hot`. */
    public static void main(String[] args) throws Exception { for (;;) new TestMain().serve(args); }

    /** What to run, from the orders. */
    private LauncherDiscoveryRequest request() {
        LauncherDiscoveryRequestBuilder request = LauncherDiscoveryRequestBuilder.request();
        List<DiscoverySelector> classes = new ArrayList<>();
        if (again.isEmpty()) for (Path root : roots) classes(root.toFile(), "", classes);
        if (!classes.isEmpty()) request.selectors(classes);
        // Some engines take no selector at all for everything there is.
        else if (again.isEmpty()) request.selectors(DiscoverySelectors.selectClasspathRoots(roots));
        else for (String id : again) request.selectors(DiscoverySelectors.selectUniqueId(id));
        request.filters(ClassNameFilter.includeClassNamePatterns(".*"));
        for (Map.Entry<String, List<String>> e : options.entrySet()) {
            List<String> names = e.getValue();
            switch (e.getKey()) {
                case "tag\t+": request.filters(TagFilter.includeTags(names)); break;
                case "tag\t-": request.filters(TagFilter.excludeTags(names)); break;
                case "engine\t+": request.filters(EngineFilter.includeEngines(names)); break;
                case "engine\t-": request.filters(EngineFilter.excludeEngines(names)); break;
                // Runner's.
                case "file\t+": case "file\t-": case "name\t+": case "name\t-": case "log\t+": case "suffix\t+": break;
                default: throw new IllegalArgumentException(e.getKey());
            }
        }
        // Those that failed are known by now.
        if (again.isEmpty()) request.filters((ClassNameFilter) n -> FilterResult.includedIf(takes(n)));
        if (filtered() || !rest) request.filters((PostDiscoveryFilter) d -> {
            String id = d.getSource().map(TestMain::sourceName).orElse(null);
            // A container stays and its children decide, unless it is a method: tests made while it runs are not asked about.
            if (!d.isTest() && !(d.getSource().orElse(null) instanceof MethodSource)) return FilterResult.included("container");
            if (id == null) return FilterResult.includedIf(rest);
            // As in Gradle, a name also selects the @Nested classes of a class, but not the static ones, which are on their own.
            List<String> ids = new ArrayList<>();
            ids.add(id);
            for (TestDescriptor at = d.getParent().orElse(null); at != null; at = at.getParent().orElse(null)) {
                if (at.getSource().orElse(null) instanceof ClassSource) ids.add(sourceName(at.getSource().get()));
            }
            return FilterResult.includedIf(wants(ids, false));
        });
        return request.build();
    }

    @Override boolean run() throws Exception {
        // One session for finding and running tests, as in Gradle: its listeners set things up once.
        AutoCloseable session = null;
        Launcher launcher;
        try { session = Session.open(); launcher = Session.launcher(); } catch (LinkageError e) { launcher = LauncherFactory.create(); }
        // Spring may not be there: only its own code loads the class that uses it.
        if (contexts != null) try { Contexts.found = new TreeMap<>(); } catch (NoClassDefFoundError e) { contexts = null; }
        if (parts != null) covered = new Parts(parts);
        // As above: without Spring there is no context to close.
        if (!evict.isEmpty()) try { Contexts.evict = evict; } catch (NoClassDefFoundError e) { evict.clear(); }
        long count = 0;
        do {
            TestPlan plan = launcher.discover(request());
            count += plan.countTestIdentifiers(TestIdentifier::isTest);
            launcher.execute(plan, this);
            if (contexts != null) found();
        } while (covered != null && others(covered));
        if (session != null) session.close();
        if (contexts != null) found();
        return count > 0;
    }

    private void found() throws java.io.IOException {
        List<String> lines = new ArrayList<>();
        synchronized (Contexts.found) { Contexts.found.forEach((test, names) -> lines.add(test + "\t" + String.join(" ", names))); }
        Files.write(contexts, lines);
    }

    /** What each test class covers, if wanted. */
    private Parts covered;

    /** The name of a class right below its engine, or nothing for another kind of test there. */
    private String whole(TestIdentifier t) {
        TestIdentifier above = plan.getParent(t).orElse(null);
        if (above == null || plan.getParent(above).isPresent()) return null;
        TestSource source = t.getSource().orElse(null);
        return source instanceof ClassSource ? outermost(((ClassSource) source).getClassName()) : "";
    }

    /** JUnit Platform 1.8 and later. */
    private static final class Session {
        private static LauncherSession session;
        static AutoCloseable open() { session = LauncherFactory.openSession(); return session::close; }
        static Launcher launcher() { return session.getLauncher(); }
    }

    private final boolean vintage = TestMain.class.getClassLoader().getResource("org/junit/vintage/engine/VintageTestEngine.class") != null;

    /** A folder's test classes in Gradle's order: its files by name, then the folders in it. Tests may only pass in that one. */
    private void classes(File dir, String prefix, List<DiscoverySelector> to) {
        File[] all = dir.listFiles();
        if (all == null) return;
        Arrays.sort(all, Comparator.comparing(File::getName));
        for (File f : all) {
            String n = f.getName();
            if (!n.endsWith(".class") || f.isDirectory()) continue;
            String name = prefix + n.substring(0, n.length() - 6);
            if (n.equals("module-info.class") || n.equals("package-info.class") || !takes(name)) continue;
            try {
                Class<?> c = Class.forName(name, false, ClassLoader.getSystemClassLoader());
                // Its outer class brings it along.
                if (c.getEnclosingClass() != null && (c.getDeclaringClass() == null || !java.lang.reflect.Modifier.isStatic(c.getModifiers()))) continue;
                if (vintage && enclosed(c)) continue;
                to.add(DiscoverySelectors.selectClass(c));
            } catch (LinkageError | ClassNotFoundException e) { /* what it needs is not there, so it holds no test that could run */ }
        }
        for (File f : all) if (f.isDirectory()) classes(f, prefix + f.getName() + ".", to);
    }

    private static String sourceName(TestSource s) {
        if (s instanceof MethodSource) return ((MethodSource) s).getClassName() + "." + ((MethodSource) s).getMethodName();
        if (s instanceof ClassSource) return ((ClassSource) s).getClassName();
        return null;
    }

    private static String type(TestIdentifier t) {
        return t.getSource().map(s -> s instanceof MethodSource ? ((MethodSource) s).getClassName() : sourceName(s)).orElse(null);
    }

    /** Spock's features with several cases are tests as well as what holds them. Gradle only counts the cases. */
    private static boolean single(TestIdentifier t) { return t.isTest() && !t.isContainer(); }

    @Override public void executionStarted(TestIdentifier t) {
        String type = type(t);
        if (single(t) && type != null) begin(type, shown(t)); else now(type);
        if (covered != null && whole(t) != null) covered.begin();
        if (covered != null && t.isTest()) covered.test();
        synchronized (this) { started.put(t.getUniqueId(), System.nanoTime()); }
    }

    @Override public void testPlanExecutionStarted(TestPlan p) { plan = p; if (covered != null) covered.keep(""); }

    /** A class left out as a whole counts by its tests, as in Gradle. */
    @Override public void executionSkipped(TestIdentifier t, String reason) {
        if (covered != null && !begun(t) && whole(t) != null) covered.keep(whole(t));
        Set<TestIdentifier> below = t.isTest() ? Collections.emptySet() : plan.getChildren(t);
        if (below.isEmpty()) { if (single(t) || !t.isTest()) add(t, t.getDisplayName(), "skipped", null); return; }
        for (TestIdentifier c : below) executionSkipped(c, reason);
    }

    @Override public void executionFinished(TestIdentifier t, TestExecutionResult r) {
        if (covered != null && whole(t) != null) covered.end(whole(t));
        Throwable e = r.getThrowable().orElse(null);
        boolean failed = r.getStatus() == TestExecutionResult.Status.FAILED;
        // One whose assumption does not hold counts as left out.
        if (t.isTest() && !single(t) && !failed) return;
        if (t.isTest()) add(t, t.getDisplayName(), failed ? "failed" : r.getStatus() == TestExecutionResult.Status.ABORTED ? "skipped" : "passed", e);
        // A class that failed outside its tests, under Gradle's names for it.
        else if (failed) add(t, plan.getDescendants(t).stream().anyMatch(this::begun) ? "executionError" : "initializationError", "failed", e);
        // An assumption that failed before the first test, say in @BeforeAll.
        else if (r.getStatus() == TestExecutionResult.Status.ABORTED)
            for (TestIdentifier c : plan.getChildren(t)) if (!begun(c)) executionSkipped(c, r.getThrowable().map(Throwable::getMessage).orElse(""));
    }

    private synchronized boolean begun(TestIdentifier t) { return started.containsKey(t.getUniqueId()); }

    /** What to run for another try of a test: a method with all its cases, as they can't be had one by one. */
    private static String id(TestIdentifier t) {
        String id = t.getUniqueId();
        if (!id.startsWith("[engine:junit-jupiter]")) return "";
        for (String part : new String[] {"/[test-template-invocation:", "/[dynamic-container:", "/[dynamic-test:"}) if (id.contains(part)) id = id.substring(0, id.indexOf(part));
        return id;
    }

    /** With the method that one of several cases belongs to, as Gradle prints it. */
    private String shown(TestIdentifier t) {
        String name = t.getDisplayName();
        for (TestIdentifier c = t; (c = plan.getParent(c).orElse(null)) != null && c.getSource().filter(s -> s instanceof MethodSource).isPresent(); ) name = c.getDisplayName() + " > " + name;
        return name;
    }

    private void add(TestIdentifier t, String name, String state, Throwable e) {
        Long from;
        synchronized (this) { from = started.get(t.getUniqueId()); }
        String type = type(t);
        end(type == null ? "unknown" : type, name, name.equals(t.getDisplayName()) ? shown(t) : name, from == null ? 0 : (System.nanoTime() - from) / 1e9, state, e, state.equals("failed") ? id(t) : "");
    }
}
