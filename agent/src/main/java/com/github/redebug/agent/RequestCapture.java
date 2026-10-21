package com.github.redebug.agent;

import net.bytebuddy.dynamic.loading.ClassInjector;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public final class RequestCapture {
    private static final Map<ClassLoader, Map<String, Class<?>>> INJECTED_WRAPPERS =
        new WeakHashMap<ClassLoader, Map<String, Class<?>>>();

    private final Object wrappedRequest;
    private final BodyBuffer body;
    private final String method;
    private final String url;
    private final Map<String, List<String>> headers;
    private final boolean metadataTruncated;
    private boolean redacted;

    private RequestCapture(Object wrappedRequest, BodyBuffer body, String method, String url,
                           Map<String, List<String>> headers, boolean metadataTruncated) {
        this.wrappedRequest = wrappedRequest;
        this.body = body;
        this.method = method;
        this.url = url;
        this.headers = headers;
        this.metadataTruncated = metadataTruncated;
    }

    public static RequestCapture wrap(Object request, int maxBodyBytes) {
        BodyBuffer body = new BodyBuffer(maxBodyBytes);
        Object wrapped = createWrapper(request, body);
        String method = invokeString(request, "getMethod");
        String url = requestUrl(request);
        boolean[] truncated = { (method != null && method.length() > 64) || url.length() > 4096 };
        Map<String, List<String>> headers = readHeaders(request, truncated);
        return new RequestCapture(wrapped, body, bounded(method, 64), bounded(url, 4096), headers, truncated[0]);
    }

    RequestCapture freeze(int bodyLimit) {
        byte[] bytes = body.bytes();
        String contentType = "";
        for (Map.Entry<String, List<String>> entry : headers.entrySet())
            if ("content-type".equalsIgnoreCase(entry.getKey()) && !entry.getValue().isEmpty()) contentType = entry.getValue().get(0);
        byte[] sanitized = Recorder.redaction().body(bytes, contentType);
        int query = url.indexOf('?');
        String sanitizedUrl = query < 0 ? url : url.substring(0, query + 1) + Recorder.redaction().query(url.substring(query + 1));
        BodyBuffer frozen = new BodyBuffer(bodyLimit);
        frozen.append(sanitized, 0, sanitized.length);
        if (body.truncated()) frozen.truncated = true;
        RequestCapture copy = new RequestCapture(null, frozen, method, sanitizedUrl, headers, metadataTruncated);
        copy.redacted = redacted || !java.util.Arrays.equals(bytes, sanitized) || !url.equals(sanitizedUrl);
        return copy;
    }

    public Object wrappedRequest() { return wrappedRequest; }
    String method() { return method; }
    String url() { return url; }
    Map<String, List<String>> headers() { return headers; }
    byte[] body() { return body.bytes(); }
    boolean metadataTruncated() { return metadataTruncated; }
    boolean bodyTruncated() { return body.truncated(); }
    boolean redacted() { return redacted; }

    private static Object createWrapper(Object request, BodyBuffer body) {
        if (request == null) return null;
        ClassLoader loader = request.getClass().getClassLoader();
        try {
            Class<?> legacy = Class.forName("javax.servlet.http.HttpServletRequest", false, loader);
            if (legacy.isInstance(request)) {
                return instantiate("com.github.redebug.agent.http.legacy.CapturingRequestWrapper", legacy, request, body);
            }
        } catch (ClassNotFoundException ignored) {
            // Spring Boot 3+ uses jakarta.servlet.
        }
        try {
            Class<?> jakarta = Class.forName("jakarta.servlet.http.HttpServletRequest", false, loader);
            if (jakarta.isInstance(request)) {
                return instantiate("com.github.redebug.agent.http.jakarta.CapturingRequestWrapper", jakarta, request, body);
            }
        } catch (ClassNotFoundException ignored) {
            // A non-servlet request is left untouched.
        } catch (Throwable failure) {
            System.err.println("[ReDebug] Request body capture is unavailable; continuing without a wrapper: " + failure);
        }
        return request;
    }

    private static Object instantiate(String className, Class<?> requestType, Object request, BodyBuffer body) {
        try {
            Class<?> wrapper = wrapperClass(className, request.getClass().getClassLoader());
            Constructor<?> constructor = wrapper.getConstructor(requestType, BodyBuffer.class);
            return constructor.newInstance(request, body);
        } catch (Throwable exception) {
            System.err.println("[ReDebug] Request body capture is unavailable: " + exception);
            return request;
        }
    }

    private static Class<?> wrapperClass(String className, ClassLoader targetLoader) throws IOException, ClassNotFoundException {
        ClassLoader agentLoader = RequestCapture.class.getClassLoader();
        if (targetLoader == agentLoader) {
            return Class.forName(className, true, agentLoader);
        }

        synchronized (INJECTED_WRAPPERS) {
            Map<String, Class<?>> cached = INJECTED_WRAPPERS.get(targetLoader);
            if (cached != null && cached.containsKey(className)) return cached.get(className);

            Map<String, byte[]> definitions = new LinkedHashMap<String, byte[]>();
            definitions.put(className, classBytes(agentLoader, className));
            definitions.put(className + "$CapturingInputStream",
                classBytes(agentLoader, className + "$CapturingInputStream"));

            Map<String, Class<?>> injected = new ClassInjector.UsingReflection(targetLoader).injectRaw(definitions);
            Map<String, Class<?>> combined = cached == null
                ? new HashMap<String, Class<?>>()
                : new HashMap<String, Class<?>>(cached);
            combined.putAll(injected);
            INJECTED_WRAPPERS.put(targetLoader, combined);
            Class<?> wrapper = combined.get(className);
            if (wrapper == null) throw new ClassNotFoundException(className);
            return wrapper;
        }
    }

    private static byte[] classBytes(ClassLoader loader, String className) throws IOException {
        String resource = className.replace('.', '/') + ".class";
        InputStream input = loader.getResourceAsStream(resource);
        if (input == null) throw new IOException("Missing Agent class resource: " + resource);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    private static String requestUrl(Object request) {
        StringBuffer base = (StringBuffer) invoke(request, "getRequestURL");
        String query = invokeString(request, "getQueryString");
        if (base == null) return "";
        return query == null || query.isEmpty() ? base.toString() : base + "?" + query;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> readHeaders(Object request, boolean[] truncated) {
        Map<String, List<String>> headers = new LinkedHashMap<String, List<String>>();
        Object namesValue = invoke(request, "getHeaderNames");
        if (!(namesValue instanceof Enumeration)) return headers;
        Enumeration<String> names = (Enumeration<String>) namesValue;
        int remaining = 8192;
        while (names.hasMoreElements() && remaining > 0 && headers.size() < 100) {
            String name = names.nextElement();
            if (name == null || name.length() > 256 || name.length() > remaining) { truncated[0] = true; break; }
            remaining -= name.length();
            if (isSensitive(name)) {
                headers.put(name, Collections.singletonList("<redacted>"));
                continue;
            }
            Object valuesValue = invoke(request, "getHeaders", new Class<?>[]{String.class}, new Object[]{name});
            List<String> values = new ArrayList<String>();
            if (valuesValue instanceof Enumeration) {
                Enumeration<String> enumeration = (Enumeration<String>) valuesValue;
                while (enumeration.hasMoreElements() && remaining > 0 && values.size() < 100) {
                    String value = enumeration.nextElement();
                    if (value != null && value.length() > Math.min(4096, remaining)) truncated[0] = true;
                    value = bounded(value, Math.min(4096, remaining));
                    remaining -= value.length() + name.length() + 128;
                    values.add(value);
                }
                if (enumeration.hasMoreElements()) truncated[0] = true;
            }
            headers.put(name, values);
        }
        if (names.hasMoreElements()) truncated[0] = true;
        return headers;
    }

    private static String bounded(String value, int length) {
        if (value == null) return "";
        return value.length() <= length ? value : value.substring(0, length);
    }

    private static boolean isSensitive(String name) {
        return Recorder.redaction().sensitive(name) || "authorization".equalsIgnoreCase(name)
            || "proxy-authorization".equalsIgnoreCase(name)
            || "cookie".equalsIgnoreCase(name)
            || "set-cookie".equalsIgnoreCase(name);
    }

    static String invokeString(Object target, String name) {
        Object value = invoke(target, name);
        return value == null ? "" : String.valueOf(value);
    }

    private static Object invoke(Object target, String name) {
        return invoke(target, name, new Class<?>[0], new Object[0]);
    }

    static Object invoke(Object target, String name, Class<?>[] parameterTypes, Object[] arguments) {
        if (target == null) return null;
        try {
            Method method = target.getClass().getMethod(name, parameterTypes);
            return method.invoke(target, arguments);
        } catch (ReflectiveOperationException exception) {
            return null;
        }
    }

    public static final class BodyBuffer {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private boolean truncated;

        public BodyBuffer(int limit) { this.limit = limit; }

        public synchronized void append(int value) {
            if (bytes.size() < limit) bytes.write(value);
            else truncated = true;
        }

        public synchronized void append(byte[] source, int offset, int length) {
            int writable = Math.min(length, limit - bytes.size());
            if (writable > 0) bytes.write(source, offset, writable);
            if (writable < length) truncated = true;
        }

        synchronized byte[] bytes() { return bytes.toByteArray(); }
        synchronized boolean truncated() { return truncated; }
    }
}
