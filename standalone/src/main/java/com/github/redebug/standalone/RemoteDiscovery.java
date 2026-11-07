package com.github.redebug.standalone;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Discovers remote registrations using a fixed script and a base64-encoded directory argument. */
final class RemoteDiscovery {
    static final String SCRIPT = """
        import base64, json, os, pathlib, sys
        root = pathlib.Path(os.path.expanduser(base64.urlsafe_b64decode(sys.argv[1]).decode('utf-8'))) / '.agents'
        out = []
        if root.is_dir():
            for path in root.glob('*.properties'):
                if len(out) >= 1000: break
                try:
                    if path.is_symlink() or not path.is_file() or path.stat().st_size > 8192: continue
                    props = {}
                    for line in path.read_text(encoding='iso-8859-1').splitlines():
                        if '=' in line and not line.startswith(('#', '!')):
                            key, value = line.split('=', 1)
                            props[key.strip()] = value.strip()
                    pid, port, instance = int(props['pid']), int(props['port']), props['instance']
                    if not (pid > 0 and 1 <= port <= 65535 and instance and len(instance) <= 200): continue
                    try: os.kill(pid, 0)
                    except ProcessLookupError: continue
                    except PermissionError: pass
                    out.append({'pid': pid, 'port': port, 'instance': instance})
                except (OSError, KeyError, ValueError, UnicodeError): continue
        print(json.dumps(out, separators=(',', ':')))
        """;
    record RemoteAgent(long pid, int port, String instance) {
        @Override public String toString() { return "PID " + pid + " · port " + port + " · " + instance; }
    }
    static List<RemoteAgent> discover(String host, int port, String directory) throws IOException, InterruptedException {
        return discover(host, port, directory, null);
    }
    static List<RemoteAgent> discover(String host, int port, String directory, java.nio.file.Path config) throws IOException, InterruptedException {
        SshTunnel.validateHost(host, port);
        if (directory == null || directory.isBlank() || directory.length() > 4096 || directory.indexOf('\0') >= 0) throw new IllegalArgumentException("远程录制目录无效");
        String encoded = Base64.getUrlEncoder().encodeToString(directory.getBytes(StandardCharsets.UTF_8));
        List<String> command = new ArrayList<>(); command.add("ssh");
        if (config != null) { command.add("-F"); command.add(config.toAbsolutePath().toString()); }
        Collections.addAll(command, "-T", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ConnectTimeout=8", "-p", Integer.toString(port), "--", host, "python3", "-", encoded);
        Process process = new ProcessBuilder(command).start();
        try { return execute(process); }
        finally { if (process.isAlive()) process.destroyForcibly(); }
    }
    static List<RemoteAgent> execute(Process process) throws IOException, InterruptedException {
        ExecutorService readers = Executors.newFixedThreadPool(2);
        try {
            Future<byte[]> out = readers.submit(() -> readLimited(process.getInputStream()));
            Future<byte[]> err = readers.submit(() -> readLimited(process.getErrorStream()));
            try (OutputStream in = process.getOutputStream()) { in.write(SCRIPT.getBytes(StandardCharsets.UTF_8)); }
            if (!process.waitFor(15, TimeUnit.SECONDS)) throw new IOException("远程发现超时");
            byte[] stdout, stderr;
            try { stdout = out.get(2, TimeUnit.SECONDS); stderr = err.get(2, TimeUnit.SECONDS); }
            catch (ExecutionException | TimeoutException error) { throw new IOException("远程发现输出不可用", error); }
            if (process.exitValue() != 0) throw new IOException("远程发现失败: " + new String(stderr, StandardCharsets.UTF_8).trim());
            try {
                JsonArray array = JsonParser.parseString(new String(stdout, StandardCharsets.UTF_8)).getAsJsonArray();
                if (array.size() > 1000) throw new IOException("远程发现结果过大");
                List<RemoteAgent> results = new ArrayList<>();
                for (JsonElement element : array) {
                    JsonObject entry = element.getAsJsonObject(); long pid = entry.get("pid").getAsLong(); int port = entry.get("port").getAsInt(); String instance = entry.get("instance").getAsString();
                    if (pid <= 0 || port < 1 || port > 65535 || instance.isBlank() || instance.length() > 200) throw new IOException("无效的远程 Agent 信息");
                    results.add(new RemoteAgent(pid, port, instance));
                }
                results.sort(Comparator.comparingLong(RemoteAgent::pid)); return List.copyOf(results);
            } catch (RuntimeException malformed) { throw new IOException("远程发现结果无效", malformed); }
        } finally { readers.shutdownNow(); }
    }
    private static byte[] readLimited(InputStream input) throws IOException {
        try (InputStream in = input) { byte[] bytes = in.readNBytes(1024 * 1024 + 1); if (bytes.length > 1024 * 1024) throw new IOException("远程输出过大"); return bytes; }
    }
}
