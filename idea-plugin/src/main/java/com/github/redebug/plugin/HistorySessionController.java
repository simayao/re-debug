package com.github.redebug.plugin;

import java.util.function.Consumer;

/** Owned by one viewer. Mutations are serialized; the IDE only receives immutable views. */
final class HistorySessionController implements AutoCloseable {
    private HistorySession session;
    private long version;
    private long revision;
    private Consumer<HistoryView> changed = ignored -> {};

    HistorySessionController(HistorySession initial) { session = initial.copy(); }
    synchronized void onChange(Consumer<HistoryView> listener) { changed = listener; }
    synchronized HistoryView view() { return session == null ? null : HistoryView.capture(session, version); }
    synchronized HistorySession copy() { return session == null ? null : session.copy(); }
    synchronized boolean update(Consumer<HistorySession> action) {
        if (session == null) return false;
        action.accept(session); version++; revision++;
        changed.accept(HistoryView.capture(session, version));
        return true;
    }
    synchronized boolean isCurrent(long token) { return session != null && token == version; }
    synchronized void observe(long callId) {
        if (session != null && session.observedCallId() != callId && session.observe(callId)) revision++;
    }
    synchronized long revision() { return revision; }
    synchronized boolean replace(long expectedRevision, HistorySession replacement) {
        if (session == null || revision != expectedRevision) return false;
        session = replacement; version++; revision++;
        changed.accept(HistoryView.capture(session, version));
        return true;
    }
    @Override public synchronized void close() { session = null; version++; revision++; changed = ignored -> {}; }
}
