package com.github.redebug.plugin;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/** Waits for a matching recorder and for the configured local HTTP listener. */
final class LocalApplicationReadiness {
    private LocalApplicationReadiness() {}

    static void requireLocalHttp(URI target) {
        String host = target.getHost();
        if ((!"http".equals(target.getScheme()) && !"https".equals(target.getScheme()))
                || host == null || !List.of("localhost", "127.0.0.1", "[::1]").contains(host.toLowerCase(java.util.Locale.ROOT))
                || target.getUserInfo() != null || target.getPort() > 65535 || target.getPort() == 0) {
            throw new IllegalArgumentException("Debug readiness requires a local HTTP(S) URL");
        }
    }

    static AgentEndpoint await(long pid, Path recordings, URI target, Duration timeout)
            throws IOException, InterruptedException, TimeoutException {
        requireLocalHttp(target);
        long deadline = System.nanoTime() + timeout.toNanos();
        boolean foundRecorder = false;
        do {
            if (ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isEmpty()) {
                throw new IllegalStateException("The IDEA application exited before it was ready");
            }
            List<AgentEndpoint> matches = AgentEndpoint.discover(recordings).stream()
                .filter(endpoint -> endpoint.pid() == pid).toList();
            if (matches.size() > 1) throw new IllegalStateException("Multiple ReDebug Agents match this process");
            if (!matches.isEmpty()) {
                foundRecorder = true;
                if (listening(target)) return matches.get(0);
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new TimeoutException(foundRecorder ? "The local HTTP listener did not become available"
            : "The IDEA process did not publish a ReDebug Agent. Check Agent injection and the Run/Debug console.");
    }

    private static boolean listening(URI target) {
        int port = target.getPort() >= 0 ? target.getPort() : ("https".equals(target.getScheme()) ? 443 : 80);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.getHost(), port), 200);
            return true;
        } catch (IOException unavailable) {
            return false;
        }
    }
}
