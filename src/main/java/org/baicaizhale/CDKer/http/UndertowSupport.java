package org.baicaizhale.CDKer.http;

import org.baicaizhale.CDKer.library.LibraryManager;
import org.baicaizhale.CDKer.library.LibrarySet;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/**
 * Undertow 不在插件 jar 内，全部通过按需下载的 classloader 反射调用。
 * 业务层只依赖 {@link Exchange}，不依赖 Undertow API。
 */
public final class UndertowSupport {

    private static final String ADAPTER = "org.baicaizhale.CDKer.http.UndertowExchange";

    private final LibraryManager libraries;
    private Object server;

    public UndertowSupport(LibraryManager libraries) {
        this.libraries = libraries;
    }

    public synchronized void start(String host, int port, Consumer<Exchange> handler) throws Exception {
        if (server != null) {
            return;
        }
        ClassLoader loader = libraries.loader(LibrarySet.UNDERTOW);
        Class<?> undertow = Class.forName("io.undertow.Undertow", true, loader);
        Class<?> options = Class.forName("io.undertow.UndertowOptions", true, loader);
        Class<?> httpHandler = Class.forName("io.undertow.server.HttpHandler", true, loader);
        Class<?> blockingHandler = Class.forName("io.undertow.server.handlers.BlockingHandler", true, loader);

        Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{httpHandler}, (self, method, args) -> {
            if (method.getName().equals("handleRequest") && args != null && args.length == 1) {
                Object exchange = args[0];
                Class<?> adapter = Class.forName(ADAPTER, true, loader);
                var constructor = adapter.getDeclaredConstructor(exchange.getClass());
                constructor.setAccessible(true);
                handler.accept((Exchange) constructor.newInstance(exchange));
                return null;
            }
            return switch (method.getName()) {
                case "toString" -> "CDKer HTTP handler";
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                default -> null;
            };
        });

        Object built = undertow.getMethod("builder").invoke(null);
        built = findMethod(built, "addHttpListener").invoke(built, port, host);
        Method setOption = findMethod(built, "setServerOption");
        built = setOption.invoke(built, options.getField("MAX_ENTITY_SIZE").get(null), 4096L);
        built = setOption.invoke(built, options.getField("IDLE_TIMEOUT").get(null), 30_000);
        Object blocking = blockingHandler.getConstructor(httpHandler).newInstance(proxy);
        built = built.getClass().getMethod("setHandler", httpHandler).invoke(built, blocking);
        Object instance = built.getClass().getMethod("build").invoke(built);
        instance.getClass().getMethod("start").invoke(instance);
        server = instance;
    }

    public synchronized void stop() {
        if (server == null) {
            return;
        }
        try {
            server.getClass().getMethod("stop").invoke(server);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to stop CDKer HTTP server", e);
        } finally {
            server = null;
        }
    }

    private Method findMethod(Object target, String name) {
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 2) {
                return method;
            }
        }
        throw new IllegalStateException("No method " + name + " on " + target.getClass());
    }
}
