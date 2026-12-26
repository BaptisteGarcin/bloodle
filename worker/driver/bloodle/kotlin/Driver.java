package bloodle.kotlin;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.*;
import org.jetbrains.kotlin.buildtools.api.*;
import org.jetbrains.kotlin.buildtools.api.jvm.*;

/** Runs inside one Kotlin version's class loader and speaks only JDK types to the worker. */
public final class Driver implements BiFunction<Map<String, List<String>>, Consumer<String>, String> {
    private final CompilationService service = CompilationService.loadImplementation(Driver.class.getClassLoader());

    @Override public String apply(Map<String, List<String>> req, Consumer<String> log) {
        return switch (req.get("cmd").get(0)) {
            case "snapshot" -> snapshot(req);
            default -> compile(req, log);
        };
    }

    private String snapshot(Map<String, List<String>> req) {
        File to = new File(one(req, "to"));
        to.getParentFile().mkdirs();
        // Member-level detail for project classes, class-level for jars, which rarely change.
        File input = new File(one(req, "input"));
        var granularity = input.isDirectory() ? ClassSnapshotGranularity.CLASS_MEMBER_LEVEL : ClassSnapshotGranularity.CLASS_LEVEL;
        // Jar snapshots are shared between builds: never expose a half-written one.
        File tmp = new File(to.getPath() + "." + UUID.randomUUID() + ".tmp");
        service.calculateClasspathSnapshot(input, granularity).saveSnapshot(tmp);
        try {
            if (!replace(tmp, to)) throw new IOException("cannot replace " + to);
        } catch (IOException e) {
            // On Windows nobody can write over it while another build reads it, and that one is as good.
            if (!tmp.delete() || !to.exists() || input.isDirectory()) throw new IllegalStateException("cannot write " + to, e);
        }
        return "ok";
    }

    private String compile(Map<String, List<String>> req, Consumer<String> log) {
        ProjectId id = new ProjectId.ProjectUUID(UUID.randomUUID());
        var strategy = service.makeCompilerExecutionStrategyConfiguration().useInProcessStrategy();
        var config = service.makeJvmCompilationConfiguration().useLogger(new Log(log));
        File cache = new File(one(req, "cache"));
        cache.mkdirs();
        // Kapt's stubs are an output next to the classes.
        List<File> outputs = new ArrayList<>(files(req, "out"));
        outputs.add(cache);
        boolean full = one(req, "full").equals("true");
        var ic = config.makeClasspathSnapshotBasedIncrementalCompilationConfiguration()
            .setRootProjectDir(new File(one(req, "root")))
            .setBuildDir(cache.getParentFile())
            .useOutputDirs(outputs)
            .usePreciseCompilationResultsBackup(true)
            .keepIncrementalCompilationCachesInMemory(true)
            .forceNonIncrementalMode(full);
        var params = new ClasspathSnapshotBasedIncrementalCompilationApproachParameters(
            files(req, "snapshot").stream().map(Driver::byContent).toList(), new File(cache, "shrunk-classpath-snapshot.bin"));
        config.useIncrementalCompilation(cache, new SourcesChanges.Known(files(req, "changed"), files(req, "removed")), params, ic);
        try {
            CompilationResult r = service.compileJvm(id, strategy, config, files(req, "source"), req.get("option").stream().map(Driver::named).toList());
            return r == CompilationResult.COMPILATION_SUCCESS ? "ok" : "failed";
        } finally {
            service.finishProjectCompilation(id);
        }
    }

    /**
     * The compiler caches snapshots by file name for the life of this JVM, so a module's snapshot, which is
     * rewritten in place, must be passed under a name that changes with its content. Modules compiled side by
     * side ask for the same one: only the first writes it.
     */
    private static synchronized File byContent(File snapshot) {
        if (!snapshot.getName().startsWith("abi-")) return snapshot;
        try {
            byte[] bytes = Files.readAllBytes(snapshot.toPath());
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 16);
            File dir = new File(snapshot.getParentFile(), "snapshots");
            File named = new File(dir, snapshot.getName() + "." + hash);
            if (named.exists()) return named;
            dir.mkdirs();
            File[] stale = dir.listFiles((d, n) -> n.startsWith(snapshot.getName() + "."));
            File tmp = new File(dir, "tmp-" + UUID.randomUUID());
            Files.write(tmp.toPath(), bytes);
            if (!replace(tmp, named)) {
                // A name of its own will do: it is only not remembered.
                named = new File(dir, snapshot.getName() + "." + hash + "-" + UUID.randomUUID());
                Files.copy(tmp.toPath(), named.toPath());
                tmp.delete();
            }
            if (stale != null) for (File f : stale) if (!f.equals(named)) f.delete();
            return named;
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Windows refuses while anybody, a virus scanner too, has one of the two open. */
    private static boolean replace(File from, File to) throws IOException {
        for (int i = 0; ; i++) {
            try {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return true;
            } catch (AccessDeniedException e) {
                if (!System.getProperty("os.name").startsWith("Windows") || i == 20) return false;
                try { Thread.sleep(10); } catch (InterruptedException x) { throw new InterruptedIOException(); }
            }
        }
    }

    private static String one(Map<String, List<String>> req, String key) { return req.get(key).get(0); }

    /** The compiler looks each source up in the parts of a Multiplatform module by its name, letter for letter. */
    private static String named(String option) { return option.startsWith("-Xfragment-sources=") ? option.replace('/', File.separatorChar) : option; }

    private static List<File> files(Map<String, List<String>> req, String key) {
        return req.get(key).stream().map(File::new).toList();
    }

    private record Log(Consumer<String> out) implements KotlinLogger {
        @Override public boolean isDebugEnabled() { return System.getenv("BLOODLE_DEBUG") != null; }
        @Override public void error(String m, Throwable t) { out.accept(marked("e: ", m) + (t == null ? "" : "\n" + t)); }
        @Override public void warn(String m) { out.accept(marked("w: ", m)); }
        @Override public void warn(String m, Throwable t) { out.accept(marked("w: ", m)); }
        /** Some of the compiler's messages come with their mark. */
        private static String marked(String mark, String m) { return m.startsWith(mark) ? m : mark + m; }
        @Override public void info(String m) { if (isDebugEnabled()) out.accept("i: " + m); }
        @Override public void debug(String m) { if (isDebugEnabled()) out.accept("v: " + m); }
        @Override public void lifecycle(String m) { out.accept(m); }
    }
}
