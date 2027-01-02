package bloodle;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.*;

/**
 * Incremental javac. Compiles the changed and new files, compares the ABI of what they produced with the last
 * build, and widens to whoever refers to a class that moved, appeared or is gone: by its class file, or by
 * naming it in its source, which catches what leaves no trace in a class file. Module directories on the
 * classpath are compared class by class. Lombok is the one annotation processor it goes on with. Anything it cannot
 * prove safe (constants, other processors, package and module descriptors, a changed jar) is a full compile.
 */
final class JavaCompiler {
    private final Path out;
    private final Path stateFile;
    private final Consumer<String> log;
    private boolean modular;
    private final Request req;
    private final javax.tools.JavaCompiler javac = ToolProvider.getSystemJavaCompiler();

    /** source path -> classes it produced. */
    private final Map<String, Set<String>> produced = new TreeMap<>();
    private final Map<String, ClassInfo> classes = new TreeMap<>();

    /** What other classes see of a class of a module directory on the classpath. */
    private record Seen(String api, String constants) {}
    /** Those of the last build, and of this one. */
    private final Map<String, Seen> depsWere = new TreeMap<>(), deps = new TreeMap<>();
    /** Their references: a subclass changes with what it extends. */
    private final Map<String, Set<String>> depRefs = new HashMap<>();

    private static final String NO_CONSTANTS = Hash.of("");

    /**
     * Whether Lombok runs. It changes the classes it is given and writes no file of its own, so a class still comes
     * from the source that declares it. That is not so for processors that generate sources.
     */
    private boolean lombok;
    /** What Lombok is told by the `lombok.config` files, at the last build. */
    private String configWas;

    /** What was read of a file, for as long as it looks the same. */
    private record Read<T>(long size, FileTime time, T value) {}
    private static final Map<Path, Read<ClassInfo>> CLASS_FILES = new ConcurrentHashMap<>();
    private static final Map<Path, Read<Set<String>>> WORDS = new ConcurrentHashMap<>();

    private interface Reader<T> { T read(Path file) throws IOException; }

    private static <T> T once(Map<Path, Read<T>> known, Path file, Reader<T> reader) throws IOException {
        var at = Files.readAttributes(file, BasicFileAttributes.class);
        Read<T> had = known.get(file);
        if (had != null && had.size == at.size() && had.time.equals(at.lastModifiedTime())) return had.value;
        T value = reader.read(file);
        known.put(file, new Read<>(at.size(), at.lastModifiedTime(), value));
        return value;
    }

    JavaCompiler(Request req, Consumer<String> log) {
        this.req = req;
        this.log = log;
        out = Path.of(req.get("out"));
        stateFile = Path.of(req.get("state"));
    }

    boolean run() throws IOException {
        List<String> sources = req.all("source");
        Set<String> changed = new TreeSet<>(req.all("changed"));
        List<String> removed = req.all("removed");
        modular = sources.stream().anyMatch(s -> new File(s).getName().equals("module-info.java"));
        // Looked at first: it says whether Lombok runs.
        boolean processed = processes();
        boolean full = modular || req.get("full").equals("true") || processed || !loadState();
        String config = lombokConfig(sources);
        // These write what they find in other types into a class, parameter names and all, which a class file tells otherwise.
        full |= lombok && (config == null || !config.equals(configWas) || mentions(sources, Set.of("Delegate", "ExtensionMethod")));
        readDeps();
        if (!full) {
            // package-info and module-info affect more than the classes that name them.
            for (String s : changed) if (s.endsWith("-info.java")) full = true;
            for (String s : removed) if (s.endsWith("-info.java") || !produced.containsKey(s)) full = true;
        }
        // Until this run succeeds there is no state to build on.
        Files.deleteIfExists(stateFile);
        boolean ok = full ? compileAll(sources) : compileChanged(sources, changed, removed);
        if (ok) saveState(config);
        return ok;
    }

    /**
     * A hash of the `lombok.config` files that apply to these sources, which are no input of the task. Null if one
     * of them brings in another file, which is not followed; empty without Lombok.
     */
    private String lombokConfig(List<String> sources) throws IOException {
        if (!lombok) return "";
        Set<Path> folders = new TreeSet<>();
        for (String s : sources) for (Path d = Path.of(s).toAbsolutePath().getParent(); d != null && folders.add(d); d = d.getParent());
        StringBuilder all = new StringBuilder();
        for (Path d : folders) {
            Path file = d.resolve("lombok.config");
            if (!Files.isRegularFile(file)) continue;
            String text = Files.readString(file, StandardCharsets.ISO_8859_1);
            if (text.lines().anyMatch(l -> l.strip().startsWith("import "))) return null;
            all.append(file).append('\n').append(text).append('\n');
        }
        return Hash.of(all.toString());
    }

