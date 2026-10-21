package com.github.redebug.agent;

/** Exact servlet method/path/header matching, before request wrapping or recording acquisition. */
final class RequestFilter {
    static final RequestFilter ANY = new RequestFilter("", "", "", "");
    final String method, path, header, value;

    RequestFilter(String method, String path, String header, String value) {
        this.method = clean(method); this.path = clean(path);
        this.header = clean(header); this.value = clean(value);
        if (!this.method.isEmpty() && !this.method.matches("[A-Za-z]+")) throw new IllegalArgumentException("Invalid HTTP method");
        if (!this.path.isEmpty() && (!this.path.startsWith("/") || this.path.contains("?") || this.path.contains("#")))
            throw new IllegalArgumentException("Request path must start with / and exclude query and fragment");
        if (!this.header.isEmpty() && !this.header.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))
            throw new IllegalArgumentException("Invalid request header name");
        if (this.header.isEmpty() != this.value.isEmpty()) throw new IllegalArgumentException("Header name and value are both required");
    }

    boolean matches(Object request) {
        return (method.isEmpty() || method.equalsIgnoreCase(RequestCapture.invokeString(request, "getMethod")))
            && (path.isEmpty() || path.equals(RequestCapture.invokeString(request, "getRequestURI")))
            && (header.isEmpty() || value.equals(RequestCapture.invoke(request, "getHeader",
                new Class<?>[]{String.class}, new Object[]{header})));
    }

    private static String clean(String value) {
        String result = value == null ? "" : value.trim();
        if (result.length() > 4096 || result.indexOf('\r') >= 0 || result.indexOf('\n') >= 0)
            throw new IllegalArgumentException("Request filter is too long or contains a line break");
        return result;
    }
}
