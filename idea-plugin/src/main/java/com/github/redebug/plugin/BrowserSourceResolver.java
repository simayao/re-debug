package com.github.redebug.plugin;

import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;

import java.util.ArrayList;
import java.util.List;

final class BrowserSourceResolver {
    record Location(Project project, VirtualFile file, String evidence) {
        @Override public String toString() {
            return evidence + " · " + project.getName() + " · " + file.getPath();
        }
    }

    static List<Location> resolve(String source, String evidence) {
        String path = sourcePath(source);
        if (path.isEmpty()) return List.of();
        String name = path.substring(path.lastIndexOf('/') + 1);
        List<Location> matches = new ArrayList<>();
        int best = 0;
        for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            if (project.isDisposed() || DumbService.isDumb(project)) continue;
            for (VirtualFile file : FilenameIndex.getVirtualFilesByName(name, GlobalSearchScope.projectScope(project))) {
                int score = matchingSegments(path, file.getPath());
                if (score < 2 || score < best) continue;
                if (score > best) matches.clear();
                best = score;
                matches.add(new Location(project, file, evidence));
            }
        }
        return matches;
    }

    static String sourcePath(String source) {
        String path = scriptPath(source);
        return path.toLowerCase(java.util.Locale.ROOT).endsWith(".vue") ? path : "";
    }

    static String scriptPath(String source) {
        String path = source.replace('\\', '/').split("[?#]", 2)[0];
        int scheme = path.indexOf("://");
        if (scheme >= 0) {
            int slash = path.indexOf('/', scheme + 3);
            if (slash < 0) return "";
            path = path.substring(slash);
        }
        try {
            path = java.net.URLDecoder.decode(path.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            return "";
        }
        if (path.startsWith("/@fs/")) path = path.substring(4);
        return path;
    }

    static int matchingSegments(String source, String destination) {
        String[] expected = source.split("/");
        String[] actual = destination.split("/");
        int matched = 0;
        while (matched < Math.min(expected.length, actual.length)
            && !expected[expected.length - 1 - matched].isEmpty()
            && expected[expected.length - 1 - matched].equals(actual[actual.length - 1 - matched])) {
            matched++;
        }
        return matched;
    }
}
