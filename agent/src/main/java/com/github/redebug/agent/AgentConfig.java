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
    enum AdmissionPolicy { WAIT, SKIP }
    AdmissionPolicy admissionPolicy = AdmissionPolicy.WAIT;
    long admissionWaitMillis = 5000;
    long maxBufferedBytes = 512L * 1024 * 1024;
    long minFreeDiskBytes = 256L * 1024 * 1024;
    int retentionDays, retentionCount;
    long retentionBytes;
    boolean propagateHttpTrace;
    boolean captureLines = true;
    int lineSnapshotInterval = 1;
    List<java.util.regex.Pattern> includeMethods = Collections.emptyList(), excludeMethods = Collections.emptyList();

    final Path outputDirectory;
    final int controlPort;
    final String token;
    final List<String> includePrefixes;
    final StackMode stackMode;
    final int maxBodyBytes;
    final int maxEvents;
    final long maxRecordingBytes;
    final long asyncWaitMillis;
    final int maxAsyncTasks;
    int maxConcurrentRecordings = 64;
    List<String> excludePrefixes = Collections.emptyList();
    byte[] sourceIndex = new byte[0];
    String runName = "Java application";
    String mainClass = "", moduleName = "";
    final String instanceId = java.util.UUID.randomUUID().toString();
    RedactionPolicy redaction = new RedactionPolicy("");
    boolean diagnostics;
    boolean lazyInstrumentation;
    boolean redactJdbcParameters = true;
    boolean projectOnly;
    ProjectClassFilter projectClasses = ProjectClassFilter.disabled();

    private AgentConfig(Path outputDirectory, int controlPort, String token,
                        List<String> includePrefixes, StackMode stackMode,
                        int maxBodyBytes, int maxEvents, long maxRecordingBytes, long asyncWaitMillis, int maxAsyncTasks) {
        this.outputDirectory = outputDirectory;
        this.controlPort = controlPort;
        this.token = token;
        this.includePrefixes = includePrefixes;
        this.stackMode = stackMode;
        this.maxBodyBytes = maxBodyBytes;
        this.maxEvents = maxEvents;
        this.maxRecordingBytes = maxRecordingBytes;
        this.asyncWaitMillis = asyncWaitMillis;
        this.maxAsyncTasks = maxAsyncTasks;
    }

    static AgentConfig parse(String arguments) {
        String defaultOutput = Paths.get(System.getProperty("user.home"), ".redebug", "recordings").toString();
        String output = defaultOutput;
        String token = java.util.UUID.randomUUID().toString();
        String includes = "", excludes = "", includeMethods = "", excludeMethods = "";
        boolean propagateHttpTrace = false;
        boolean captureLines = true;
        int lineSnapshotInterval = 1;
        String sourceIndex = "";
        String runName = "Java application", mainClass = "", moduleName = "";
        String redactedFields = "";
        boolean diagnostics = false, lazyInstrumentation = false, projectOnly = false;
        String projectRoots = "";
        boolean redactJdbcParameters = true;
        int port = 63343;
        int maxBody = 1024 * 1024;
        int maxEvents = 200_000;
        long maxRecordingBytes = 256L * 1024L * 1024L;
        long asyncWaitMillis = 30_000L;
        int maxAsyncTasks = 1024;
        int maxConcurrentRecordings = 64;
        StackMode stackMode = StackMode.TRACE;
        AdmissionPolicy admissionPolicy = AdmissionPolicy.WAIT;
        long admissionWaitMillis = 5000, maxBufferedBytes = 512L * 1024 * 1024;
        long minFreeDiskBytes = 256L * 1024 * 1024, retentionBytes = 0;
        int retentionDays = 0, retentionCount = 0;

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
                    else if ("exclude64".equals(key)) excludes = decode(value);
                    else if ("projectOnly".equals(key)) projectOnly = Boolean.parseBoolean(value);
                    else if ("projectRoots64".equals(key)) projectRoots = decode(value);
                    else if ("sourceIndex64".equals(key)) sourceIndex = decode(value);
                    else if ("runName64".equals(key)) runName = decode(value);
                    else if ("mainClass64".equals(key)) mainClass = decode(value);
                    else if ("moduleName64".equals(key)) moduleName = decode(value);
                    else if ("redactedFields64".equals(key)) redactedFields = decode(value);
                    else if ("redactJdbcParameters".equals(key)) redactJdbcParameters = Boolean.parseBoolean(value);
                    else if ("startupMode".equals(key)) lazyInstrumentation = "lazy".equalsIgnoreCase(value);
                    else if ("diagnostics".equals(key)) diagnostics = Boolean.parseBoolean(value);
                    else if ("port".equals(key)) port = Integer.parseInt(value);
                    else if ("maxBodyBytes".equals(key)) maxBody = Integer.parseInt(value);
                    else if ("maxEvents".equals(key)) maxEvents = Integer.parseInt(value);
                    else if ("maxRecordingBytes".equals(key)) maxRecordingBytes = Long.parseLong(value);
                    else if ("asyncWaitMillis".equals(key)) asyncWaitMillis = Long.parseLong(value);
                    else if ("maxConcurrentRecordings".equals(key)) maxConcurrentRecordings = Integer.parseInt(value);
                    else if ("admissionPolicy".equals(key)) admissionPolicy = AdmissionPolicy.valueOf(value.toUpperCase(java.util.Locale.ROOT));
                    else if ("admissionWaitMillis".equals(key)) admissionWaitMillis = Long.parseLong(value);
                    else if ("maxBufferedBytes".equals(key)) maxBufferedBytes = Long.parseLong(value);
                    else if ("minFreeDiskBytes".equals(key)) minFreeDiskBytes = Long.parseLong(value);
                    else if ("retentionDays".equals(key)) retentionDays = Integer.parseInt(value);
                    else if ("retentionCount".equals(key)) retentionCount = Integer.parseInt(value);
                    else if ("retentionBytes".equals(key)) retentionBytes = Long.parseLong(value);
                    else if ("includeMethods64".equals(key)) includeMethods = decode(value);
                    else if ("excludeMethods64".equals(key)) excludeMethods = decode(value);
                    else if ("propagateHttpTrace".equals(key)) propagateHttpTrace = Boolean.parseBoolean(value);
                    else if ("captureMode".equals(key)) captureLines = !"methods".equalsIgnoreCase(value);
                    else if ("lineSnapshotInterval".equals(key)) lineSnapshotInterval = Integer.parseInt(value);
                    else if ("maxAsyncTasks".equals(key)) maxAsyncTasks = Integer.parseInt(value);
                    else if ("stackMode".equals(key)) stackMode = "full".equalsIgnoreCase(value) ? StackMode.FULL : StackMode.TRACE;
                } catch (RuntimeException ignored) {
                    System.err.println("[ReDebug] Ignoring invalid agent option: " + key);
                }
            }
        }

        List<String> prefixes = new ArrayList<String>();
        for (String prefix : includes.split(",")) {
            String normalized = prefix.trim();
            while (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
            if (!normalized.isEmpty()) prefixes.add(normalized);
        }
        AgentConfig config = new AgentConfig(Paths.get(output), port, token,
            Collections.unmodifiableList(prefixes), stackMode,
            Math.max(1024, maxBody), Math.max(1000, maxEvents),
            Math.max(1024L * 1024L, maxRecordingBytes), Math.max(100L, Math.min(3_600_000L, asyncWaitMillis)),
            Math.max(1, Math.min(100_000, maxAsyncTasks)));
        config.projectOnly = projectOnly;
        config.projectClasses = projectOnly ? ProjectClassFilter.fromRoots(projectRoots) : ProjectClassFilter.disabled();
        if (!sourceIndex.isEmpty()) {
            try {
                Path path = Paths.get(sourceIndex);
                if (java.nio.file.Files.size(path) <= 64 * 1024) config.sourceIndex = java.nio.file.Files.readAllBytes(path);
            } catch (java.io.IOException unavailable) { System.err.println("[ReDebug] Launch source fingerprints unavailable"); }
        }
        List<String> excluded = new ArrayList<>();
        for (String prefix : excludes.split(",")) {
            String normalized = prefix.trim().replaceAll("\\.+$", "");
            if (!normalized.isEmpty()) excluded.add(normalized);
        }
        config.excludePrefixes = Collections.unmodifiableList(excluded);
        config.maxConcurrentRecordings = Math.max(1, Math.min(1024, maxConcurrentRecordings));
        config.admissionPolicy = admissionPolicy;
        config.admissionWaitMillis = Math.max(0, Math.min(3_600_000L, admissionWaitMillis));
        config.maxBufferedBytes = Math.max(1024L * 1024, maxBufferedBytes);
        config.minFreeDiskBytes = Math.max(0, minFreeDiskBytes);
        config.retentionDays = Math.max(0, Math.min(36500, retentionDays));
        config.retentionCount = Math.max(0, retentionCount);
        config.retentionBytes = Math.max(0, retentionBytes);
        config.propagateHttpTrace = propagateHttpTrace;
        config.captureLines = captureLines;
        config.lineSnapshotInterval = Math.max(1, Math.min(1000000, lineSnapshotInterval));
        config.includeMethods = methodPatterns(includeMethods);
        config.excludeMethods = methodPatterns(excludeMethods);
        config.lazyInstrumentation = lazyInstrumentation;
        config.diagnostics = diagnostics;
        config.runName = runName; config.mainClass = mainClass; config.moduleName = moduleName;
        config.redaction = new RedactionPolicy(redactedFields); config.redactJdbcParameters = redactJdbcParameters;
        return config;
    }

    private static List<java.util.regex.Pattern> methodPatterns(String value) {
        List<java.util.regex.Pattern> result = new ArrayList<java.util.regex.Pattern>();
        for (String pattern : value.split(",")) {
            if (pattern.trim().isEmpty()) continue;
            StringBuilder regex = new StringBuilder();
            for (String part : pattern.trim().split("\\*", -1)) {
                if (regex.length() > 0) regex.append(".*");
                regex.append(java.util.regex.Pattern.quote(part));
            }
            result.add(java.util.regex.Pattern.compile(regex.toString()));
        }
        return Collections.unmodifiableList(result);
    }

    boolean includesMethod(String owner, String method) {
        String name = owner + "#" + method;
        if (excludesMethod(owner, method)) return false;
        if (includeMethods.isEmpty()) return true;
        for (java.util.regex.Pattern pattern : includeMethods) if (pattern.matcher(name).matches()) return true;
        return false;
    }

    boolean excludesMethod(String owner, String method) {
        String name = owner + "#" + method;
        for (java.util.regex.Pattern pattern : excludeMethods) if (pattern.matcher(name).matches()) return true;
        return false;
    }

    private static String decode(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    boolean includes(String name) {
        if (name == null || name.contains("$$") || name.startsWith("java.")
            || name.startsWith("javax.") || name.startsWith("jakarta.")
            || name.startsWith("jdk.") || name.startsWith("sun.") || name.startsWith("com.sun.")
            || name.startsWith("net.bytebuddy.") || name.startsWith("org.objectweb.asm.")
            || name.startsWith("com.github.redebug.agent.")
            || name.startsWith("org.junit.") || name.startsWith("org.gradle.")
            || name.startsWith("org.springframework.")
            || name.startsWith("org.apache.") || name.startsWith("org.hibernate.")
            || name.startsWith("org.slf4j.") || name.startsWith("ch.qos.logback.")
            || name.startsWith("com.fasterxml.") || name.startsWith("com.zaxxer.")
            || name.startsWith("io.netty.") || name.startsWith("kotlin.")
            || name.startsWith("reactor.") || name.startsWith("org.jetbrains.")) return false;
        for (String prefix : excludePrefixes) if (name.startsWith(prefix + ".")) return false;
        for (String prefix : includePrefixes) if (name.startsWith(prefix + ".")) return true;
        return false;
    }
}
