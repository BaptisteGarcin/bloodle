package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * `--affected`: which test classes have passed with exactly the code they can reach. A class is known by a hash of all the
 * project classes it leads to, of the settings, of the jars and of every resource. One that leads to code whose effects its
 * references do not tell (reflection by name, files, any library not listed here) depends on every class.
 *
 * A test with a Spring context reaches, besides, what that context is made of, which the last run wrote down (`Contexts`).
 * The same beans come back as long as nothing changes that decides on them: resources, settings, and what scans see of every
 * class (its annotations, its parents). Code that takes part in the decision is taken as reached by all these tests.
 */
final class Affected {
    /** What only calls the project's code through what it was handed. */
    private static final List<String> PLAIN = List.of("java/", "kotlin/", "kotlinx/coroutines/", "org/junit/jupiter/", "org/junit/Test", "org/junit/Assert",
        "org/junit/Before", "org/junit/After", "org/junit/Ignore", "org/junit/Rule", "org/junit/rules/", "org/opentest4j/", "org/apiguardian/", "org/assertj/", "org/hamcrest/",
        "org/mockito/", "io/mockk/", "com/ninjasquad/springmockk/", "org/awaitility/", "org/slf4j/", "org/apache/commons/logging/", "org/jetbrains/annotations/", "org/jspecify/", "org/reactivestreams/", "reactor/", "io/reactivex/",
        "javax/annotation/", "jakarta/annotation/", "com/google/errorprone/annotations/");
    /** Among those, what finds classes by name or reads files. */
    private static final List<String> BLIND = List.of("java/lang/ClassLoader", "java/lang/Process", "java/util/ServiceLoader", "java/util/ResourceBundle", "java/util/jar/", "java/util/zip/ZipFile",
        "java/net/URLClassLoader", "java/io/File", "java/io/RandomAccessFile", "java/io/ObjectInputStream", "java/nio/file/", "java/nio/channels/FileChannel", "java/sql/", "java/beans/",
        "kotlin/io/", "kotlin/reflect/full/", "kotlin/reflect/jvm/", "org/junit/jupiter/api/io/");
    /** Libraries that do find the project's classes, but by annotations, parents, resources or beans. */
    private static final List<String> FRAMEWORKS = List.of("org/springframework/", "jakarta/", "javax/persistence/", "javax/validation/", "javax/servlet/", "javax/transaction/", "javax/inject/", "javax/xml/bind/", "javax/sql/", "javax/cache/",
        "org/hibernate/annotations/", "org/hibernate/validator/constraints/", "com/fasterxml/jackson/annotation/", "com/fasterxml/jackson/core/", "com/fasterxml/jackson/databind/", "com/fasterxml/jackson/module/kotlin/", "tools/jackson/", "org/aspectj/lang/", "io/micrometer/", "com/github/benmanes/caffeine/");
    /** Among those, what looks for classes or files on its own. */
    private static final List<String> SEARCHES = List.of("org/springframework/core/io/", "org/springframework/core/type/classreading/", "org/springframework/util/ClassUtils", "org/springframework/util/ResourceUtils",
        "org/springframework/context/annotation/ClassPath", "org/springframework/cglib/", "org/springframework/aot/", "org/springframework/asm/", "jakarta/persistence/Persistence", "javax/persistence/Persistence", "com/fasterxml/jackson/databind/jsontype/", "tools/jackson/databind/jsontype/");
    /** What may start a context. */
    private static final List<String> STARTS = List.of("org/springframework/boot/", "org/springframework/context/", "org/springframework/test/", "org/springframework/web/context/", "jakarta/enterprise/", "jakarta/ejb/", "jakarta/servlet/ServletContainerInitializer");
    /** What starts another context than the one written down. */
    private static final List<String> OWN = List.of("org/springframework/boot/SpringApplication", "org/springframework/boot/builder/", "org/springframework/boot/test/context/runner/", "org/springframework/context/support/", "org/springframework/web/context/support/", "org/springframework/boot/web/context/", "org/springframework/boot/web/servlet/context/", "org/springframework/boot/web/reactive/context/",
        "org/springframework/context/annotation/AnnotationConfigApplicationContext", "org/springframework/test/context/TestContextManager", "org/springframework/test/web/servlet/setup/");
    /** Except in the application itself, whose main method no test calls: `runs` tells. */
    private static final Set<String> APPLICATION = Set.of("org/springframework/boot/autoconfigure/SpringBootApplication", "org/springframework/boot/SpringBootConfiguration", "org/springframework/boot/autoconfigure/EnableAutoConfiguration");
    /** A class that extends one of these and that an annotation names may decide what a context holds without being in it. */
    private static final List<String> DECIDERS = List.of("org/springframework/context/", "org/springframework/boot/", "org/springframework/core/", "org/springframework/beans/", "org/springframework/test/");
    /** Annotations on classes that only their own code or Spring's scan, which `shape` covers, looks at. */
    private static final List<String> SEEN = List.of("java/", "kotlin/", "org/springframework/", "com/fasterxml/jackson/annotation/", "org/junit/", "org/mockito/", "org/testcontainers/", "lombok/", "jakarta/validation/", "jakarta/annotation/", "jakarta/xml/bind/", "javax/xml/bind/", "org/jetbrains/annotations/", "org/jspecify/");
    /** Of these, a constant is the same for all tests of a JVM, whatever they do. */
    private static final List<String> STILL = List.of("java/lang/String;", "java/lang/Integer;", "java/lang/Long;", "java/lang/Short;", "java/lang/Byte;", "java/lang/Character;", "java/lang/Boolean;", "java/lang/Double;", "java/lang/Float;", "java/lang/Class;",
        "java/lang/invoke/", "java/math/", "java/time/", "java/util/Locale;", "java/util/UUID;", "java/util/regex/Pattern;", "java/net/URI;", "java/nio/charset/Charset;", "java/util/logging/Logger;", "java/lang/System$Logger;",
        "org/slf4j/Logger;", "org/slf4j/Marker;", "org/apache/commons/logging/Log;", "org/apache/logging/log4j/Logger;", "kotlin/reflect/");
    private static final String HINTS = "org/springframework/aot/hint/RuntimeHintsRegistrar";
    private static final Set<String> BY_NAME = Set.of("forName", "loadClass", "findClass", "defineClass");

