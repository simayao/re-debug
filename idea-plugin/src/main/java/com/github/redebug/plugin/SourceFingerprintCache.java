package com.github.redebug.plugin;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.*;

/** Cached launch checkout snapshots. VFS events invalidate content; directory stamps detect additions. */
final class SourceFingerprintCache {
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    private final Map<String, Snapshot> snapshots = new LinkedHashMap<>();
    private final Map<Path, CachedFile> files = new HashMap<>();
    synchronized void invalidate(Path changed) {
        Path path = changed.toAbsolutePath().normalize();
        files.keySet().removeIf(file -> file.startsWith(path));
        snapshots.entrySet().removeIf(entry -> entry.getValue().sources.stream().anyMatch(source -> path.startsWith(source) || source.startsWith(path)));
    }
    synchronized Result capture(Path root, List<Path> sourcePaths, String includes, long budgetNanos, Runnable checkCanceled) throws IOException {
        long start = System.nanoTime();
        List<Path> sources = sourcePaths.stream().map(path -> path.toAbsolutePath().normalize()).distinct().sorted().toList();
        List<String> prefixes = Arrays.stream(includes.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(s -> s.replaceAll("\\.+$", "")).sorted().toList();
        String key = root + "|" + sources + "|" + prefixes;
        Snapshot previous = snapshots.get(key);
        if (previous != null && previous.valid()) return new Result(copy(previous.index), true, 0, System.nanoTime() - start);
        Properties index = new Properties();
        Map<Path, Stamp> directories = new HashMap<>(), selected = new HashMap<>();
        Map<String, String> seen = new HashMap<>();
        int examined = 0, read = 0, encodedBytes = 0; boolean truncated = false;
        scan: for (Path source : sources) {
            if (!source.startsWith(root) || !Files.isDirectory(source)) continue;
            try (var paths = Files.walk(source)) {
                Iterator<Path> iterator = paths.iterator();
                while (iterator.hasNext()) {
                    checkCanceled.run();
                    if (System.nanoTime() - start > budgetNanos) { truncated = true; break scan; }
                    Path file = iterator.next();
                    if (Files.isDirectory(file)) { directories.put(file, stamp(file)); continue; }
                    if (!file.toString().endsWith(".java") || !Files.isRegularFile(file)) continue;
                    if (++examined > 10000) { truncated = true; break scan; }
                    Stamp stamp = stamp(file);
                    if (stamp.size > 2 * 1024 * 1024) { truncated = true; continue; }
                    CachedFile cached = files.get(file);
                    if (cached == null || !cached.stamp.equals(stamp)) {
                        String text = Files.readString(file); read++;
                        // Reject a racing write rather than certifying a mixed launch snapshot.
                        if (!stamp.equals(stamp(file))) { truncated = true; continue; }
                        Matcher matcher = PACKAGE.matcher(text);
                        cached = new CachedFile(stamp, matcher.find() ? matcher.group(1) : "", LaunchSources.hash(text));
                        files.put(file, cached);
                    }
                    String pkg = cached.pkg;
                    if (prefixes.stream().noneMatch(prefix -> pkg.equals(prefix) || pkg.startsWith(prefix + "."))) continue;
                    String type = pkg + "." + file.getFileName().toString().replaceFirst("\\.java$", "");
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    String old = seen.putIfAbsent(type, relative);
                    if (old != null) { if (!old.equals(relative)) index.setProperty("hash." + type, "ambiguous"); selected.put(file, stamp); continue; }
                    Properties entry = new Properties(); entry.setProperty("hash." + type, cached.hash); entry.setProperty("path." + type, relative);
                    // Encode each new entry once: never re-serialize the growing whole index.
                    int length = encode(entry).length;
                    if (encodedBytes + length > 58000) { truncated = true; break scan; }
                    encodedBytes += length; index.putAll(entry); selected.put(file, stamp);
                }
            }
        }
        index.setProperty("source.capture", "launch-checkout");
        index.setProperty("source.index.truncated", Boolean.toString(truncated));
        if (files.size() > 20000) files.clear();
        if (!truncated) {
            if (snapshots.size() >= 8) snapshots.clear();
            snapshots.put(key, new Snapshot(sources, directories, selected, copy(index)));
        }
        return new Result(index, false, read, System.nanoTime() - start);
    }
    static byte[] encode(Properties index) throws IOException { ByteArrayOutputStream out = new ByteArrayOutputStream(); index.store(out, "ReDebug launch source fingerprints"); return out.toByteArray(); }
    private static Properties copy(Properties input) { Properties out = new Properties(); out.putAll(input); return out; }
    private static Stamp stamp(Path path) throws IOException {
        BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class); return new Stamp(a.size(), a.lastModifiedTime(), a.fileKey());
    }
    record Result(Properties index, boolean hit, int filesRead, long nanos) {}
    private record Stamp(long size, java.nio.file.attribute.FileTime modified, Object key) {}
    private record CachedFile(Stamp stamp, String pkg, String hash) {}
    private record Snapshot(List<Path> sources, Map<Path, Stamp> directories, Map<Path, Stamp> selected, Properties index) {
        boolean valid() {
            try {
                for (var entry : directories.entrySet()) if (!entry.getValue().equals(stamp(entry.getKey()))) return false;
                for (var entry : selected.entrySet()) if (!entry.getValue().equals(stamp(entry.getKey()))) return false;
                return true;
            } catch (IOException unavailable) { return false; }
        }
    }
}
