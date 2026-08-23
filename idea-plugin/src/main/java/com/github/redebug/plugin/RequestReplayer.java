package com.github.redebug.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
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
    }

    private RequestReplayer() {}

    static String replay(RecordingSummary recording, String baseUrl) throws IOException, InterruptedException {
        byte[] body = Files.readAllBytes(recording.directory.resolve("request-body.bin"));
        URI target = targetUri(recording.url(), baseUrl);
        HttpRequest.Builder request = HttpRequest.newBuilder(target)
            .timeout(Duration.ofSeconds(60));
        addHeaders(request, recording);
        request.method(recording.method(),
            body.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));

        HttpResponse<byte[]> response = HttpClient.newHttpClient()
            .send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        byte[] responseBody = response.body();
        int visible = Math.min(responseBody.length, 64 * 1024);
        return "HTTP " + response.statusCode() + "\n\n"
            + new String(responseBody, 0, visible, StandardCharsets.UTF_8)
            + (responseBody.length > visible ? "\n\n[response truncated]" : "");
    }

    private static URI targetUri(String original, String baseUrl) {
        URI originalUri = URI.create(original);
        if (baseUrl == null || baseUrl.trim().isEmpty()) return originalUri;
        URI base = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
        String path = originalUri.getRawPath();
        if (path.startsWith("/")) path = path.substring(1);
        String relative = path + (originalUri.getRawQuery() == null ? "" : "?" + originalUri.getRawQuery());
        return base.resolve(relative);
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
            if (SKIPPED_HEADERS.contains(name.toLowerCase()) || "<redacted>".equals(value)) continue;
            request.header(name, value);
        }
    }

    private static String decode(Base64.Decoder decoder, String value) {
        return new String(decoder.decode(value), StandardCharsets.UTF_8);
    }
}
