package com.github.redebug.standalone;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** One SSH subprocess, one local loopback forwarding port. */
final class SshTunnel implements AutoCloseable {
    private final Process process;
    private final int port;
    private final StringBuilder errors = new StringBuilder();

    private SshTunnel(Process process, int port) {
        this.process = process; this.port = port;
        Thread reader = new Thread(() -> {
            try (InputStream input = process.getErrorStream()) {
                byte[] buffer = new byte[1024]; int count;
                while ((count = input.read(buffer)) != -1) synchronized (errors) {
                    if (errors.length() < 8192) errors.append(new String(buffer, 0, Math.min(count, 8192 - errors.length()), StandardCharsets.UTF_8));
                }
            } catch (IOException ignored) { }
        }, "redebug-ssh-errors");
        reader.setDaemon(true); reader.start();
    }

    static SshTunnel connect(String host, int sshPort, int agentPort) throws IOException, InterruptedException {
        return connect(host, sshPort, agentPort, null);
    }

    static SshTunnel connect(String host, int sshPort, int agentPort, java.nio.file.Path config) throws IOException, InterruptedException {
        validateHost(host, sshPort);
        if (agentPort < 1 || agentPort > 65535) throw new IllegalArgumentException("端口必须在 1–65535 之间");
        int localPort;
        try (ServerSocket available = new ServerSocket()) {
            available.bind(new InetSocketAddress("127.0.0.1", 0)); localPort = available.getLocalPort();
        }
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("ssh"); if (config != null) { command.add("-F"); command.add(config.toAbsolutePath().toString()); }
        java.util.Collections.addAll(command, "-N", "-T", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes", "-o", "ExitOnForwardFailure=yes", "-o", "ConnectTimeout=8", "-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=2", "-p", Integer.toString(sshPort), "-L", "127.0.0.1:" + localPort + ":127.0.0.1:" + agentPort, "--", host);
        Process process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        SshTunnel tunnel = new SshTunnel(process, localPort);
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        try {
            while (System.nanoTime() < deadline) {
                if (!process.isAlive()) throw new IOException("SSH 连接失败: " + tunnel.errorText());
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress("127.0.0.1", localPort), 150);
                    if (!process.isAlive()) throw new IOException("SSH 连接已关闭: " + tunnel.errorText());
                    return tunnel;
                } catch (java.net.ConnectException | java.net.SocketTimeoutException unavailable) { Thread.sleep(100); }
            }
            throw new IOException("SSH 连接超时: " + tunnel.errorText());
        } catch (IOException | InterruptedException failure) { tunnel.close(); throw failure; }
    }
    static void validateHost(String host, int sshPort) {
        if (host == null || !host.matches("[A-Za-z0-9_.-]+(?:@[A-Za-z0-9_.-]+)?") || host.startsWith("-"))
            throw new IllegalArgumentException("SSH 地址应为 hostname 或 user@hostname");
        if (sshPort < 1 || sshPort > 65535) throw new IllegalArgumentException("SSH 端口必须在 1–65535 之间");
    }
    int port() { return port; }
    boolean isAlive() { return process.isAlive(); }
    String errorText() { synchronized (errors) { return errors.toString().trim(); } }
    @Override public void close() {
        process.destroy();
        try { if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly(); }
        catch (InterruptedException e) { process.destroyForcibly(); Thread.currentThread().interrupt(); }
    }
}
