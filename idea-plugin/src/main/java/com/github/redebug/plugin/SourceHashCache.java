package com.github.redebug.plugin;

import com.intellij.openapi.editor.Document;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Launch-style source hash cached per open document until its content changes.
 * History navigation resolves the same file for every stack frame, so hashing the
 * whole document on each frame dominates the cost of a large pause.
 */
final class SourceHashCache {
    private record Entry(long stamp, String hash) {}

    // Weak keys: a closed document must not be retained by the plugin.
    private static final Map<Document, Entry> CACHE = Collections.synchronizedMap(new WeakHashMap<>());

    private SourceHashCache() {}

    static String hash(Document document) {
        long stamp = document.getModificationStamp();
        Entry cached = CACHE.get(document);
        if (cached != null && cached.stamp() == stamp) return cached.hash();
        String hash = LaunchSources.hash(document.getText());
        CACHE.put(document, new Entry(stamp, hash));
        return hash;
    }
}
