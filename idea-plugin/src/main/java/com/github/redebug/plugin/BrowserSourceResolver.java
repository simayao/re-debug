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
                if (score < best) continue;
                if (score < 2) {
                    if (!path.replaceFirst("^/+", "").equals(name) || name.startsWith(".")
                        || file.is(com.intellij.openapi.vfs.VFileProperty.SYMLINK)
                        || file.getParent() == null || !file.getParent().getPath().equals(project.getBasePath())) continue;
                }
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

    static String scriptPath(String source) { return FrontendSources.scriptPath(source); }
    static int matchingSegments(String source, String destination) {
        return FrontendSources.matchingSegments(source, destination);
    }
}
