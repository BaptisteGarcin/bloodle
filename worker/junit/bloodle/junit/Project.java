package bloodle.junit;

import java.io.IOException;
import java.net.*;
import java.util.*;

/**
 * The project's folders and jars, apart from the libraries, for the run that records an AOT cache: the JVM only records with
 * jars on its class path, and only takes the cache with the same libraries first. Folders come first here, as on Gradle's
 * class path. In Java 8.
 */
final class Project extends URLClassLoader {
    static { ClassLoader.registerAsParallelCapable(); }

    Project(URL[] own) { super(own, ClassLoader.getSystemClassLoader()); }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null && findResource(name.replace('.', '/') + ".class") != null) c = findClass(name);
            if (c == null) return super.loadClass(name, resolve);
            if (resolve) resolveClass(c);
            return c;
        }
    }

    @Override public URL getResource(String name) {
        URL own = findResource(name);
        return own != null ? own : getParent().getResource(name);
    }

    @Override public Enumeration<URL> getResources(String name) throws IOException {
        List<URL> all = Collections.list(findResources(name));
        all.addAll(Collections.list(getParent().getResources(name)));
        return Collections.enumeration(all);
    }
}
