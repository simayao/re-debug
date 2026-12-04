package com.github.redebug.standalone;

import com.github.redebug.plugin.StandaloneHistory;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** JSON-lines bridge to the Electron main process; never exposes a network listener. */
public final class DesktopBridge {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final class RemoteSession implements AutoCloseable {
        private volatile SshTunnel tunnel; private volatile LocalTargets.Target target;
        private boolean closed;
        private final String host; private final int sshPort, agentPort; private final Path config;
        RemoteSession(SshTunnel tunnel, LocalTargets.Target target, String host, int sshPort, int agentPort, Path config) {
            this.tunnel = tunnel; this.target = target; this.host = host; this.sshPort = sshPort; this.agentPort = agentPort; this.config = config;
        }
        SshTunnel tunnel() { return tunnel; }
        LocalTargets.Target target() { return target; }
        synchronized LocalTargets.Target targetForRequest() throws IOException {
            if (closed) throw new IOException("SSH 连接已断开");
            if (tunnel.isAlive()) return target;
            tunnel.close();
            try { tunnel = SshTunnel.connect(host, sshPort, agentPort, config); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("SSH 重连被中断", interrupted); }
            target = new LocalTargets.Target(target.pid(), tunnel.port(), target.instance(), target.name(), target.mainClass());
            return target;
        }
        @Override public synchronized void close() { closed = true; tunnel.close(); }
    }
    private static final Map<String, RemoteSession> REMOTE = new LinkedHashMap<>();
    private static LiveDebugger live;
    private static SshTunnel liveTunnel;
    public static void main(String[] args) throws IOException {
        Runtime.getRuntime().addShutdownHook(new Thread(DesktopBridge::closeRemoteSessions, "redebug-ssh-cleanup"));
        serve(new InputStreamReader(System.in, StandardCharsets.UTF_8), new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
    }
    static void serve(Reader reader, Writer writer) throws IOException {
        java.util.concurrent.ThreadPoolExecutor downloads = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 30, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(1), task -> {
                Thread thread = new Thread(task, "redebug-bridge-download"); thread.setDaemon(true); return thread;
            });
        try (BufferedReader input = new BufferedReader(reader);
             BufferedWriter output = new BufferedWriter(writer)) {
            String line;
            while ((line = input.readLine()) != null) {
                final String requestLine = line;
                boolean download = false;
                try { download = "remote-download".equals(JsonParser.parseString(line).getAsJsonObject().get("action").getAsString()); }
                catch (RuntimeException malformed) { /* Normal handler returns a protocol error. */ }
                if (download) {
                    try { downloads.execute(() -> { try { reply(requestLine, output); } catch (IOException failure) { System.err.println("[ReDebug] Download reply failed: " + failure.getMessage()); } }); }
                    catch (java.util.concurrent.RejectedExecutionException busy) { replyError(requestLine, output, "下载队列已满"); }
                } else reply(requestLine, output);
            }
            downloads.shutdown();
            try { if (!downloads.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS)) downloads.shutdownNow(); }
            catch (InterruptedException interrupted) { downloads.shutdownNow(); Thread.currentThread().interrupt(); }
        } finally { downloads.shutdownNow(); closeRemoteSessions(); }
    }
    private static void reply(String line, BufferedWriter output) throws IOException {
        JsonObject reply = new JsonObject();
        try {
            JsonObject request = JsonParser.parseString(line).getAsJsonObject(); reply.add("id", request.get("id"));
            reply.add("result", JSON.toJsonTree(dispatch(request.get("action").getAsString(), request.getAsJsonObject("params"))));
        } catch (Exception error) { reply.addProperty("error", error.getMessage() == null ? "Operation failed" : error.getMessage()); }
        writeReply(output, reply);
    }
    private static void replyError(String line, BufferedWriter output, String message) throws IOException {
        JsonObject reply = new JsonObject();
        try { reply.add("id", JsonParser.parseString(line).getAsJsonObject().get("id")); } catch (RuntimeException ignored) { }
        reply.addProperty("error", message); writeReply(output, reply);
    }
    private static void writeReply(BufferedWriter output, JsonObject reply) throws IOException {
        synchronized (output) { output.write(JSON.toJson(reply)); output.newLine(); output.flush(); }
    }
    static Object dispatch(String action, JsonObject p) throws Exception {
        Path root = Path.of(p.get("directory").getAsString()).toAbsolutePath().normalize();
        switch (action) {
            case "discover": {
                var local = LocalTargets.discover(root);
                List<Object> targets = new ArrayList<>(local);
                synchronized (REMOTE) {
                    REMOTE.forEach((key, session) -> targets.add(remoteView(key, session)));
                }
                return Map.of("targets", targets, "jvms", JavaProcesses.discover(local), "recordings", recordings(root));
            }
            case "status": case "arm": case "start": case "disarm": case "clear-probe": case "set-probe": {
                var target = resolveTarget(root, p.get("instance").getAsString());
                AgentClient client = new AgentClient(); String token = p.get("token").getAsString();
                if (action.equals("arm") || action.equals("start")) {
                    CaptureFilter filter = new CaptureFilter(string(p, "method"), string(p, "path"), string(p, "header"), string(p, "value"));
                    return client.capture(target, token, action, filter);
                }
                if (action.equals("set-probe")) return client.setProbe(target, token, p.get("className").getAsString(), p.get("methodName").getAsString(), p.get("line").getAsInt(), p.get("hits").getAsLong(), p.get("seconds").getAsLong());
                return client.send(target, token, action.equals("clear-probe") ? "snapshot-probe-clear" : action);
            }
            case "live-connect": {
                synchronized (DesktopBridge.class) {
                    if (live != null) throw new IOException("请先断开当前实时调试会话");
                    live = LiveDebugger.connect(p.get("port").getAsInt()); return live.status();
                }
            }
            case "live-connect-remote": return connectRemoteLive(p.get("host").getAsString(), p.get("sshPort").getAsInt(), p.get("port").getAsInt(), null);
            case "live-breakpoint": { synchronized (DesktopBridge.class) { requireLive().setBreakpoint(p.get("className").getAsString(), p.get("line").getAsInt(), string(p, "condition")); return live.status(); } }
            case "live-remove-breakpoint": { synchronized (DesktopBridge.class) { requireLive().removeBreakpoint(p.get("className").getAsString(), p.get("line").getAsInt()); return live.status(); } }
            case "live-select-thread": { synchronized (DesktopBridge.class) { requireLive().selectThread(p.get("threadId").getAsString()); return live.status(); } }
            case "live-select-frame": { synchronized (DesktopBridge.class) { requireLive().selectFrame(p.get("index").getAsInt()); return live.status(); } }
            case "live-set-variable": { synchronized (DesktopBridge.class) { requireLive().setVariable(p.get("name").getAsString(), p.get("value")); return live.status(); } }
            case "live-evaluate": { synchronized (DesktopBridge.class) { Object value = requireLive().evaluate(p.get("expression").getAsString()); return java.util.Collections.singletonMap("value", value); } }
            case "live-status": { synchronized (DesktopBridge.class) { return requireLive().status(); } }
            case "live-resume": { synchronized (DesktopBridge.class) { requireLive().resume(p.get("mode").getAsString()); return live.status(); } }
            case "live-disconnect": { synchronized (DesktopBridge.class) { closeLive(); return Map.of("disconnected", true); } }
            case "remote-discover": return RemoteDiscovery.discover(p.get("host").getAsString(), p.get("sshPort").getAsInt(), p.get("remoteDirectory").getAsString());
            case "remote-connect": return connectRemote(p.get("host").getAsString(), p.get("sshPort").getAsInt(), p.get("agentPort").getAsInt(), string(p, "expectedInstance"), p.get("token").getAsString(), null);
            case "remote-disconnect": {
                RemoteSession removed; synchronized (REMOTE) { removed = REMOTE.remove(p.get("instance").getAsString()); }
                if (removed != null) removed.close(); return Map.of("disconnected", removed != null);
            }
            case "remote-recordings": {
                var target = resolveTarget(root, p.get("instance").getAsString());
                return new RecordingDownloader().list(target, p.get("token").getAsString());
            }
            case "remote-download": {
                var target = resolveTarget(root, p.get("instance").getAsString()); String token = p.get("token").getAsString();
                RecordingDownloader downloader = new RecordingDownloader(); String id = p.get("recordingId").getAsString();
                var item = downloader.list(target, token).stream().filter(record -> record.id().equals(id)).findFirst().orElseThrow(() -> new IOException("录制已不可用"));
                return Map.of("recordingId", downloader.download(target, token, item, root).getFileName().toString());
            }
            case "history": {
                StandaloneHistory history = StandaloneHistory.open(recording(root, p));
                int offset = p.has("offset") ? p.get("offset").getAsInt() : 0;
                return Map.of("calls", history.calls().stream().limit(1000).toList(), "snapshots", history.snapshots(offset, 100),
                    "total", history.snapshotCount(), "diagnostics", history.diagnostics());
            }
            case "snapshot": {
                StandaloneHistory history = StandaloneHistory.open(recording(root, p)); long id = p.get("snapshotId").getAsLong();
                return Map.of("stack", history.stack(id), "variables", history.variables(id), "position", history.position(id, 0));
            }
            case "snapshot-neighbor": {
                StandaloneHistory history = StandaloneHistory.open(recording(root, p));
                return history.position(p.get("snapshotId").getAsLong(), p.get("direction").getAsInt());
            }
            case "source": {
                StandaloneHistory history = StandaloneHistory.open(recording(root, p));
                return SourceLookup.resolve(Path.of(p.get("sourceRoot").getAsString()), history.sourceReference(p.get("snapshotId").getAsLong()));
            }
            default: throw new IllegalArgumentException("Unknown action");
        }
    }
    static Map<String, Object> connectRemote(String host, int sshPort, int agentPort, String expected, String token, Path sshConfig) throws Exception {
        synchronized (REMOTE) { if (REMOTE.size() >= 8) throw new IOException("最多允许 8 个远程连接"); }
        SshTunnel tunnel = SshTunnel.connect(host, sshPort, agentPort, sshConfig);
        try {
            LocalTargets.Target provisional = new LocalTargets.Target(0, tunnel.port(), expected, host, "");
            JsonObject status = new AgentClient().send(provisional, token, "status");
            if (!tunnel.isAlive()) throw new IOException("SSH 连接已关闭");
            long pid = status.get("processId").getAsLong(); String identity = status.get("instanceId").getAsString();
            String name = status.has("serviceName") ? status.get("serviceName").getAsString() : "Java application";
            String key = "ssh-" + UUID.randomUUID();
            RemoteSession session = new RemoteSession(tunnel, new LocalTargets.Target(pid, tunnel.port(), identity, name + " @ " + host, ""), host, sshPort, agentPort, sshConfig);
            synchronized (REMOTE) { if (REMOTE.size() >= 8) throw new IOException("最多允许 8 个远程连接"); REMOTE.put(key, session); }
            return remoteView(key, session);
        } catch (Exception failure) { tunnel.close(); throw failure; }
    }
    static LiveDebugger.Status connectRemoteLive(String host, int sshPort, int debugPort, Path sshConfig) throws Exception {
        synchronized (DesktopBridge.class) {
            if (live != null) throw new IOException("请先断开当前实时调试会话");
            SshTunnel tunnel = SshTunnel.connect(host, sshPort, debugPort, sshConfig);
            try { live = LiveDebugger.connect(tunnel.port()); liveTunnel = tunnel; return live.status(); }
            catch (Exception failure) { tunnel.close(); throw failure; }
        }
    }
    private static void closeLive() {
        try { if (live != null) live.close(); }
        finally { live = null; if (liveTunnel != null) { liveTunnel.close(); liveTunnel = null; } }
    }
    private static LiveDebugger requireLive() throws IOException { if (live == null) throw new IOException("尚未连接实时调试目标"); return live; }
    private static Map<String, Object> remoteView(String key, RemoteSession session) {
        var target = session.target(); return Map.of("instance", key, "pid", target.pid(), "port", target.port(), "name", target.name(), "remote", true);
    }
    static LocalTargets.Target resolveTarget(Path root, String instance) throws IOException {
        RemoteSession session;
        synchronized (REMOTE) { session = REMOTE.get(instance); }
        if (session != null) return session.targetForRequest();
        return LocalTargets.discover(root).stream().filter(target -> target.instance().equals(instance)).findFirst()
            .orElseThrow(() -> new IOException("Agent 已退出或注册信息已改变"));
    }
    private static void closeRemoteSessions() {
        List<RemoteSession> sessions;
        synchronized (REMOTE) { sessions = new ArrayList<>(REMOTE.values()); REMOTE.clear(); }
        sessions.forEach(RemoteSession::close);
        synchronized (DesktopBridge.class) { closeLive(); }
    }
    private static String string(JsonObject object, String name) { return object.has(name) && !object.get(name).isJsonNull() ? object.get(name).getAsString() : ""; }
    private static List<String> recordings(Path root) throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        try (var entries = Files.list(root)) {
            return entries.filter(p -> !p.getFileName().toString().startsWith(".")).filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).filter(p -> Files.isRegularFile(p.resolve("recording.json"), LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(p.resolve("metadata.properties"), LinkOption.NOFOLLOW_LINKS))
                .map(p -> p.getFileName().toString()).sorted(Comparator.reverseOrder()).limit(1000).toList();
        }
    }
    private static Path recording(Path root, JsonObject p) throws IOException {
        String id = p.get("recordingId").getAsString();
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,159}") || id.contains("..")) throw new IOException("Invalid recording ID");
        Path path = root.resolve(id);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Recording not found");
        for (String name : List.of("recording.json", "calls.jsonl", "snapshots.jsonl", "trace.jsonl", "metadata.properties", "source-files.properties"))
            if (Files.isSymbolicLink(path.resolve(name))) throw new IOException("Recording contains symbolic links");
        return path;
    }
}
