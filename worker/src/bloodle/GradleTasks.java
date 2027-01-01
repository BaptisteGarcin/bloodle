package bloodle;

import java.io.*;
import java.lang.reflect.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Runs a few tasks in the project's own Gradle, over a connection kept open: starting its command line
 * costs more than most tasks. Reflection again, since each project brings its own version.
 */
final class GradleTasks {
    private static final Map<String, ClassLoader> LOADERS = new ConcurrentHashMap<>();
    private static final Map<String, Object> CONNECTIONS = new ConcurrentHashMap<>();
    private static final String API = "org.gradle.tooling.";

    /** One run at a time for a project: a second would start its own daemon. */
    private static final Map<String, Object> TURNS = new ConcurrentHashMap<>();

    private static Object turn(Request req) {
        return TURNS.computeIfAbsent(req.get("dir", ""), k -> new Object());
    }

    /** Starts the daemon, if it has left, ahead of the tasks that will want it. */
    static void wake(Request req) {
        String home = req.get("home", ""), java = req.get("java", "");
        if (home.isEmpty() || !Files.isDirectory(Path.of(home, "lib")) || !Files.isDirectory(Path.of(java))) return;
        synchronized (turn(req)) {
            try {
                connected(req, Tests.environment(req), home, java, OutputStream.nullOutputStream());
            } catch (Exception e) {
                // Only a head start.
                if (System.getenv("BLOODLE_DEBUG") != null) e.printStackTrace();
            }
        }
    }

    static String run(Request req, Consumer<String> log) throws Exception {
        synchronized (turn(req)) {
            return alone(req, log);
        }
    }

    private static String alone(Request req, Consumer<String> log) throws Exception {
        Map<String, String> env = Tests.environment(req);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Boolean passed = null;
        String home = req.get("home", ""), java = req.get("java", "");
        if (!home.isEmpty() && Files.isDirectory(Path.of(home, "lib")) && Files.isDirectory(Path.of(java))) {
            try {
                passed = connected(req, env, home, java, out);
            } catch (ReflectiveOperationException | RuntimeException e) {
                if (System.getenv("BLOODLE_DEBUG") != null) e.printStackTrace();
                out.reset();
            }
        }
        if (passed == null) passed = commandLine(req, env, out);
        out.toString(StandardCharsets.UTF_8).lines().forEach(log);
        return passed ? "ok" : "failed";
    }

    /** Null when the connection itself did not work. */
    private static Boolean connected(Request req, Map<String, String> env, String home, String java, OutputStream out) throws ReflectiveOperationException {
        ClassLoader loader = LOADERS.computeIfAbsent(home, h -> {
            try (var jars = Files.list(Path.of(h, "lib"))) {
                List<URL> urls = new ArrayList<>();
                for (Path p : (Iterable<Path>) jars.filter(f -> f.toString().endsWith(".jar")).sorted()::iterator) urls.add(p.toUri().toURL());
                return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        String user = env.getOrDefault("GRADLE_USER_HOME", "");
        File userHome = user.isEmpty() ? new File(System.getProperty("user.home"), ".gradle") : new File(user);
        Object connection = CONNECTIONS.computeIfAbsent(home + "\n" + userHome + "\n" + req.get("dir"), k -> {
            try {
                Object c = loader.loadClass(API + "GradleConnector").getMethod("newConnector").invoke(null);
                for (var step : List.of(Map.entry("forProjectDirectory", new File(req.get("dir"))), Map.entry("useInstallation", new File(home)), Map.entry("useGradleUserHomeDir", userHome)))
                    c = loader.loadClass(API + "GradleConnector").getMethod(step.getKey(), File.class).invoke(c, step.getValue());
                return loader.loadClass(API + "GradleConnector").getMethod("connect").invoke(c);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        Class<?> type = loader.loadClass(API + "BuildLauncher"), op = loader.loadClass(API + "LongRunningOperation");
        Object build = loader.loadClass(API + "ProjectConnection").getMethod("newBuild").invoke(connection);
        op.getMethod("setJavaHome", File.class).invoke(build, new File(java));
        op.getMethod("setEnvironmentVariables", Map.class).invoke(build, env);
        op.getMethod("withArguments", String[].class).invoke(build, (Object) req.all("arg").toArray(String[]::new));
        op.getMethod("setStandardOutput", OutputStream.class).invoke(build, out);
        op.getMethod("setStandardError", OutputStream.class).invoke(build, out);
        try {
            type.getMethod("run").invoke(build);
            return true;
        } catch (InvocationTargetException e) {
            if (loader.loadClass(API + "BuildException").isInstance(e.getCause())) return false;
            if (System.getenv("BLOODLE_DEBUG") != null) e.getCause().printStackTrace();
            return null;
        }
    }

    private static boolean commandLine(Request req, Map<String, String> env, OutputStream out) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(Host.gradle(req.get("program")), "-p", req.get("dir")));
        cmd.addAll(req.all("arg"));
        ProcessBuilder b = new ProcessBuilder(cmd).directory(new File(req.get("dir"))).redirectErrorStream(true);
        b.redirectInput(Host.NOTHING);
        b.environment().clear();
        b.environment().putAll(env);
        Process p = b.start();
        p.getInputStream().transferTo(out);
        return p.waitFor() == 0;
    }
}
