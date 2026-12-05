package io.mateu.zcbe.node;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;

/** CPU time of this process and the CPU model, for requests per CPU-second (load/README.md). */
final class CpuInfo {

    /** "model name" of /proc/cpuinfo on Linux, else the architecture. ASCII, short. */
    static final String MODEL = model();

    private static final com.sun.management.OperatingSystemMXBean OS = os();

    private CpuInfo() {
    }

    /** CPU time used by every thread of the process so far, in nanoseconds; -1 if unknown. */
    static long processCpuNanos() {
        return OS == null ? -1 : OS.getProcessCpuTime();
    }

    private static com.sun.management.OperatingSystemMXBean os() {
        java.lang.management.OperatingSystemMXBean b = ManagementFactory.getOperatingSystemMXBean();
        return b instanceof com.sun.management.OperatingSystemMXBean ? (com.sun.management.OperatingSystemMXBean) b : null; // Java 11 (Pi)
    }

    private static String model() {
        try {
            for (String line : Files.readAllLines(Path.of("/proc/cpuinfo"))) {
                if (line.startsWith("model name") || line.startsWith("Model")) {
                    return ascii(line.substring(line.indexOf(':') + 1).trim());
                }
            }
        } catch (Exception e) {
            // not Linux
        }
        return ascii(System.getProperty("os.name") + " " + System.getProperty("os.arch"));
    }

    private static String ascii(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c >= 32 && c < 127 && c != '"' && c != '\\') {
                b.append(c);
            }
        }
        return b.length() > 80 ? b.substring(0, 80) : b.toString();
    }
}
