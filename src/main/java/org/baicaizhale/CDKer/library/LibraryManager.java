package org.baicaizhale.CDKer.library;

import org.baicaizhale.CDKer.CDKer;
import org.bukkit.configuration.Configuration;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 可选依赖按需下载到 plugins/CDKer/libs，不随插件 jar 分发。
 * 启动参数兼容 FakePlayer-CE：-DLeaf.library-download-repo=<url> 可指定 Maven 镜像；
 * 同时支持插件专属的 -DCDKer.library-download-repo=<url>（后者优先）。
 *
 * <p>安全约束：仓库必须是 https；下载产物与本地缓存都按 {@link LibrarySet} 中固定的 SHA-256
 * 逐字节校验，校验失败即删除并报错，绝不加载未经验证的 jar。
 */
public final class LibraryManager {

    private static final String REPO_PROPERTY = "CDKer.library-download-repo";
    private static final String LEGACY_REPO_PROPERTY = "Leaf.library-download-repo";
    private static final String DEFAULT_REPO = "https://repo1.maven.org/maven2";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String SAFE_PART = "[A-Za-z0-9_.-]+";

    private final CDKer plugin;
    private final Logger log;
    private final Map<LibrarySet, LibraryClassLoader> loaders = new ConcurrentHashMap<>();

    public LibraryManager(CDKer plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
    }

    /** HTTP 管理接口是否启用，供启动流程判断是否需要准备依赖；启动参数优先。 */
    public boolean isHttpAdminEnabled(Configuration config) {
        String property = System.getProperty("CDKer.http-admin.enabled");
        if (property != null && !property.isBlank()) {
            return Boolean.parseBoolean(property.trim());
        }
        return config.getBoolean("http-admin.enabled", false);
    }

    /** 按配置决定需要哪些可选依赖；必须在创建任何使用可选依赖的对象之前调用。 */
    public void ensureEnabledFeatures(Configuration config) {
        if (isHttpAdminEnabled(config)) {
            ensure(LibrarySet.UNDERTOW);
        }
    }

    public synchronized void ensure(LibrarySet set) {
        if (loaders.containsKey(set)) {
            return;
        }
        Path directory = libraryDirectory();
        try {
            Files.createDirectories(directory);
            var urls = new ArrayList<URL>();
            URL pluginJar = pluginJarUrl();
            if (pluginJar != null) {
                urls.add(pluginJar);
            }
            for (String coordinate : set.coordinates()) {
                Path file = resolveLibraryFile(directory, coordinate);
                if (!isValidJar(file, set.checksum(coordinate))) {
                    download(coordinate, file, set.checksum(coordinate));
                }
                urls.add(file.toUri().toURL());
            }
            loaders.put(set, new LibraryClassLoader(
                    urls.toArray(new URL[0]),
                    plugin.getClass().getClassLoader(),
                    set.prefixes(),
                    set.exactClasses()));
            log.info("Loaded " + set + " libraries from " + directory + " (all SHA-256 verified)");
        } catch (IOException | RuntimeException e) {
            log.severe("Failed to prepare " + set + " libraries: " + e);
            throw new IllegalStateException("Optional libraries unavailable: " + set, e);
        }
    }

    public ClassLoader loader(LibrarySet set) {
        ClassLoader loader = loaders.get(set);
        if (loader == null) {
            throw new IllegalStateException("Libraries not prepared: " + set);
        }
        return loader;
    }

    private Path libraryDirectory() {
        return plugin.getDataFolder().toPath().resolve("libs").toAbsolutePath().normalize();
    }

    /** 坐标写死在 {@link LibrarySet} 中，仍然逐段校验，防止路径逃逸。 */
    private Path resolveLibraryFile(Path directory, String coordinate) {
        String[] parts = coordinate.split(":");
        if (parts.length != 3) {
            throw new IllegalArgumentException("Invalid library coordinate: " + coordinate);
        }
        for (String part : parts) {
            if (part.isBlank() || !part.matches(SAFE_PART) || part.contains("..")) {
                throw new SecurityException("Unsafe library coordinate: " + coordinate);
            }
        }
        Path relative = Path.of(
                parts[0].replace('.', '/'),
                parts[1],
                parts[2],
                parts[1] + "-" + parts[2] + ".jar");
        Path target = directory.resolve(relative).normalize();
        if (!target.startsWith(directory)) {
            throw new SecurityException("Library path escapes libs directory: " + coordinate);
        }
        return target;
    }

    private URL pluginJarUrl() {
        var source = plugin.getClass().getProtectionDomain().getCodeSource();
        return source == null ? null : source.getLocation();
    }

    /** 缓存复用也要校验：既是 jar（PK 头）又要与固定摘要一致。 */
    private boolean isValidJar(Path file, String expectedSha256) {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (InputStream in = Files.newInputStream(file)) {
            if (in.read() != 'P' || in.read() != 'K') {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        String actual = sha256(file);
        if (!expectedSha256.equalsIgnoreCase(actual)) {
            log.warning("Cached library failed SHA-256 check, will re-download: " + file
                    + " (expected " + expectedSha256 + ", got " + actual + ")");
            return false;
        }
        return true;
    }

    private String sha256(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash;
            try (InputStream in = Files.newInputStream(file)) {
                hash = digest.digest(in.readAllBytes());
            }
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void download(String coordinate, Path file, String expectedSha256) throws IOException {
        URL url = URI.create(repository() + "/" + coordinatePath(coordinate)).toURL();
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout((int) TIMEOUT.toMillis());
        connection.setReadTimeout((int) TIMEOUT.toMillis());
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", "CDKer-LibraryLoader");
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) {
            connection.disconnect();
            throw new IOException("HTTP " + status + " while downloading " + coordinate);
        }

        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.createDirectories(file.getParent());
        try (InputStream in = connection.getInputStream()) {
            Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            connection.disconnect();
        }
        String actual = sha256(part);
        if (!expectedSha256.equalsIgnoreCase(actual)) {
            Files.deleteIfExists(part);
            throw new IOException("SHA-256 mismatch for " + coordinate
                    + " (expected " + expectedSha256 + ", got " + actual + ")");
        }
        try (InputStream in = Files.newInputStream(part)) {
            if (in.read() != 'P' || in.read() != 'K') {
                Files.deleteIfExists(part);
                throw new IOException("Downloaded file is not a jar: " + coordinate);
            }
        }
        try {
            Files.move(part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
        }
        log.info("Downloaded " + coordinate + " to " + file + " (SHA-256 verified)");
    }

    private String coordinatePath(String coordinate) {
        String[] parts = coordinate.split(":");
        return parts[0].replace('.', '/')
                + "/" + parts[1] + "/" + parts[2]
                + "/" + parts[1] + "-" + parts[2] + ".jar";
    }

    private String repository() {
        String configured = System.getProperty(REPO_PROPERTY);
        if (configured == null || configured.isBlank()) {
            configured = System.getProperty(LEGACY_REPO_PROPERTY, DEFAULT_REPO);
        }
        configured = configured.trim();
        URI uri = URI.create(configured);
        // 镜像/劫持风险：只允许 https，杜绝明文传输；产物还会再经过 SHA-256 校验
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException(
                    "-D" + REPO_PROPERTY + " / -D" + LEGACY_REPO_PROPERTY + " must be an https URL");
        }
        return configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
    }
}
