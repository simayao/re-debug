package com.github.redebug.agent;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.HttpURLConnection;
import java.net.URL;
import static org.junit.jupiter.api.Assertions.*;

class ControlServerTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path output;
    @Test void reportsBindingFailureAndEnforcesAuthenticatedFilters() throws Exception {
        AgentConfig config = AgentConfig.parse("port=0;token=test-secret;output64=" + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        config.runName = "Orders"; config.moduleName = "orders-module"; config.mainClass = "example.OrdersApplication";
        Recorder.initialize(config);
        HttpServer server = ControlServer.start(config);
        assertNotNull(server);
        int port = server.getAddress().getPort();
        try {
            assertNull(ControlServer.start(AgentConfig.parse("port=" + port)));
            assertEquals(403, request(port, "GET", "status", "wrong", null).getResponseCode());
            HttpURLConnection status = request(port, "GET", "status", "test-secret", null);
            assertEquals(200, status.getResponseCode());
            String json = new String(read(status), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(json.contains("\"protocolVersion\":1"));
            assertTrue(json.contains("\"processId\":"));
            assertTrue(json.contains("\"agentVersion\":"));
            assertTrue(json.contains("orders-module")); assertTrue(json.contains("example.OrdersApplication"));
            assertFalse(json.contains("test-secret"));
            java.util.Properties endpoint = new java.util.Properties();
            try (java.io.InputStream input = java.nio.file.Files.newInputStream(output.resolve(".agents").resolve(config.instanceId + ".properties"))) {
                endpoint.load(input);
            }
            assertEquals(Integer.toString(port), endpoint.getProperty("port"));
            assertEquals(config.instanceId, endpoint.getProperty("instance")); assertNull(endpoint.getProperty("token"));
            assertEquals(400, request(port, "POST", "arm", "test-secret", "bad-path").getResponseCode());
            HttpURLConnection staleArm = request(port, "POST", "arm", "test-secret", null);
            staleArm.setRequestProperty("X-ReDebug-Instance", "stale-instance");
            assertEquals(409, staleArm.getResponseCode()); assertEquals("idle", Recorder.status());
            assertEquals(200, request(port, "POST", "arm", "test-secret", "/orders").getResponseCode());
            HttpURLConnection staleDisarm = request(port, "POST", "disarm", "test-secret", null);
            staleDisarm.setRequestProperty("X-ReDebug-Instance", "stale-instance");
            assertEquals(409, staleDisarm.getResponseCode()); assertEquals("armed", Recorder.status());
            Recorder.beginRequest(new Request("GET", "/health", ""));
            assertEquals("armed", Recorder.status());
            assertEquals(409, request(port, "POST", "arm", "test-secret", "/other").getResponseCode());
            assertEquals(200, request(port, "POST", "disarm", "test-secret", null).getResponseCode());
            assertEquals("idle", Recorder.status());
        } finally { Recorder.disarm(); server.stop(0); }
    }

    @Test void continuousControlsRequireAuthenticationAndIdentityAndAdvertiseProgress() throws Exception {
        AgentConfig config = AgentConfig.parse("port=0;token=continuous-secret;output64=" + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(output.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Recorder.disarm(); Recorder.initialize(config);
        HttpServer server = ControlServer.start(config);
        assertNotNull(server);
        int port = server.getAddress().getPort();
        try {
            assertEquals(403, request(port, "POST", "start", "wrong", null).getResponseCode());
            assertEquals(405, request(port, "GET", "start", config.token, null).getResponseCode());
            assertEquals(400, request(port, "POST", "start", config.token, "invalid").getResponseCode());
            HttpURLConnection start = request(port, "POST", "start", config.token, "/orders");
            assertEquals(200, start.getResponseCode());
            String status = new String(read(start), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(status.contains("continuousRecording")); assertTrue(status.contains("\"state\":\"continuous\""));
            assertTrue(status.contains("\"inFlight\":0"));
            assertTrue(status.contains("\"completedRecordings\":"));
            assertEquals(409, request(port, "POST", "arm", config.token, null).getResponseCode());
            assertEquals(409, request(port, "POST", "start", config.token, null).getResponseCode());
            HttpURLConnection stale = request(port, "POST", "stop", config.token, null);
            stale.setRequestProperty("X-ReDebug-Instance", "wrong");
            assertEquals(409, stale.getResponseCode()); assertEquals("continuous", Recorder.status());
            assertEquals(200, request(port, "POST", "stop", config.token, null).getResponseCode());
            assertEquals("idle", Recorder.status());
            assertEquals(200, request(port, "POST", "start", config.token, null).getResponseCode());
            assertEquals(200, request(port, "POST", "disarm", config.token, null).getResponseCode());
            assertEquals("idle", Recorder.status());
        } finally { Recorder.disarm(); server.stop(0); }
    }

    @Test void filtersDoNotConsumeTheArmForWrongMethodPathOrCorrelation() {
        RequestFilter filter = new RequestFilter("POST", "/orders", "X-ReDebug-Request-ID", "expected");
        assertFalse(filter.matches(new Request("GET", "/orders", "expected")));
        assertFalse(filter.matches(new Request("POST", "/orders/extra", "expected")));
        assertFalse(filter.matches(new Request("POST", "/orders", "other")));
        assertTrue(filter.matches(new Request("POST", "/orders", "expected")));
        assertThrows(IllegalArgumentException.class, () -> new RequestFilter("", "/orders?q=x", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new RequestFilter("", "", "X-Test", ""));
    }

    public static final class Request {
        final String method, path, id;
        Request(String method, String path, String id) { this.method = method; this.path = path; this.id = id; }
        public String getMethod() { return method; }
        public String getRequestURI() { return path; }
        public String getHeader(String name) { return "X-ReDebug-Request-ID".equalsIgnoreCase(name) ? id : null; }
    }
    private static HttpURLConnection request(int port, String method, String path, String token, String filter) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/" + path).openConnection();
        connection.setConnectTimeout(2000); connection.setReadTimeout(2000);
        connection.setRequestMethod(method); connection.setRequestProperty("X-ReDebug-Token", token);
        if (filter != null) connection.setRequestProperty("X-ReDebug-Path", filter);
        return connection;
    }
    private static byte[] read(HttpURLConnection connection) throws Exception {
        try (java.io.InputStream input = connection.getInputStream(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024]; int count;
            while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toByteArray();
        } finally { connection.disconnect(); }
    }
}
