package com.github.redebug.agent;

import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.BiPredicate;

/** Java 8 loadable bridge: Java 11 HTTP APIs are accessed only on their rewritten call paths. */
public final class HttpTracePropagation {
    private HttpTracePropagation() {}

    private static void prepare(URLConnection connection) {
        String trace = Recorder.outgoingTraceparent();
        if (trace == null || !(connection instanceof HttpURLConnection)) return;
        try {
            for (String name : connection.getRequestProperties().keySet()) if ("traceparent".equalsIgnoreCase(name)) return;
            connection.setRequestProperty("traceparent", trace);
        } catch (Throwable ignored) { /* Connected/read-only clients keep their original behavior. */ }
    }
    public static InputStream getInputStream(URLConnection connection) throws IOException { prepare(connection); return connection.getInputStream(); }
    public static OutputStream getOutputStream(URLConnection connection) throws IOException { prepare(connection); return connection.getOutputStream(); }
    public static void connect(URLConnection connection) throws IOException { prepare(connection); connection.connect(); }
    public static int getResponseCode(HttpURLConnection connection) throws IOException { prepare(connection); return connection.getResponseCode(); }

    /** Keep OSF's URI, body publisher, timeout and operation-context headers on the original builder. */
    public static void jdkRequestBuilder(Object builder) {
        String trace = Recorder.outgoingTraceparent();
        if (trace == null || builder == null) return;
        try {
            Class<?> builderType = Class.forName("java.net.http.HttpRequest$Builder");
            Object request = builderType.getMethod("build").invoke(builder);
            Object headers = Class.forName("java.net.http.HttpRequest").getMethod("headers").invoke(request);
            Optional<?> existing = (Optional<?>) Class.forName("java.net.http.HttpHeaders")
                .getMethod("firstValue", String.class).invoke(headers, "traceparent");
            if (!existing.isPresent()) builderType.getMethod("header", String.class, String.class)
                .invoke(builder, "traceparent", trace);
        } catch (Throwable ignored) { /* Unsupported OSF versions retain their original behavior. */ }
    }

    /** Invoked immediately before Spring's framework-owned request executes. */
    @SuppressWarnings("unchecked")
    public static void springRequest(Object request) {
        String trace = Recorder.outgoingTraceparent();
        if (trace == null) return;
        try {
            Class<?> type = Class.forName("org.springframework.http.HttpMessage", false, request.getClass().getClassLoader());
            Map<String, List<String>> headers = (Map<String, List<String>>) type.getMethod("getHeaders").invoke(request);
            for (String name : headers.keySet()) if ("traceparent".equalsIgnoreCase(name)) return;
            headers.put("traceparent", Collections.singletonList(trace));
        } catch (Throwable ignored) { /* Instrumentation must not replace the business result. */ }
    }

    public static Object send(Object client, Object request, Object handler) throws Throwable {
        return invokeClient(client, "send", request, handler, null, false);
    }
    public static Object sendAsync(Object client, Object request, Object handler) throws Throwable {
        return invokeClient(client, "sendAsync", request, handler, null, false);
    }
    public static Object sendAsync(Object client, Object request, Object handler, Object pushHandler) throws Throwable {
        return invokeClient(client, "sendAsync", request, handler, pushHandler, true);
    }

    private static Object invokeClient(Object client, String method, Object request, Object handler, Object pushHandler, boolean push) throws Throwable {
        Objects.requireNonNull(client, "client");
        Class<?> requestType = Class.forName("java.net.http.HttpRequest");
        Class<?> handlerType = Class.forName("java.net.http.HttpResponse$BodyHandler");
        Class<?> clientType = Class.forName("java.net.http.HttpClient");
        Object propagated = copyRequest(request, requestType);
        try {
            if (!push) return clientType.getMethod(method, requestType, handlerType).invoke(client, propagated, handler);
            return clientType.getMethod(method, requestType, handlerType, Class.forName("java.net.http.HttpResponse$PushPromiseHandler"))
                .invoke(client, propagated, handler, pushHandler);
        } catch (InvocationTargetException business) { throw business.getCause(); }
    }

    @SuppressWarnings("unchecked")
    private static Object copyRequest(Object request, Class<?> type) {
        String trace = Recorder.outgoingTraceparent();
        if (trace == null || request == null || !request.getClass().getName().startsWith("jdk.internal.net.http.")) return request;
        try {
            Object headers = type.getMethod("headers").invoke(request);
            Optional<String> existing = (Optional<String>) Class.forName("java.net.http.HttpHeaders")
                .getMethod("firstValue", String.class).invoke(headers, "traceparent");
            if (existing.isPresent()) return request;
            Class<?> builderType = Class.forName("java.net.http.HttpRequest$Builder");
            Object builder;
            try {
                builder = type.getMethod("newBuilder", type, BiPredicate.class).invoke(null, request, (BiPredicate<String, String>) (name, value) -> true);
            } catch (NoSuchMethodException java11) {
                builder = type.getMethod("newBuilder", URI.class).invoke(null, type.getMethod("uri").invoke(request));
                Map<String, List<String>> map = (Map<String, List<String>>) Class.forName("java.net.http.HttpHeaders").getMethod("map").invoke(headers);
                for (Map.Entry<String, List<String>> entry : map.entrySet())
                    for (String value : entry.getValue()) builderType.getMethod("header", String.class, String.class).invoke(builder, entry.getKey(), value);
                for (String option : new String[]{"version", "timeout"}) {
                    Optional<?> value = (Optional<?>) type.getMethod(option).invoke(request);
                    if (value.isPresent()) builderType.getMethod(option, Class.forName(option.equals("version")
                        ? "java.net.http.HttpClient$Version" : "java.time.Duration")).invoke(builder, value.get());
                }
                builderType.getMethod("expectContinue", boolean.class).invoke(builder, type.getMethod("expectContinue").invoke(request));
                Object body = ((Optional<?>) type.getMethod("bodyPublisher").invoke(request)).orElse(null);
                if (body == null) body = Class.forName("java.net.http.HttpRequest$BodyPublishers").getMethod("noBody").invoke(null);
                builderType.getMethod("method", String.class, Class.forName("java.net.http.HttpRequest$BodyPublisher"))
                    .invoke(builder, type.getMethod("method").invoke(request), body);
            }
            builderType.getMethod("header", String.class, String.class).invoke(builder, "traceparent", trace);
            return builderType.getMethod("build").invoke(builder);
        } catch (Throwable unavailable) { return request; }
    }
}
