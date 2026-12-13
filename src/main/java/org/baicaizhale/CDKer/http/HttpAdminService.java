package org.baicaizhale.CDKer.http;

import org.baicaizhale.CDKer.CDKer;
import org.baicaizhale.CDKer.library.LibraryManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/** HTTP 管理服务的生命周期、路由与安全前置处理（鉴权、限流、Host/Origin、CORS）。 */
public final class HttpAdminService extends HttpSupport {

    private static final int MAX_REQUEST_URI_LENGTH = 4096;
    private static final int MAX_TRACKED_CLIENTS = 1024;

    @FunctionalInterface
    private interface Route {
        void handle(Exchange ex) throws IOException;
    }

    private final LibraryManager libraries;
    private final UndertowSupport server;
    private final CdkHttpHandler handler;
    private final Map<String, Route> routes = new LinkedHashMap<>();
    private final Map<String, ClientState> clients = new ConcurrentHashMap<>();
    private String token;

    public HttpAdminService(CDKer plugin, LibraryManager libraries) {
        super(plugin);
        this.libraries = libraries;
        this.server = new UndertowSupport(libraries);
        this.handler = new CdkHttpHandler(plugin);
    }

    public void start() {
        if (!enabled()) {
            return;
        }
        String configuredToken = stringProperty("token", plugin.getConfig().getString("http-admin.token", ""));
        if (configuredToken == null || configuredToken.isBlank()) {
            configuredToken = UUID.randomUUID().toString().replace("-", "");
            plugin.getLogger().warning("http-admin.token is empty, using a generated token: " + configuredToken);
        }
        this.token = configuredToken;

        String host = stringProperty("host", plugin.getConfig().getString("http-admin.host", "127.0.0.1"));
        int port = intProperty("port", plugin.getConfig().getInt("http-admin.port", 3254));
        if (port < 1 || port > 65535) {
            plugin.getLogger().severe("Invalid http-admin.port: " + port);
            return;
        }

        registerRoutes();
        try {
            server.start(host, port, exchange -> {
                try {
                    handleRequest(exchange);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to start CDKer HTTP admin server", e);
            return;
        }
        plugin.getLogger().info("CDKer HTTP admin server started on " + host + ":" + port);
    }

    public void stop() {
        server.stop();
        clients.clear();
        token = null;
    }

    private boolean enabled() {
        return booleanProperty("enabled", plugin.getConfig().getBoolean("http-admin.enabled", false));
    }

    private void registerRoutes() {
        routes.clear();
        register("/health", handler::handleHealth);
        register("/cdk/create", handler::handleCreate);
        register("/create", handler::handleCreate);
        register("/cdk/delete", handler::handleDelete);
        register("/cdk/destroy", handler::handleDelete);
        register("/delete", handler::handleDelete);
        register("/destroy", handler::handleDelete);
        register("/cdk/query", handler::handleQuery);
        register("/query", handler::handleQuery);
        register("/cdk/list", handler::handleList);
        register("/list", handler::handleList);
        register("/cdk/set", handler::handleSet);
        register("/set", handler::handleSet);
        register("/cdk/add", handler::handleAdd);
        register("/add", handler::handleAdd);
        register("/cdk/logs", handler::handleLogs);
        register("/logs", handler::handleLogs);
        register("/cdk/reload", handler::handleReload);
        register("/reload", handler::handleReload);
        register("/cdk/delete-all", handler::handleDeleteAll);
        register("/delete-all", handler::handleDeleteAll);
        register("/cdk/export", handler::handleExport);
        register("/export", handler::handleExport);
        register("/cdk/import", handler::handleImport);
        register("/import", handler::handleImport);
    }

    private void register(String path, Route route) {
        routes.put(path, route);
    }

    private void handleRequest(Exchange ex) throws IOException {
        Route endpoint = routes.get(ex.getRequestURI().getPath());
        if (endpoint == null) {
            sendJsonNoQuery(ex, 404, "failure", "Not found");
            return;
        }
        if (ex.getRequestURI().toString().length() > MAX_REQUEST_URI_LENGTH) {
            sendJsonNoQuery(ex, 414, "failure", "Request URI too long");
            return;
        }

        String ip = remoteAddress(ex);
        ClientState state = client(ip);
        if (state == null) {
            // 追踪表已满且无可回收项：拒绝新客户端，避免上限失效后被用来绕过限流
            sendJsonNoQuery(ex, 429, "failure", "Too many tracked clients, try again later");
            return;
        }
        long now = System.currentTimeMillis();
        if (state.isLocked(now)) {
            sendJsonNoQuery(ex, 429, "failure", "Too many failed attempts, try again later");
            return;
        }
        if (!state.allowRequest(now, requestsPerMinute())) {
            sendJsonNoQuery(ex, 429, "failure", "Too many requests");
            return;
        }
        if (!checkHost(ex) || !checkOrigin(ex)) {
            sendJsonNoQuery(ex, 403, "failure", "Host not allowed");
            return;
        }
        if (!applyCors(ex)) {
            sendJsonNoQuery(ex, 403, "failure", "Origin not allowed");
            return;
        }
        // 预检请求不带令牌，必须在方法校验与鉴权之前处理
        if (handlePreflight(ex)) {
            return;
        }
        if (!isMethodAllowed(ex)) {
            sendJsonNoQuery(ex, 405, "failure", "Method not allowed");
            return;
        }
        if (!authorize(ex)) {
            if (state.recordFailure(now, authFailures(), lockoutSeconds() * 1000L)) {
                plugin.getLogger().warning("HTTP admin: too many failed attempts from " + ip
                        + ", locked for " + lockoutSeconds() + "s");
            }
            sendJsonNoQuery(ex, 401, "failure",
                    "Unauthorized: pass the token via the Authorization: Bearer header");
            return;
        }
        state.recordSuccess();
        endpoint.handle(ex);
    }

    private ClientState client(String ip) {
        ClientState state = clients.get(ip);
        if (state != null) {
            return state;
        }
        if (clients.size() >= MAX_TRACKED_CLIENTS) {
            long now = System.currentTimeMillis();
            clients.entrySet().removeIf(entry -> entry.getValue().isExpired(now));
            // 清理后仍满：真正拒绝新 IP，而不是继续加入导致上限失效
            if (clients.size() >= MAX_TRACKED_CLIENTS && !clients.containsKey(ip)) {
                return null;
            }
        }
        return clients.computeIfAbsent(ip, key -> new ClientState());
    }

    private boolean authorize(Exchange ex) {
        String auth = ex.getRequestHeader("Authorization");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String provided = auth.substring(7).trim();
        if (token == null || provided.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private boolean checkHost(Exchange ex) {
        List<String> allowed = allowedHosts();
        if (allowed.isEmpty()) {
            return true;
        }
        String host = ex.getRequestHeader("Host");
        return host != null && isAllowedHost(allowed, host);
    }

    private boolean checkOrigin(Exchange ex) {
        String origin = ex.getRequestHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        if (corsEnabled() && matchCorsOrigin(origin) != null) {
            return true;
        }
        String host = ex.getRequestHeader("Host");
        if (host == null) {
            return false;
        }
        String originHost = hostOf(origin);
        if (originHost == null) {
            return false;
        }
        if (originHost.equals(hostOf(host))) {
            return true;
        }
        return isAllowedHost(allowedHosts(), originHost);
    }

    private String matchCorsOrigin(String origin) {
        List<String> allowed = corsOrigins();
        for (String rule : allowed) {
            if ("*".equals(rule)) {
                return "*";
            }
            if (rule.equalsIgnoreCase(origin)) {
                return origin;
            }
        }
        return null;
    }

    private boolean applyCors(Exchange ex) {
        if (!corsEnabled()) {
            return true;
        }
        String origin = ex.getRequestHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String allow = matchCorsOrigin(origin);
        if (allow == null) {
            return false;
        }
        ex.addResponseHeader("Access-Control-Allow-Origin", allow);
        ex.addResponseHeader("Vary", "Origin");
        return true;
    }

    private boolean handlePreflight(Exchange ex) throws IOException {
        if (!corsEnabled() || !"OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            return false;
        }
        if (ex.getRequestHeader("Access-Control-Request-Method") == null) {
            return false;
        }
        ex.addResponseHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ex.addResponseHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
        ex.addResponseHeader("Access-Control-Max-Age", String.valueOf(corsMaxAge()));
        ex.sendResponseHeaders(204, -1);
        return true;
    }

    private List<String> allowedHosts() {
        return listProperty("allowed-hosts", plugin.getConfig().getStringList("http-admin.allowed-hosts"));
    }

    private List<String> corsOrigins() {
        return listProperty("cors.allowed-origins",
                plugin.getConfig().getStringList("http-admin.cors.allowed-origins"));
    }

    private boolean corsEnabled() {
        return booleanProperty("cors.enabled",
                plugin.getConfig().getBoolean("http-admin.cors.enabled", false));
    }

    private int corsMaxAge() {
        return intProperty("cors.max-age", plugin.getConfig().getInt("http-admin.cors.max-age", 600));
    }

    private int requestsPerMinute() {
        return intProperty("rate-limit.requests-per-minute",
                plugin.getConfig().getInt("http-admin.rate-limit.requests-per-minute", 120));
    }

    private int authFailures() {
        return intProperty("rate-limit.auth-failures",
                plugin.getConfig().getInt("http-admin.rate-limit.auth-failures", 10));
    }

    private int lockoutSeconds() {
        return intProperty("rate-limit.lockout-seconds",
                plugin.getConfig().getInt("http-admin.rate-limit.lockout-seconds", 60));
    }

    private static boolean isAllowedHost(List<String> allowed, String host) {
        String hostName = hostOf(host);
        if (hostName == null) {
            return false;
        }
        String rawHost = host.trim().toLowerCase(Locale.ROOT);
        for (String entry : allowed) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String value = entry.trim().toLowerCase(Locale.ROOT);
            if (value.equals(rawHost) || value.equals(hostName)) {
                return true;
            }
        }
        return false;
    }

    /** 从 Host / Origin 中取出主机名（剥掉协议、路径、端口），IPv6 保留方括号。 */
    private static String hostOf(String value) {
        if (value == null) {
            return null;
        }
        String host = value.trim();
        int schemeEnd = host.indexOf("://");
        if (schemeEnd >= 0) {
            host = host.substring(schemeEnd + 3);
        }
        int end = host.length();
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        host = host.substring(0, end);
        if (host.isBlank()) {
            return null;
        }
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            return (close < 0 ? host : host.substring(0, close + 1)).toLowerCase(Locale.ROOT);
        }
        int colon = host.indexOf(':');
        return (colon < 0 ? host : host.substring(0, colon)).toLowerCase(Locale.ROOT);
    }

    private static final class ClientState {

        private final ArrayDeque<Long> requests = new ArrayDeque<>();
        private int failures;
        private long lastFailureAt;
        private long lockedUntil;

        synchronized boolean isLocked(long now) {
            return now < lockedUntil;
        }

        synchronized boolean isExpired(long now) {
            return requests.isEmpty() && failures == 0
                    && now - lastFailureAt > 300_000L && now >= lockedUntil;
        }

        synchronized boolean allowRequest(long now, int maxPerMinute) {
            long cutoff = now - 60_000L;
            while (!requests.isEmpty() && requests.peekFirst() < cutoff) {
                requests.pollFirst();
            }
            if (requests.size() >= maxPerMinute) {
                return false;
            }
            requests.addLast(now);
            return true;
        }

        synchronized boolean recordFailure(long now, int maxFailures, long lockMillis) {
            if (maxFailures <= 0) {
                return false;
            }
            if (now - lastFailureAt > 60_000L) {
                failures = 0;
            }
            lastFailureAt = now;
            if (++failures < maxFailures) {
                return false;
            }
            failures = 0;
            lockedUntil = now + lockMillis;
            return true;
        }

        synchronized void recordSuccess() {
            failures = 0;
        }
    }
}
