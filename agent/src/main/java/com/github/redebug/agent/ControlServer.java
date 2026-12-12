package com.github.redebug.agent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class ControlServer {
    private ControlServer() {}

    static HttpServer start(AgentConfig config) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", config.controlPort), 0);
            server.createContext("/status", new Handler(config, "status"));
            server.createContext("/recordings", new RecordingTransfer(config, false));
            server.createContext("/recording-file", new RecordingTransfer(config, true));
            server.createContext("/start", new Handler(config, "start"));
            server.createContext("/stop", new Handler(config, "stop"));
            server.createContext("/arm", new Handler(config, "arm"));
            server.createContext("/prepare", new Handler(config, "prepare"));
            server.createContext("/snapshot-probe", new Handler(config, "snapshot-probe"));
            server.createContext("/snapshot-probe-clear", new Handler(config, "snapshot-probe-clear"));
            server.createContext("/cancel-request", new Handler(config, "cancel-request"));
            server.createContext("/disarm", new Handler(config, "disarm"));
            ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(), runnable -> {
                Thread thread = new Thread(runnable, "redebug-control");
                thread.setDaemon(true);
                return thread;
            });
            workers.allowCoreThreadTimeOut(true);
            server.setExecutor(workers);
            server.start();
            publishEndpoint(config, server.getAddress().getPort());
            return server;
        } catch (IOException exception) {
            System.err.println("[ReDebug] Control server did not start: " + exception);
            return null;
        }
    }

    private static void publishEndpoint(AgentConfig config, int port) {
        try {
            java.nio.file.Path directory = config.outputDirectory.resolve(".agents");
            java.nio.file.Files.createDirectories(directory);
            final java.nio.file.Path target = directory.resolve(config.instanceId + ".properties");
            java.util.Properties endpoint = new java.util.Properties();
            endpoint.setProperty("port", Integer.toString(port));
            endpoint.setProperty("pid", processId()); endpoint.setProperty("instance", config.instanceId);
            endpoint.setProperty("name", config.runName);
            endpoint.setProperty("mainClass", config.mainClass); endpoint.setProperty("module", config.moduleName);
            java.nio.file.Path temporary = java.nio.file.Files.createTempFile(directory, ".endpoint-", ".tmp");
            try (OutputStream output = java.nio.file.Files.newOutputStream(temporary)) { endpoint.store(output, "ReDebug local endpoint (no credentials)"); }
            try { java.nio.file.Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException ignored) { java.nio.file.Files.move(temporary, target); }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { java.nio.file.Files.deleteIfExists(target); } catch (IOException ignored) { }
            }, "redebug-endpoint-cleanup"));
        } catch (IOException | RuntimeException unavailable) {
            System.err.println("[ReDebug] Process discovery unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    static String processId() {
        return java.lang.management.ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
    }

    private static final class Handler implements HttpHandler {
        private final AgentConfig config;
        private final String action;

        private Handler(AgentConfig config, String action) {
            this.config = config;
            this.action = action;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!config.token.equals(exchange.getRequestHeaders().getFirst("X-ReDebug-Token"))) {
                respond(exchange, 403, "{\"error\":\"forbidden\"}");
                return;
            }
            String expectedInstance = exchange.getRequestHeaders().getFirst("X-ReDebug-Instance");
            if (expectedInstance != null && !config.instanceId.equals(expectedInstance)) {
                respond(exchange, 409, "{\"error\":\"agent_instance_changed\"}");
                return;
            }
            if (!"status".equals(action) && !"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                respond(exchange, 405, "{\"error\":\"method_not_allowed\"}");
                return;
            }

            if ("status".equals(action)) { respond(exchange, 200, statusJson()); return; }
            // Instrumentation and recording state transitions were previously serialized by the server.
            synchronized (config) { handleMutation(exchange); }
        }

        private void handleMutation(HttpExchange exchange) throws IOException {
            if ("snapshot-probe".equals(action)) {
                try {
                    String owner = exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Class");
                    String method = exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Method");
                    int line = Integer.parseInt(exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Line"));
                    long hits = Long.parseLong(exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Hits"));
                    long seconds = Long.parseLong(exchange.getRequestHeaders().getFirst("X-ReDebug-Probe-Seconds"));
                    SnapshotProbe.installManaged(owner, method, line, hits, seconds);
                } catch (IllegalArgumentException invalid) { respond(exchange, 400, "{\"error\":\"invalid_probe\"}"); return; }
                catch (IOException unavailable) { respond(exchange, 409, "{\"error\":\"dynamic_probe_unavailable\",\"message\":\"" + escape(unavailable.getMessage()) + "\"}"); return; }
            } else if ("snapshot-probe-clear".equals(action)) {
                try { SnapshotProbe.clearManaged(); }
                catch (IOException unavailable) { respond(exchange, 409, "{\"error\":\"dynamic_probe_unavailable\",\"message\":\"" + escape(unavailable.getMessage()) + "\"}"); return; }
            } else if ("prepare".equals(action)) {
                InstrumentationPreparation.prepare();
            } else if ("arm".equals(action) || "start".equals(action)) {
                if (!InstrumentationPreparation.prepare()) { respond(exchange, 409, statusJson()); return; }
                RequestFilter filter;
                try {
                    filter = new RequestFilter(exchange.getRequestHeaders().getFirst("X-ReDebug-Method"),
                        exchange.getRequestHeaders().getFirst("X-ReDebug-Path"),
                        exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Header"),
                        exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Value"));
                } catch (IllegalArgumentException invalid) {
                    respond(exchange, 400, "{\"error\":\"invalid_request_filter\"}");
                    return;
                }
                if (!("start".equals(action) ? Recorder.startContinuous(filter) : Recorder.armNext(filter))) {
                    respond(exchange, 409, statusJson());
                    return;
                }
            } else if ("cancel-request".equals(action)) {
                String requestId = exchange.getRequestHeaders().getFirst("X-ReDebug-Match-Value");
                if (!Recorder.validDebugRequestId(requestId)) {
                    respond(exchange, 400, "{\"error\":\"invalid_request_id\"}");
                    return;
                }
                Recorder.cancelDebugRequest(requestId);
            } else if ("disarm".equals(action) || "stop".equals(action)) {
                Recorder.disarm();
            }
            respond(exchange, 200, statusJson());
        }

        private String statusJson() {
            return "{\"protocolVersion\":1,\"processId\":\""
                + escape(processId()) + "\",\"instanceId\":\"" + config.instanceId
                + "\",\"agentVersion\":\"" + escape(ReDebugAgent.version())
                + "\",\"serviceName\":\"" + escape(config.runName)
                + "\",\"mainClass\":\"" + escape(config.mainClass) + "\",\"module\":\"" + escape(config.moduleName)
                + "\",\"capabilities\":[\"requestFilter\",\"correlatedReplay\",\"prepareInstrumentation\",\"continuousRecording\",\"jvmMetrics\",\"recordingTransfer\",\"snapshotProbe\",\"dynamicMethodProbe\"],\"state\":\"" + InstrumentationPreparation.state(Recorder.status()) + "\",\"lastRecording\":\""
                + escape(Recorder.lastRecording()) + "\",\"pendingAsync\":" + Recorder.pendingAsync()
                + ",\"activeDebugRequestIds\":" + Recorder.activeDebugRequestIdsJson()
                + ",\"inFlight\":" + Recorder.inFlight() + ",\"maxConcurrentRecordings\":" + config.maxConcurrentRecordings
                + ",\"completedRecordings\":" + Recorder.completedRecordings() + ",\"failedRecordings\":" + Recorder.failedRecordings()
                + ",\"bufferedBytes\":" + Recorder.bufferedBytes() + ",\"maxBufferedBytes\":" + config.maxBufferedBytes
                + ",\"writerQueueDepth\":" + Recorder.writerQueueDepth() + ",\"waitingAdmissions\":" + Recorder.waitingAdmissions()
                + ",\"skippedAdmissions\":" + Recorder.skippedAdmissions() + ",\"timedOutAdmissions\":" + Recorder.timedOutAdmissions()
                + ",\"admissionPolicy\":\"" + config.admissionPolicy + "\",\"admissionWaitMillis\":" + config.admissionWaitMillis
                + ",\"interruptedAdmissions\":" + Recorder.interruptedAdmissions()
                + ",\"snapshotProbe\":" + SnapshotProbe.json()
                + ",\"jvmMetrics\":" + JvmMetrics.json()
                + ",\"lastError\":\"" + escape(InstrumentationPreparation.error().isEmpty() ? (Recorder.lastError().isEmpty() ? PerformanceDiagnostics.error() : Recorder.lastError()) : InstrumentationPreparation.error()) + "\",\"instrumentation\":" + PerformanceDiagnostics.json() + ",\"preparation\":" + InstrumentationPreparation.json() + "}";
        }

        private static String escape(String value) {
            StringBuilder escaped = new StringBuilder();
            for (int i = 0; i < value.length(); i++) {
                char character = value.charAt(i);
                if (character == '\\') escaped.append("\\\\");
                else if (character == '"') escaped.append("\\\"");
                else if (character < 0x20) escaped.append(String.format("\\u%04x", (int) character));
                else escaped.append(character);
            }
            return escaped.toString();
        }

        private static void respond(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }
}
