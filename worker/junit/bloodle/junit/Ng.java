package bloodle.junit;

import java.lang.reflect.*;
import java.util.*;
import org.testng.*;
import org.testng.annotations.*;

/** Runs a module's tests with TestNG, all in one suite, as Gradle does. */
public final class Ng extends Runner {
    public static void main(String[] args) throws Exception { new Ng().serve(args); }

    private boolean any;

    @Override String above() { return "Gradle suite > Gradle test > "; }

    @Override boolean run() throws Exception {
        List<Class<?>> classes = new ArrayList<>();
        for (String n : names()) {
            if (!takes(n)) continue;
            // Gradle only reads the class file, and does not trip over a helper whose library is not there.
            try { Class<?> c = Class.forName(n, false, ClassLoader.getSystemClassLoader()); if (isTest(c)) classes.add(c); } catch (LinkageError | ClassNotFoundException e) { continue; }
        }
        if (classes.isEmpty()) return false;
        TestNG ng = new TestNG(false);
        ng.setDefaultSuiteName("Gradle suite");
        ng.setDefaultTestName("Gradle test");
        ng.setVerbose(0);
        if (options.containsKey("group\t+")) ng.setGroups(String.join(",", options.get("group\t+")));
        if (options.containsKey("group\t-")) ng.setExcludedGroups(String.join(",", options.get("group\t-")));
        for (String o : options.getOrDefault("ng\t+", Collections.emptyList())) {
            String value = o.substring(o.indexOf('=') + 1);
            switch (o.substring(0, o.indexOf('='))) {
                // An enum in some versions, text in others.
                case "policy":
                    for (Method m : TestNG.class.getMethods()) if (m.getName().equals("setConfigFailurePolicy") && m.getParameterCount() == 1) {
                        Class<?> kind = m.getParameterTypes()[0];
                        Object policy = value;
                        if (kind.isEnum()) for (Object c : kind.getEnumConstants()) if (c.toString().equalsIgnoreCase(value)) policy = c;
                        m.invoke(ng, policy);
                        break;
                    }
                    break;
                case "ordered": ng.setPreserveOrder(Boolean.parseBoolean(value)); break;
                case "grouped": ng.setGroupByInstances(Boolean.parseBoolean(value)); break;
                case "listener": listen(ng, Class.forName(value).getDeclaredConstructor().newInstance()); break;
                default: throw new IllegalArgumentException(o);
            }
        }
        if (filtered()) listen(ng, new Asked());
        listen(ng, new Listener());
        ng.setTestClasses(classes.toArray(new Class<?>[0]));
        ng.run();
        return any;
    }

    /** What `addListener` takes has changed over time. */
    private static void listen(TestNG ng, Object listener) throws ReflectiveOperationException {
        for (Class<?> kind : new Class<?>[] {ITestNGListener.class, Object.class}) {
            Method m;
            try { m = TestNG.class.getMethod("addListener", kind); } catch (NoSuchMethodException e) { continue; }
            m.invoke(ng, listener);
            return;
        }
        throw new NoSuchMethodException("addListener");
    }

    private static boolean isTest(Class<?> c) {
        if (Modifier.isAbstract(c.getModifiers()) || c.isAnnotation()) return false;
        for (Class<?> at = c; at != null && at != Object.class; at = at.getSuperclass()) {
            if (at.isAnnotationPresent(Test.class)) return true;
            for (Method m : at.getDeclaredMethods()) if (m.isAnnotationPresent(Test.class) || m.isAnnotationPresent(Factory.class)) return true;
            for (Constructor<?> m : at.getDeclaredConstructors()) if (m.isAnnotationPresent(Factory.class)) return true;
        }
        return false;
    }

    /** Leaves the tests the command line and the build ask for. */
    private final class Asked implements IMethodInterceptor {
        @Override public List<IMethodInstance> intercept(List<IMethodInstance> all, ITestContext context) {
            List<IMethodInstance> left = new ArrayList<>();
            for (IMethodInstance m : all) if (wants(m.getMethod().getTestClass().getName() + "." + m.getMethod().getMethodName())) left.add(m);
            return left;
        }
    }

    private final class Listener implements ITestListener, IConfigurationListener {
        /** Told before a test starts, when its number is still right. */
        private final Map<ITestResult, String> names = Collections.synchronizedMap(new IdentityHashMap<>());

        private String type(ITestResult r) { return r.getTestClass().getName(); }

        /** Gradle's name for one case of a test with parameters: `test[1](a, b)`. */
        private String name(ITestResult r) {
            Object[] with = r.getParameters();
            if (with == null || with.length == 0) return r.getName();
            StringJoiner all = new StringJoiner(", ", r.getName() + "[" + r.getMethod().getCurrentInvocationCount() + "](", ")");
            for (Object o : with) {
                String s;
                try { s = o == null ? "null" : o.toString(); } catch (Exception e) { s = o.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(o)); }
                all.add(s);
            }
            return all.toString();
        }

        private void done(ITestResult r, String state) {
            any = true;
            String known = names.remove(r), name = known == null ? name(r) : known;
            end(type(r), name, name, Math.max(0, r.getEndMillis() - r.getStartMillis()) / 1e3, state, state.equals("failed") ? r.getThrowable() : null, "");
        }

        @Override public void onTestStart(ITestResult r) { any = true; names.put(r, name(r)); begin(type(r), names.get(r)); }
        @Override public void onTestSuccess(ITestResult r) { done(r, "passed"); }
        @Override public void onTestFailure(ITestResult r) { done(r, "failed"); }
        @Override public void onTestSkipped(ITestResult r) { done(r, "skipped"); }
        @Override public void onTestFailedButWithinSuccessPercentage(ITestResult r) { done(r, "passed"); }
        @Override public void onConfigurationFailure(ITestResult r) { done(r, "failed"); }
        @Override public void onConfigurationSuccess(ITestResult r) { }
        @Override public void onConfigurationSkip(ITestResult r) { }
        @Override public void onStart(ITestContext c) { }
        @Override public void onFinish(ITestContext c) { }
    }
}
