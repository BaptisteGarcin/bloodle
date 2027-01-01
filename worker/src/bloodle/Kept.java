package bloodle;

import java.io.*;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * JVMs other than the worker's own, kept from one build to the next: kapt and AspectJ on the JDK Gradle would give them. One takes a
 * job at a time and prints what a JVM of its own would, then a line that says how it went.
 */
final class Kept {
    /** A JVM with nothing to do for this long goes. */
    private static final long REST = 600_000;

    /** More would cost too much memory. */
    private static final int LIMIT = 3;

    /** Whatever a tool leaves behind adds up: after this many jobs, a new JVM. */
    private static final int JOBS = 100;

    private static final class Jvm {
        final Process process;
        final String key;
        final InputStream says;
        int jobs;
        long since;

        Jvm(List<String> command, String key) throws IOException {
            this.key = key;
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            says = new BufferedInputStream(process.getInputStream());
        }
    }

    /** Those with nothing to do, the one used longest ago first. */
    private static final List<Jvm> IDLE = new ArrayList<>();
    private static final Set<Jvm> ALL = ConcurrentHashMap.newKeySet();

    static { Runtime.getRuntime().addShutdownHook(new Thread(() -> ALL.forEach(j -> j.process.destroyForcibly()))); }

    /**
     * Has a JVM started with `jvm` do a job, and copies what it prints to `text`. `tools`: what it loads to do it; a
     * change to one of them means another JVM. `reads`: the other jars it opens. Returns 0 when the job went well.
     * When a kept JVM dies, `again` runs and a new one has a second try; without it, the job has failed.
     */
    static int run(List<String> jvm, List<String> tools, List<String> reads, List<String> job, OutputStream to, IOAction again) throws IOException {
        List<String> command = new ArrayList<>(jvm);
        command.addAll(List.of("-cp", Path.of(path()).toString(), "bloodle.Kept"));
        String key = String.join("\n", command) + "\n" + stamps(tools) + stamps(List.of(Path.of(jvm.get(0)).resolveSibling("../release").toString()));
        // On Windows an open jar cannot be written again: a JVM that may hold one of the build's goes.
        boolean keep = !Host.locks(tools) && !Host.locks(reads);
        for (boolean retry = false; ; retry = true) {
            Jvm j = retry || !keep ? null : take(key);
            boolean used = j != null;
            if (j == null) {
                j = new Jvm(command, key);
                ALL.add(j);
            }
            ByteArrayOutputStream said = new ByteArrayOutputStream();
            boolean back = false;
            try {
                String mark = "bloodle " + UUID.randomUUID() + " ";
                String end = ask(j, mark, job, said);
                if (end != null) {
                    to.write(said.toByteArray());
                    String[] how = end.split(" ");
                    if (keep && how[1].equals("clean") && ++j.jobs < JOBS) { give(j); back = true; }
                    return Integer.parseInt(how[0]);
                }
                // It ended in the middle: a tool that calls System.exit, or ran out of memory. In a new JVM that is the answer.
                if (!used || again == null) {
                    to.write(said.toByteArray());
                    return exit(j.process);
                }
                again.run();
            } finally {
                if (!back) end(j);
            }
        }
    }

    interface IOAction { void run() throws IOException; }

