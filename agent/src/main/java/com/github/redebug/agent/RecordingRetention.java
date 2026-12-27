package com.github.redebug.agent;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Opt-in retention of completed, recognizable recordings; never follows symbolic links. */
final class RecordingRetention {
    private static final Set<String> FILES = new HashSet<String>(Arrays.asList(
        "recording.json", "metadata.properties", "request-headers.properties", "request-body.bin",
        "trace.jsonl", "calls.jsonl", "snapshots.jsonl", "interactions.jsonl", "failure.txt",
        "source-files.properties", ".snapshot-index-v1"));

    private RecordingRetention() {}

    // One agent configuration per JVM. Coalesce bursts and keep at most one pending pass.
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(job -> {
        Thread thread = new Thread(job, "redebug-retention");
        thread.setDaemon(true);
        return thread;
    });
    private static Path latest;
    private static boolean scheduled;

    // Pair publication with protection so a running pass cannot remove a newly visible directory.
    static synchronized Path publish(AgentConfig config, Path temporary, Path destination) throws IOException {
        try { Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, destination); }
        schedule(config, destination);
        return destination;
    }

    private static synchronized boolean isLatest(Path path) { return path.equals(latest); }

    private static void schedule(AgentConfig config, Path published) {
        if (config.retentionDays == 0 && config.retentionCount == 0 && config.retentionBytes == 0) return;
        latest = published;
        if (scheduled) return;
        try {
            scheduled = true;
            WORKER.schedule(() -> {
                Path protectedPath;
                synchronized (RecordingRetention.class) {
                    protectedPath = latest;
                    scheduled = false;
                }
                try { clean(config, protectedPath); }
                catch (IOException | RuntimeException failure) {
                    System.err.println("[ReDebug] Retention cleanup failed: " + failure.getMessage());
                }
            }, 1, TimeUnit.SECONDS);
        } catch (RuntimeException failure) {
            scheduled = false;
            System.err.println("[ReDebug] Cannot schedule retention: " + failure.getMessage());
        }
    }

    static void clean(AgentConfig config, Path protectedRecording) throws IOException {
        if (config.retentionDays == 0 && config.retentionCount == 0 && config.retentionBytes == 0) return;
        Path root = config.outputDirectory;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root)) return;
        Path lockPath = root.resolve(".retention.lock");
        if (Files.isSymbolicLink(lockPath)) return;
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)) {
            try (FileLock lock = channel.tryLock()) {
                if (lock != null) cleanLocked(config, protectedRecording);
            } catch (OverlappingFileLockException busy) { /* Another writer owns cleanup. */ }
        }
    }

    private static void cleanLocked(AgentConfig config, Path protectedRecording) throws IOException {
        List<Entry> entries = new ArrayList<Entry>();
        try (DirectoryStream<Path> directories = Files.newDirectoryStream(config.outputDirectory)) {
            for (Path directory : directories) {
                if (!directory.getFileName().toString().matches("\\d{8}-\\d{6}-\\d{3}-[0-9a-f]{8}")
                        || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(directory.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS)) continue;
                long size = 0;
                boolean deletable = !directory.equals(protectedRecording);
                try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                    for (Path file : files) {
                        if (!FILES.contains(file.getFileName().toString())
                                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) deletable = false;
                        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) size += Files.size(file);
                    }
                }
                entries.add(new Entry(directory, size, deletable));
            }
        }
        entries.sort(Comparator.comparing(entry -> entry.path.getFileName().toString()));
        long bytes = 0;
        for (Entry entry : entries) bytes += entry.bytes;
        int count = entries.size();
        String cutoff = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(
            new Date(System.currentTimeMillis() - config.retentionDays * 86_400_000L));
        for (Entry entry : entries) {
            boolean expired = config.retentionDays > 0 && entry.path.getFileName().toString().compareTo(cutoff) < 0;
            if (!entry.deletable || (!expired && (config.retentionCount == 0 || count <= config.retentionCount)
                    && (config.retentionBytes == 0 || bytes <= config.retentionBytes))) continue;
            // Re-check protection immediately before deletion. Unknown files make a recording ineligible.
            if (isLatest(entry.path) || Files.exists(entry.path.resolve(".pinned"), LinkOption.NOFOLLOW_LINKS)) continue;
            List<Path> files = new ArrayList<Path>();
            try (DirectoryStream<Path> children = Files.newDirectoryStream(entry.path)) {
                for (Path child : children) {
                    if (!FILES.contains(child.getFileName().toString())
                            || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) { files.clear(); break; }
                    files.add(child);
                }
            }
            if (files.isEmpty()) continue;
            Path trash = entry.path.resolveSibling(".deleted-" + UUID.randomUUID() + ".tmp");
            try { Files.move(entry.path, trash, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(entry.path, trash); }
            for (Path file : files) Files.deleteIfExists(trash.resolve(file.getFileName()));
            Files.delete(trash);
            bytes -= entry.bytes;
            count--;
        }
    }

    private static final class Entry {
        final Path path;
        final long bytes;
        final boolean deletable;
        Entry(Path path, long bytes, boolean deletable) { this.path = path; this.bytes = bytes; this.deletable = deletable; }
    }
}
