package org.baicaizhale.CDKer.http;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;

/** HTTP 管理接口用到的最小请求/响应抽象，具体由 {@link UndertowExchange} 适配。 */
public interface Exchange {

    String getRequestMethod();

    URI getRequestURI();

    String getRequestHeader(String name);

    InetSocketAddress getRemoteAddress();

    void addResponseHeader(String name, String value);

    /** 写入状态码与 Content-Length；length 为负时交给服务器决定。 */
    void sendResponseHeaders(int status, long contentLength) throws IOException;

    OutputStream getResponseBody() throws IOException;

    void close();
}
