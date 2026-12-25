package bloodle.junit;

import java.io.*;
import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.*;

/** For `--affected` with JaCoCo's agent: writes what each test class covered to a file of its own, listed in `index`. */
final class Parts {
    private final Path folder;
    private final List<String> index = new ArrayList<>();
    private Object agent;
    private Method take;
    private int running, asked;
    /** Classes ran at the same time, or the agent is not the one expected. */
    private boolean mixed;
    /** A test has started since the last call of `keep`. */
    private boolean busy;

    Parts(Path folder) {
        this.folder = folder;
        try {
            // Its jar is on the class path.
            ClassLoader loader = ClassLoader.getSystemClassLoader();
            agent = Class.forName("org.jacoco.agent.rt.RT", true, loader).getMethod("getAgent").invoke(null);
            take = Class.forName("org.jacoco.agent.rt.IAgent", true, loader).getMethod("getExecutionData", boolean.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            mixed = true;
        }
    }

    synchronized void begin() { if (++running > 1) mixed = true; }

    synchronized void test() { busy = true; }

    synchronized void end(String test) { running--; keep(test); }

    /** What was covered since the last call goes to this class. */
    synchronized void keep(String test) {
        if (agent == null || take == null) return;
        try {
            String file = Integer.toString(index.size());
            Files.write(folder.resolve(file), (byte[]) take.invoke(agent, true));
            index.add(file + "\t" + (busy ? "ran" : "idle") + "\t" + test);
            busy = false;
        } catch (ReflectiveOperationException | IOException e) {
            throw new IllegalStateException("coverage data", e);
        }
    }

    /** Hands over what there is, and learns which classes have to run as well. */
    Set<String> ask(PrintStream out, String word) throws IOException, InterruptedException {
        List<String> lines;
        synchronized (this) {
            lines = new ArrayList<>(index);
            if (mixed) lines.add(0, "mixed");
        }
        Files.write(folder.resolve("index"), lines);
        Path answer = folder.resolve("answer" + asked++);
        System.out.flush();
        out.println(word);
        out.flush();
        // Tests run on Java 8 too, which has no ProcessHandle: leave after a while if the worker is gone.
        long until = System.nanoTime() + 120_000_000_000L;
        while (!Files.exists(answer)) {
            if (System.nanoTime() > until) {
                System.err.println("coverage: no answer from the worker for " + answer.getFileName() + ", giving up");
                System.exit(1);
            }
            Thread.sleep(1);
        }
        return new LinkedHashSet<>(Files.readAllLines(answer));
    }
}
