package com.github.redebug.plugin;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.OrderEnumerator;
import java.util.LinkedHashSet;
import java.util.Set;

/** Resolve project module outputs without adding library or SDK class roots. */
final class ProjectOutputRoots {
    private ProjectOutputRoots() {}
    static String capture(Project project) {
        return ReadAction.compute(() -> {
            Set<String> paths = new LinkedHashSet<>();
            for (var module : ModuleManager.getInstance(project).getModules()) {
                for (var root : OrderEnumerator.orderEntries(module).withoutLibraries().withoutSdk().classes().getRoots()) {
                    if (root.isInLocalFileSystem() && root.isDirectory()) paths.add(root.getPath());
                }
            }
            return String.join("\n", paths);
        });
    }
}
