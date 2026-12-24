package bloodle;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** What differs between systems. */
final class Host {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    /** A file with nothing in it. */
    static final File NOTHING = new File(WINDOWS ? "NUL" : "/dev/null");

    private Host() {}

    /** A path the way the engine writes it: always with `/`. */
    static String path(String p) { return WINDOWS ? p.replace('\\', '/') : p; }

    /** A map for environment variables. */
    static Map<String, String> variables() { return WINDOWS ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER) : new TreeMap<>(); }

    /** Makes `dir` for this user only. On Windows the user's own folder already is. */
    static void ownFolder(Path dir) throws IOException {
        if (WINDOWS) Files.createDirectories(dir);
        else Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    /** Writes a file nobody else may read, all at once. */
    static void writeSecret(Path to, String text) throws IOException {
        Path part = to.resolveSibling(to.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            if (WINDOWS) {
                Files.createFile(part);
                // BLOODLE_HOME may be anywhere: this doesn't count on the folder around it.
                AclFileAttributeView view = Files.getFileAttributeView(part, AclFileAttributeView.class);
                if (view != null) view.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(user(view)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            } else {
                Files.createFile(part, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            }
            Files.writeString(part, text);
            replace(part, to);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    /** The user, who does not own what an administrator's shell makes. */
    private static UserPrincipal user(AclFileAttributeView view) throws IOException {
        String domain = System.getenv("USERDOMAIN"), name = System.getProperty("user.name");
        for (String n : domain == null ? List.of(name) : List.of(domain + "\\" + name, name)) {
            try { return FileSystems.getDefault().getUserPrincipalLookupService().lookupPrincipalByName(n); } catch (UserPrincipalNotFoundException e) { /* the next one */ }
        }
        return view.getOwner();
    }

    /** Moves a finished file over an older one. On Windows that fails while somebody reads the older one. */
    static void replace(Path from, Path to) throws IOException {
        for (int i = 0; ; i++) {
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AccessDeniedException e) {
                if (!WINDOWS || i == 20) throw e;
                try { Thread.sleep(10); } catch (InterruptedException x) { throw new InterruptedIOException(); }
            }
        }
    }

    private static volatile Path held;

    /** Where `held` keeps its copies. Those of a worker that is gone are deleted. */
    static void home(Path dir) {
        held = dir.resolve("held").resolve(Long.toString(ProcessHandle.current().pid()));
        try (var old = Files.newDirectoryStream(dir.resolve("held"))) {
            for (Path p : old) if (ProcessHandle.of(Long.parseLong(p.getFileName().toString())).isEmpty() || p.equals(held)) JavaCompiler.deleteTree(p);
        } catch (IOException | NumberFormatException e) { /* they stay until the next one */ }
    }

    /** Jars that never change once they are there. */
    static boolean settled(String jar) {
        return jar.contains("/modules-2/files-2.1/") || jar.contains("/.m2/") || (held != null && jar.startsWith(path(held.getParent().getParent().toString()) + "/")) || jar.startsWith(OWN + "/");
    }

    /** Where bloodle's own jars are. */
    private static final String OWN = own();

    private static String own() {
        try { return path(Path.of(Host.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent().toString()); }
        catch (java.net.URISyntaxException e) { throw new IllegalStateException(e); }
    }

    /** Whether a JVM waiting with this class path would keep a later build from writing or deleting something. */
    static boolean locks(List<String> classpath) { return WINDOWS && classpath.stream().anyMatch(c -> c.endsWith(".jar") && !settled(path(c))); }

    /** Deletes a file `p` wrote. On Windows that has to wait until it has closed it. */
    static void delete(Path file, Process p) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            p.onExit().thenRun(() -> { try { Files.deleteIfExists(file); } catch (IOException x) { /* a stray temporary file */ } });
        }
    }

    /** On Windows an open jar cannot be deleted or written again, so one the project itself makes is opened as a copy. */
    static String held(String jar) {
        File f = new File(jar);
        if (!WINDOWS || held == null || !jar.endsWith(".jar") || settled(path(jar)) || !f.exists()) return jar;
        return copy(f, held).toString();
    }

    static Path copy(File f, Path dir) {
        Path to = dir.resolve(Hash.of(f.getPath() + "\n" + f.length() + "\n" + f.lastModified()).substring(0, 16) + "-" + f.getName());
        try {
            if (Files.exists(to)) return to;
            Files.createDirectories(dir);
            Path part = Files.createTempFile(dir, "part", "");
            Files.copy(f.toPath(), part, StandardCopyOption.REPLACE_EXISTING);
            replace(part, to);
            return to;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The major version of a JDK, 0 when unknown. */
    private static int level(String java) {
        try {
            for (String l : Files.readAllLines(Path.of(java, "release")))
                if (l.startsWith("JAVA_VERSION=\"")) { String[] v = l.substring(14).split("[^0-9]+"); return Integer.parseInt(v[0].equals("1") ? v[1] : v[0]); }
        } catch (IOException | RuntimeException e) { /* not a JDK we know */ }
        return 0;
    }

    /** What a JVM started with `args` prints in. Only Windows still has anything but UTF-8 there. */
    static Charset printed(String java, List<String> args) {
        if (!WINDOWS) return StandardCharsets.UTF_8;
        String name = level(java) >= 18 ? "UTF-8" : System.getProperty("native.encoding", "UTF-8");
        for (String a : args) if (a.startsWith("-Dfile.encoding=")) name = a.substring(16);
        try { return Charset.forName(name); } catch (IllegalArgumentException e) { return StandardCharsets.UTF_8; }
    }

    /** Windows takes 32767 characters. Some are for quotes. */
    static final int LONGEST = 30_000;

    /** `command`, with everything after the program in a file when it is too long for Windows. */
    static List<String> fit(String java, List<String> command, Path dir) throws IOException {
        return WINDOWS && level(java) >= 9 ? fit(command, dir, LONGEST) : command;
    }

    static List<String> fit(List<String> command, Path dir, int longest) throws IOException {
        if (command.stream().mapToInt(a -> a.length() + 3).sum() <= longest) return command;
        StringBuilder text = new StringBuilder();
        for (String a : command.subList(1, command.size())) text.append('"').append(a.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")).append("\"\n");
        Files.createDirectories(dir);
        Path file = dir.resolve(Hash.of(text.toString()));
        // The JVM may still be reading it.
        if (!Files.exists(file)) Files.writeString(file, text, Charset.forName(WINDOWS ? System.getProperty("native.encoding", "UTF-8") : "UTF-8"));
        return List.of(command.get(0), "@" + file);
    }

    /** Batch files are what Windows has for `gradlew` and `gradle`. */
    static String gradle(String program) { return WINDOWS ? new File(program + ".bat").getPath() : program; }
}
