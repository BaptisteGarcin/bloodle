package bloodle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.*;

/**
 * Kotlin compiled by kc, a native Kotlin compiler (github.com/BaptisteGarcin/kotlin-compiler-go), when BLOODLE_KC names one.
 * It compiles whole modules, in the time the official compiler takes for a file. Whatever it does not know or does not
 * accept is left to the official compiler, which so has the last word on errors.
 */
final class Kc {
    /** A `kc -serve` process, which keeps what it read of the class path. */
    private record Server(Process process, BufferedReader out, Writer in) {
        void end() {
            try { in.close(); } catch (IOException e) { /* it is gone already */ }
            process.destroy();
        }
    }

    private record Program(String path, String kotlin, long time, long size) {}

    private static final Map<String, Program> PROGRAMS = new ConcurrentHashMap<>();
    private static final Map<Program, Deque<Server>> IDLE = new ConcurrentHashMap<>();
    private static final Pattern COMPILER = Pattern.compile("kotlin-compiler(?:-embeddable)?-(\\d+)\\.(\\d+)[^/\\\\]*\\.jar$");
    private static final Pattern ANSWER = Pattern.compile("^\\{\"code\":(\\d+),\"out\":\"");
    /** Plugins kc has itself, and which do nothing without the options that follow. */
    private static final List<String> OWN = List.of("allopen", "noarg", "sam-with-receiver", "assignment", "power-assert");
    /** With power-assert, kc gives no message in lambdas whose types come from what they do, and does not know the annotation. */
    private static final Pattern UNEXPLAINED = Pattern.compile("\\b(?:PowerAssert|CallExplanation)\\b|\\b(?:build[A-Z]\\w*|sequence|iterator|flow|channelFlow|callbackFlow|produce)\\s*(?:<[^{}]*>)?\\s*(?:\\([^{}]*\\))?\\s*\\{");
    /** What the official compiler's plugins need beside them, and the plugin that only compiles scripts. */
    private static final List<String> HARMLESS = List.of("kotlin-stdlib", "kotlin-scripting", "kotlin-script-runtime", "kotlinx-coroutines", "annotations-");

    /** Compiles the request into its output folder, and returns null, or why the official compiler has to: "" if nobody asked for kc. */
    static String compile(Request req, Consumer<String> log) {
        String why = compile(req, req.get("out"), log);
        // The official compiler's caches describe other classes now.
        if (why == null) try { JavaCompiler.deleteTree(Path.of(req.get("cache"))); } catch (IOException e) { throw new UncheckedIOException(e); }
        return why;
    }

    /** Reads the request's class path ahead of the first edit. False if kc will not compile it. */
    static boolean warm(Request req, String out) {
        return compile(req, out, l -> { }) == null;
    }

    private static String compile(Request req, String out, Consumer<String> log) {
        if (req.get("kc", "").isEmpty()) return "";
        Path made = Path.of(out + ".kc");
        List<String> args = new ArrayList<>();
        String why = why(req, args);
        if (why != null) return why;
        try {
            JavaCompiler.deleteTree(made);
            args.addAll(List.of("-d", made.toString()));
            args.addAll(req.all("source"));
            var answer = ask(program(req.get("kc")), args);
            if (answer.getKey() != 0) return answer.getValue().lines().findFirst().orElse("exit code " + answer.getKey());
            replace(made, Path.of(out));
            answer.getValue().lines().filter(l -> !l.isBlank()).forEach(l -> log.accept(warning(l)));
            return null;
        } catch (IOException e) {
            return e.toString();
        } finally {
            try { JavaCompiler.deleteTree(made); } catch (IOException e) { /* overwritten next time */ }
        }
    }

    private static final Pattern WARNING = Pattern.compile("(.+?):(\\d+:\\d+): warning: (.*)");

    /** As the official compiler says it. */
    private static String warning(String line) {
        Matcher m = WARNING.matcher(line);
        return m.matches() ? "w: " + Path.of(m.group(1)).toUri() + ":" + m.group(2) + " " + m.group(3) : "w: " + line;
    }

    /** Adds kc's arguments for the request to `args`, or says what it cannot do. */
    private static String why(Request req, List<String> args) {
        // A module descriptor changes how the compiler reads the class path; kc does not know it.
        if (req.get("modular", "").equals("true")) return "module-info.java";
        Program kc;
        try {
            kc = program(req.get("kc"));
        } catch (IOException e) {
            return e.getMessage();
        }
        String theirs = null;
        for (String jar : req.all("compiler")) {
            Matcher m = COMPILER.matcher(jar);
            if (m.find()) theirs = m.group(1) + "." + m.group(2);
        }
        if (!near(theirs, kc.kotlin)) return "the project's Kotlin is " + theirs + " and kc's is " + kc.kotlin;
        List<String> options = req.all("option");
        for (int i = 0; i < options.size(); i++) {
            String o = options.get(i);
            if (o.equals("-no-stdlib") || o.equals("-no-reflect")) continue;
            if (o.equals("-d")) { i++; continue; }
            if (o.equals("-classpath") || o.equals("-cp")) {
                List<String> built = new ArrayList<>(), all = new ArrayList<>();
                for (String p : options.get(++i).split(Pattern.quote(File.pathSeparator))) {
                    File f = new File(p);
                    if (p.isEmpty() || !f.exists()) continue;
                    all.add(p);
                    if (f.isDirectory()) built.add(p);
                }
                if (!all.isEmpty()) args.addAll(List.of("-cp", String.join(File.pathSeparator, all)));
                // Read anew each time.
                if (!built.isEmpty()) args.addAll(List.of("-build-cp", String.join(File.pathSeparator, built)));
            } else if (o.startsWith("-Xfriend-paths=")) {
                args.addAll(List.of("-friend-paths", o.substring(o.indexOf('=') + 1).replace(",", File.pathSeparator)));
            } else if (o.startsWith("-Xplugin=")) {
                for (String jar : o.substring(o.indexOf('=') + 1).split(",")) {
                    String name = new File(jar).getName();
                    if (name.contains("serialization-compiler-plugin")) { if (!args.contains("-serialization")) args.add("-serialization"); }
                    else if (name.contains("lombok-compiler-plugin")) { if (!args.contains("-lombok")) args.add("-lombok"); }
                    else if (OWN.stream().noneMatch(p -> name.contains(p + "-compiler-plugin")) && HARMLESS.stream().noneMatch(name::startsWith))
                        return "it has no plugin like " + name;
                    if (name.contains("power-assert") && unexplained(req)) return "power-assert here needs more than kc does";
                }
            } else {
                args.add(o);
            }
        }
        return null;
    }