    private boolean mentions(List<String> sources, Set<String> names) throws IOException {
        for (String s : sources) if (!Collections.disjoint(words(Path.of(s)), names)) return true;
        return false;
    }

    private Set<String> words(Path source) throws IOException {
        Charset encoding = encoding();
        return once(WORDS, source, f -> words(new String(Files.readAllBytes(f), encoding)));
    }

    /** The classes of the module directories on the classpath, this build's Kotlin among them. */
    private void readDeps() throws IOException {
        for (String entry : req.all("classpath")) {
            Path dir = Path.of(entry);
            if (!Files.isDirectory(dir) || dir.equals(out)) continue;
            try (var walk = Files.walk(dir)) {
                for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".class"))::iterator) {
                    ClassInfo c = once(CLASS_FILES, p, f -> {
                        byte[] bytes = Files.readAllBytes(f);
                        return f.getFileName().toString().equals("module-info.class") ? ClassInfo.module(bytes) : ClassInfo.read(bytes);
                    });
                    // Two of one name: either of them moving counts.
                    deps.merge(c.name, new Seen(c.abi + " " + c.hides, c.constants), (x, y) -> new Seen(x.api + " " + y.api,
                        x.constants.equals(NO_CONSTANTS) && y.constants.equals(NO_CONSTANTS) ? NO_CONSTANTS : x.constants + y.constants));
                    depRefs.computeIfAbsent(c.name, k -> new HashSet<>()).addAll(c.refs);
                }
            }
        }
    }

    /**
     * Rebuilds the state from classes another build wrote, so that the first edit after it is incremental too.
     * Kept only if every class has one source and every source a class; else the next compile is a full one.
     */
    void adopt() {
        List<String> sources = req.all("source");
        try {
            // Weaving changes classes after javac, and processors write some that no source here stands for.
            if (sources.stream().anyMatch(s -> new File(s).getName().equals("module-info.java")) || processes()
                    || !req.all("weave").isEmpty()) return;
            Map<String, List<String>> named = new HashMap<>();
            for (String s : sources) named.computeIfAbsent(new File(s).getName(), k -> new ArrayList<>()).add(s);
            try (var walk = Files.walk(out)) {
                for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".class"))::iterator) {
                    ClassInfo c = ClassInfo.read(Files.readAllBytes(p));
                    if (c.source == null || !classFile(c.name).equals(p)) return;
                    String end = "/" + c.name.substring(0, c.name.lastIndexOf('/') + 1) + c.source;
                    List<String> from = named.getOrDefault(c.source, List.of()).stream()
                        .filter(s -> s.replace('\\', '/').endsWith(end)).toList();
                    if (from.size() != 1) return;
                    produced.computeIfAbsent(from.get(0), k -> new TreeSet<>()).add(c.name);
                    classes.put(c.name, c);
                }
            }
            for (String s : sources) if (!s.endsWith("-info.java") && !produced.containsKey(s)) return;
            readDeps();
            saveState(lombokConfig(sources));
        } catch (IOException | RuntimeException e) {
            // Only a head start.
        }
    }

    private boolean compileAll(List<String> sources) throws IOException {
        for (Set<String> names : produced.values()) for (String c : names) Files.deleteIfExists(classFile(c));
        deleteTree(out);
        produced.clear();
        classes.clear();
        log.accept("java: full compile, " + sources.size() + " files");
        return compile(sources, log);
    }

    private boolean compileChanged(List<String> sources, Set<String> changed, List<String> removed) throws IOException {
        // The classes of modules on the classpath that appeared, moved or went.
        Set<String> moved = new TreeSet<>(), fresh = new TreeSet<>(), gone = new TreeSet<>();
        Set<String> names = new TreeSet<>(depsWere.keySet());
        names.addAll(deps.keySet());
        for (String c : names) {
            Seen was = depsWere.get(c), is = deps.get(c);
            if (was != null && was.equals(is)) continue;
            if (c.endsWith("module-info") || c.endsWith("package-info")) return compileAll(sources);
            // javac inlines constants without leaving a reference to their class.
            if (was != null && !was.constants.equals(is == null ? NO_CONSTANTS : is.constants)) return compileAll(sources);
            (was == null ? fresh : is == null ? gone : moved).add(c);
        }
        // A source imports a package that is no longer anywhere.
        for (String c : gone) if (!packages().contains(packageOf(c))) return compileAll(sources);
        Set<String> added = new TreeSet<>(changed);
        added.removeAll(produced.keySet());
        for (String s : removed) {
            for (String c : produced.remove(s)) {
                if (!classes.remove(c).constants.equals(NO_CONSTANTS)) return compileAll(sources);
                Files.deleteIfExists(classFile(c));
                gone.add(c);
                // A full compile would leave no folder for a package that is empty now.
                if (classes.keySet().stream().noneMatch(o -> packageOf(o).equals(packageOf(c)))) return compileAll(sources);
            }
        }
        // Weaving goes over the whole folder, woven classes included.
        boolean wider = !added.isEmpty() || !gone.isEmpty() || !fresh.isEmpty() || !moved.isEmpty();
        if (wider && !req.all("weave").isEmpty() || clashes(fresh)) return compileAll(sources);
        moved.addAll(fresh);
        moved.addAll(gone);
        Set<String> todo = new TreeSet<>(changed);
        todo.addAll(affected(sources, moved));
        for (int round = 0; !todo.isEmpty(); round++) {
            if (round == 8) return compileAll(sources);
            Map<String, ClassInfo> before = new TreeMap<>();
            for (String s : todo) {
                for (String c : produced.getOrDefault(s, Set.of())) {
                    before.put(c, classes.remove(c));
                    Files.deleteIfExists(classFile(c));
                }
                produced.remove(s);
            }
            log.accept("java: incremental, " + todo.size() + " of " + sources.size() + " files");
            List<String> said = new ArrayList<>();
            if (!compile(new ArrayList<>(todo), said::add)) {
                // Whether it is the sources or what was left out, a full compile says. So it does for Lombok, which
                // may trip over a class file where a full compile gives it the source.
                if (wider || lombok) return compileAll(sources);
                said.forEach(log);
                return false;
            }
            said.forEach(log);
            Set<String> after = new TreeSet<>();
            fresh = new TreeSet<>();
            for (String s : todo) (added.contains(s) ? fresh : after).addAll(produced.getOrDefault(s, Set.of()));
            // javac, given only the new file, writes over a class another one declares; given both, it says so.
            if (!after.equals(before.keySet()) || clashes(fresh) || !added.isEmpty() && twice(fresh)) return compileAll(sources);
            moved = new TreeSet<>(fresh);
            for (String c : after) {
                ClassInfo was = before.get(c), is = classes.get(c);
                if (!was.constants.equals(is.constants)) return compileAll(sources);
                if (!was.abi.equals(is.abi) || !was.hides.equals(is.hides)) moved.add(c);
            }
            added = Set.of();
            Set<String> next = affected(sources, moved);
            // These saw each other's sources. What an earlier round compiled saw them as they were.
            next.removeAll(todo);
            todo = next;
        }
        return true;
    }

    /** Whether two sources declare one of these classes. */
    private boolean twice(Set<String> names) {
        Set<String> seen = new HashSet<>();
        for (Set<String> made : produced.values()) for (String c : made) if (!seen.add(c) && names.contains(c)) return true;
        return false;
    }

    private Set<String> packages() {
        Set<String> all = new HashSet<>();
        for (String c : classes.keySet()) all.add(packageOf(c));
        for (String c : deps.keySet()) all.add(packageOf(c));
        return all;
    }

    private static String packageOf(String name) { return name.substring(0, Math.max(0, name.lastIndexOf('/'))); }

    /** Whether one of these classes has the name of a package, or lies in a package with the name of a class. */
    private boolean clashes(Set<String> names) {
        if (names.isEmpty()) return false;
        Set<String> packages = new HashSet<>();
        for (String p : packages()) for (; !p.isEmpty(); p = packageOf(p)) packages.add(p);
        for (String c : names) {
            if (packages.contains(c)) return true;
            for (String p = packageOf(c); !p.isEmpty(); p = packageOf(p)) if (classes.containsKey(p) || deps.containsKey(p)) return true;
        }
        return false;
    }

    /**
     * The sources to compile again after these classes moved, appeared or went: those of every class that refers
     * to one of them, however indirectly, and those that name one of all these. The second finds what a class file
     * does not tell: an import, an annotation that is not kept, a constant inherited through another class, a name
     * that a new class takes over.
     */
    private Set<String> affected(List<String> sources, Set<String> moved) throws IOException {
        if (moved.isEmpty()) return new TreeSet<>();
        Map<String, List<String>> users = new HashMap<>();
        for (ClassInfo c : classes.values()) for (String r : c.refs) users.computeIfAbsent(r, k -> new ArrayList<>()).add(c.name);
        depRefs.forEach((c, refs) -> { for (String r : refs) users.computeIfAbsent(r, k -> new ArrayList<>()).add(c); });
        Set<String> reached = new HashSet<>(moved);
        Deque<String> next = new ArrayDeque<>(moved);
        while (!next.isEmpty()) for (String c : users.getOrDefault(next.pop(), List.of())) if (reached.add(c)) next.add(c);
        Set<String> words = new HashSet<>();
        for (String c : reached) {
            String simple = c.substring(c.lastIndexOf('/') + 1);
            words.add(simple);
            String last = simple.substring(simple.lastIndexOf('$') + 1);
            if (!last.isEmpty() && !Character.isDigit(last.charAt(0))) words.add(last);
        }
        Set<String> result = new TreeSet<>();
        for (var e : produced.entrySet()) if (!Collections.disjoint(e.getValue(), reached)) result.add(e.getKey());
        for (String s : sources) {
            if (!result.contains(s) && !Collections.disjoint(words(Path.of(s)), words)) result.add(s);
        }
        return result;
    }

    private Charset encoding() {
        List<String> options = req.all("option");
        int at = options.lastIndexOf("-encoding");
        return at < 0 || at + 1 == options.size() ? StandardCharsets.UTF_8 : Charset.forName(options.get(at + 1));
    }

    private static final Pattern ESCAPE = Pattern.compile("\\\\u+([0-9a-fA-F]{4})");

    /** Every word of a source that could name a class, comments and texts included. */
    static Set<String> words(String source) {
        if (source.contains("\\u")) source = ESCAPE.matcher(source).replaceAll(m -> Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(m.group(1), 16))));
        Set<String> words = new HashSet<>();
        for (int i = 0; i < source.length(); ) {
            int c = source.codePointAt(i), from = i;
            i += Character.charCount(c);
            if (!Character.isJavaIdentifierPart(c)) continue;
            while (i < source.length() && Character.isJavaIdentifierPart(c = source.codePointAt(i))) i += Character.charCount(c);
            words.add(source.substring(from, i));
        }
        return words;
    }

    private boolean compile(List<String> sources, Consumer<String> log) throws IOException {
        if (sources.isEmpty()) return true;
        Files.createDirectories(out);
        List<String> options = new ArrayList<>(req.all("option"));
        List<String> cp = new ArrayList<>(req.all("classpath"));
        if (modular) {
            // As Gradle does: what is a module goes to one path, the rest to the other.
            List<String> modules = cp.stream().filter(JavaCompiler::isModule).toList();
            cp.removeAll(modules);
            options.addAll(List.of("--module-path", String.join(File.pathSeparator, modules)));
        } else {
            cp.add(0, out.toString());
        }
        options.addAll(List.of("-d", out.toString(), "-classpath", String.join(File.pathSeparator, cp)));
        if (req.all("processor").isEmpty()) {
            options.add("-proc:none");
        } else {
            Path gen = Path.of(req.get("generated"));
            deleteTree(gen);
            Files.createDirectories(gen);
            options.addAll(List.of("-s", gen.toString(), "-processorpath", req.all("processor").stream().map(Host::held).collect(java.util.stream.Collectors.joining(File.pathSeparator))));
        }
        Map<String, Set<String>> made = new TreeMap<>();
        for (String s : sources) made.put(s, new TreeSet<>());
        DiagnosticListener<JavaFileObject> diags = d -> {
            if (d.getKind() != Diagnostic.Kind.OTHER || !options.contains("-proc:none")) log.accept(d.toString());
        };
        try (StandardJavaFileManager base = javac.getStandardFileManager(diags, Locale.ROOT, StandardCharsets.UTF_8)) {
            JavaFileManager files = new ForwardingJavaFileManager<JavaFileManager>(base) {
                @Override public JavaFileObject getJavaFileForOutput(Location l, String name, JavaFileObject.Kind kind, FileObject sibling) throws IOException {
                    if (kind == JavaFileObject.Kind.CLASS && sibling != null) {
                        synchronized (made) {
                            made.computeIfAbsent(Host.path(Path.of(sibling.toUri()).toString()), k -> new TreeSet<>()).add(name.replace('.', '/'));
                        }
                    }
                    return super.getJavaFileForOutput(l, name, kind, sibling);
                }
            };
            StringWriter extra = new StringWriter();
            boolean ok = javac.getTask(extra, files, diags, options, null, base.getJavaFileObjectsFromStrings(sources)).call();
            if (!extra.toString().isBlank()) log.accept(extra.toString().strip());
            if (!ok) return false;
        }
        produced.putAll(made);
        for (Set<String> names : made.values()) {
            for (String c : names) {
                byte[] bytes = Files.readAllBytes(classFile(c));
                classes.put(c, c.equals("module-info") ? ClassInfo.module(bytes) : ClassInfo.read(bytes));
            }
        }
        return true;
    }

    /** A module by its descriptor, or a jar that names itself one. */
    static boolean isModule(String entry) {
        File f = new File(entry);
        if (f.isDirectory()) return new File(f, "module-info.class").exists();
        if (!f.isFile() || !entry.endsWith(".jar")) return false;
        try (var jar = new java.util.jar.JarFile(f)) {
            if (jar.getEntry("module-info.class") != null) return true;
            var m = jar.getManifest();
            if (m == null) return false;
            if (m.getMainAttributes().getValue("Automatic-Module-Name") != null) return true;
            return Boolean.parseBoolean(m.getMainAttributes().getValue("Multi-Release"))
                && jar.stream().anyMatch(e -> e.getName().matches("META-INF/versions/\\d+/module-info\\.class"));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Whether there are annotation processors that may look at every file, or write new ones: any but Lombok. Checks
     * such as error-prone's come the same way, and look at one at a time.
     */
    private boolean processes() throws IOException {
        for (String p : req.all("processor")) {
            if (Files.isDirectory(Path.of(p))) return true;
            try (var jar = new java.util.zip.ZipFile(p)) {
                List<String> named = lines(jar, "META-INF/services/javax.annotation.processing.Processor");
                if (named.isEmpty()) continue;
                // As Gradle does: only those that say they read the file they are on.
                List<String> said = lines(jar, "META-INF/gradle/incremental.annotation.processors");
                for (String n : named) if (!n.startsWith("lombok.") || !said.contains(n + ",isolating")) return true;
                lombok = true;
            }
        }
        return false;
    }

    private static List<String> lines(java.util.zip.ZipFile jar, String name) throws IOException {
        var entry = jar.getEntry(name);
        if (entry == null) return List.of();
        try (var in = jar.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                .map(l -> l.replaceAll("#.*", "").strip()).filter(l -> !l.isEmpty()).toList();
        }
    }

    /**
     * The ABI hash of every class this compiler knows. A snapshot used to read and parse every class file of
     * the module again; the state already holds what that walk sees. Null when a processor or a module
     * descriptor may have written classes this map does not list.
     */
    String abi() {
        if (modular || !req.all("processor").isEmpty()) return null;
        List<String> parts = new ArrayList<>(classes.size());
        for (ClassInfo c : classes.values()) parts.add(c.name + " " + c.abi);
        return Worker.abiHash(parts);
    }

    private Path classFile(String name) { return out.resolve(name + ".class"); }

    private boolean loadState() {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(stateFile)))) {
            if (in.readInt() != 4) return false;
            configWas = in.readUTF();
            for (int i = in.readInt(); i > 0; i--) {
                Set<String> names = new TreeSet<>();
                String source = in.readUTF();
                for (int k = in.readInt(); k > 0; k--) names.add(in.readUTF());
                produced.put(source, names);
            }
            for (int i = in.readInt(); i > 0; i--) {
                ClassInfo c = new ClassInfo();
                c.name = in.readUTF();
                c.abi = in.readUTF();
                c.constants = in.readUTF();
                c.hides = in.readUTF();
                for (int k = in.readInt(); k > 0; k--) c.refs.add(in.readUTF());
                classes.put(c.name, c);
                if (!Files.exists(classFile(c.name))) return false;
            }
            for (int i = in.readInt(); i > 0; i--) depsWere.put(in.readUTF(), new Seen(in.readUTF(), in.readUTF()));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void saveState(String config) throws IOException {
        Files.createDirectories(stateFile.getParent());
        Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
            o.writeInt(4);
            o.writeUTF(config == null ? "" : config);
            o.writeInt(produced.size());
            for (var e : produced.entrySet()) {
                o.writeUTF(e.getKey());
                o.writeInt(e.getValue().size());
                for (String c : e.getValue()) o.writeUTF(c);
            }
            o.writeInt(classes.size());
            for (ClassInfo c : classes.values()) {
                o.writeUTF(c.name);
                o.writeUTF(c.abi);
                o.writeUTF(c.constants);
                o.writeUTF(c.hides);
                o.writeInt(c.refs.size());
                for (String r : c.refs) o.writeUTF(r);
            }
            o.writeInt(deps.size());
            for (var e : deps.entrySet()) {
                o.writeUTF(e.getKey());
                o.writeUTF(e.getValue().api);
                o.writeUTF(e.getValue().constants);
            }
        }
        Host.replace(tmp, stateFile);
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}
