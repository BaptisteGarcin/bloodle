package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** AspectJ over classes just compiled, as the Freefair plugin has Gradle's compile tasks do. */
final class Weave {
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
            ProcessBuilder b = new ProcessBuilder(Path.of(req.get("weavejdk"), "bin", "java").toString(), "-cp", weave.get(0), "org.aspectj.tools.ajc.Main", "-argfile", file.toString());
            Process p = b.redirectErrorStream(true).start();
            String said = new String(p.getInputStream().readAllBytes(), Host.printed(req.get("weavejdk"), b.command())).strip();
            if (!said.isEmpty()) log.accept(said);
            return p.waitFor() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            Files.delete(file);
        }
    }
}
