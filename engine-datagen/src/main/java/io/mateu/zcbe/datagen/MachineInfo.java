package io.mateu.zcbe.datagen;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Describes the machine and JVM a measurement ran on, for reproducibility in the README. */
public final class MachineInfo {

    private MachineInfo() {
    }

    public static String describe() {
        var rt = ManagementFactory.getRuntimeMXBean();
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        StringBuilder gcs = new StringBuilder();
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcs.append(gcs.length() == 0 ? "" : ", ").append(gc.getName());
        }
        return "CPU      : " + cpu() + " (" + Runtime.getRuntime().availableProcessors() + " logical cores)\n"
                + "RAM      : " + totalMemory(os) / (1L << 30) + " GiB\n"
                + "OS       : " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch") + "\n"
                + "JVM      : " + rt.getVmName() + " " + rt.getVmVersion() + " (" + System.getProperty("java.vendor") + ")\n"
                + "GC       : " + gcs + "\n"
                + "Flags    : " + String.join(" ", rt.getInputArguments()) + "\n"
                + "Max heap : " + Runtime.getRuntime().maxMemory() / (1L << 20) + " MiB";
    }

    @SuppressWarnings("deprecation") // getTotalMemorySize() is Java 14+; this builds with --release 11 too
    private static long totalMemory(com.sun.management.OperatingSystemMXBean os) {
        return os.getTotalPhysicalMemorySize();
    }

    private static String cpu() {
        try {
            Path cpuinfo = Path.of("/proc/cpuinfo");
            if (Files.exists(cpuinfo)) {
                for (String line : Files.readAllLines(cpuinfo)) {
                    if (line.startsWith("model name")) {
                        return line.substring(line.indexOf(':') + 1).trim();
                    }
                }
            }
            Process p = new ProcessBuilder(List.of("sysctl", "-n", "machdep.cpu.brand_string")).start();
            try (var in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = in.readLine();
                return line == null ? System.getProperty("os.arch") : line.trim();
            }
        } catch (Exception e) {
            return System.getProperty("os.arch");
        }
    }
}
