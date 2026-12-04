package com.github.redebug.plugin;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;

final class ControllerRequestSupport {
    static HttpRequest request(String method, String url, String headers, String body, String requestId) {
        return request(method, url, headers, body, requestId, RequestReplayer.REQUEST_TIMEOUT);
    }

    static HttpRequest request(String method, String url, String headers, String body, String requestId,
                               Duration timeout) {
        URI uri = URI.create(url.trim());
        RequestReplayer.validateBaseUrl(uri.getScheme() + "://" + uri.getRawAuthority());
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null || url.contains("{") || url.contains("}"))
            throw new IllegalArgumentException(ReDebugBundle.message("controller.credentials"));
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(timeout);
        for (String line : headers.split("\\R")) {
            if (line.isBlank()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException(ReDebugBundle.message("controller.headerFormat"));
            String name = line.substring(0, colon).trim();
            if (name.equalsIgnoreCase("X-ReDebug-Request-ID"))
                throw new IllegalArgumentException(ReDebugBundle.message("controller.managedHeader"));
            request.header(name, line.substring(colon + 1).trim());
        }
        if (!requestId.isEmpty()) request.header("X-ReDebug-Request-ID", requestId);
        return request.method(method, body.isEmpty() ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build();
    }
}
