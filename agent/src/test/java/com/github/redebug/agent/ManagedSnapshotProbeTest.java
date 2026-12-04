package com.github.redebug.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ManagedSnapshotProbeTest {
    private Field preparationField;
    private Object previousPreparation;
    private LineTraceTransformer transformer;
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicBoolean failEnumeration = new AtomicBoolean();
    @BeforeEach void setup() throws Exception {
        preparationField = InstrumentationPreparation.class.getDeclaredField("current"); preparationField.setAccessible(true);
        previousPreparation = preparationField.get(null);
        String includes = Base64.getUrlEncoder().withoutPadding().encodeToString("fixture".getBytes(StandardCharsets.UTF_8));
        String methods = Base64.getUrlEncoder().withoutPadding().encodeToString("*#other".getBytes(StandardCharsets.UTF_8));
        AgentConfig config = AgentConfig.parse("include64=" + includes + ";includeMethods64=" + methods);
        transformer = new LineTraceTransformer(config);
        Instrumentation instrumentation = (Instrumentation) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Instrumentation.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getAllLoadedClasses":
                    if (failEnumeration.get()) throw new SecurityException("enumeration denied");
                    return new Class<?>[]{fixture.SamplingLoopFixture.class};
                case "isModifiableClass": case "isRetransformClassesSupported": return true;
                case "retransformClasses":
                    if (failures.getAndUpdate(value -> Math.max(0, value - 1)) > 0) throw new UnmodifiableClassException("test failure");
                    return null;
                default: throw new UnsupportedOperationException(method.getName());
            }
        });
        InstrumentationPreparation.initialize(instrumentation, config, transformer);
    }
    @AfterEach void cleanup() throws Exception {
        try { failures.set(0); failEnumeration.set(false); SnapshotProbe.clearManaged(); }
        finally { preparationField.set(null, previousPreparation); }
    }
    @Test void hitLimitRestoresInstrumentationWithoutEnablingUnfilteredCapture() throws Exception {
        SnapshotProbe.installManaged("fixture.SamplingLoopFixture", "calculate", -1, 1, 60);
        assertNotNull(transformer.dynamicTarget());
        assertTrue(SnapshotProbe.allow("fixture.SamplingLoopFixture", "calculate", 5));
        awaitCleanup("restored");
        assertNull(transformer.dynamicTarget());
        assertTrue(status().get("enabled").getAsBoolean()); assertFalse(status().get("active").getAsBoolean());
        assertFalse(SnapshotProbe.allow("fixture.SamplingLoopFixture", "calculate", 5));
        SnapshotProbe.clearManaged(); assertTrue(SnapshotProbe.allow("anything", "anything", 1));
    }
    @Test void expirationRestoresInstrumentationWithoutARequest() throws Exception {
        SnapshotProbe.installManaged("fixture.SamplingLoopFixture", "calculate", -1, 5, 1);
        awaitCleanup("restored");
        assertNull(transformer.dynamicTarget()); assertFalse(status().get("active").getAsBoolean());
    }
    @Test void queuedCleanupCannotUndoAReplacementProbe() throws Exception {
        Field lifecycle = SnapshotProbe.class.getDeclaredField("LIFECYCLE"); lifecycle.setAccessible(true);
        synchronized (lifecycle.get(null)) {
            SnapshotProbe.installManaged("fixture.SamplingLoopFixture", "calculate", -1, 1, 60);
            assertTrue(SnapshotProbe.allow("fixture.SamplingLoopFixture", "calculate", 5));
            SnapshotProbe.installManaged("fixture.SamplingLoopFixture", "newMethod", -1, 10, 60);
        }
        Field cleanup = SnapshotProbe.class.getDeclaredField("CLEANUP"); cleanup.setAccessible(true);
        ((ScheduledThreadPoolExecutor) cleanup.get(null)).submit(() -> {}).get(5, TimeUnit.SECONDS);
        assertTrue(transformer.dynamicTarget().matches("fixture.SamplingLoopFixture", "newMethod"));
        assertTrue(status().get("active").getAsBoolean()); assertEquals("scheduled", status().get("dynamicCleanup").getAsString());
    }
    @Test void failedAutomaticCleanupIsVisibleAndCanBeRetriedByClear() throws Exception {
        SnapshotProbe.installManaged("fixture.SamplingLoopFixture", "calculate", -1, 1, 60);
        failures.set(1); assertTrue(SnapshotProbe.allow("fixture.SamplingLoopFixture", "calculate", 5));
        awaitCleanup("failed");
        assertNotNull(transformer.dynamicTarget()); assertTrue(status().has("dynamicCleanupError"));
        SnapshotProbe.clearManaged(); assertNull(transformer.dynamicTarget());
    }
    @Test void unexpectedRuntimeFailureIsVisibleAndCanBeRetried() throws Exception {
        SnapshotProbe.installManaged("fixture.SamplingLoopFixture", "calculate", -1, 1, 60);
        failEnumeration.set(true); assertTrue(SnapshotProbe.allow("fixture.SamplingLoopFixture", "calculate", 5));
        awaitCleanup("failed");
        assertEquals("enumeration denied", status().get("dynamicCleanupError").getAsString());
        failEnumeration.set(false); SnapshotProbe.clearManaged(); assertNull(transformer.dynamicTarget());
    }
    private static JsonObject status() { return JsonParser.parseString(SnapshotProbe.json()).getAsJsonObject(); }
    private static void awaitCleanup(String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5); JsonObject state;
        do {
            state = status(); if (expected.equals(state.get("dynamicCleanup").getAsString())) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Expected " + expected + ": " + state);
    }
}
