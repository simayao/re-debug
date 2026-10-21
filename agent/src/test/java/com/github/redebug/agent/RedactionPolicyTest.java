package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RedactionPolicyTest {
    @TempDir Path output;
    @Test void nestedJsonFormsAndEncodedQueryKeysUseTheSameRules() {
        RedactionPolicy policy = new RedactionPolicy("phone");
        assertEquals("q=ok&access_token=%3Credacted%3E&phone=%3Credacted%3E",
            policy.query("q=ok&access_token=secret&phone=123"));
        assertEquals("%74oken=%3Credacted%3E", policy.query("%74oken=hidden"));
        String json = new String(policy.body("{\"orders\":[{\"password\":\"secret\",\"phone\":\"123\",\"id\":7}]}".getBytes(StandardCharsets.UTF_8), "application/json"), StandardCharsets.UTF_8);
        assertFalse(json.contains("secret")); assertFalse(json.contains("123")); assertTrue(json.contains("\"id\":7"));
        assertEquals("phone=%3Credacted%3E&id=7", new String(policy.body("phone=123&id=7".getBytes(StandardCharsets.UTF_8),
            "application/x-www-form-urlencoded"), StandardCharsets.UTF_8));
        assertTrue(new String(policy.body("{\"password\":\"secret".getBytes(StandardCharsets.UTF_8), "application/json"), StandardCharsets.UTF_8).contains("invalid"));
    }
    @Test void persistedArtifactsRedactQueriesLocalNamesCustomFieldsAndJdbcParameters() throws Exception {
        String options = "output64=" + encode(output.toString()) + ";redactedFields64=" + encode("phone");
        Recorder.initialize(AgentConfig.parse(options)); assertTrue(Recorder.armNext());
        Recorder.RequestScope request = Recorder.beginRequest(new Request());
        Recorder.MethodScope method = Recorder.methodEnter("app.Service", "run", "()V");
        Recorder.line(method, 5, new String[]{"phone", "password", "id"}, new Object[]{"555-private", "pwd-private", 42});
        Object statement = new Object(); JdbcCapture.prepared(statement, "SELECT ?");
        JdbcCapture.parameter(statement, 1, "sql-private"); JdbcCapture.executed(statement, "execute", null, false, null);
        Recorder.methodExit(method, null); Recorder.finish(request, new RecorderTest.FakeResponse(), null);
        InstrumentationProbeSupport.awaitPublication();
        Path directory = Paths.get(Recorder.lastRecording());
        try (java.util.stream.Stream<Path> paths = Files.list(directory)) {
            for (Path file : (Iterable<Path>) paths::iterator) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                for (String secret : Arrays.asList("query-private", "555-private", "pwd-private", "sql-private", "header-private"))
                    assertFalse(text.contains(secret), file.toString());
            }
        }
        assertTrue(new String(Files.readAllBytes(directory.resolve("recording.json")), StandardCharsets.UTF_8).contains("\"redacted\":true"));
    }
    public static class Request {
        public String getMethod() { return "POST"; }
        public StringBuffer getRequestURL() { return new StringBuffer("http://localhost/orders"); }
        public String getQueryString() { return "token=query-private&id=7"; }
        public Enumeration<String> getHeaderNames() { return Collections.enumeration(Collections.singletonList("X-Phone")); }
        public Enumeration<String> getHeaders(String name) { return Collections.enumeration(Collections.singletonList("header-private")); }
    }
    private static String encode(String value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }
}
