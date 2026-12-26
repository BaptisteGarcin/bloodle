package bloodle.junit;

import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.*;
import org.junit.runner.manipulation.*;
import org.junit.runner.notification.*;

/** Runs a module's tests with JUnit 4 alone, for builds that don't use the JUnit Platform. */
public final class Old extends Runner {
    public static void main(String[] args) throws Exception { new Old().serve(args); }

    @Override boolean run() throws Exception {
        Listener listener = new Listener();
        boolean any = false;
        Set<String> failed = new LinkedHashSet<>();
        for (String id : again) failed.add(id.substring(0, id.lastIndexOf('.')));
        for (String n : again.isEmpty() ? names() : failed) {
            if (!takes(n)) continue;
            Class<?> c;
            // Gradle only reads the class file, and does not trip over a helper whose library is not there.
            try { c = Class.forName(n, false, ClassLoader.getSystemClassLoader()); if (!isTest(c) || enclosed(c)) continue; } catch (LinkageError | ClassNotFoundException e) { continue; }
            Request request = Request.aClass(c);
            if (!again.isEmpty()) request = request.filterWith(new Filter() {
                @Override public boolean shouldRun(Description d) { return d.isTest() ? again.contains(id(d)) : d.getChildren().stream().anyMatch(this::shouldRun); }
                @Override public String describe() { return "tests that failed"; }
            });
            if (filtered()) request = request.filterWith(new Filter() {
                @Override public boolean shouldRun(Description d) {
                    if (d.isTest()) return wants(d.getMethodName() == null ? d.getClassName() : d.getClassName() + "." + plain(d.getMethodName()));
                    return d.getChildren().stream().anyMatch(this::shouldRun);
                }
                @Override public String describe() { return "tests asked for"; }
            });
            if (options.containsKey("category\t+") || options.containsKey("category\t-")) request = request.filterWith(new Categories());
            org.junit.runner.Runner runner = request.getRunner();
            if (nothing(runner)) continue;
            // What the filter leaves of a class without such a test: an error that says so.
            if (filtered() && runner.getDescription().getChildren().stream().allMatch(d -> "initializationError".equals(d.getMethodName())) && !wants(n) ) continue;
            any = true;
            listener.type = n;
            now(n);
            // One for each class: Mockito's runner, for one, leaves a listener of its own behind.
            RunNotifier notifier = new RunNotifier();
            notifier.addListener(listener);
            runner.run(notifier);
        }
        return any;
    }

    /** Names a test for another try: a plain method of a class that runs by itself. Any other has none. */
    private static String id(Description d) {
        Class<?> c = d.getTestClass();
        if (c == null || d.getMethodName() == null) return "";
        for (Method m : c.getMethods()) if (m.getName().equals(d.getMethodName()) && m.getParameterCount() == 0 && m.isAnnotationPresent(Test.class)) return c.getName() + "." + m.getName();
        return "";
    }

    /** What JUnit makes of a class whose filter leaves nothing. */
    private static boolean nothing(org.junit.runner.Runner r) {
        return r instanceof org.junit.internal.runners.ErrorReportingRunner && !r.getDescription().getChildren().isEmpty()
            && r.getDescription().getChildren().get(0).getTestClass() == Filter.class;
    }

    /** Gradle's rule: a test has the categories of its method and of its class, and those they extend. */
    private final class Categories extends Filter {
        private final List<Class<?>> with = load("category\t+"), without = load("category\t-");

        private List<Class<?>> load(String kind) {
            List<Class<?>> all = new ArrayList<>();
            for (String n : options.getOrDefault(kind, Collections.emptyList()))
                try { all.add(Class.forName(n, false, ClassLoader.getSystemClassLoader())); } catch (ClassNotFoundException e) { throw new IllegalArgumentException("Can't load category class [" + n + "].", e); }
            return all;
        }

        @Override public boolean shouldRun(Description d) {
            if (!d.isTest()) return d.getChildren().stream().anyMatch(this::shouldRun);
            Set<Class<?>> own = new HashSet<>();
            org.junit.experimental.categories.Category here = d.getAnnotation(org.junit.experimental.categories.Category.class);
            if (here != null) Collections.addAll(own, here.value());
            if (d.getTestClass() != null) {
                org.junit.experimental.categories.Category above = d.getTestClass().getAnnotation(org.junit.experimental.categories.Category.class);
                if (above != null) Collections.addAll(own, above.value());
            }
            return (with.isEmpty() || any(with, own)) && !any(without, own);
        }

        private boolean any(List<Class<?>> wanted, Set<Class<?>> own) { return own.stream().anyMatch(o -> wanted.stream().anyMatch(w -> w.isAssignableFrom(o))); }

        @Override public String describe() { return "categories"; }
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
            end(type(d), name(d), name(d), from == null ? 0 : (System.nanoTime() - from) / 1e9, f != null ? "failed" : skip ? "skipped" : "passed", e, f != null && type(d).equals(type) ? id(d) : "");
        }
    }
}
