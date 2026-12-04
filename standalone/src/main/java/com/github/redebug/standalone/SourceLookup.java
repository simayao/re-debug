package com.github.redebug.standalone;

import com.github.redebug.plugin.StandaloneHistory.SourceReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Resolves source within a user-selected root; fingerprints match the plugin's newline normalization. */
final class SourceLookup {
    record Line(int number, String text, boolean selected) {}
    record Result(String path, String match, int line, List<Line> lines) {}
    static Result resolve(Path requestedRoot, SourceReference reference) throws IOException {
        Path root = requestedRoot.toRealPath();
        if (!Files.isDirectory(root)) throw new IOException("源码目录不存在");
        String relative = reference.relativePath();
        if (relative == null || relative.isBlank()) {
            String className = reference.className().split("\\$")[0];
            if (!className.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")) throw new IOException("无法定位源码类名");
            relative = className.replace('.', '/') + ".java";
        }
        Path relativePath = Path.of(relative);
        if (relativePath.isAbsolute()) throw new IOException("源码路径不是相对路径");
        List<Path> bases = List.of(root, root.resolve("src/main/java"), root.resolve("src/test/java"));
        List<Path> matches = new ArrayList<>();
        for (Path base : bases) {
            Path candidate = base.resolve(relativePath).normalize();
            if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) continue;
            Path real = candidate.toRealPath();
            if (!real.startsWith(root)) throw new IOException("源码路径越过所选目录");
            if (!matches.contains(real)) matches.add(real);
        }
        if (matches.isEmpty()) throw new IOException("所选目录下未找到源码：" + relative);
        if (matches.size() > 1) throw new IOException("找到多个源码文件，请选择更具体的源码目录");
        Path file = matches.get(0); if (Files.size(file) > 2 * 1024 * 1024) throw new IOException("源码文件超过 2 MiB");
        String text = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n');
        String hash;
        try { hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        String fingerprint = reference.fingerprint();
        String match = fingerprint == null || fingerprint.isBlank() || fingerprint.equals("ambiguous") ? "unknown" : fingerprint.equals(hash) ? "match" : "mismatch";
        String[] all = text.split("\n", -1); int requested = reference.line();
        int line = requested > 0 && requested <= all.length ? requested : -1;
        int center = line > 0 ? line - 1 : 0; int start = Math.max(0, center - 12), end = Math.min(all.length, center + 13);
        List<Line> lines = new ArrayList<>();
        for (int i = start; i < end; i++) lines.add(new Line(i + 1, all[i].length() > 4000 ? all[i].substring(0, 4000) + "…" : all[i], i + 1 == line));
        return new Result(root.relativize(file).toString(), match, line, List.copyOf(lines));
    }
}
