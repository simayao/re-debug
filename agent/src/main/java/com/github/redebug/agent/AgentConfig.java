package com.github.redebug.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

final class AgentConfig {
    enum StackMode { TRACE, FULL }

    final Path outputDirectory;
    final int controlPort;
    final String token;
    final List<String> includePrefixes;
    final StackMode stackMode;
    final int maxBodyBytes;
    final int maxEvents;
    final long maxRecordingBytes;

    private AgentConfig(Path outputDirectory, int controlPort, String token,
                        List<String> includePrefixes, StackMode stackMode,
                        int maxBodyBytes, int maxEvents, long maxRecordingBytes) {
        this.outputDirectory = outputDirectory;
        this.controlPort = controlPort;
        this.token = token;
        this.includePrefixes = includePrefixes;
        this.stackMode = stackMode;
        this.maxBodyBytes = maxBodyBytes;
        this.maxEvents = maxEvents;
        this.maxRecordingBytes = maxRecordingBytes;
    }

    static AgentConfig parse(String arguments) {
        String defaultOutput = Paths.get(System.getProperty("user.home"), ".redebug", "recordings").toString();
        String output = defaultOutput;
        String token = "local-development";
        String includes = "";
        int port = 63343;
        int maxBody = 1024 * 1024;
        int maxEvents = 200_000;
        long maxRecordingBytes = 256L * 1024L * 1024L;
        StackMode stackMode = StackMode.TRACE;

        if (arguments != null && !arguments.trim().isEmpty()) {
            for (String entry : arguments.split(";")) {
                int separator = entry.indexOf('=');
                if (separator < 1) continue;
                String key = entry.substring(0, separator).trim();
                String value = entry.substring(separator + 1).trim();
                try {
                    if ("output64".equals(key)) output = decode(value);
                    else if ("token".equals(key)) token = value;
                    else if ("include64".equals(key)) includes = decode(value);
                    else if ("port".equals(key)) port = Integer.parseInt(value);
                    else if ("maxBodyBytes".equals(key)) maxBody = Integer.parseInt(value);
                    else if ("maxEvents".equals(key)) maxEvents = Integer.parseInt(value);
                    else if ("maxRecordingBytes".equals(key)) maxRecordingBytes = Long.parseLong(value);
                    else if ("stackMode".equals(key)) stackMode = "full".equalsIgnoreCase(value) ? StackMode.FULL : StackMode.TRACE;
                } catch (RuntimeException ignored) {
                    System.err.println("[ReDebug] Ignoring invalid agent option: " + entry);
                }
            }
        }

        List<String> prefixes = new ArrayList<String>();
        for (String prefix : includes.split(",")) {
            String normalized = prefix.trim();
            if (!normalized.isEmpty()) prefixes.add(normalized);
        }
        return new AgentConfig(Paths.get(output), port, token,
            Collections.unmodifiableList(prefixes), stackMode,
            Math.max(1024, maxBody), Math.max(1000, maxEvents),
            Math.max(1024L * 1024L, maxRecordingBytes));
    }

    private static String decode(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    boolean includes(String name) {
        if (name == null || name.contains("$$") || name.startsWith("org.springframework.")
            || name.startsWith("org.apache.") || name.startsWith("org.hibernate.")
            || name.startsWith("org.slf4j.") || name.startsWith("ch.qos.logback.")
            || name.startsWith("com.fasterxml.") || name.startsWith("com.zaxxer.")
            || name.startsWith("io.netty.") || name.startsWith("kotlin.")
            || name.startsWith("reactor.") || name.startsWith("org.jetbrains.")) return false;
        if (includePrefixes.isEmpty()) return true;
        for (String prefix : includePrefixes) if (name.startsWith(prefix)) return true;
        return false;
    }
}
