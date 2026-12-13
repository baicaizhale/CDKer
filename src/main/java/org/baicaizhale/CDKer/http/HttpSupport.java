package org.baicaizhale.CDKer.http;

import org.baicaizhale.CDKer.CDKer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** HTTP 管理接口共享基类：参数解析、JSON 序列化、响应写出与日志脱敏。 */
public abstract class HttpSupport {

    protected static final int MAX_LOG_LENGTH = 512;

    @FunctionalInterface
    protected interface Endpoint {
        void handle(Exchange exchange) throws Exception;
    }

    protected final CDKer plugin;

    protected HttpSupport(CDKer plugin) {
        this.plugin = plugin;
    }

    protected static String query(Exchange ex, String key) {
        String q = ex.getRequestURI().getQuery();
        if (q == null) {
            return null;
        }
        for (String pair : q.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && kv[0].equals(key)) {
                try {
                    return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return kv[1];
                }
            }
        }
        return null;
    }

    protected static String required(Exchange ex, String key) {
        String value = query(ex, key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing parameter: " + key);
        }
        return value.trim();
    }

    protected static Integer intQuery(Exchange ex, String key) {
        String raw = query(ex, key);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number: " + key);
        }
    }

    protected static int requiredInt(Exchange ex, String key) {
        Integer value = intQuery(ex, key);
        if (value == null) {
            throw new IllegalArgumentException("Missing parameter: " + key);
        }
        return value;
    }

    protected static int intOr(Exchange ex, String key, int fallback) {
        Integer value = intQuery(ex, key);
        return value == null ? fallback : value;
    }

    protected static boolean boolQuery(Exchange ex, String key, boolean fallback) {
        String raw = query(ex, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return Boolean.parseBoolean(raw.trim());
    }

    /** 启动参数优先于 config.yml：兼容 FakePlayer-CE 风格的 -D 参数。 */
    protected static String stringProperty(String key, String fallback) {
        String value = System.getProperty("CDKer.http-admin." + key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    protected static boolean booleanProperty(String key, boolean fallback) {
        String value = System.getProperty("CDKer.http-admin." + key);
        return value == null || value.isBlank() ? fallback : Boolean.parseBoolean(value.trim());
    }

    protected static int intProperty(String key, int fallback) {
        String value = System.getProperty("CDKer.http-admin." + key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    protected static List<String> listProperty(String key, List<String> fallback) {
        String value = System.getProperty("CDKer.http-admin." + key);
        if (value == null) {
            return fallback;
        }
        if (value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    protected static String remoteAddress(Exchange ex) {
        InetSocketAddress remote = ex.getRemoteAddress();
        return remote == null ? "unknown" : remote.getAddress().getHostAddress();
    }

    protected boolean allowGet() {
        return booleanProperty("allow-get", plugin.getConfig().getBoolean("http-admin.allow-get", true));
    }

    protected boolean interfaceEnabled(String name) {
        // 危险接口即便老配置里缺失对应键也默认关闭，避免“只在旧 config.yml 加一行 enabled: true”
        // 时把 import / import-replace / delete-all 意外打开。
        boolean fallback = switch (name) {
            case "import", "import-replace", "delete-all" -> false;
            default -> true;
        };
        return plugin.getConfig().getBoolean("http-admin.interface." + name, fallback);
    }

    protected boolean isMethodAllowed(Exchange ex) {
        String method = ex.getRequestMethod();
        if ("POST".equalsIgnoreCase(method)) {
            return true;
        }
        return "GET".equalsIgnoreCase(method) && allowGet();
    }

    /** 统一包装：方法/接口开关校验 + 参数错误 400 + 未知异常 500。 */
    protected final void execute(Exchange ex, String name, Endpoint endpoint) throws IOException {
        if (!preflight(ex, name)) {
            return;
        }
        try {
            endpoint.handle(ex);
        } catch (IllegalArgumentException e) {
            // 参数校验错误是业务主动抛出的，不含敏感信息，可安全回显
            sendJson(ex, 400, "failure", e.getMessage());
        } catch (Exception e) {
            // 内部异常只写日志，对外返回通用提示，避免带出 SQL 语句或文件路径
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "[HTTP] " + name + " failed", e);
            sendJson(ex, 500, "failure", "Internal server error");
        }
    }

    protected boolean preflight(Exchange ex, String name) throws IOException {
        if (!isMethodAllowed(ex)) {
            sendJson(ex, 405, "failure", "Method not allowed");
            return false;
        }
        if (!interfaceEnabled(name)) {
            sendJson(ex, 403, "failure", "Interface disabled");
            return false;
        }
        return true;
    }

    protected void sendJsonNoQuery(Exchange ex, int code, String status, String msg) throws IOException {
        logCall(ex, code, status, msg, false);
        writeJson(ex, code, status, msg);
    }

    protected void sendJson(Exchange ex, int code, String status, String msg) throws IOException {
        logCall(ex, code, status, msg, true);
        writeJson(ex, code, status, msg);
    }

    protected void sendJson(Exchange ex, int code, Map<String, Object> payload) throws IOException {
        logCall(ex, code, String.valueOf(payload.getOrDefault("status", "success")), null, true);
        send(ex, code, "application/json", toJson(payload));
    }

    protected void writeJson(Exchange ex, int code, String status, String msg) throws IOException {
        String body = msg == null
                ? "{\"status\":\"" + escape(status) + "\"}"
                : "{\"status\":\"" + escape(status) + "\",\"msg\":\"" + escape(msg) + "\"}";
        send(ex, code, "application/json", body);
    }

    protected void send(Exchange ex, int code, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.addResponseHeader("Content-Type", contentType + "; charset=utf-8");
        ex.addResponseHeader("Cache-Control", "no-store");
        ex.addResponseHeader("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    protected static String toJson(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Map<?, ?> map) {
            var sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append('"').append(escape(String.valueOf(entry.getKey()))).append("\":")
                        .append(toJson(entry.getValue()));
            }
            return sb.append('}').toString();
        }
        if (value instanceof Iterable<?> iterable) {
            var sb = new StringBuilder("[");
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(toJson(item));
            }
            return sb.append(']').toString();
        }
        if (value instanceof Double d) {
            return Double.isFinite(d) ? d.toString() : "null";
        }
        if (value instanceof Float f) {
            return Float.isFinite(f) ? f.toString() : "null";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        return "\"" + escape(String.valueOf(value)) + "\"";
    }

    protected static String escape(String s) {
        var sb = new StringBuilder(s.length() + 16);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    protected static String rootMsg(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return m != null ? m : t.getClass().getSimpleName();
    }

    protected static String redactParam(String param) {
        int eq = param.indexOf('=');
        if (eq >= 0 && param.substring(0, eq).toLowerCase(Locale.ROOT).contains("token")) {
            return param.substring(0, eq) + "=***";
        }
        return param;
    }

    protected static String sanitize(String s) {
        int end = Math.min(s.length(), MAX_LOG_LENGTH);
        var sb = new StringBuilder(end + 3);
        for (int i = 0; i < end; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? '?' : c);
        }
        return s.length() > MAX_LOG_LENGTH ? sb.append("...").toString() : sb.toString();
    }

    protected void logCall(Exchange ex, int code, String status, String detail) {
        logCall(ex, code, status, detail, true);
    }

    protected void logCall(Exchange ex, int code, String status, String detail, boolean withQuery) {
        String uri = ex.getRequestURI().getPath();
        String q = ex.getRequestURI().getQuery();
        if (withQuery && q != null && !q.isEmpty()) {
            uri += "?" + Arrays.stream(q.split("&"))
                    .map(HttpSupport::redactParam)
                    .collect(Collectors.joining("&"));
        }
        plugin.getLogger().info(String.format(
                "[HTTP] %s %s from %s -> %d %s%s",
                ex.getRequestMethod(),
                sanitize(uri),
                remoteAddress(ex),
                code,
                status,
                detail == null ? "" : " (" + sanitize(detail) + ")"));
    }

    protected Map<String, Object> payload(String status) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("status", status);
        return map;
    }
}
