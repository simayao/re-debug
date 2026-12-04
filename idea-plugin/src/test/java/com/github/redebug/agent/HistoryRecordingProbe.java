package com.github.redebug.agent;

import com.github.redebug.agent.Recorder;
import com.github.redebug.agent.RequestCapture;
import com.github.redebug.historyfixture.business.HistoryController;
import java.sql.*;
import java.util.Collections;

/** Setup intentionally lives outside the instrumented business namespace. */
public final class HistoryRecordingProbe {
    public static void main(String[] args) throws Exception {
        try (Connection database = DriverManager.getConnection(args[0]); Statement statement = database.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS events(id INT)");
        }
        if (!Recorder.armNext()) throw new AssertionError("arm failed");
        Recorder.RequestScope scope = Recorder.begin(RequestCapture.wrap(new Request(args[1]), 1024));
        new HistoryController().handle(args[0], args[1]);
        Recorder.finish(scope, new Response(), null);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!"idle".equals(Recorder.status()) && System.nanoTime() < deadline) Thread.sleep(5);
        if (!"idle".equals(Recorder.status())) throw new AssertionError("recording not published");
        System.out.println("HISTORY_PROBE_OK");
        System.exit(0);
    }
    public static final class Request {
        private final String url;
        Request(String url) { this.url = url; }
        public String getMethod() { return "POST"; }
        public StringBuffer getRequestURL() { return new StringBuffer(url); }
        public String getQueryString() { return null; }
        public java.util.Enumeration<String> getHeaderNames() { return Collections.emptyEnumeration(); }
    }
    public static final class Response { public int getStatus() { return 200; } }
}
