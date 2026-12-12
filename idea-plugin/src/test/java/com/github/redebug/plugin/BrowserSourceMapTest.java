package com.github.redebug.plugin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class BrowserSourceMapTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void mapsBundledPortalFramesAndLeavesUnmappedSegmentsUnresolved() throws Exception {
        Path root = folder.getRoot().toPath().toRealPath();
        Path pkg = root.resolve("packages/base");
        Path source = Files.createDirectories(pkg.resolve("src")).resolve("Login.vue");
        Files.writeString(source, "<template />");
        Path map = Files.createDirectories(pkg.resolve("dist")).resolve("index.mjs.map");
        Files.writeString(map, """
            {"version":3,"sourceRoot":"../src","sources":["Login.vue"],"mappings":";EAGE,E;AACA"}
            """);
        String url = "http://127.0.0.1:30006/@fs" + map.resolveSibling("index.mjs").toUri().getRawPath() + "?t=42";
        BrowserSourceMap sourceMaps = new BrowserSourceMap();

        assertEquals(new BrowserSourceMap.Location(source, 3, 2), sourceMaps.resolve(root, url, 1, 3).orElseThrow());
        assertTrue(sourceMaps.resolve(root, url, 1, 1).isEmpty());
        assertTrue(sourceMaps.resolve(root, url, 1, 4).isEmpty());
        assertEquals(new BrowserSourceMap.Location(source, 4, 2), sourceMaps.resolve(root, url, 2, 0).orElseThrow());
    }

    @Test public void ignoresMappedFilesOutsideTheConfiguredRepository() throws Exception {
        Path parent = folder.getRoot().toPath().toRealPath();
        Path root = Files.createDirectory(parent.resolve("frontend"));
        Files.writeString(parent.resolve("Outside.vue"), "<template />");
        Path dist = Files.createDirectory(root.resolve("dist"));
        Files.writeString(dist.resolve("index.mjs.map"), """
            {"version":3,"sources":["../../Outside.vue"],"mappings":"AAAA"}
            """);
        assertTrue(new BrowserSourceMap().resolve(root, "http://localhost/dist/index.mjs", 0, 0).isEmpty());
    }
}
