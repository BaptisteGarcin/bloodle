package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * `--affected`: which test classes have passed with exactly the code they can reach. A class is known by a hash of all the
 * project classes it leads to, of the settings, of the jars and of every resource. One that leads to code whose effects its
 * references do not tell (reflection by name, files, Spring, any library not listed here) depends on every class.
 */
final class Affected {
    /** What only calls the project's code through what it was handed. */
    private static final List<String> PLAIN = List.of("java/", "kotlin/", "kotlinx/coroutines/", "org/junit/jupiter/", "org/junit/Test", "org/junit/Assert",
        "org/junit/Before", "org/junit/After", "org/junit/Ignore", "org/junit/Rule", "org/junit/rules/", "org/opentest4j/", "org/apiguardian/", "org/assertj/", "org/hamcrest/",
        "org/mockito/", "org/awaitility/", "org/slf4j/", "org/jetbrains/annotations/", "org/jspecify/", "org/reactivestreams/", "reactor/", "io/reactivex/",
        "javax/annotation/", "jakarta/annotation/", "com/google/errorprone/annotations/");
    /** Among those, what finds classes by name or reads files. */
    private static final List<String> BLIND = List.of("java/lang/ClassLoader", "java/lang/Process", "java/util/ServiceLoader", "java/util/ResourceBundle", "java/util/jar/", "java/util/zip/ZipFile",
        "java/net/URLClassLoader", "java/io/File", "java/io/RandomAccessFile", "java/io/ObjectInputStream", "java/nio/file/", "java/nio/channels/FileChannel", "java/sql/", "java/beans/",
        "kotlin/io/", "kotlin/reflect/full/", "kotlin/reflect/jvm/", "org/junit/jupiter/api/io/");
    private static final Set<String> BY_NAME = Set.of("forName", "loadClass", "findClass", "defineClass");

    private final Map<String, String> hashes = new TreeMap<>();
    private final Map<String, Set<String>> leads = new HashMap<>();
    private final Set<String> blind = new HashSet<>();
    private final Set<String> named = new TreeSet<>();
    private String base;
    private String all;

    /** Reads what the tests will see. */
    static Affected read(String key, List<String> classpath) throws IOException {
        Affected a = new Affected();
        StringBuilder base = new StringBuilder(key);
        Map<String, ClassInfo> infos = new HashMap<>();
        List<byte[]> texts = new ArrayList<>();
        for (String c : classpath) {
            Path dir = Path.of(c);
            if (!Files.isDirectory(dir)) {
                File f = dir.toFile();
                base.append('\n').append(c).append(' ').append(f.length()).append(' ').append(f.lastModified());
                continue;
            }
            List<Path> files;
            try (var walk = Files.walk(dir)) { files = walk.filter(Files::isRegularFile).sorted().toList(); }
            for (Path f : files) {
                String name = dir.relativize(f).toString().replace(File.separatorChar, '/');
                byte[] bytes = Files.readAllBytes(f);
                if (!name.endsWith(".class") || name.endsWith("module-info.class")) {
                    if (name.endsWith(".kotlin_module")) continue;
                    base.append('\n').append(name).append(' ').append(Hash.of(bytes));
                    texts.add(bytes);
                    continue;
                }
                ClassInfo info = ClassInfo.full(bytes);
                // The first one on the classpath is the one that is used.
                if (infos.putIfAbsent(info.name, info) == null) a.hashes.put(info.name, Hash.of(bytes));
            }
        }
        // A resource may name a class to load: a service, an extension, a setting.
        for (byte[] t : texts)
            for (String word : new String(t, StandardCharsets.ISO_8859_1).split("[^\\w.$/-]+")) {
                String n = word.replace('.', '/');
                if (a.hashes.containsKey(n)) a.named.add(n);
            }
        for (ClassInfo info : infos.values()) {
            Set<String> to = new TreeSet<>();
            for (String r : info.refs) {
                if (a.hashes.containsKey(r)) to.add(r);
                // ClassInfo starts at every L of a descriptor: `Lp/Lib;` also gives `ib`, and `<L:Lp/A;>` gives `:Lp/A`.
                else if (r.indexOf('/') < 0 || r.indexOf(':') >= 0 || info.refs.stream().anyMatch(o -> o.endsWith("L" + r))) continue;
                else if (BLIND.stream().anyMatch(r::startsWith) || PLAIN.stream().noneMatch(r::startsWith)) a.blind.add(info.name);
            }
            for (String s : info.strings) {
                if (BY_NAME.contains(s)) a.blind.add(info.name);
                // @MethodSource("a.Other#method")
                int end = s.indexOf('#');
                String n = (end < 0 ? s : s.substring(0, end)).replace('.', '/');
                if (a.hashes.containsKey(n) && !n.equals(info.name)) to.add(n);
            }
            a.leads.put(info.name, to);
        }
        // Classes in one file are one test class here, whether or not they name each other.
        for (String n : a.hashes.keySet()) if (!top(n).equals(n) && a.leads.containsKey(top(n))) a.leads.get(top(n)).add(n);
        a.base = Hash.of(base.toString());
        a.all = Hash.of(a.base + a.hashes);
        return a;
    }

