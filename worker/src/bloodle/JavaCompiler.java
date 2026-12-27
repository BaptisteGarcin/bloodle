package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import javax.tools.*;

/**
 * Incremental javac. Compiles the changed files, compares the ABI of what they produced with the last
 * build, and widens to every transitive dependent when it moved. Anything it cannot prove safe
 * (constants, new or removed classes, annotation processors, a changed classpath) is a full compile.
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
        boolean full = modular || req.get("full").equals("true") || processes()
            || !removed.isEmpty() || !loadState();
        if (!full) {
            for (String s : changed) if (!produced.containsKey(s)) full = true;
            // package-info and module-info affect more than the classes that name them.
            for (String s : changed) if (s.endsWith("-info.java")) full = true;
        }
        // Until this run succeeds there is no state to build on.
        Files.deleteIfExists(stateFile);
        boolean ok = full ? compileAll(sources) : compileChanged(sources, changed);
        if (ok) saveState();
        return ok;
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
            saveState();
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
        return compile(sources);
    }

    private boolean compileChanged(List<String> sources, Set<String> changed) throws IOException {
        if (changed.isEmpty()) return true;
        Set<String> done = new TreeSet<>();
        Set<String> todo = changed;
        while (!todo.isEmpty()) {
            Map<String, ClassInfo> before = new TreeMap<>();
            for (String s : todo) {
                for (String c : produced.getOrDefault(s, Set.of())) {
                    before.put(c, classes.remove(c));
                    Files.deleteIfExists(classFile(c));
                }
                produced.remove(s);
            }
            log.accept("java: incremental, " + todo.size() + " of " + sources.size() + " files");
            if (!compile(new ArrayList<>(todo))) return false;
            done.addAll(todo);
            Set<String> moved = new TreeSet<>();
            Set<String> after = new TreeSet<>();
            for (String s : todo) after.addAll(produced.getOrDefault(s, Set.of()));
            if (!after.equals(before.keySet())) return compileAll(sources);
            for (String c : after) {
                ClassInfo was = before.get(c), is = classes.get(c);
                // javac inlines constants without leaving a reference to their class.
                if (!was.constants.equals(is.constants)) return compileAll(sources);
                if (!was.abi.equals(is.abi)) moved.add(c);
            }
            todo = new TreeSet<>(dependents(moved));
            todo.removeAll(done);
        }
        return true;
    }

    private Set<String> dependents(Set<String> moved) {
        Set<String> reached = new TreeSet<>(moved);
        for (boolean grew = !moved.isEmpty(); grew; ) {
            grew = false;
            for (ClassInfo c : classes.values()) {
                if (!reached.contains(c.name) && !Collections.disjoint(c.refs, reached)) {
                    reached.add(c.name);
                    grew = true;
                }
            }
        }
        Set<String> result = new TreeSet<>();
        for (var e : produced.entrySet()) if (!Collections.disjoint(e.getValue(), reached)) result.add(e.getKey());
        return result;
    }

    private boolean compile(List<String> sources) throws IOException {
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

    /** Whether there are annotation processors, which may look at every file. Checks such as error-prone's come the same way, and look at one at a time. */
    private boolean processes() throws IOException {
        for (String p : req.all("processor")) {
            if (Files.isDirectory(Path.of(p))) return true;
            try (var jar = new java.util.zip.ZipFile(p)) {
                if (jar.getEntry("META-INF/services/javax.annotation.processing.Processor") != null) return true;
            }
        }
        return false;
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
            if (in.readInt() != 2) return false;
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
                for (int k = in.readInt(); k > 0; k--) c.refs.add(in.readUTF());
                classes.put(c.name, c);
                if (!Files.exists(classFile(c.name))) return false;
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void saveState() throws IOException {
        Files.createDirectories(stateFile.getParent());
        Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
            o.writeInt(2);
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
                o.writeInt(c.refs.size());
                for (String r : c.refs) o.writeUTF(r);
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
