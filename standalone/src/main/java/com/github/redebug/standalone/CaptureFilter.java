package com.github.redebug.standalone;

/** Match rules for one recording operation; empty fields match any request. */
record CaptureFilter(String method, String path, String header, String value) {
    static final CaptureFilter ANY = new CaptureFilter("", "", "", "");
    CaptureFilter {
        method = clean(method); path = clean(path); header = clean(header); value = clean(value);
        if (!method.isEmpty() && !method.matches("[A-Za-z]+")) throw new IllegalArgumentException("HTTP 方法只能包含英文字母");
        if (!path.isEmpty() && (!path.startsWith("/") || path.contains("?") || path.contains("#"))) throw new IllegalArgumentException("路径须以 / 开头，不能包含查询参数或片段");
        if (!header.isEmpty() && !header.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) throw new IllegalArgumentException("请求头名称无效");
        if (header.isEmpty() != value.isEmpty()) throw new IllegalArgumentException("请求头名称和值必须同时填写");
    }
    private static String clean(String value) {
        String text = value == null ? "" : value.trim();
        if (text.length() > 4096 || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0) throw new IllegalArgumentException("过滤条件过长或含换行");
        return text;
    }
}
