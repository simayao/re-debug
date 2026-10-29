package com.github.redebug.sample;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** Local two-service fixture for propagation and request-preservation acceptance. */
@RestController
public class TraceDiagnosticsController {
    @GetMapping("/trace/hop")
    public String hop(@RequestParam String target, @RequestParam(defaultValue = "url") String client,
                      @RequestParam(defaultValue = "") String existing) throws Exception {
        URI uri = URI.create(target);
        if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || !"/trace/echo".equals(uri.getPath()))
            throw new IllegalArgumentException("This fixture accepts a loopback trace echo endpoint only");
        String body = "trace-probe-汉字";
        if (client.equals("url")) {
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setConnectTimeout(5000); connection.setReadTimeout(5000);
            connection.setRequestMethod("POST"); connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "text/plain;charset=UTF-8"); connection.setRequestProperty("X-Probe", "preserved");
            if (!existing.isEmpty()) connection.setRequestProperty("Traceparent", existing);
            try {
                try (var output = connection.getOutputStream()) { output.write(body.getBytes(StandardCharsets.UTF_8)); }
                try (var input = connection.getInputStream()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
            } finally { connection.disconnect(); }
        }
        if (client.equals("spring")) {
            HttpHeaders headers = new HttpHeaders(); headers.setContentType(new MediaType("text", "plain", StandardCharsets.UTF_8));
            headers.set("X-Probe", "preserved"); if (!existing.isEmpty()) headers.set("traceparent", existing);
            return new RestTemplate().postForObject(uri, new HttpEntity<>(body, headers), String.class);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
            .header("Content-Type", "text/plain;charset=UTF-8").header("X-Probe", "preserved")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (!existing.isEmpty()) builder.header("traceparent", existing);
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpRequest request = builder.build();
        return client.equals("jdkAsync") ? http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).join().body()
            : http.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    @PostMapping("/trace/echo")
    public Map<String, String> echo(HttpServletRequest request, @RequestBody String body) {
        return Map.of("traceparent", String.valueOf(request.getHeader("traceparent")), "method", request.getMethod(),
            "body", body, "custom", String.valueOf(request.getHeader("X-Probe")));
    }
}
