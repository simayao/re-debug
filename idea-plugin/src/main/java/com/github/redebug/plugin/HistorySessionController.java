package com.github.redebug.plugin;

import java.util.function.Consumer;

/** Owned by one viewer. Mutations are serialized; the IDE only receives immutable views. */
final class HistorySessionController implements AutoCloseable {
    private HistorySession session;
    private long version;
    private long revision;
    private long transformation;
    private javax.swing.SwingWorker<HistorySession, Void> task;
    private Consumer<HistoryView> changed = ignored -> {};

    HistorySessionController(HistorySession initial) { session = initial.copy(); }
    synchronized void onChange(Consumer<HistoryView> listener) { changed = listener; }
    synchronized HistoryView view() { return session == null ? null : HistoryView.capture(session, version); }
    synchronized HistorySession copy() { return session == null ? null : session.copy(); }
    synchronized boolean update(Consumer<HistorySession> action) {
        if (session == null) return false;
        cancelTransform();
        action.accept(session); version++; revision++;
        changed.accept(HistoryView.capture(session, version));
        return true;
    }
    synchronized boolean isCurrent(long token) { return session != null && token == version; }
    synchronized void observe(long callId) {
        if (session != null && session.observedCallId() != callId && session.observe(callId)) { cancelTransform(); revision++; }
    }
    synchronized long revision() { return revision; }
    synchronized boolean replace(long expectedRevision, HistorySession replacement) {
        if (session == null || revision != expectedRevision) return false;
        session = replacement; version++; revision++;
        changed.accept(HistoryView.capture(session, version));
        return true;
    }
    /** Both viewers use this copy/commit path; navigation and cancellation invalidate pending work. */
    synchronized void transform(Consumer<HistorySession> operation, Consumer<Exception> failure) {
        cancelTransform();
        if (session == null) return;
        HistorySession draft = session.copy();
        long expectedRevision = revision, token = transformation;
        javax.swing.SwingWorker<HistorySession, Void> worker = new javax.swing.SwingWorker<>() {
            @Override protected HistorySession doInBackground() { operation.accept(draft); return draft; }
            @Override protected void done() {
                synchronized (HistorySessionController.this) {
                    if (isCancelled() || session == null || token != transformation || task != this) return;
                    task = null;
                    try { replace(expectedRevision, get()); }
                    catch (Exception error) { failure.accept(error); }
                }
            }
        };
        task = worker; worker.execute();
    }
    synchronized void cancelTransform() {
        transformation++;
        if (task != null) { task.cancel(true); task = null; }
    }
    @Override public synchronized void close() {
        cancelTransform(); session = null; version++; revision++; changed = ignored -> {};
    }
}
