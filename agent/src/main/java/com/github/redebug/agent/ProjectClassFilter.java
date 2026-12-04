package com.github.redebug.agent;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Restricts capture to the exact project output directories supplied by the IDE. */
final class ProjectClassFilter {
    private final boolean enabled;
    private final Set<Path> roots;

    private ProjectClassFilter(boolean enabled, Set<Path> roots) { this.enabled = enabled; this.roots = roots; }
    static ProjectClassFilter disabled() { return new ProjectClassFilter(false, new HashSet<Path>()); }
    static ProjectClassFilter fromRoots(String value) {
        Set<Path> roots = new HashSet<Path>();
        for (String entry : value.split("\\n")) {
            if (entry.isEmpty()) continue;
            try { roots.add(normalize(Paths.get(entry))); } catch (RuntimeException ignored) { }
        }
        return new ProjectClassFilter(true, roots);
    }
    boolean accepts(Class<?> type) {
        if (!enabled) return true;
        try { return accepts(type.getProtectionDomain()); } catch (SecurityException denied) { return false; }
    }
    boolean accepts(ProtectionDomain domain) {
        if (!enabled) return true;
        try {
            CodeSource source = domain == null ? null : domain.getCodeSource();
            URL location = source == null ? null : source.getLocation();
            if (location == null || !"file".equalsIgnoreCase(location.getProtocol())) return false;
            Path path = normalize(Paths.get(location.toURI()));
            return roots.contains(path) && Files.isDirectory(path);
        } catch (Exception unavailable) { return false; }
    }
    private static Path normalize(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        try { return normalized.toRealPath(); } catch (java.io.IOException unavailable) { return normalized; }
    }

    /** Class context preserves loader identity; names alone cannot distinguish same-named JAR classes. */
    List<String> filterStack(StackTraceElement[] stack) {
        List<String> result = new ArrayList<String>();
        try {
            Class<?>[] context = new ClassContext().classes();
            int cursor = 0;
            for (StackTraceElement element : stack) {
                // getStackTrace() has returned before getClassContext() runs. Matching its
                // Thread class to the later Thread.run frame would skip the entire stack.
                if ("java.lang.Thread".equals(element.getClassName()) && "getStackTrace".equals(element.getMethodName())) continue;
                int found = cursor;
                while (found < context.length && !context[found].getName().equals(element.getClassName())) found++;
                if (found == context.length) continue;
                cursor = found + 1;
                if (accepts(context[found])) result.add(element.toString());
            }
        } catch (SecurityException | UnsupportedOperationException unavailable) {
            // Unverifiable stack frames are not included when the filter is enabled.
        }
        return result;
    }
    private static final class ClassContext extends SecurityManager {
        Class<?>[] classes() { return getClassContext(); }
    }
}
