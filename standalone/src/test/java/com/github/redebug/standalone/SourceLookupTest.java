package com.github.redebug.standalone;

import com.github.redebug.plugin.StandaloneHistory.SourceReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class SourceLookupTest {
    @TempDir Path root;
    @Test void comparesNormalizedFingerprintAndHighlightsCapturedLine() throws Exception {
        Path source = root.resolve("src/main/java/demo/Service.java"); Files.createDirectories(source.getParent());
        Files.writeString(source, "package demo;\r\nclass Service {\r\n  void run() {}\r\n}\r\n");
        String normalized = Files.readString(source).replace("\r\n", "\n");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8)));
        var reference = new SourceReference("demo.Service", "src/main/java/demo/Service.java", hash, 3);
        var result = SourceLookup.resolve(root, reference);
        assertEquals("match", result.match()); assertEquals(3, result.line());
        assertTrue(result.lines().stream().anyMatch(line -> line.number() == 3 && line.selected() && line.text().contains("run")));
        Files.writeString(source, normalized + "// changed\n");
        assertEquals("mismatch", SourceLookup.resolve(root, reference).match());
        assertEquals("unknown", SourceLookup.resolve(root, new SourceReference("demo.Service", "", "", 3)).match());
    }
    @Test void rejectsTraversalAndSymlinkEscape() throws Exception {
        Path external = Files.createTempFile("redebug-source", ".java");
        try {
            assertThrows(java.io.IOException.class, () -> SourceLookup.resolve(root, new SourceReference("demo.Service", "../outside.java", "", 1)));
            Path link = root.resolve("linked.java"); Files.createSymbolicLink(link, external);
            assertThrows(java.io.IOException.class, () -> SourceLookup.resolve(root, new SourceReference("demo.Service", "linked.java", "", 1)));
        } finally { Files.deleteIfExists(external); }
    }
}
