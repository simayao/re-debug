package com.github.redebug.plugin;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Rebuildable metadata cache. Both the source and cache payload are SHA-256 checked. */
final class SnapshotIndexCache {
    private static final String NAME = ".snapshot-index-v1";
    private static final int MAGIC = 0x52444931;
    private static final long MAX_INDEX_BYTES = 256L * 1024 * 1024;
    private SnapshotIndexCache() {}

    static byte[] fingerprint(Path source) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = Files.newInputStream(source)) {
            byte[] buffer = new byte[64 * 1024]; int read;
            while ((read = input.read(buffer)) != -1) { HistoryIndex.checkCancelled(); digest.update(buffer, 0, read); }
        }
        return digest.digest();
    }

    static Map<Long, List<FrameSnapshot>> load(Path directory, byte[] sourceDigest, SnapshotVariables.Cache variables) {
        Path path = directory.resolve(NAME);
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
            long size = Files.size(path);
            if (size < 72 || size > MAX_INDEX_BYTES) return null;
            long sourceSize = Files.size(directory.resolve("snapshots.jsonl"));
            try (DataInputStream header = new DataInputStream(new BufferedInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)))) {
                if (header.readInt() != MAGIC || !Arrays.equals(header.readNBytes(32), sourceDigest)) return null;
                DigestInputStream checked = new DigestInputStream(header, sha256());
                int count = bounded(new DataInputStream(checked).readInt(), 0, 1_000_000);
                if (count * 80L > size - 72) return null;
                long[] ids = new long[count], calls = new long[count];
                int[] positions = new int[count], pageForRow = new int[count];
                List<PagedFrames.Page> pages = new ArrayList<>();
                Set<Long> seen = new HashSet<>();
                DigestInputStream pageDigest = new DigestInputStream(checked, sha256());
                DataInputStream data = new DataInputStream(pageDigest);
                int offset = 40, pageStart = 40, pageFirstRow = 0;
                for (int i = 0; i < count; i++) {
                    HistoryIndex.checkCancelled();
                    positions[i] = offset; pageForRow[i] = pages.size();
                    ids[i] = data.readLong(); calls[i] = data.readLong();
                    data.readInt(); data.readLong(); long sourceOffset = data.readLong();
                    int length = bounded(data.readInt(), 1, 2 * 1024 * 1024);
                    bounded(data.readInt(), 0, 100_000);
                    if (data.readNBytes(32).length != 32 || ids[i] <= 0 || !seen.add(ids[i])
                            || sourceOffset < 0 || sourceOffset > sourceSize - length) return null;
                    int depth = bounded(data.readInt(), 0, 100_000);
                    if (offset + 80L + depth * 8L > size - 32) return null;
                    for (int n = 0; n < depth; n++) data.readLong();
                    offset += 80 + depth * 8;
                    if (i - pageFirstRow + 1 >= 64 || offset - pageStart >= 1024 * 1024 || i == count - 1) {
                        pages.add(new PagedFrames.Page(pageStart, offset - pageStart, pageDigest.getMessageDigest().digest()));
                        pageStart = offset; pageFirstRow = i + 1;
                    }
                }
                pageDigest.on(false); checked.on(false);
                if (!Arrays.equals(data.readNBytes(32), checked.getMessageDigest().digest()) || data.read() != -1) return null;
                return new PagedFrames(path, pages, pageForRow, ids, calls, positions, variables);
            }
        } catch (IOException | RuntimeException invalid) {
            if (invalid instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
            return null;
        }
    }

    static void save(Path directory, byte[] sourceDigest, Map<Long, List<FrameSnapshot>> frames) {
        Path temporary = directory.resolve(".snapshot-index-" + UUID.randomUUID() + ".tmp");
        try {
            if (!Arrays.equals(sourceDigest, fingerprint(directory.resolve("snapshots.jsonl")))) return;
            long count = frames.values().stream().mapToLong(List::size).sum();
            if (count > 1_000_000) return;
            try (DataOutputStream header = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary,
                    StandardOpenOption.CREATE_NEW)))) {
                header.writeInt(MAGIC); header.write(sourceDigest);
                DigestOutputStream checked = new DigestOutputStream(header, sha256());
                DataOutputStream data = new DataOutputStream(checked);
                data.writeInt((int) count);
                for (List<FrameSnapshot> group : frames.values()) for (FrameSnapshot frame : group) {
                    HistoryIndex.checkCancelled();
                    SnapshotVariables values = (SnapshotVariables) frame.variables;
                    data.writeLong(frame.snapshotId); data.writeLong(frame.callId); data.writeInt(frame.line);
                    data.writeLong(frame.offsetNanos); data.writeLong(values.offset()); data.writeInt(values.encodedLength());
                    data.writeInt(values.size()); data.write(values.rowDigest()); data.writeInt(frame.stack.size());
                    for (long id : frame.stack) data.writeLong(id);
                    if (data.size() > MAX_INDEX_BYTES - 32) throw new IOException("Snapshot index too large");
                }
                data.flush(); checked.on(false); data.write(checked.getMessageDigest().digest()); data.flush();
            }
            try { Files.move(temporary, directory.resolve(NAME), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException fallback) { Files.move(temporary, directory.resolve(NAME), StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException ignored) { /* Read-only recordings remain readable without a cache. */ }
        finally { try { Files.deleteIfExists(temporary); } catch (IOException ignored) { } }
    }

    private static int bounded(int value, int minimum, int maximum) throws IOException {
        if (value < minimum || value > maximum) throw new IOException("Invalid snapshot index size");
        return value;
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
