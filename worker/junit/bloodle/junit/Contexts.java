package bloodle.junit;

import java.util.*;
import org.springframework.context.*;
import org.springframework.test.context.*;

/**
 * For `--affected`: which classes the Spring context of each test class is made of. Spring's tests find this listener in
 * META-INF/spring.factories; a test class that chose its own listeners leaves nothing here, and is then run every time.
 */
public final class Contexts implements TestExecutionListener {
    /** By test class; null unless wanted. */
    static volatile Map<String, Set<String>> found;
    private static final Map<Object, Set<String>> KNOWN = new WeakHashMap<>();
    /** With `--hot`: the test classes whose context is not to be kept for the next run. */
    static volatile Set<String> evict = Collections.emptySet();

    @Override public void afterTestClass(TestContext context) {
        note(context);
        // Closed with its database: what these tests left in it is gone before they run again.
        if (evict.contains(context.getTestClass().getName())) context.markApplicationContextDirty(org.springframework.test.annotation.DirtiesContext.HierarchyMode.EXHAUSTIVE);
    }

    private static void note(TestContext context) {
        Map<String, Set<String>> to = found;
        if (to == null) return;
        try {
            // Asking for a context that is gone would make a new one.
            if (!context.hasApplicationContext()) return;
            Set<String> names = new TreeSet<>();
            List<String> beans = new ArrayList<>();
            for (ApplicationContext c = context.getApplicationContext(); c != null; c = c.getParent()) {
                names.addAll(classes(c));
                beans.addAll(new TreeSet<>(Arrays.asList(((ConfigurableApplicationContext) c).getBeanFactory().getBeanDefinitionNames())));
            }
            // Test classes that share a context have the same one here.
            names.add("=" + beans.size() + "-" + Integer.toHexString(beans.hashCode()));
            synchronized (to) { to.computeIfAbsent(context.getTestClass().getName(), k -> new TreeSet<>()).addAll(names); }
        } catch (Throwable e) {
            // Another Spring than expected: nothing is known about this test then.
        }
    }

    private static Set<String> classes(ApplicationContext context) {
        synchronized (KNOWN) {
            Set<String> names = KNOWN.get(context);
            if (names != null) return names;
            names = new TreeSet<>();
            org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans = ((ConfigurableApplicationContext) context).getBeanFactory();
            for (String b : beans.getBeanDefinitionNames()) {
                add(names, beans.getType(b, false));
                String made = beans.getMergedBeanDefinition(b).getBeanClassName();
                if (made != null) names.add(made);
            }
            for (String b : beans.getSingletonNames()) { Object o = beans.getSingleton(b); if (o != null) add(names, o.getClass()); }
            KNOWN.put(context, names);
            return names;
        }
    }

    /** With what it extends and implements: a proxy or a mock only shows there what it stands for. */
    private static void add(Set<String> names, Class<?> c) {
        if (c == null || c.getName().startsWith("java.") || !names.add(c.getName())) return;
        add(names, c.getSuperclass());
        for (Class<?> i : c.getInterfaces()) add(names, i);
    }
}
