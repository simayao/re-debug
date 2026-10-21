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
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    static Path capture(Project project, String includes) {
        try {
            String base = project.getBasePath();
            if (base == null || includes.isBlank()) return null;
            Path root = Path.of(base).toAbsolutePath().normalize();
            List<Path> sources = ReadAction.compute(() -> Arrays.stream(ProjectRootManager.getInstance(project).getContentSourceRoots())
                .filter(file -> file.isInLocalFileSystem()).map(file -> Path.of(file.getPath())).toList());
            Properties index = new Properties();
            Set<String> seen = new HashSet<>();
            int count = 0; boolean truncated = false;
            scan: for (Path source : sources) {
                if (!source.startsWith(root)) continue;
                try (var files = Files.walk(source)) {
                    for (Path file : (Iterable<Path>) files.filter(path -> path.toString().endsWith(".java") && Files.isRegularFile(path))::iterator) {
                        com.intellij.openapi.progress.ProgressManager.checkCanceled();
                        if (++count > 10000) { truncated = true; break scan; }
                        if (Files.size(file) > 2 * 1024 * 1024) continue;
                        String text = Files.readString(file); Matcher match = PACKAGE.matcher(text);
                        if (!match.find()) continue;
                        String pkg = match.group(1);
                        if (Arrays.stream(includes.split(",")).map(String::trim).noneMatch(prefix -> !prefix.isEmpty()
                            && (pkg.equals(prefix) || pkg.startsWith(prefix + ".")))) continue;
                        String type = pkg + "." + file.getFileName().toString().replaceFirst("\\.java$", "");
                        String relative = root.relativize(file).toString().replace('\\', '/');
                        if (!seen.add(type)) {
                            if (!relative.equals(index.getProperty("path." + type))) index.setProperty("hash." + type, "ambiguous");
                            continue;
                        }
                        index.setProperty("hash." + type, hash(text)); index.setProperty("path." + type, relative);
                        if (serialized(index).length > 60 * 1024) {
                            index.remove("hash." + type); index.remove("path." + type); truncated = true; break scan;
                        }
                    }
                }
            }
            index.setProperty("source.capture", "launch-checkout"); index.setProperty("source.index.truncated", Boolean.toString(truncated));
            String commit = git(root, "rev-parse", "HEAD");
            if (commit.matches("[0-9a-f]{40,64}")) index.setProperty("source.git.commit", commit);
            Path destination = Files.createTempFile("redebug-launch-sources-", ".properties");
            Files.write(destination, serialized(index)); destination.toFile().deleteOnExit(); return destination;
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
    private static byte[] serialized(Properties index) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(); index.store(out, "ReDebug launch source fingerprints"); return out.toByteArray();
    }
}
