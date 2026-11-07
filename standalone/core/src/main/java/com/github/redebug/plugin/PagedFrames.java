package com.github.redebug.plugin;

import java.nio.ByteBuffer;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.io.*;
import java.util.*;

/** Read-only disk-paged metadata. Encoded pages and materialized frames each use at most 8 MiB. */
final class PagedFrames extends AbstractMap<Long, List<FrameSnapshot>> {
    private static final int CACHE_LIMIT = 512;
    private static final int BYTE_LIMIT = 8 * 1024 * 1024;
    record Page(int offset, int length, byte[] digest) {}
    private final Path path;
    private final List<Page> pages;
    private final int[] pageForRow;
    private final LinkedHashMap<Integer, ByteBuffer> pageCache = new LinkedHashMap<>(16, .75f, true);
    private int pageBytes, frameBytes;
    private final long[] ids, calls;
    private final int[] offsets;
    private final SnapshotVariables.Cache variables;
    private final Map<Long, List<FrameSnapshot>> byCall;
    private final LinkedHashMap<Integer, FrameSnapshot> cache = new LinkedHashMap<>(64, .75f, true);
    private final Map<Long, Integer> byId = new HashMap<>();
    final List<FrameSnapshot> all;

    PagedFrames(Path path, List<Page> pages, int[] pageForRow, long[] ids, long[] calls, int[] offsets, SnapshotVariables.Cache variables) {
        this.path = path; this.pages = List.copyOf(pages); this.pageForRow = pageForRow;
        this.ids = ids; this.calls = calls; this.offsets = offsets; this.variables = variables;
        Integer[] ordered = new Integer[ids.length];
        Map<Long, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < ids.length; i++) {
            HistoryIndex.checkCancelled();
            ordered[i] = i; byId.put(ids[i], i);
            groups.computeIfAbsent(calls[i], ignored -> new ArrayList<>()).add(i);
        }
        Arrays.sort(ordered, Comparator.comparingLong(row -> ids[row]));
        int[] positions = new int[ordered.length];
        for (int i = 0; i < positions.length; i++) positions[i] = ordered[i];
        all = new Rows(positions);
        Map<Long, List<FrameSnapshot>> result = new LinkedHashMap<>();
        groups.forEach((call, rows) -> {
            rows.sort(Comparator.comparingLong(row -> ids[row]));
            int[] selected = new int[rows.size()];
            for (int i = 0; i < selected.length; i++) selected[i] = rows.get(i);
            result.put(call, new Rows(selected));
        });
        byCall = Collections.unmodifiableMap(result);
    }

    FrameSnapshot find(long id) { Integer row = byId.get(id); return row == null ? null : frame(row); }
    boolean owns(FrameSnapshot frame) { return frame.sourceIdentity == this; }
    synchronized int materializedCount() { return cache.size(); }

    Map<Long, List<FrameSnapshot>> threads(Map<Long, CallNode> callNodes) {
        Map<Long, List<Integer>> groups = new HashMap<>();
        for (int row : ((Rows) all).positions) {
            HistoryIndex.checkCancelled();
            CallNode call = callNodes.get(calls[row]);
            if (call != null && call.threadId != 0) groups.computeIfAbsent(call.threadId, ignored -> new ArrayList<>()).add(row);
        }
        Map<Long, List<FrameSnapshot>> result = new HashMap<>();
        groups.forEach((thread, rows) -> {
            int[] positions = new int[rows.size()];
            for (int i = 0; i < positions.length; i++) positions[i] = rows.get(i);
            result.put(thread, new Rows(positions));
        });
        return result;
    }

    void validateReferences(Map<Long, CallNode> callNodes, List<String> diagnostics) {
        for (int row = 0; row < ids.length; row++) {
            HistoryIndex.checkCancelled();
            if (!callNodes.containsKey(calls[row])) diagnostics.add("Snapshot #" + ids[row] + " references missing call #" + calls[row]);
            ByteBuffer entry = entry(row); entry.position(entry.position() + 76);
            int depth = entry.getInt();
            for (int i = 0; i < depth; i++) {
                long callId = entry.getLong();
                if (!callNodes.containsKey(callId)) diagnostics.add("Snapshot #" + ids[row] + " has missing stack call #" + callId);
            }
        }
    }

    private synchronized ByteBuffer entry(int row) {
        int index = pageForRow[row]; Page page = pages.get(index);
        ByteBuffer bytes = pageCache.get(index);
        if (bytes == null) {
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                bytes = ByteBuffer.allocate(page.length()); channel.position(page.offset());
                while (bytes.hasRemaining()) {
                    HistoryIndex.checkCancelled();
                    if (channel.read(bytes) < 0) throw new EOFException("Snapshot index was truncated");
                }
                bytes.flip();
                var digest = java.security.MessageDigest.getInstance("SHA-256"); digest.update(bytes.duplicate());
                if (!Arrays.equals(digest.digest(), page.digest())) throw new IOException("Snapshot index changed after opening");
            } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
            catch (IOException failure) { throw new UncheckedIOException(failure); }
            while (!pageCache.isEmpty() && (pageCache.size() >= 8 || pageBytes + page.length() > BYTE_LIMIT)) {
                var iterator = pageCache.entrySet().iterator(); var removed = iterator.next();
                pageBytes -= removed.getValue().limit(); iterator.remove();
            }
            pageCache.put(index, bytes); pageBytes += page.length();
        }
        ByteBuffer result = bytes.duplicate(); result.position(offsets[row] - page.offset()); return result;
    }

    private synchronized FrameSnapshot frame(int row) {
        FrameSnapshot existing = cache.get(row);
        if (existing != null) return existing;
        HistoryIndex.checkCancelled();
        ByteBuffer entry;
        try { entry = entry(row); }
        catch (UncheckedIOException unavailable) {
            return new FrameSnapshot(ids[row], calls[row], -1, 0, List.of(),
                List.of(new CapturedValue("[unavailable snapshot metadata]", new com.google.gson.JsonPrimitive(unavailable.getMessage()))), this, false);
        }
        long id = entry.getLong(), call = entry.getLong(); int line = entry.getInt();
        long nanos = entry.getLong(), offset = entry.getLong(); int length = entry.getInt(), count = entry.getInt();
        byte[] digest = new byte[32]; entry.get(digest); int depth = entry.getInt();
        List<Long> stack = new ArrayList<>(depth);
        for (int i = 0; i < depth; i++) stack.add(entry.getLong());
        FrameSnapshot result = new FrameSnapshot(id, call, line, nanos, stack, new SnapshotVariables(variables, offset, length, count, digest), this);
        int retained = cost(result);
        while (!cache.isEmpty() && (cache.size() >= CACHE_LIMIT || frameBytes + retained > BYTE_LIMIT)) {
            var iterator = cache.entrySet().iterator(); var removed = iterator.next(); frameBytes -= cost(removed.getValue()); iterator.remove();
        }
        if (retained <= BYTE_LIMIT) { cache.put(row, result); frameBytes += retained; }
        return result;
    }

    private static int cost(FrameSnapshot frame) { return 256 + frame.stack.size() * 32; }
    synchronized int encodedPageBytes() { return pageBytes; }
    synchronized int materializedBytes() { return frameBytes; }

    @Override public Set<Entry<Long, List<FrameSnapshot>>> entrySet() { return byCall.entrySet(); }
    @Override public List<FrameSnapshot> get(Object key) { return byCall.get(key); }
    @Override public Collection<List<FrameSnapshot>> values() { return byCall.values(); }
    @Override public int size() { return byCall.size(); }

    private final class Rows extends AbstractList<FrameSnapshot> implements RandomAccess {
        private final int[] positions;
        Rows(int[] positions) { this.positions = positions; }
        @Override public int size() { return positions.length; }
        @Override public FrameSnapshot get(int index) { return frame(positions[Objects.checkIndex(index, positions.length)]); }
        @Override public boolean contains(Object candidate) { return indexOf(candidate) >= 0; }
        @Override public int indexOf(Object candidate) {
            if (!(candidate instanceof FrameSnapshot frame) || !owns(frame)) return -1;
            int low = 0, high = positions.length;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (ids[positions[mid]] < frame.snapshotId) low = mid + 1; else high = mid;
            }
            return low < positions.length && ids[positions[low]] == frame.snapshotId ? low : -1;
        }
    }
}
