package com.github.redebug.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

final class RequestReplayer {
    private static final Set<String> SKIPPED_HEADERS = new HashSet<String>();

    static {
        SKIPPED_HEADERS.add("host");
        SKIPPED_HEADERS.add("content-length");
        SKIPPED_HEADERS.add("connection");
        SKIPPED_HEADERS.add("transfer-encoding");
        SKIPPED_HEADERS.add("expect");
        SKIPPED_HEADERS.add("x-redebug-request-id");
    }

    private RequestReplayer() {}

    static String replay(RecordingSummary recording, String baseUrl) throws IOException, InterruptedException {
        return replay(recording, baseUrl, "");
    }

    static String replay(RecordingSummary recording, String baseUrl, String requestId) throws IOException, InterruptedException {
        validateRecording(recording);
        byte[] body = Files.readAllBytes(recording.directory.resolve("request-body.bin"));
        URI target = targetUri(recording.url(), baseUrl);
        HttpRequest.Builder request = HttpRequest.newBuilder(target)
            .timeout(Duration.ofSeconds(60));
        addHeaders(request, recording);
        if (!requestId.isEmpty()) request.header("X-ReDebug-Request-ID", requestId);
        request.method(recording.method(),
            body.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));

        return send(request.build());
    }

    static String send(HttpRequest request) throws IOException, InterruptedException {
        URI target = request.uri();
        HttpClient.Builder client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10));
        String host = target.getHost();
        if ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
            || "[::1]".equals(host) || "::1".equals(host)) {
            client.proxy(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) { return Collections.singletonList(Proxy.NO_PROXY); }
                @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
            });
        }
        HttpResponse<byte[]> response = client.build()
            .send(request, info -> new LimitedResponseSubscriber(64 * 1024));
        byte[] responseBody = response.body();
        int visible = Math.min(responseBody.length, 64 * 1024);
        return "HTTP " + response.statusCode() + "\n\n"
            + new String(responseBody, 0, visible, StandardCharsets.UTF_8)
            + (responseBody.length > visible ? "\n\n[response truncated]" : "");
    }

    static void validateRecording(RecordingSummary recording) throws IOException {
        if (Boolean.parseBoolean(recording.metadata.getProperty("request.redacted", "false")))
            throw new IOException("The recorded query or body contains redacted values. Provide a fresh request instead of replaying placeholders.");
        if (Boolean.parseBoolean(recording.metadata.getProperty("request.metadata.truncated", "false"))) {
            throw new IOException("The recorded request URL or headers were truncated. An incomplete request cannot be replayed.");
        }
        if (Boolean.parseBoolean(recording.metadata.getProperty("request.body.truncated", "false"))) {
            throw new IOException("The recorded request body was truncated. Record again with a larger body limit before replaying.");
        }
        if (!Files.isRegularFile(recording.directory.resolve("request-body.bin"))
            || !Files.isRegularFile(recording.directory.resolve("request-headers.properties"))) {
            throw new IOException("Recording is missing the request body or headers required for replay.");
        }
    }

    static URI validateBaseUrl(String value) {
        URI uri = httpUri(value.trim());
        if (uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Replay base URL must not contain credentials, a query or a fragment.");
        }
        return uri;
    }

    private static URI httpUri(String value) {
        URI uri = URI.create(value);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
            || uri.getHost() == null || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Replay URL must be an absolute HTTP or HTTPS URL with a valid host and port.");
        }
        return uri;
    }

    static URI targetUri(String original, String baseUrl) {
        URI originalUri = httpUri(original);
        if (baseUrl == null || baseUrl.trim().isEmpty()) return originalUri;
        URI base = validateBaseUrl(baseUrl);
        String prefix = base.getRawPath();
        if (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
        String path = originalUri.getRawPath();
        return URI.create(base.getScheme() + "://" + base.getRawAuthority() + prefix + path
            + (originalUri.getRawQuery() == null ? "" : "?" + originalUri.getRawQuery()));
    }

    private static void addHeaders(HttpRequest.Builder request, RecordingSummary recording) throws IOException {
        Properties headers = new Properties();
        try (InputStream input = Files.newInputStream(recording.directory.resolve("request-headers.properties"))) {
            headers.load(input);
        }
        Base64.Decoder decoder = Base64.getUrlDecoder();
        int count = Integer.parseInt(headers.getProperty("header.count", "0"));
        for (int index = 0; index < count; index++) {
            String name = decode(decoder, headers.getProperty("header." + index + ".name64", ""));
            String value = decode(decoder, headers.getProperty("header." + index + ".value64", ""));
            if (SKIPPED_HEADERS.contains(name.toLowerCase(Locale.ROOT)) || "<redacted>".equals(value)) continue;
            request.header(name, value);
        }
    }

    private static String decode(Base64.Decoder decoder, String value) {
        return new String(decoder.decode(value), StandardCharsets.UTF_8);
    }
}
