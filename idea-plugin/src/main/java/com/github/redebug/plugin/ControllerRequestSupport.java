package com.github.redebug.plugin;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;

final class ControllerRequestSupport {
    static HttpRequest request(String method, String url, String headers, String body, String requestId) {
        URI uri = URI.create(url.trim());
        RequestReplayer.validateBaseUrl(uri.getScheme() + "://" + uri.getRawAuthority());
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null || url.contains("{") || url.contains("}"))
            throw new IllegalArgumentException("请移除 URL 凭据、片段并替换所有路径变量。");
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60));
        for (String line : headers.split("\\R")) {
            if (line.isBlank()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("请求头格式应为 Name: Value");
            String name = line.substring(0, colon).trim();
            if (name.equalsIgnoreCase("X-ReDebug-Request-ID"))
                throw new IllegalArgumentException("X-ReDebug-Request-ID 由插件管理。");
            request.header(name, line.substring(colon + 1).trim());
        }
        if (!requestId.isEmpty()) request.header("X-ReDebug-Request-ID", requestId);
        return request.method(method, body.isEmpty() ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build();
    }
}
