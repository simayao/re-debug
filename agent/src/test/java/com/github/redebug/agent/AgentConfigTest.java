package com.github.redebug.agent;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import net.bytebuddy.description.type.TypeDescription;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AgentConfigTest {
    @Test
    void parsesEncodedPathsAndLimits() {
        String output = "/tmp/a path/recordings";
        String packages = "com.acme.orders, com.acme.shared";
        String arguments = "output64=" + encode(output)
            + ";include64=" + encode(packages)
            + ";port=64001;token=secret;stackMode=full;maxBodyBytes=4096;maxEvents=5000";

        AgentConfig config = AgentConfig.parse(arguments);

        assertEquals(output, config.outputDirectory.toString());
        assertEquals(64001, config.controlPort);
        assertEquals("secret", config.token);
        assertEquals(AgentConfig.StackMode.FULL, config.stackMode);
        assertEquals(4096, config.maxBodyBytes);
        assertEquals(5000, config.maxEvents);
        assertEquals(2, config.includePrefixes.size());
        assertEquals("com.acme.orders", config.includePrefixes.get(0));
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void requiresExplicitApplicationPackagesAndHonorsPackageBoundaries() {
        assertFalse(AgentConfig.parse(null).includes("com.acme.Service"));
        AgentConfig config = AgentConfig.parse("include64=" + encode("com.acme,com.other."));
        assertTrue(config.includes("com.acme.Service"));
        assertTrue(config.includes("com.acme.nested.Service"));
        assertTrue(config.includes("com.other.Service"));
        assertFalse(config.includes("com.acmeevil.Service"));
        assertFalse(config.includes("com.acme.Service$$Proxy"));
    }

    @Test
    void neverInstrumentsRuntimeOrInstrumentationLibrariesEvenWhenExplicitlyIncluded() {
        for (String prefix : new String[] { "java", "javax", "jakarta", "jdk", "sun", "com.sun",
            "net.bytebuddy", "org.objectweb.asm", "com.github.redebug.agent", "org.junit", "org.gradle" }) {
            AgentConfig config = AgentConfig.parse("include64=" + encode(prefix));
            assertFalse(config.includes(prefix + ".Example"), prefix);
        }
    }

    @Test
    void byteBuddyUsesTheSameApplicationClassPolicy() {
        AgentConfig config = AgentConfig.parse("include64=" + encode("com.acme,java,net.bytebuddy"));
        ReDebugAgent.ApplicationTypeMatcher matcher = new ReDebugAgent.ApplicationTypeMatcher(config);
        for (String name : new String[] { "com.acme.Service", "com.acmeevil.Service", "java.util.Example", "net.bytebuddy.Example" }) {
            TypeDescription type = new TypeDescription.Latent(name, 1, TypeDescription.Generic.OBJECT);
            assertEquals(config.includes(name), matcher.matches(type), name);
        }
    }

    @Test
    void boundsAsyncWaitAndPendingTaskCount() {
        AgentConfig defaults = AgentConfig.parse(null);
        assertEquals(30_000L, defaults.asyncWaitMillis);
        assertEquals(1024, defaults.maxAsyncTasks);
        AgentConfig minimum = AgentConfig.parse("asyncWaitMillis=-1;maxAsyncTasks=0");
        assertEquals(100L, minimum.asyncWaitMillis);
        assertEquals(1, minimum.maxAsyncTasks);
        AgentConfig maximum = AgentConfig.parse("asyncWaitMillis=999999999;maxAsyncTasks=999999999");
        assertEquals(3_600_000L, maximum.asyncWaitMillis);
        assertEquals(100_000, maximum.maxAsyncTasks);
    }
}
