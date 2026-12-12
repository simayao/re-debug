package com.github.redebug.plugin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class WebStormSourceTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void resolvesVitePathsInAnIndependentMonorepo() throws Exception {
        Path root = folder.getRoot().toPath().toRealPath();
        Path first = component(root, "packages/als9-cre");
        Path second = component(root, "packages/als9-aps");
        component(root, "node_modules/dependency");

        assertEquals(List.of(first), WebStormSource.resolve(root,
            "http://localhost:5173/@fs" + first + "?vue&type=script"));
        assertEquals(List.of(second, first), WebStormSource.resolve(root,
            "http://localhost:5173/src/views/查询.vue?t=9"));
        assertEquals(List.of(), WebStormSource.resolve(root, "../src/views/查询.vue"));
    }

    @Test public void passesMappedCoordinatesAndTheFullPathToTheLauncher() throws Exception {
        Path root = folder.getRoot().toPath();
        Path file = root.resolve("项目 空格.vue");
        Path launcher = root.resolve("WebStorm launcher");
        assertEquals(List.of(launcher.toString(), "--line", "84", "--column", "5", file.toString()),
            WebStormSource.command(file, launcher.toString(), 84, 5));
        assertEquals(List.of(launcher.toString(), file.toString()),
            WebStormSource.command(file, launcher.toString(), 0, 0));
    }

    private static Path component(Path root, String module) throws Exception {
        Path file = root.resolve(module).resolve("src/views/查询.vue");
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "<template />");
    }
}
