package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpTraceContextTest {
    @Test void continuesValidParentWithNewSpanAndPreservesFlags() {
        String trace = "0123456789abcdef0123456789abcdef", parent = "0123456789abcdef";
        HttpTraceContext context = HttpTraceContext.create(Collections.singletonMap("Traceparent", Collections.singletonList("00-" + trace + "-" + parent + "-00")));
        assertEquals(trace, context.traceId); assertEquals(parent, context.parentSpanId);
        assertNotEquals(parent, context.spanId); assertTrue(HttpTraceContext.valid(context.outgoing())); assertTrue(context.outgoing().endsWith("-00"));
    }
    @Test void invalidOrRedactedParentGeneratesIndependentIdentity() {
        for (String parent : Arrays.asList("<redacted>", "ff-0123456789abcdef0123456789abcdef-0123456789abcdef-01",
                "00-00000000000000000000000000000000-0123456789abcdef-01", "invalid")) {
            HttpTraceContext context = HttpTraceContext.create(Collections.singletonMap("traceparent", Collections.singletonList(parent)));
            assertEquals("", context.parentSpanId); assertTrue(HttpTraceContext.valid(context.outgoing()));
        }
        HttpTraceContext first = HttpTraceContext.create(Collections.emptyMap()), second = HttpTraceContext.create(Collections.emptyMap());
        assertNotEquals(first.traceId, second.traceId);
    }
    @Test void disabledConfigurationRemainsDefault() {
        assertFalse(AgentConfig.parse(null).propagateHttpTrace);
        assertTrue(AgentConfig.parse("propagateHttpTrace=true").propagateHttpTrace);
        assertNull(Recorder.outgoingTraceparent());
    }
}
