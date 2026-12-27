package com.github.redebug.plugin;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import javax.swing.*;
import java.awt.*;
import java.nio.file.*;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

public class RecordingLibraryPanelTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void refreshRetainsMultipleSelectionAndExplicitNewSelectionReplacesIt() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path first = recording(root, "one"), second = recording(root, "two");
        RecordingLibraryPanel[] panel = new RecordingLibraryPanel[1]; AtomicInteger refreshed = new AtomicInteger();
        try {
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new RecordingLibraryPanel(() -> {}, ignored -> {}, error -> fail(error), refreshed::incrementAndGet);
                panel[0].refresh(root, false);
            });
            await(() -> refreshed.get() == 1);
            SwingUtilities.invokeAndWait(() -> {
                list(panel[0]).setSelectionInterval(0, 1);
                panel[0].refresh(root, false);
            });
            await(() -> refreshed.get() == 2);
            SwingUtilities.invokeAndWait(() -> assertEquals(Set.of(first, second), Set.copyOf(panel[0].selectedDirectories())));
            Path newest = recording(root, "three");
            SwingUtilities.invokeAndWait(() -> panel[0].refresh(root, true));
            await(() -> refreshed.get() == 3);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(java.util.List.of(newest), panel[0].selectedDirectories());
                panel[0].refresh(root, false); panel[0].close();
            });
            SwingUtilities.invokeAndWait(() -> assertEquals(3, refreshed.get()));
        } finally { if (panel[0] != null) SwingUtilities.invokeAndWait(panel[0]::close); }
    }
    @Test public void navigationRechecksDuplicatesAndRecoveryWithoutManualRefresh() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path first = recording(root, "one");
        Files.writeString(first.resolve("recording.json"), "{\"id\":\"same\"}");
        var panel = new java.util.concurrent.atomic.AtomicReference<RecordingLibraryPanel>();
        SwingUtilities.invokeAndWait(() -> panel.set(new RecordingLibraryPanel(
            () -> {}, ignored -> {}, error -> fail(error), () -> {})));
        try {
            assertEquals(first, lookup(panel.get(), root).directory());
            Path duplicate = recording(root, "two");
            Files.copy(first.resolve("recording.json"), duplicate.resolve("recording.json"));
            assertEquals(RecordingLink.State.AMBIGUOUS, lookup(panel.get(), root).state());
            Files.delete(duplicate.resolve("recording.json"));
            assertEquals(first, lookup(panel.get(), root).directory());
            Files.writeString(first.resolve("recording.json"), "{\"id\":\"other\"}");
            assertEquals(RecordingLink.State.PENDING, lookup(panel.get(), root).state());
        } finally { SwingUtilities.invokeAndWait(panel.get()::close); }
    }

    private static RecordingLink lookup(RecordingLibraryPanel panel, Path root) throws Exception {
        var result = new java.util.concurrent.CompletableFuture<RecordingLink>();
        SwingUtilities.invokeAndWait(() -> panel.resolveForNavigation(root, "same", "",
            result::complete, message -> result.completeExceptionally(new AssertionError(message))));
        return result.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static Path recording(Path root, String name) throws Exception {
        Path path = Files.createDirectory(root.resolve(name));
        Files.writeString(path.resolve("metadata.properties"), "request.method=GET\nrequest.url=http://localhost/" + name + "\n");
        return path;
    }
    private static JList<?> list(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JList<?> list) return list;
            if (child instanceof Container nested) { JList<?> list = list(nested); if (list != null) return list; }
        }
        return null;
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> {});
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("Library refresh did not finish");
    }
}
