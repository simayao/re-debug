package com.github.redebug.agent;

import com.amarsoft.osf.client.HttpClient;
import com.amarsoft.osf.server.MicroServiceServlet;
import java.net.http.HttpRequest;
import java.util.*;

public class OsfProbe {
    public static class Request {
        private final String trace;
        Request(String trace) { this.trace = trace; }
        public String getMethod() { return "POST"; }
        public StringBuffer getRequestURL() { return new StringBuffer("http://localhost/osf/service"); }
        public String getQueryString() { return null; }
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(trace == null ? Collections.emptyList() : Collections.singletonList("traceparent"));
        }
        public Enumeration<String> getHeaders(String name) { return Collections.enumeration(Collections.singletonList(trace)); }
    }
    public static void main(String[] args) throws Exception {
        HttpClient client = new HttpClient(null);
        MicroServiceServlet servlet = new MicroServiceServlet();
        if (args[0].equals("lazy")) InstrumentationProbeSupport.prepare();
        if (client.request().headers().firstValue("traceparent").isPresent()) throw new AssertionError("idle injected");
        Recorder.RequestScope scope = InstrumentationProbeSupport.begin();
        String outgoing = Recorder.outgoingTraceparent();
        HttpRequest request = client.request();
        if (!Objects.equals(outgoing, request.headers().firstValue("traceparent").orElse(null))) throw new AssertionError("missing propagation");
        if (!request.method().equals("POST") || request.bodyPublisher().get().contentLength() != 8
            || !request.headers().firstValue("OSF-Test").orElse("").equals("preserved")
            || request.timeout().get().getSeconds() != 3) throw new AssertionError("request changed");
        String explicit = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        if (!new HttpClient(explicit).request().headers().firstValue("traceparent").orElse("").equals(explicit))
            throw new AssertionError("explicit overwritten");
        InstrumentationProbeSupport.finish(scope);
        InstrumentationProbeSupport.assertIdle();
        if (!Recorder.armNext()) throw new AssertionError();
        servlet.doGet(new Request(outgoing), new RecorderTest.FakeResponse());
        InstrumentationProbeSupport.assertIdle();
        if (Recorder.isTracing()) throw new AssertionError("scope leaked");
        fixture.osf.Business.fail = true;
        if (!Recorder.armNext()) throw new AssertionError();
        try { servlet.doPost(new Request(outgoing), new RecorderTest.FakeResponse()); throw new AssertionError("failure swallowed"); }
        catch (IllegalStateException expected) { if (!expected.getMessage().equals("osf-business-failure")) throw expected; }
        InstrumentationProbeSupport.assertIdle();
        if (Recorder.isTracing()) throw new AssertionError("failed scope leaked");
        fixture.osf.Business.fail = false;
        servlet.doPost(new Request(outgoing), new RecorderTest.FakeResponse());
        System.out.println("OSF_PROBE_OK");
        System.exit(0);
    }
}
