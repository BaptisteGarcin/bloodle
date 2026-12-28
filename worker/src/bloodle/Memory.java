package bloodle;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.*;

/** What of this machine's memory is there for more JVMs. */
final class Memory {
    /** Linux says what it can give. Elsewhere, free memory leaves out what a system would free: a quarter of it all stands in. */
    static long available() {
        try {
            for (String line : Files.readAllLines(Path.of("/proc/meminfo")))
                if (line.startsWith("MemAvailable:")) return Long.parseLong(line.replaceAll("\\D", "")) * 1024;
        } catch (IOException | NumberFormatException e) { /* no such system */ }
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize() / 4;
    }
}
