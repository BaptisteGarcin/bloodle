package bloodle;

import java.io.*;
import java.lang.reflect.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** AspectJ over classes just compiled, as the Freefair plugin has Gradle's compile tasks do. */
final class Weave {
    static boolean wanted(Request req) { return !req.all("weave").isEmpty(); }

    static boolean run(Request req, Consumer<String> log) throws IOException {
        List<String> weave = req.all("weave");
        if (weave.isEmpty()) return true;
        String out = req.get("out");
        List<String> args = new ArrayList<>(List.of("-inpath", out, "-d", out, "-classpath", String.join(File.pathSeparator, req.all("weaveclasspath"))));
        args.addAll(weave.subList(1, weave.size()));
        Path file = Files.createTempFile("bloodle", ".ajc");
        try {
            // An argument on each line, quoted as ajc reads them.
            Files.write(file, args, StandardCharsets.UTF_8);
            String jdk = req.get("weavejdk"), java = Path.of(jdk, "bin", "java").toString();
            List<String> jars = List.of(weave.get(0).split(File.pathSeparator));
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            int code;
            // ajc reads the JDK's own classes: it runs on the project's, not on the worker's.
            if (Host.level(jdk) >= 17) {
                List<String> jvm = List.of(java, "-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30");
                code = Kept.run(jvm, jars, req.all("weaveclasspath"), List.of("ajc", weave.get(0), file.toString()), text, null);
            } else {
                Process p = new ProcessBuilder(java, "-cp", weave.get(0), MAIN, "-argfile", file.toString()).redirectErrorStream(true).start();
                p.getInputStream().transferTo(text);
                code = p.waitFor();
            }
            String said = text.toString(Host.printed(jdk, List.of())).strip();
            if (!said.isEmpty()) log.accept(said);
            return code == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            Files.delete(file);
        }
    }

    private static final String MAIN = "org.aspectj.tools.ajc.Main";

    /** The other side, in a kept JVM. ajc holds on to what it has read in static fields: each job loads it anew. */
    static int apart(String classpath, String argfile) throws Exception {
        List<URL> urls = new ArrayList<>();
        for (String j : classpath.split(File.pathSeparator)) urls.add(Path.of(j).toUri().toURL());
        System.setProperty("java.class.path", classpath);
        int[] code = {1};
        try (URLClassLoader tool = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            // A thread of its own takes what ajc keeps for each thread along.
            Thread job = new Thread(() -> {
                try {
                    code[0] = ajc(tool.loadClass(MAIN), new String[] {"-argfile", argfile});
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }, "ajc");
            job.setContextClassLoader(tool);
            job.start();
            job.join();
        }
        return code[0];
    }

    private static int ajc(Class<?> main, String[] args) throws ReflectiveOperationException {
        Object it = main.getConstructor().newInstance();
        Method run = main.getMethod("runMain", String[].class, boolean.class);
        Field fails, errors;
        try {
            fails = main.getDeclaredField("lastFails");
            errors = main.getDeclaredField("lastErrors");
            fails.setAccessible(true);
            errors.setAccessible(true);
        } catch (NoSuchFieldException e) {
            // A version that only says how it went by ending its JVM: let it.
            run.invoke(it, args, true);
            return 1;
        }
        run.invoke(it, args, false);
        return fails.getInt(it) == 0 && errors.getInt(it) == 0 ? 0 : 1;
    }
}
