package com.github.redebug.plugin;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;

/** Local library operations share the Agent's retention lock and never follow symlinks. */
final class RecordingFiles {
    record Deletion(List<Path> directories, long bytes) {}
    private RecordingFiles() {}

    static boolean pinned(Path directory) { return Files.exists(directory.resolve(".pinned"), LinkOption.NOFOLLOW_LINKS); }

    static void pin(List<Path> directories, boolean pin) throws IOException {
        for (Path directory : directories) {
            try (FileChannel channel = lockChannel(directory); FileLock lock = channel.lock()) {
                requireRecording(directory);
                Path marker = directory.resolve(".pinned");
                if (pin) {
                    if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) Files.createFile(marker);
                } else Files.deleteIfExists(marker);
            }
        }
    }

    static Deletion preview(List<Path> directories) throws IOException {
        long bytes = 0;
        for (Path directory : directories) {
            requireRecording(directory);
            if (pinned(directory)) throw new IOException(ReDebugBundle.message("Unpin recordings before deleting them."));
            try (var files = Files.walk(directory)) {
                for (Path path : files.toList()) {
                    if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) bytes = Math.addExact(bytes, Files.size(path));
                }
            }
        }
        return new Deletion(List.copyOf(directories), bytes);
    }

    static void delete(Deletion preview) throws IOException {
        for (Path directory : preview.directories) {
            try (FileChannel channel = lockChannel(directory); FileLock lock = channel.lock()) {
                requireRecording(directory);
                if (pinned(directory)) throw new IOException(ReDebugBundle.message("Unpin recordings before deleting them."));
                Path trash = directory.resolveSibling(".deleted-" + UUID.randomUUID() + ".tmp");
                try { Files.move(directory, trash, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException unsupported) { Files.move(directory, trash); }
                try (var files = Files.walk(trash)) {
                    for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
        }
    }

    private static FileChannel lockChannel(Path directory) throws IOException {
        return FileChannel.open(directory.getParent().resolve(".retention.lock"), StandardOpenOption.CREATE,
            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    private static void requireRecording(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || directory.getFileName().toString().startsWith(".")
                || (!Files.isRegularFile(directory.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(directory.resolve("metadata.properties"), LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("Not a completed recording: " + directory.getFileName());
    }
}
