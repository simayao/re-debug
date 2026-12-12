package com.github.redebug.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class WebStormSource {
    private static final Path MAC_APP = Path.of("/Applications/WebStorm.app");
    private static final Set<String> IGNORED = Set.of("node_modules", "dist", "build", "target");

    static List<Path> resolve(Path directory, String source) throws IOException {
        String path = BrowserSourceResolver.sourcePath(source);
        if (path.isEmpty()) return List.of();
        Path root = directory.toRealPath();
        Path suffix = Path.of(path.replaceFirst("^/+", ""));
        for (Path part : suffix) {
            if (part.toString().equals("..")) return List.of();
        }
        suffix = suffix.normalize();
        if (suffix.getNameCount() < 2) return List.of();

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
                    int score = BrowserSourceResolver.matchingSegments(path, file.toString());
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

    static void open(Path file, String launcher, long line, long column) throws IOException {
        new ProcessBuilder(command(file, launcher, line, column)).start();
    }

    static List<String> command(Path file, String launcher, long line, long column) throws IOException {
        Path executable = launcher.isBlank() ? MAC_APP.resolve("Contents/MacOS/webstorm")
            : Path.of(launcher).toAbsolutePath();
        if (launcher.isBlank() && (!System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")
            || !Files.isExecutable(executable))) {
            throw new IOException("Configure the WebStorm launcher path.");
        }
        var command = new java.util.ArrayList<String>();
        command.add(executable.toString());
        if (line > 0) {
            command.add("--line");
            command.add(Long.toString(line));
            if (column > 0) {
                command.add("--column");
                command.add(Long.toString(column));
            }
        }
        command.add(file.toString());
        return command;
    }
}
