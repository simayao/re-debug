package com.github.redebug.standalone;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Enumerates visible Java executables without returning command lines or system properties. */
final class JavaProcesses {
    record ProcessInfo(long pid, String startedAt, boolean agentRegistered, String springBoot) {
        @Override public String toString() {
            return "PID " + pid + "  ·  " + (agentRegistered ? "Agent 已注册" : "未发现 Agent")
                + "  ·  " + (springBoot.equals("probable") ? "疑似 Spring Boot" : "框架未知");
        }
    }
    static List<ProcessInfo> discover(List<LocalTargets.Target> agents) {
        Set<Long> registered = agents.stream().map(LocalTargets.Target::pid).collect(Collectors.toSet());
        try (var processes = ProcessHandle.allProcesses()) {
            return processes.map(process -> {
                try {
                    ProcessHandle.Info info = process.info();
                    String command = info.command().orElse("");
                    if (!isJava(command)) return null;
                    return new ProcessInfo(process.pid(), info.startInstant().map(Instant::toString).orElse(""),
                        registered.contains(process.pid()), classify(info.arguments().orElse(new String[0]), processWorkingDirectory(process.pid())));
                } catch (SecurityException | IllegalArgumentException inaccessible) { return null; }
            }).filter(java.util.Objects::nonNull).sorted(Comparator.comparingLong(ProcessInfo::pid)).limit(2000).toList();
        }
    }
    static boolean isJava(String command) {
        if (command == null || command.isEmpty()) return false;
        try {
            String executable = Path.of(command).getFileName().toString().toLowerCase(Locale.ROOT);
            return executable.equals("java") || executable.equals("java.exe") || executable.equals("javaw.exe");
        } catch (RuntimeException invalid) { return false; }
    }
    private static Path processWorkingDirectory(long pid) {
        if (!System.getProperty("os.name", "").equalsIgnoreCase("Linux")) return null;
        Path cwd = Path.of("/proc", Long.toString(pid), "cwd");
        return java.nio.file.Files.isDirectory(cwd) ? cwd : null;
    }
    private static boolean isBootJar(String argument, Path workingDirectory) {
        try {
            Path jar = Path.of(argument);
            // Relative paths belong to the target process, never the workbench's own directory.
            if (!jar.isAbsolute()) {
                if (workingDirectory == null) return false;
                jar = workingDirectory.resolve(jar);
            }
            if (!java.nio.file.Files.isRegularFile(jar, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || !jar.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) return false;
            try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(jar.toFile())) {
                var entry = archive.getEntry("META-INF/MANIFEST.MF");
                if (entry == null || entry.getSize() < 0 || entry.getSize() > 65536) return false;
                try (var input = archive.getInputStream(entry)) {
                    byte[] bytes = input.readNBytes(65537); if (bytes.length > 65536) return false;
                    String mainClass = new java.util.jar.Manifest(new java.io.ByteArrayInputStream(bytes)).getMainAttributes().getValue("Main-Class");
                    return mainClass != null && mainClass.startsWith("org.springframework.boot.loader.");
                }
            }
        } catch (java.io.IOException | RuntimeException inaccessible) { return false; }
    }
    static String classify(String[] arguments) { return classify(arguments, null); }
    static String classify(String[] arguments, Path workingDirectory) {
        for (int i = 0; i < arguments.length; i++) {
            String arg = arguments[i];
            if (arg.startsWith("org.springframework.boot.loader.")) return "probable";
            if (arg.equals("-jar") && i + 1 < arguments.length && isBootJar(arguments[i + 1], workingDirectory)) return "probable";
        }
        return "unknown";
    }
}
