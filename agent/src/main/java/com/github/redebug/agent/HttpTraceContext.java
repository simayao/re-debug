package com.github.redebug.agent;

import java.util.*;

/** A recording's W3C identity. Application-supplied outbound identities always take precedence. */
final class HttpTraceContext {
    final String traceId, spanId, parentSpanId, flags;
    private HttpTraceContext(String traceId, String spanId, String parentSpanId, String flags) {
        this.traceId = traceId; this.spanId = spanId; this.parentSpanId = parentSpanId; this.flags = flags;
    }
    static HttpTraceContext create(Map<String, List<String>> headers) {
        String parent = null;
        for (Map.Entry<String, List<String>> header : headers.entrySet())
            if (header.getKey().equalsIgnoreCase("traceparent") && header.getValue().size() == 1) parent = header.getValue().get(0);
        if (!valid(parent)) parent = null;
        return new HttpTraceContext(parent == null ? random() : parent.substring(3, 35), random().substring(0, 16),
            parent == null ? "" : parent.substring(36, 52), parent == null ? "01" : parent.substring(53, 55));
    }
    static boolean valid(String parent) {
        return parent != null && parent.matches("[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
            && !parent.startsWith("ff-") && !parent.substring(3, 35).equals("00000000000000000000000000000000")
            && !parent.substring(36, 52).equals("0000000000000000");
    }
    String outgoing() { return "00-" + traceId + "-" + spanId + "-" + flags; }
    private static String random() { return UUID.randomUUID().toString().replace("-", ""); }
}
