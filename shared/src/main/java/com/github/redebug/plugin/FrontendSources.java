package com.github.redebug.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class FrontendSources {
    private static final Set<String> IGNORED = Set.of("node_modules", "dist", "build", "target");

    public static List<Path> resolve(Path directory, String source) throws IOException {
        String path = scriptPath(source);
        if (!path.matches("(?i).+[.](vue|[cm]?[jt]sx?)") || path.contains("\0")) return List.of();
        Path root = directory.toRealPath();
        Path suffix = Path.of(path.replaceFirst("^/+", ""));
        for (Path part : suffix) {
            if (part.toString().equals("..")) return List.of();
        }
        suffix = suffix.normalize();
        if (suffix.getNameCount() == 1) {
            // A filename alone is insufficient evidence for a recursive suffix match.
            Path direct = inside(root, root.resolve(suffix));
            return direct == null ? List.of() : List.of(direct);
        }

        for (int start = 0; start < suffix.getNameCount() - 1; start++) {
            Path relative = suffix.subpath(start, suffix.getNameCount());
            Path direct = inside(root, root.resolve(relative));
            if (direct != null) return List.of(direct);
        }

        Set<Path> matches = new LinkedHashSet<>();
        Path filename = suffix.getFileName();
        Files.walkFileTree(root, Set.of(), 32, new java.nio.file.SimpleFileVisitor<Path>() {
            private int best = 1;

            @Override public java.nio.file.FileVisitResult preVisitDirectory(Path file, java.nio.file.attribute.BasicFileAttributes attributes) {
                return !file.equals(root) && ignored(root.relativize(file))
                    ? java.nio.file.FileVisitResult.SKIP_SUBTREE : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attributes) throws IOException {
                if (attributes.isRegularFile() && file.getFileName().equals(filename) && !ignored(root.relativize(file))) {
                    int score = matchingSegments(path, file.toString());
                    if (score >= 2 && score >= best) {
                        if (score > best) matches.clear();
                        best = score;
                        matches.add(file);
                    }
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
                if (file.equals(root)) throw error;
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return matches.stream().sorted().toList();
    }

    private static boolean ignored(Path relative) {
        for (Path segment : relative) {
            String name = segment.toString();
            if (name.startsWith(".") || IGNORED.contains(name)) return true;
        }
        return false;
    }

    static Path inside(Path root, Path candidate) throws IOException {
        if (!candidate.startsWith(root) || ignored(root.relativize(candidate)) || !Files.isRegularFile(candidate)) return null;
        Path real = candidate.toRealPath();
        return real.startsWith(root) && !ignored(root.relativize(real)) ? real : null;
    }

    static String scriptPath(String source) {
        String path = source.replace('\\', '/').split("[?#]", 2)[0];
        int scheme = path.indexOf("://");
        if (scheme >= 0) {
            int slash = path.indexOf('/', scheme + 3);
            if (slash < 0) return "";
            path = path.substring(slash);
        }
        try {
            path = java.net.URLDecoder.decode(path.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            return "";
        }
        if (path.startsWith("/@fs/")) path = path.substring(4);
        return path;
    }

    static int matchingSegments(String source, String destination) {
        String[] expected = source.split("/");
        String[] actual = destination.split("/");
        int matched = 0;
        while (matched < Math.min(expected.length, actual.length)
            && !expected[expected.length - 1 - matched].isEmpty()
            && expected[expected.length - 1 - matched].equals(actual[actual.length - 1 - matched])) {
            matched++;
        }
        return matched;
    }
}
