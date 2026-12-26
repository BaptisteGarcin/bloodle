package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.spi.ToolProvider;

/**
 * What `--hot` needs to tell whether a JVM that has run tests may run them again after an edit: only method bodies may have
 * changed, and none of those that ran when objects were set up.
 */
final class HotTests {
    /** Every file of the folders on a classpath. Jars are part of a plan's key. */
    static Map<String, byte[]> files(List<String> classpath) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (String entry : classpath) {
            Path dir = Path.of(entry);
            if (!Files.isDirectory(dir)) continue;
            try (var walk = Files.walk(dir)) {
                for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile).sorted()::iterator) files.put(entry + "\n" + dir.relativize(f), Files.readAllBytes(f));
            }
        }
        return files;
    }

    /** `redefine` orders for what changed, or null if the JVM can't take it. */
    static List<String> changes(Map<String, byte[]> before, Map<String, byte[]> now, List<String> why) throws IOException {
        if (!before.keySet().equals(now.keySet())) {
            why.add("files came or went");
            return null;
        }
        List<String> changed = new ArrayList<>();
        for (var e : now.entrySet()) {
            byte[] old = before.get(e.getKey()), fresh = e.getValue();
            if (Arrays.equals(old, fresh)) continue;
            int at = e.getKey().indexOf('\n');
            String file = e.getKey().substring(at + 1);
            if (!file.endsWith(".class") || !bodiesOnly(old, fresh)) {
                why.add(file + " changed in more than the body of a method");
                return null;
            }
            String name = file.substring(0, file.length() - 6).replace(File.separatorChar, '.');
            changed.add(name + "\t" + Path.of(e.getKey().substring(0, at), file));
        }
        return changed;
    }

    /** Set up once, and kept: beans, what runs after construction, and whole configurations. */
    private static final Pattern ONCE = Pattern.compile("Configuration;|SpringBootApplication;|/Bean;|PostConstruct|BeforeAll;|BeforeClass;");

    private static boolean bodiesOnly(byte[] old, byte[] fresh) throws IOException {
        String shape = ClassInfo.full(fresh).shape;
        return !ONCE.matcher(shape).find() && shape.equals(ClassInfo.full(old).shape) && setUp(old).equals(setUp(fresh));
    }

    /** The code of constructors and of the static initializer, as `javap` prints it, without its numbers into the constant pool. */
    private static String setUp(byte[] bytes) throws IOException {
        Path file = Files.createTempFile("bloodle", ".class");
        try {
            Files.write(file, bytes);
            StringWriter text = new StringWriter();
            PrintWriter to = new PrintWriter(text);
            // Without it nothing is known.
            if (ToolProvider.findFirst("javap").map(t -> t.run(to, to, "-c", "-p", "-constants", file.toString())).orElse(1) != 0) return "unknown " + file;
            to.flush();
            String name = ClassInfo.read(bytes).name.replace('/', '.');
            StringBuilder kept = new StringBuilder();
            for (String block : text.toString().split("\\R\\s*\\R")) {
                for (String part : block.split("(?m)(?=^  \\S)")) {
                    String head = part.lines().findFirst().orElse("");
                    if (head.contains(" " + name + "(") || head.startsWith("  " + name + "(") || head.contains("static {}")) kept.append(part.replaceAll("#\\d+(, +\\d+)?", "#").trim()).append('\n');
                }
            }
            return kept.toString();
        } finally {
            Files.delete(file);
        }
    }
}