    private static boolean unexplained(Request req) {
        try {
            for (String s : req.all("source")) if (UNEXPLAINED.matcher(Files.readString(Path.of(s))).find()) return true;
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /** kc writes the metadata of its own Kotlin, which a compiler reads up to one minor version ahead. */
    private static boolean near(String theirs, String ours) {
        if (theirs == null) return false;
        String[] a = theirs.split("\\."), b = ours.split("[.-]");
        int ahead = Integer.parseInt(b[1]) - Integer.parseInt(a[1]);
        return a[0].equals(b[0]) && (ahead == 0 || ahead == 1);
    }

    private static Program program(String path) throws IOException {
        File f = new File(path);
        if (!f.isFile()) throw new IOException("there is no " + path);
        Program known = PROGRAMS.get(path);
        if (known != null && known.time == f.lastModified() && known.size == f.length()) return known;
        Process p = new ProcessBuilder(path, "-kotlin-version").redirectErrorStream(true).start();
        p.getOutputStream().close();
        String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (!said.matches("\\d+\\.\\d+.*")) throw new IOException(path + " is no kc");
        Program now = new Program(path, said, f.lastModified(), f.length());
        PROGRAMS.put(path, now);
        if (known != null) end(IDLE.remove(known));
        return now;
    }

    private static Map.Entry<Integer, String> ask(Program kc, List<String> args) throws IOException {
        Deque<Server> idle = IDLE.computeIfAbsent(kc, k -> new ConcurrentLinkedDeque<>());
        Server s = idle.pollFirst();
        if (s == null || !s.process.isAlive()) {
            // Up to four class paths (e.g. two modules' main and test) stay in memory.
            ProcessBuilder b = new ProcessBuilder(kc.path, "-serve", "-libraries", "4").redirectError(ProcessBuilder.Redirect.DISCARD);
            Process p = b.start();
            s = new Server(p, new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)), new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        }
        boolean good = false;
        try {
            StringBuilder line = new StringBuilder("[");
            for (String a : args) quote(line.append(line.length() > 1 ? "," : ""), a);
            s.in.write(line.append("]\n").toString());
            s.in.flush();
            String answer = s.out.readLine();
            if (answer == null) throw new EOFException("kc stopped");
            Matcher code = ANSWER.matcher(answer);
            if (!code.find()) throw new IOException("kc said " + answer);
            StringBuilder out = new StringBuilder();
            int end = unquote(answer, code.end(), out);
            good = !answer.startsWith(",\"exit\":true", end);
            return Map.entry(Integer.parseInt(code.group(1)), out.toString());
        } finally {
            if (good) idle.addFirst(s); else s.end();
        }
    }

    private static void quote(StringBuilder to, String s) {
        to.append('"');
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') to.append('\\').append(c);
            else if (c < ' ') to.append(String.format("\\u%04x", (int) c));
            else to.append(c);
        }
        to.append('"');
    }

    /** Reads a JSON string from just after its first quote, and returns where it ends. */
    private static int unquote(String s, int at, StringBuilder to) {
        for (; s.charAt(at) != '"'; at++) {
            if (s.charAt(at) != '\\') { to.append(s.charAt(at)); continue; }
            switch (s.charAt(++at)) {
                case 'n' -> to.append('\n');
                case 't' -> to.append('\t');
                case 'r' -> to.append('\r');
                case 'b' -> to.append('\b');
                case 'f' -> to.append('\f');
                case 'u' -> { to.append((char) Integer.parseInt(s.substring(at + 1, at + 5), 16)); at += 4; }
                default -> to.append(s.charAt(at));
            }
        }
        return at + 1;
    }

    /** Makes `to` hold what `from` does, and leaves alone what is the same. */
    private static void replace(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        Set<Path> kept = new HashSet<>();
        for (Path f : below(from)) {
            Path rel = from.relativize(f), old = to.resolve(rel.toString());
            kept.add(rel);
            if (Files.isRegularFile(old) && Files.mismatch(f, old) < 0) continue;
            Files.createDirectories(old.getParent());
            Files.copy(f, old, StandardCopyOption.REPLACE_EXISTING);
        }
        for (Path f : below(to)) if (!kept.contains(to.relativize(f))) Files.delete(f);
    }

    private static List<Path> below(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (var walk = Files.walk(dir)) { return walk.filter(Files::isRegularFile).toList(); }
    }

    /** Nobody builds: its memory goes back to the system, and the next build starts it again. */
    static void rest() {
        for (Program p : List.copyOf(IDLE.keySet())) end(IDLE.remove(p));
    }

    private static void end(Deque<Server> idle) {
        if (idle != null) for (Server s; (s = idle.pollFirst()) != null; ) s.end();
    }
}
