package com.amarsoft.osf.client;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;

/** Contract fixture for the private OSF 3.3 builder method inspected in the local dependency. */
public class HttpClient {
    private final String explicit;
    public HttpClient(String explicit) { this.explicit = explicit; }
    private HttpRequest.Builder requestBuilder(String url) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(3)).POST(HttpRequest.BodyPublishers.noBody())
            .header("OSF-Test", "preserved");
        if (explicit != null) builder.header("traceparent", explicit);
        return builder;
    }
    public HttpRequest request() {
        return requestBuilder("http://localhost/osf/service")
            .POST(HttpRequest.BodyPublishers.ofString("osf-body")).build();
    }
}
