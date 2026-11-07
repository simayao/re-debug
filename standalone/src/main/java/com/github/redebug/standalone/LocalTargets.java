package com.github.redebug.standalone;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/** Discovery files contain no credential; the operator supplies the Agent token separately. */
final class LocalTargets {
    record Target(long pid, int port, String instance, String name, String mainClass) {
        @Override public String toString() { return name + "  ·  PID " + pid + "  ·  :" + port; }
    }

    static List<Target> discover(Path root) throws IOException {
        Path registry = root.resolve(".agents");
        if (!Files.isDirectory(registry)) return List.of();
        List<Target> targets = new ArrayList<>();
        try (var entries = Files.list(registry)) {
            for (Path file : entries.filter(p -> p.getFileName().toString().endsWith(".properties")).limit(1000).toList()) {
                try {
                    if (!Files.isRegularFile(file) || Files.size(file) > 8192) continue;
                    Properties props = new Properties();
                    try (InputStream in = Files.newInputStream(file)) { props.load(in); }
                    long pid = Long.parseLong(props.getProperty("pid"));
                    int port = Integer.parseInt(props.getProperty("port"));
                    String instance = props.getProperty("instance", "");
                    if (port < 1 || port > 65535 || instance.isBlank() || ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isEmpty()) continue;
                    targets.add(new Target(pid, port, instance, props.getProperty("name", "Java application"), props.getProperty("mainClass", "")));
                } catch (IOException | RuntimeException ignored) { /* Ignore stale or malformed registrations. */ }
            }
        }
        targets.sort(Comparator.comparing(Target::name).thenComparingLong(Target::pid));
        return List.copyOf(targets);
    }
}
