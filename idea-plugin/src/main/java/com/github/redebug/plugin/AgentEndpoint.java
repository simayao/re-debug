package com.github.redebug.plugin;

import java.io.*;
import java.nio.file.*;
import java.util.*;

record AgentEndpoint(long pid, int port, String instance, String name, String module, String mainClass) {
    static List<AgentEndpoint> discover(Path recordings) throws IOException {
        Path directory = recordings.resolve(".agents");
        if (!Files.isDirectory(directory)) return List.of();
        List<AgentEndpoint> endpoints = new ArrayList<>();
        try (var files = Files.list(directory)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".properties")).limit(1000).toList()) {
                try {
                    if (!Files.isRegularFile(file) || Files.size(file) > 8192) continue;
                    Properties data = new Properties();
                    try (InputStream input = Files.newInputStream(file)) { data.load(input); }
                    long pid = Long.parseLong(data.getProperty("pid")); int port = Integer.parseInt(data.getProperty("port"));
                    String instance = data.getProperty("instance", "");
                    if (port < 1 || port > 65535 || instance.isBlank()
                        || ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isEmpty()) continue;
                    endpoints.add(new AgentEndpoint(pid, port, instance, data.getProperty("name", "Java application"), data.getProperty("module", ""), data.getProperty("mainClass", "")));
                } catch (IOException | RuntimeException invalid) { /* Stale or incomplete discovery entry. */ }
            }
        }
        endpoints.sort(Comparator.comparing(AgentEndpoint::name).thenComparingLong(AgentEndpoint::pid));
        return List.copyOf(endpoints);
    }
    @Override public String toString() { return name + " · PID " + pid + " · port " + port; }
}