    private static String path() {
        try { return Path.of(Kept.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(); }
        catch (java.net.URISyntaxException e) { throw new IllegalStateException(e); }
    }

    private static String stamps(List<String> files) {
        StringBuilder b = new StringBuilder();
        for (String f : files) { File file = new File(f); b.append(f).append(' ').append(file.length()).append(' ').append(file.lastModified()).append('\n'); }
        return b.toString();
    }

    private static int exit(Process p) {
        try { return p.waitFor(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return 1; }
    }

    /** What follows the mark, or null when the JVM ended without it. */
    private static String ask(Jvm j, String mark, List<String> job, OutputStream said) throws IOException {
        try {
            OutputStream to = j.process.getOutputStream();
            to.write((mark + "\t" + String.join("\t", job) + "\n").getBytes(StandardCharsets.UTF_8));
            to.flush();
        } catch (IOException e) {
            // Gone already: what it said before is still to be read.
        }
        byte[] wanted = mark.getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int b; (b = j.says.read()) >= 0; ) {
            if (b != '\n') { line.write(b); continue; }
            byte[] bytes = line.toByteArray();
            int at = find(bytes, wanted);
            if (at >= 0) {
                said.write(bytes, 0, at);
                return new String(bytes, at + wanted.length, bytes.length - at - wanted.length, StandardCharsets.US_ASCII).strip();
            }
            said.write(bytes);
            said.write('\n');
            line.reset();
        }
        said.write(line.toByteArray());
        return null;
    }

    private static int find(byte[] in, byte[] what) {
        next: for (int i = 0; i + what.length <= in.length; i++) {
            for (int k = 0; k < what.length; k++) if (in[i + k] != what[k]) continue next;
            return i;
        }
        return -1;
    }

    private static synchronized Jvm take(String key) {
        for (Iterator<Jvm> i = IDLE.iterator(); i.hasNext(); ) {
            Jvm j = i.next();
            if (!j.process.isAlive()) { i.remove(); end(j); }
            else if (j.key.equals(key)) { i.remove(); return j; }
        }
        return null;
    }

    private static synchronized void give(Jvm j) {
        j.since = System.currentTimeMillis();
        // One for each JDK and set of tools.
        for (Iterator<Jvm> i = IDLE.iterator(); i.hasNext(); ) {
            Jvm other = i.next();
            if (other.key.equals(j.key)) { i.remove(); end(other); }
        }
        IDLE.add(j);
        while (IDLE.size() > LIMIT) end(IDLE.remove(0));
    }

    /** Lets those go that nobody has asked anything for a while. */
    static synchronized void expire() {
        for (Iterator<Jvm> i = IDLE.iterator(); i.hasNext(); ) {
            Jvm j = i.next();
            if (System.currentTimeMillis() - j.since > REST) { i.remove(); end(j); }
        }
    }

    /** It ends when its input does. */
    private static void end(Jvm j) {
        ALL.remove(j);
        try { j.process.getOutputStream().close(); } catch (IOException e) { /* gone already */ }
        j.process.destroy();
    }

    /** The other side: jobs come on standard input, one a line. */
    public static void main(String[] args) throws Exception {
        InputStream in = System.in;
        PrintStream out = System.out, err = System.err;
        // Tools get what they would in a JVM of their own: nothing to read, and jars that are read again each time.
        System.setIn(InputStream.nullInputStream());
        URLConnection.setDefaultUseCaches("jar", false);
        BlockingQueue<String> jobs = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) jobs.add(l);
            } catch (IOException e) {
                // As good as the end.
            }
            // Whoever asked is gone, maybe in the middle of a job.
            Runtime.getRuntime().halt(0);
        }, "jobs");
        reader.setDaemon(true);
        reader.start();
        Thread main = Thread.currentThread();
        ClassLoader context = main.getContextClassLoader();
        while (true) {
            String[] job = jobs.take().split("\t");
            Properties properties = (Properties) System.getProperties().clone();
            Locale locale = Locale.getDefault();
            TimeZone zone = TimeZone.getDefault();
            Set<Thread> before = Thread.getAllStackTraces().keySet();
            int code;
            try {
                code = switch (job[1]) {
                    case "kapt" -> Kapt.apart(job[2]);
                    case "ajc" -> Weave.apart(job[2], job[3]);
                    default -> throw new IllegalArgumentException(job[1]);
                };
            } catch (Throwable t) {
                // What a JVM does with what nobody catches.
                System.err.print("Exception in thread \"main\" ");
                t.printStackTrace();
                code = 1;
            }
            // A thread the job left would have ended with its JVM.
            boolean clean = code == 0 && Thread.getAllStackTraces().keySet().stream().allMatch(t -> before.contains(t) || t.isDaemon() || !t.isAlive());
            System.setOut(out);
            System.setErr(err);
            System.setIn(InputStream.nullInputStream());
            System.setProperties(properties);
            Locale.setDefault(locale);
            TimeZone.setDefault(zone);
            main.setContextClassLoader(context);
            System.err.flush();
            out.print(job[0] + code + (clean ? " clean" : " spent") + "\n");
            out.flush();
            // Between builds it only holds what it needs to be fast again.
            System.gc();
        }
    }
}
