package org.baicaizhale.CDKer.http;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.HttpString;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;

/** Undertow 适配；只在 blocking handler 中使用，读写流会阻塞工作线程。 */
public final class UndertowExchange implements Exchange {

    private final HttpServerExchange exchange;

    public UndertowExchange(HttpServerExchange exchange) {
        this.exchange = exchange;
    }

    @Override
    public String getRequestMethod() {
        return exchange.getRequestMethod().toString();
    }

    @Override
    public URI getRequestURI() {
        return URI.create(exchange.getRequestURI());
    }

    @Override
    public String getRequestHeader(String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
        return exchange.getSourceAddress();
    }

    @Override
    public void addResponseHeader(String name, String value) {
        exchange.getResponseHeaders().put(new HttpString(name), value);
    }

    @Override
    public void sendResponseHeaders(int status, long contentLength) {
        exchange.setStatusCode(status);
        if (contentLength >= 0) {
            exchange.setResponseContentLength(contentLength);
        }
    }

    @Override
    public OutputStream getResponseBody() throws IOException {
        return exchange.getOutputStream();
    }

    @Override
    public void close() {
        exchange.endExchange();
    }
}
