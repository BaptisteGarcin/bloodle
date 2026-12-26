package bloodle.junit;

import java.io.IOException;
import java.lang.instrument.*;
import java.nio.file.*;
import java.util.*;

/** For `--hot`: the agent that puts changed classes into a test JVM that goes on living. In Java 8. */
public final class Hot {
    private static Instrumentation instrumentation;

    public static void premain(String args, Instrumentation i) { instrumentation = i; }

    /** `name\\tfile` each. A class that was not loaded yet is read from its file when it is wanted. */
    static void redefine(List<String> changed) throws Exception {
        Map<String, String> files = new HashMap<>();
        for (String c : changed) files.put(c.substring(0, c.indexOf('\t')), c.substring(c.indexOf('\t') + 1));
        List<ClassDefinition> all = new ArrayList<>();
        for (Class<?> c : instrumentation.getAllLoadedClasses()) {
            String file = files.get(c.getName());
            if (file != null) all.add(new ClassDefinition(c, Files.readAllBytes(Paths.get(file))));
        }
        if (!all.isEmpty()) instrumentation.redefineClasses(all.toArray(new ClassDefinition[0]));
    }
}
