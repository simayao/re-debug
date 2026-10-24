package com.github.redebug.plugin;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectRootManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Hash source files at launch; this identifies the launch checkout, not proof of compiler inputs. */
final class LaunchSources {
    private static final com.intellij.openapi.util.Key<SourceFingerprintCache> CACHE = com.intellij.openapi.util.Key.create("redebug.launch.sources");
    private static SourceFingerprintCache cache(Project project) {
        synchronized (project) {
            SourceFingerprintCache cache = project.getUserData(CACHE);
            if (cache != null) return cache;
            cache = new SourceFingerprintCache(); project.putUserData(CACHE, cache);
            SourceFingerprintCache target = cache;
            project.getMessageBus().connect(project).subscribe(com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES,
                new com.intellij.openapi.vfs.newvfs.BulkFileListener() {
                    @Override public void after(java.util.List<? extends com.intellij.openapi.vfs.newvfs.events.VFileEvent> events) {
                        for (var event : events) {
                            target.invalidate(Path.of(event.getPath()));
                            if (event instanceof com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent move)
                                target.invalidate(Path.of(move.getOldParent().getPath(), move.getFile().getName()));
                            if (event instanceof com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent change
                                && com.intellij.openapi.vfs.VirtualFile.PROP_NAME.equals(change.getPropertyName()))
                                target.invalidate(Path.of(change.getFile().getParent().getPath(), String.valueOf(change.getOldValue())));
                        }
                    }
                });
            return cache;
        }
    }
    static Path capture(Project project, String includes) { return capture(project, includes, null); }
    static Path capture(Project project, String includes, com.intellij.openapi.module.Module module) {
        try {
            String base = project.getBasePath();
            if (base == null || includes.isBlank()) return null;
            long start = System.nanoTime();
            Path root = Path.of(base).toAbsolutePath().normalize();
            List<Path> sources = ReadAction.compute(() -> Arrays.stream(module == null
                ? ProjectRootManager.getInstance(project).getContentSourceRoots()
                : com.intellij.openapi.roots.OrderEnumerator.orderEntries(module).recursively().withoutLibraries().withoutSdk().sources().getRoots())
                .filter(file -> file.isInLocalFileSystem()).map(file -> Path.of(file.getPath())).toList());
            SourceFingerprintCache.Result snapshot = cache(project).capture(root, sources, includes,
                java.util.concurrent.TimeUnit.SECONDS.toNanos(2), com.intellij.openapi.progress.ProgressManager::checkCanceled);
            Properties index = snapshot.index();
            String commit = git(root, "rev-parse", "HEAD");
            if (commit.matches("[0-9a-f]{40,64}")) index.setProperty("source.git.commit", commit);
            byte[] bytes = SourceFingerprintCache.encode(index);
            if (bytes.length > 60 * 1024) throw new java.io.IOException("Source index budget exceeded");
            Path destination = Files.createTempFile("redebug-launch-sources-", ".properties");
            Files.write(destination, bytes); destination.toFile().deleteOnExit();
            System.err.println("[ReDebug] Source fingerprints: " + (snapshot.hit() ? "cached" : "scanned")
                + "; filesRead=" + snapshot.filesRead() + "; truncated=" + index.getProperty("source.index.truncated")
                + "; elapsedMs=" + (System.nanoTime() - start) / 1000000);
            return destination;
        } catch (com.intellij.openapi.progress.ProcessCanceledException cancelled) { throw cancelled; }
        catch (Exception unavailable) {
            System.err.println("[ReDebug] Source fingerprint capture unavailable: " + unavailable.getClass().getSimpleName()); return null;
        }
    }
    static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(text.replace("\r\n", "\n").replace('\r', '\n').getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static String git(Path root, String... arguments) {
        Process process = null;
        try {
            List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
            command.addAll(List.of(arguments));
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0) return "";
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return ""; }
        catch (java.io.IOException unavailable) { return ""; }
        finally { if (process != null && process.isAlive()) process.destroyForcibly(); }
    }
}
