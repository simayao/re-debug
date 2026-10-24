package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import static org.junit.Assert.*;

public class SourceFingerprintCacheTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void warmLaunchReadsNoSourceAndInvalidationNeverCertifiesOldHash() throws Exception {
        Path root = temporary.newFolder().toPath(), source = Files.createDirectories(root.resolve("src/app"));
        Path file = source.resolve("Service.java"); Files.writeString(file, "package app; class Service { int x=1; }");
        SourceFingerprintCache cache = new SourceFingerprintCache();
        var first = capture(cache, root, root.resolve("src"));
        assertEquals(1, first.filesRead());
        var warm = capture(cache, root, root.resolve("src"));
        assertTrue(warm.hit()); assertEquals(0, warm.filesRead());
        FileTime old = Files.getLastModifiedTime(file);
        Files.writeString(file, "package app; class Service { int x=2; }"); Files.setLastModifiedTime(file, old);
        cache.invalidate(file); // Same-size, same-time VFS edits still invalidate hashes.
        var changed = capture(cache, root, root.resolve("src"));
        assertFalse(changed.hit());
        assertNotEquals(first.index().getProperty("hash.app.Service"), changed.index().getProperty("hash.app.Service"));
        Files.writeString(source.resolve("Added.java"), "package app; class Added {}"); cache.invalidate(source.resolve("Added.java"));
        assertNotNull(capture(cache, root, root.resolve("src")).index().getProperty("hash.app.Added"));
        Files.delete(file); cache.invalidate(file);
        assertNull(capture(cache, root, root.resolve("src")).index().getProperty("hash.app.Service"));
    }
    @Test public void scopesToSourcesKeepsSharedModulesAndDetectsAmbiguousClasses() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path orders = Files.createDirectories(root.resolve("orders")), shared = Files.createDirectories(root.resolve("shared")), unrelated = Files.createDirectories(root.resolve("payments"));
        Files.writeString(orders.resolve("Order.java"), "package app; class Order {}");
        Files.writeString(shared.resolve("Shared.java"), "package app; class Shared {}");
        Files.writeString(unrelated.resolve("Payment.java"), "package app; class Payment {}");
        SourceFingerprintCache cache = new SourceFingerprintCache();
        var result = cache.capture(root, List.of(orders, shared), "app", Long.MAX_VALUE, () -> {});
        assertNotNull(result.index().getProperty("hash.app.Order")); assertNotNull(result.index().getProperty("hash.app.Shared"));
        assertNull(result.index().getProperty("hash.app.Payment"));
        Files.writeString(shared.resolve("Order.java"), "package app; class Order {}"); cache.invalidate(shared);
        assertEquals("ambiguous", cache.capture(root, List.of(orders, shared), "app", Long.MAX_VALUE, () -> {}).index().getProperty("hash.app.Order"));
    }
    @Test public void budgetExhaustionIsMarkedAndNotCachedAsComplete() throws Exception {
        Path root = temporary.newFolder().toPath(); Files.writeString(root.resolve("A.java"), "package app; class A {}");
        SourceFingerprintCache cache = new SourceFingerprintCache();
        var partial = cache.capture(root, List.of(root), "app", 0, () -> {});
        assertEquals("true", partial.index().getProperty("source.index.truncated"));
        var complete = capture(cache, root, root);
        assertFalse(complete.hit()); assertNotNull(complete.index().getProperty("hash.app.A"));
        assertTrue(SourceFingerprintCache.encode(complete.index()).length < 60 * 1024);
    }
    private SourceFingerprintCache.Result capture(SourceFingerprintCache cache, Path root, Path source) throws Exception {
        return cache.capture(root, List.of(source), "app", Long.MAX_VALUE, () -> {});
    }
}
