package com.github.redebug.plugin;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import java.util.Arrays;

public class SourceResolverTest extends BasePlatformTestCase {
    public void testHistoricalMarkerAndMissingSourceFallback() {
        myFixture.addFileToProject("qa/OrderService.java", "package qa; public class OrderService {\n public int load() {\n  return 7;\n }\n}");
        SourceResolver resolver = new SourceResolver(getProject());
        CallNode call = new CallNode(1, 0, "qa.OrderService", "load", "()I", "main");
        String status = resolver.navigate(call, 3);
        assertEquals("Opened recorded line 3", status);
        Editor editor = FileEditorManager.getInstance(getProject()).getSelectedTextEditor();
        assertNotNull(editor);
        RangeHighlighter marker = Arrays.stream(editor.getMarkupModel().getAllHighlighters())
            .filter(item -> String.valueOf(item.getErrorStripeTooltip()).startsWith("ReDebug historical position"))
            .findFirst().orElseThrow();
        resolver.clear(); assertFalse(marker.isValid());
        assertTrue(resolver.navigate(new CallNode(2, 0, "missing.Type", "get", "()V", "main"), 1).contains("not found"));
        assertTrue(resolver.navigate(call, 999).contains("opened declaration"));
        resolver.clear();
    }
    public void testNestedBinaryNamesConstructorsAndParameterDescriptors() {
        myFixture.addFileToProject("qa/Outer.java", "package qa; public class Outer {\n"
            + " public static class Inner { public Inner(int value) {} public int read() { return 1; } }\n"
            + " public void save(Inner value) {}\n}");
        SourceResolver resolver = new SourceResolver(getProject());
        assertEquals("Opened method declaration", resolver.navigate(
            new CallNode(1, 0, "qa.Outer$Inner", "read", "()I", "main"), -1));
        assertEquals("Opened method declaration", resolver.navigate(
            new CallNode(2, 0, "qa.Outer$Inner", "<init>", "(I)V", "main"), -1));
        assertEquals("Opened method declaration", resolver.navigate(
            new CallNode(3, 0, "qa.Outer", "save", "(Lqa/Outer$Inner;)V", "main"), -1));
        resolver.clear();
    }
    public void testLaunchFingerprintRejectsChangedSourceLines() {
        String text = "package qa; public class Stamped {\n public int load() {\n  return 1;\n }\n}";
        myFixture.addFileToProject("qa/Stamped.java", text);
        SourceResolver resolver = new SourceResolver(getProject());
        CallNode call = new CallNode(1, 0, "qa.Stamped", "load", "()I", "main");
        call.sourceHash = LaunchSources.hash(text);
        assertTrue(resolver.navigate(call, 3).contains("matches launch checkout"));
        call.sourceHash = LaunchSources.hash(text.replace("return 1", "return 2"));
        assertTrue(resolver.navigate(call, 3).contains("differs from launch checkout"));
        assertFalse(resolver.resolveSafely(call, 3).exactLine());
        resolver.clear();
    }

    public void testRecordGeneratedAccessorResolvesToCurrentSource() {
        com.intellij.openapi.roots.LanguageLevelProjectExtension.getInstance(getProject())
            .setLanguageLevel(com.intellij.pom.java.LanguageLevel.JDK_17);
        myFixture.addFileToProject("qa/RecordOwner.java", "package qa; public class RecordOwner {\n"
            + " public record Request(int path) {}\n}");
        SourceResolver resolver = new SourceResolver(getProject());
        assertEquals("Opened recorded line 2", resolver.navigate(
            new CallNode(1, 0, "qa.RecordOwner$Request", "path", "()I", "main"), 2));
        assertFalse(resolver.navigate(new CallNode(2, 0, "qa.RecordOwner$Request", "<init>", "(I)V", "main"), -1)
            .contains("Source class not found"));
        resolver.clear();
    }

    public void testSourceHashCacheFollowsDocumentChanges() {
        com.intellij.psi.PsiFile file = myFixture.addFileToProject("qa/HashCache.java",
            "package qa; public class HashCache { }");
        com.intellij.openapi.editor.Document document =
            com.intellij.psi.PsiDocumentManager.getInstance(getProject()).getDocument(file);
        assertNotNull(document);
        String initial = SourceHashCache.hash(document);
        assertEquals(initial, SourceHashCache.hash(document));
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(getProject(),
            () -> document.insertString(0, "// changed\n"));
        assertFalse(initial.equals(SourceHashCache.hash(document)));
    }

    public void testHistoryWorkerNavigatesSourceThroughIdeScheduler() throws Exception {
        myFixture.addFileToProject("qa/AsyncSource.java", "package qa; public class AsyncSource {\n public int load() {\n  return 1;\n }\n}");
        java.nio.file.Path directory = java.nio.file.Files.createTempDirectory("history-safe-navigation");
        HistoryDebugPanel panel = new HistoryDebugPanel(new SourceResolver(getProject()), ignored -> {});
        try {
            java.nio.file.Files.writeString(directory.resolve("recording.json"), "{\"schemaVersion\":2}");
            java.nio.file.Files.writeString(directory.resolve("calls.jsonl"),
                "{\"kind\":\"CALL_START\",\"callId\":1,\"threadId\":1,\"className\":\"qa.AsyncSource\",\"methodName\":\"load\",\"descriptor\":\"()I\"}");
            java.nio.file.Files.writeString(directory.resolve("snapshots.jsonl"),
                "{\"snapshotId\":2,\"callId\":1,\"line\":3,\"stack\":[1]}");
            panel.open(directory, ignored -> {});
            pumpUntil(() -> panel.session() != null && FileEditorManager.getInstance(getProject()).getSelectedTextEditor() != null);
            panel.changeScope(HistorySession.Scope.CALL);
            pumpUntil(() -> panel.session().scope() == HistorySession.Scope.CALL);
            com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(2, panel.session().cursor().snapshotId);
            assertNotNull(FileEditorManager.getInstance(getProject()).getSelectedTextEditor());
        } finally {
            panel.close();
            try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(directory)) {
                for (java.nio.file.Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.delete(file);
            }
        }
    }

    private static void pumpUntil(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("History navigation did not complete");
    }

}
