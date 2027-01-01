package bloodle;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/** A tool's class loader, which can link all it loaded. The class archive is written as the JVM ends, and the JVM leaves
 * what another loader than its own loaded as it is. A class that was looked at but never linked, such as the outer one that
 * Kotlin's reflection asks about, goes in with pointers to the classes it named. A later worker then hands one loader a
 * class that points into another's: "disagree on InnerClasses attribute". Linked classes are stored clean. */
final class Loader extends URLClassLoader {
    private static final Set<Loader> ALL = Collections.newSetFromMap(new WeakHashMap<>());
    private final Queue<Class<?>> defined = new ConcurrentLinkedQueue<>();

    static { registerAsParallelCapable(); }

    Loader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
        synchronized (ALL) { ALL.add(this); }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        Class<?> found = super.findClass(name);
        defined.add(found);
        return found;
    }

    /** Before the JVM ends. */
    static void linkAll() {
        // A loader nothing holds any more goes now, and its classes stay out of the archive.
        System.gc();
        List<Loader> loaders;
        synchronized (ALL) { loaders = new ArrayList<>(ALL); }
        // Once over: what linking loads now has not been looked at, and so names nothing yet.
        for (Loader l : loaders) {
            for (Class<?> c : l.defined.toArray(Class<?>[]::new)) {
                // Asking what it declares links a class, without running anything of it. Of an interface, Java answers
                // "no constructors" by itself.
                try {
                    if (c.isInterface()) c.getDeclaredMethods(); else c.getDeclaredConstructors();
                } catch (LinkageError | RuntimeException e) {
                    // A part it can do without is missing: the class is linked all the same.
                } catch (OutOfMemoryError e) {
                    // No archive is better than one with classes left unlinked.
                    Runtime.getRuntime().halt(0);
                }
            }
        }
    }
}
