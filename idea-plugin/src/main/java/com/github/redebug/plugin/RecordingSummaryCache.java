package com.github.redebug.plugin;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;

/** Panel-owned cache. Failed and changing summaries are retried on the next refresh. */
final class RecordingSummaryCache {
    record Failure(Path directory, String reason) {}
    record Scan(List<RecordingSummary> recordings, List<Failure> failures) {}
    private Map<Path, Entry> entries = Map.of();
    private record Stamp(FileTime modified, long size, Object key) {}
    private record Fingerprint(Stamp metadata, Stamp manifest, Stamp pin) {}
    private record Entry(Fingerprint fingerprint, RecordingSummary summary) {}

    List<RecordingSummary> load(Path directory) throws IOException { return scan(directory).recordings(); }

    synchronized Scan scan(Path directory) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        Map<Path, Entry> next = new HashMap<>();
        List<RecordingSummary> result = new ArrayList<>();
        List<Failure> failures = new ArrayList<>();
        if (Files.isDirectory(root)) {
            try (var paths = Files.list(root)) {
                for (Path path : paths.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                        .filter(p -> !p.getFileName().toString().startsWith("."))
                        .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList()) {
                    checkCancelled();
                    try {
                        Fingerprint fingerprint = fingerprint(path);
                        if (fingerprint.metadata == null && fingerprint.manifest == null) continue;
                        Entry cached = entries.get(path);
                        if (cached != null && cached.fingerprint.equals(fingerprint)) {
                            next.put(path, cached);
                            result.add(cached.summary);
                            continue;
                        }
                        RecordingSummary summary = RecordingSummary.load(path);
                        if (fingerprint.equals(fingerprint(path))) next.put(path, new Entry(fingerprint, summary));
                        result.add(summary);
                    } catch (IOException | RuntimeException incomplete) {
                        checkCancelled();
                        failures.add(new Failure(path, incomplete.getMessage() == null
                            ? incomplete.getClass().getSimpleName() : incomplete.getMessage()));
                    }
                }
            }
        }
        checkCancelled();
        entries = Map.copyOf(next);
        return new Scan(List.copyOf(result), List.copyOf(failures));
    }

    private static Fingerprint fingerprint(Path directory) throws IOException {
        return new Fingerprint(stamp(directory.resolve("metadata.properties")),
            stamp(directory.resolve("recording.json")), stamp(directory.resolve(".pinned")));
    }
    private static Stamp stamp(Path file) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) return null;
            return new Stamp(attributes.lastModifiedTime(), attributes.size(), attributes.fileKey());
        } catch (NoSuchFileException missing) { return null; }
    }
    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Recording refresh cancelled");
    }
}
