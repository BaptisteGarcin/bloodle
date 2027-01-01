package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Spring's AOT processing, started as Gradle's task would: a JVM of its own, on the same classpath, after its output
 * folders are deleted. A class archive of the libraries saves it most of their loading. Whatever fails, Gradle runs
 * the task again and says why.
 */
final class Aot {
    static String run(Request req, Consumer<String> log) throws IOException, InterruptedException {
        for (File out : req.files("out")) {
            JavaCompiler.deleteTree(out.toPath());
            // Gradle makes them before the task runs, filled or not.
            Files.createDirectories(out.toPath());
        }
        String java = req.get("java");
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(java, "bin", "java").toString());
        // It runs for a few seconds: the quick compiler is enough, and marking the heap each time class data grows is
        // wasted. The project's own settings win.
        cmd.add("-XX:TieredStopAtLevel=1");
        cmd.add("-XX:MetaspaceSize=256m");
        cmd.addAll(req.all("jvmarg"));
        List<String> classpath = new ArrayList<>(req.all("classpath"));
        Map<String, String> env = Tests.environment(req);
        List<String> jars = classpath.stream().filter(c -> c.endsWith(".jar") && new File(c).isFile()).toList();
        Path archive = Tests.archivable(req, cmd, env, jars), list = null;
        // Apart from the tests' one for the same jars: other classes are loaded here.
        if (archive != null) archive = archive.resolveSibling("aot-" + archive.getFileName());
        if (archive != null && Files.exists(archive)) {
            List<String> folders = classpath.stream().filter(c -> !jars.contains(c)).toList();
            if (!Tests.hidden(Path.of(archive + ".names"), folders)) {
                // As for tests: a JVM only takes the archive if its jars come first.
                classpath = new ArrayList<>(jars);
                classpath.addAll(folders);
                cmd.addAll(1, List.of("-XX:SharedArchiveFile=" + archive, "-Xlog:cds=off"));
                archive.toFile().setLastModified(System.currentTimeMillis());
            }
        } else if (archive != null && !Files.exists(Path.of(archive + ".no"))) {
            Files.createDirectories(archive.getParent());
            list = Files.createTempFile(archive.getParent(), "", ".list");
            cmd.add(1, "-XX:DumpLoadedClassList=" + list);
        }
        cmd.addAll(List.of("-cp", String.join(File.pathSeparator, classpath), req.get("main")));
        cmd.addAll(req.all("arg"));
        ProcessBuilder b = new ProcessBuilder(Host.fit(java, cmd, Tests.home.resolve("args")))
            .directory(new File(req.get("cwd"))).redirectErrorStream(true);
        b.environment().clear();
        b.environment().putAll(env);
        Process p = b.start();
        p.getOutputStream().close();
        List<String> said = new ArrayList<>();
        try (var out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = out.readLine()) != null; ) said.add(line);
        } finally {
            p.destroy();
        }
        if (p.waitFor() != 0) {
            if (list != null) Files.deleteIfExists(list);
            return "failed";
        }
        for (String line : said) log.accept("out: " + line);
        if (list != null) Archives.later(list, archive, java, jars);
        return "ok";
    }
}
