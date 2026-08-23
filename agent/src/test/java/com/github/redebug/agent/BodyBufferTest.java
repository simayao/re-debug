package com.github.redebug.agent;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BodyBufferTest {
    @Test
    void truncatesWithoutChangingTheApplicationRead() {
        RequestCapture.BodyBuffer buffer = new RequestCapture.BodyBuffer(4);

        buffer.append("abcdef".getBytes(StandardCharsets.UTF_8), 0, 6);

        assertArrayEquals("abcd".getBytes(StandardCharsets.UTF_8), buffer.bytes());
        assertTrue(buffer.truncated());
    }
}