    /** The outermost class of a name. */
    static String top(String name) {
        int at = name.indexOf('$', name.lastIndexOf('/') + 2);
        return at < 0 ? name : name.substring(0, at);
    }

    /** Changes whenever something this test class can reach does. */
    private String mark(String test) {
        Set<String> seen = new TreeSet<>();
        Deque<String> todo = new ArrayDeque<>(named);
        todo.add(test);
        StringBuilder text = new StringBuilder(base);
        while (!todo.isEmpty()) {
            String n = todo.pop();
            if (!seen.add(n)) continue;
            if (blind.contains(n)) return all;
            todo.addAll(leads.get(n));
        }
        for (String n : seen) text.append('\n').append(n).append(' ').append(hashes.get(n));
        return Hash.of(text.toString());
    }

    private static String shown(Path report) {
        String n = report.getFileName().toString();
        return n.startsWith("TEST-") && n.endsWith(".xml") ? top(n.substring(5, n.length() - 4).replace('.', '/')) : "";
    }

    /** Test classes by whether all their reports say they passed. */
    private static Map<String, Boolean> results(Path reports) throws IOException {
        Map<String, Boolean> out = new TreeMap<>();
        if (!Files.isDirectory(reports)) return out;
        try (var files = Files.newDirectoryStream(reports, "TEST-*.xml")) {
            for (Path f : files) {
                String head = "";
                try (BufferedReader r = Files.newBufferedReader(f)) {
                    for (String l; (l = r.readLine()) != null; ) if (l.startsWith("<testsuite ")) { head = l; break; }
                }
                out.merge(shown(f), head.contains(" failures=\"0\"") && head.contains(" errors=\"0\""), Boolean::logicalAnd);
            }
        }
        return out;
    }

    /** The test classes that need not run: what they reach is what they last passed with, and their reports are still there. */
    Set<String> settled(Path record, Path reports) throws IOException {
        Set<String> out = new TreeSet<>();
        if (!Files.exists(record)) return out;
        Map<String, Boolean> results = results(reports);
        for (String line : Files.readAllLines(record)) {
            int at = line.indexOf(' ');
            String name = line.substring(at + 1);
            if (hashes.containsKey(name) && results.getOrDefault(name, false) && line.substring(0, at).equals(mark(name))) out.add(name);
        }
        return out;
    }

    /** Removes the reports of all other classes. */
    static void clear(Path reports, Set<String> settled) throws IOException {
        if (!Files.isDirectory(reports)) return;
        List<Path> files;
        try (var list = Files.list(reports)) { files = list.toList(); }
        for (Path f : files) if (!settled.contains(shown(f))) JavaCompiler.deleteTree(f);
    }

    /** Writes down what has passed, from the reports of this run and the ones kept. */
    void record(Path record, Path reports) throws IOException {
        List<String> lines = new ArrayList<>();
        results(reports).forEach((name, passed) -> { if (passed && hashes.containsKey(name)) lines.add(mark(name) + " " + name); });
        Files.createDirectories(record.getParent());
        Files.write(record, lines);
    }
}
