package com.github.redebug.agent;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