    private static final String WORDS = "[^\\w.$/-]+";
    private static boolean in(List<String> starts, String name) { return starts.stream().anyMatch(name::startsWith); }

    private final Map<String, String> hashes = new TreeMap<>();
    private final Map<String, Set<String>> leads = new HashMap<>();
    private final Set<String> blind = new HashSet<>();
    /** Classes that may start a Spring context. */
    private final Set<String> starts = new HashSet<>();
    /** What every test with a context reaches, and what it does if there is a database behind. */
    private final Set<String> deciders = new TreeSet<>(), stored = new TreeSet<>();
    private String shapes;
    /** Classes with a static field in which one test may leave something for the next. */
    private final Set<String> holders = new TreeSet<>();
    /** By test class, the project's classes in its Spring context. The first is `+` with an entity manager, `-` without. */
    private final Map<String, Set<String>> contexts = new TreeMap<>();
    private final Set<String> named = new TreeSet<>();
    private String base;
    private String all;

    /** Reads what the tests will see. */
    static Affected read(String key, List<String> classpath, boolean aot) throws IOException {
        Affected a = new Affected();
        StringBuilder base = new StringBuilder(key);
        Map<String, ClassInfo> infos = new HashMap<>();
        List<byte[]> texts = new ArrayList<>(), factories = new ArrayList<>();
        for (String c : classpath) {
            Path dir = Path.of(c);
            // What Spring prepared for a native image; the tests of a JVM only read it if told to.
            if (!aot && dir.endsWith("aotTest")) continue;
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
                    // What only a context reads: whatever it names takes part in making one.
                    if (name.equals("META-INF/spring.factories") || name.startsWith("META-INF/spring/")) factories.add(bytes);
                    else texts.add(bytes);
                    continue;
                }
                ClassInfo info = ClassInfo.full(bytes);
                // The first one on the classpath is the one that is used.
                if (infos.putIfAbsent(info.name, info) == null) a.hashes.put(info.name, Hash.of(bytes));
            }
        }
        // A resource may name a class to load: a service, an extension, a setting.
        a.names(texts, a.named);
        a.names(factories, a.deciders);
        for (ClassInfo info : infos.values()) {
            Set<String> to = new TreeSet<>();
            // It only says what a native image must keep.
            boolean hints = info.parents.contains(HINTS);
            boolean application = info.notes.stream().anyMatch(APPLICATION::contains);
            if (info.runs) a.blind.add(info.name);
            for (String r : info.refs) {
                if (a.hashes.containsKey(r)) to.add(r);
                // ClassInfo starts at every L of a descriptor: `Lp/Lib;` also gives `ib`, and `<L:Lp/A;>` gives `:Lp/A`.
                else if (r.indexOf('/') < 0 || r.indexOf(':') >= 0 || info.refs.stream().anyMatch(o -> o.endsWith("L" + r))) continue;
                else if (hints && (r.equals("java/lang/ClassLoader") || r.startsWith("org/springframework/aot/") || !in(BLIND, r) && !in(SEARCHES, r))) continue;
                else if (in(BLIND, r) || in(SEARCHES, r) || !(in(PLAIN, r) || in(FRAMEWORKS, r))) a.blind.add(info.name);
                else if (!application && info.calls.contains(r) && in(OWN, r) && !r.startsWith("org/springframework/context/support/ResourceBundle") && !r.startsWith("org/springframework/context/support/ReloadableResource")) a.blind.add(info.name);
                else if (in(STARTS, r) && !r.startsWith("org/springframework/context/i18n/")) a.starts.add(info.name);
            }
            for (String s : info.strings) {
                if (BY_NAME.contains(s)) a.blind.add(info.name);
                // @MethodSource("a.Other#method"), an expression, some JSON.
                if (s.indexOf('.') < 0) continue;
                for (String word : s.split(WORDS)) {
                    String n = word.replace('.', '/');
                    if (a.hashes.containsKey(n) && !n.equals(info.name)) to.add(n);
                }
            }
            a.leads.put(info.name, to);
        }
        StringBuilder shapes = new StringBuilder();
        for (ClassInfo info : infos.values()) for (String line : info.shape.split("\n")) if (line.indexOf('@') >= 0) shapes.append(line);
        String annotations = shapes.toString();
        shapes.setLength(0);
        for (String n : a.hashes.keySet()) {
            ClassInfo info = infos.get(n);
            shapes.append(info.shape).append('\n');
            if (parents(info, infos).stream().anyMatch(p -> in(DECIDERS, p) && !p.equals(HINTS) && !p.equals("org/springframework/core/ParameterizedTypeReference")) && annotations.contains("L" + n + ";")) a.deciders.add(n);
            for (String note : info.notes) {
                if (note.startsWith("jakarta/persistence/") || note.startsWith("javax/persistence/")) a.stored.add(n);
                else if (!in(SEEN, note) && !a.hashes.containsKey(note)) a.deciders.add(n);
            }
        }
        a.shapes = Hash.of(shapes.toString());
        Map<String, List<ClassInfo>> under = new HashMap<>();
        for (ClassInfo info : infos.values()) for (String p : info.parents) under.computeIfAbsent(p, k -> new ArrayList<>()).add(info);
        // The compiler's own are synthetic.
        for (ClassInfo info : infos.values()) for (ClassInfo.Field f : info.fields) if ((f.access() & 0x1008) == 8 && !still(f, infos, under, new HashSet<>())) a.holders.add(info.name);
        // Classes in one file are one test class here, whether or not they name each other.
        for (String n : a.hashes.keySet()) if (!top(n).equals(n) && a.leads.containsKey(top(n))) a.leads.get(top(n)).add(n);
        a.base = Hash.of(base.toString());
        a.all = Hash.of(a.base + a.hashes);
        return a;
    }

    /** Whether what this field leads to never changes. */
    private static boolean still(ClassInfo.Field f, Map<String, ClassInfo> infos, Map<String, List<ClassInfo>> under, Set<String> seen) {
        if ((f.access() & 0x10) == 0) return false;
        String type = f.type();
        if (type.length() == 1) return true;
        return type.startsWith("L") && (in(STILL, type.substring(1)) || still(type.substring(1, type.length() - 1), infos, under, seen));
    }

    /** The same for an object of the project's: neither it nor any class it may be of has a field that does. */
    private static boolean still(String type, Map<String, ClassInfo> infos, Map<String, List<ClassInfo>> under, Set<String> seen) {
        ClassInfo info = infos.get(type);
        if (info == null || (info.access & 0x200) != 0) return false;
        if (!seen.add(type)) return true;
        for (ClassInfo.Field f : info.fields) if ((f.access() & 8) == 0 && !still(f, infos, under, seen)) return false;
        String parent = info.parents.get(0);
        if (!parent.equals("java/lang/Object") && !parent.equals("java/lang/Enum") && !parent.equals("java/lang/Record") && !still(parent, infos, under, seen)) return false;
        for (ClassInfo sub : under.getOrDefault(type, List.of())) if (!still(sub.name, infos, under, seen)) return false;
        return true;
    }

    private void names(List<byte[]> texts, Set<String> to) {
        for (byte[] t : texts)
            for (String word : new String(t, StandardCharsets.ISO_8859_1).split(WORDS)) {
                String n = word.replace('.', '/');
                if (hashes.containsKey(n)) to.add(n);
            }
    }

    /** What a class extends and implements outside the project, directly or not. */
    private static Set<String> parents(ClassInfo info, Map<String, ClassInfo> infos) {
        Set<String> out = new HashSet<>(), seen = new HashSet<>();
        Deque<String> todo = new ArrayDeque<>(info.parents);
        while (!todo.isEmpty()) {
            String p = todo.pop();
            if (!seen.add(p)) continue;
            if (infos.containsKey(p)) todo.addAll(infos.get(p).parents); else out.add(p);
        }
        return out;
    }

    /** The outermost class of a name. */
    static String top(String name) {
        int at = name.indexOf('$', name.lastIndexOf('/') + 2);
        return at < 0 ? name : name.substring(0, at);
    }

    /** The project's classes a test class can reach, or null if that could be any. */
    Set<String> reach(String test) {
        Set<String> seen = new TreeSet<>();
        Deque<String> todo = new ArrayDeque<>(named);
        todo.add(test);
        Set<String> context = contexts.get(test);
        if (context != null) {
            todo.addAll(deciders);
            if (context.contains("+")) todo.addAll(stored);
            // One that is gone changed the shapes.
            for (String n : context) if (hashes.containsKey(n)) todo.add(n);
        }
        while (!todo.isEmpty()) {
            String n = todo.pop();
            if (!seen.add(n)) continue;
            if (blind.contains(n) || (context == null && starts.contains(n))) return null;
            todo.addAll(leads.get(n));
        }
        return seen;
    }

    private static final String ANY = "=";

    /**
     * Where a test class may find what another one left behind in the same JVM: classes that hold something in static fields, and its
     * Spring context, by a name that starts with `=`. Null before it has run, if only that tells. `idle`: none of its tests ran.
     */
    Set<String> meets(String test, boolean ran, boolean idle) {
        Set<String> to = reach(test), out = new TreeSet<>(holders), context = contexts.getOrDefault(test, Set.of());
        if (to != null) out.retainAll(to);
        else if (!ran) return null;
        for (String n : context) if (n.startsWith("=")) out.add(n);
        if (to == null && context.isEmpty() && !idle && mayStart(test)) out.add(ANY);
        return out;
    }

    /** Whether what it names, near or far, may start a Spring context. */
    private boolean mayStart(String test) {
        Set<String> seen = new HashSet<>();
        Deque<String> todo = new ArrayDeque<>(List.of(test));
        while (!todo.isEmpty()) {
            String n = todo.pop();
            if (starts.contains(n)) return true;
            if (seen.add(n)) todo.addAll(leads.getOrDefault(n, Set.of()));
        }
        return false;
    }

    static boolean meet(Set<String> a, Set<String> b) {
        return !Collections.disjoint(a, b) || a.contains(ANY) && b.stream().anyMatch(n -> n.startsWith("=")) || b.contains(ANY) && a.stream().anyMatch(n -> n.startsWith("="));
    }

    /** Changes whenever something this test class can reach does. */
    private String mark(String test) {
        Set<String> seen = reach(test);
        if (seen == null) return all;
        StringBuilder text = new StringBuilder(base);
        if (contexts.containsKey(test)) text.append('\n').append(shapes);
        for (String n : seen) text.append('\n').append(n).append(' ').append(hashes.get(n));
        return Hash.of(text.toString());
    }

    String hash(String name) { return hashes.get(name); }

    Map<String, String> hashes() { return hashes; }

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
            String[] parts = line.split(" ");
            String name = parts[1];
            if (parts.length > 2) contexts.put(name, new TreeSet<>(Arrays.asList(parts).subList(2, parts.length)));
            if (hashes.containsKey(name) && results.getOrDefault(name, false) && parts[0].equals(mark(name))) out.add(name);
            else contexts.remove(name);
        }
        return out;
    }

    /** These run after all: what is known of their contexts is to be found again. */
    void again(Set<String> tests) { contexts.keySet().removeAll(tests); }

    /** Removes the reports of all other classes. */
    static void clear(Path reports, Set<String> settled) throws IOException {
        if (!Files.isDirectory(reports)) return;
        List<Path> files;
        try (var list = Files.list(reports)) { files = list.toList(); }
        for (Path f : files) if (!settled.contains(shown(f))) JavaCompiler.deleteTree(f);
    }

    /** Takes in what contexts this run's tests had. */
    void learn(Path found) throws IOException {
        for (String line : Files.readAllLines(found)) {
            String[] parts = line.split("[\t ]");
            Set<String> to = contexts.computeIfAbsent(top(parts[0].replace('.', '/')), k -> new TreeSet<>());
            boolean database = false;
            for (int i = 1; i < parts.length; i++) {
                String n = parts[i].replace('.', '/');
                if (n.startsWith("=")) { to.add(n); continue; }
                if (n.endsWith("/persistence/EntityManagerFactory")) database = true;
                // A class Spring made from one of the project's: `A$$SpringCGLIB$$0`.
                int made = n.indexOf("$$");
                if (made > 0) n = n.substring(0, made);
                if (hashes.containsKey(n)) to.add(n);
            }
            to.add(database ? "+" : "-");
        }
    }

    /** Writes down what has passed, from the reports of this run and the ones kept. */
    void record(Path record, Path reports, Path found) throws IOException {
        List<String> lines = new ArrayList<>();
        learn(found);
        results(reports).forEach((name, passed) -> { if (passed && hashes.containsKey(name)) lines.add(mark(name) + " " + name + (contexts.containsKey(name) ? " " + String.join(" ", contexts.get(name)) : "")); });
        Files.createDirectories(record.getParent());
        Files.write(record, lines);
    }
}
