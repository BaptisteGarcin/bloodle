package bloodle.junit;

import java.io.IOException;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import org.junit.*;
import org.junit.runner.*;
import org.junit.runner.manipulation.*;
import org.junit.runner.notification.*;

/** Runs a module's tests with JUnit 4 alone, for builds that don't use the JUnit Platform. */
public final class Old extends Runner {
    public static void main(String[] args) throws Exception { new Old().serve(args); }

    @Override boolean run() throws Exception {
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
        RunNotifier notifier = new RunNotifier();
        Listener listener = new Listener();
        notifier.addListener(listener);
        boolean any = false;
        for (String n : names) {
            if (!takes(n)) continue;
            Class<?> c;
            // Gradle only reads the class file, and does not trip over a helper whose library is not there.
            try { c = Class.forName(n, false, ClassLoader.getSystemClassLoader()); if (!isTest(c)) continue; } catch (LinkageError | ClassNotFoundException e) { continue; }
            Request request = Request.aClass(c);
            if (filtered()) request = request.filterWith(new Filter() {
                @Override public boolean shouldRun(Description d) {
                    if (d.isTest()) return wants(d.getMethodName() == null ? d.getClassName() : d.getClassName() + "." + plain(d.getMethodName()));
                    return d.getChildren().stream().anyMatch(this::shouldRun);
                }
                @Override public String describe() { return "tests asked for"; }
            });
            org.junit.runner.Runner runner = request.getRunner();
            // What the filter leaves of a class without such a test: an error that says so.
            if (filtered() && runner.getDescription().getChildren().stream().allMatch(d -> "initializationError".equals(d.getMethodName())) && !wants(n) ) continue;
            any = true;
            listener.type = n;
            now(n);
            runner.run(notifier);
        }
        return any;
    }

    /** `test[0]`, one case of a parameterized test, goes by the name of the method too. */
    private static String plain(String method) { int at = method.indexOf('['); return at > 0 ? method.substring(0, at) : method; }

    /** Gradle's rule: a TestCase, a runner of its own, or a method with @Test, here or in a parent. */
    private static boolean isTest(Class<?> c) {
        if (Modifier.isAbstract(c.getModifiers()) || c.isAnnotation()) return false;
        if (junit.framework.TestCase.class.isAssignableFrom(c) || c.isAnnotationPresent(RunWith.class)) return true;
        for (Class<?> at = c; at != null && at != Object.class; at = at.getSuperclass())
            for (Method m : at.getDeclaredMethods()) if (m.isAnnotationPresent(Test.class)) return true;
        return false;
    }

    private final class Listener extends RunListener {
        private final Map<Description, Long> started = new HashMap<>();
        private final Map<Description, Failure> odd = new HashMap<>();
        private final Set<Description> skipped = new HashSet<>();
        String type;

        private String type(Description d) { return d.getClassName() == null ? type : d.getClassName(); }
        private String name(Description d) { return d.getMethodName() == null ? "classMethod" : d.getMethodName(); }

        @Override public synchronized void testStarted(Description d) { started.put(d, System.nanoTime()); begin(type(d), name(d)); }

        @Override public synchronized void testFinished(Description d) { add(d, odd.remove(d), skipped.remove(d)); }

        @Override public synchronized void testFailure(Failure f) {
            // Outside of any test: in @BeforeClass, say.
            if (started.containsKey(f.getDescription())) odd.putIfAbsent(f.getDescription(), f); else add(f.getDescription(), f, false);
        }

        @Override public synchronized void testAssumptionFailure(Failure f) {
            Description d = f.getDescription();
            if (started.containsKey(d)) skipped.add(d); else testIgnored(d);
        }

        @Override public synchronized void testIgnored(Description d) {
            if (d.getMethodName() != null) { add(d, null, true); return; }
            // A whole class: it counts by its tests.
            Class<?> c = d.getTestClass();
            if (c != null) for (Method m : c.getMethods()) if (m.isAnnotationPresent(Test.class)) add(Description.createTestDescription(c, m.getName()), null, true);
        }

        private void add(Description d, Failure f, boolean skip) {
            Long from = started.remove(d);
            Throwable e = f == null ? null : f.getException();
            end(type(d), name(d), name(d), from == null ? 0 : (System.nanoTime() - from) / 1e9, f != null ? "failed" : skip ? "skipped" : "passed", e, "");
        }
    }
}
