/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.transport.http;

import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http.client.ProxyConfiguration;
import com.predic8.membrane.core.transport.http2.Http2Client;
import com.predic8.membrane.core.transport.http2.Http2ClientPool;
import com.predic8.membrane.core.transport.http2.Http2TlsSupport;
import com.predic8.membrane.core.transport.ssl.SSLContext;
import com.predic8.membrane.core.transport.ssl.SSLProvider;
import com.predic8.membrane.core.transport.ssl.StaticSSLContext;
import com.predic8.membrane.core.util.TimerManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.concurrent.GuardedBy;
import java.io.IOException;

import static com.predic8.membrane.core.exchange.Exchange.SNI_SERVER_NAME;
import static com.predic8.membrane.core.exchange.Exchange.SSL_CONTEXT;
import static com.predic8.membrane.core.util.ExceptionUtil.concatMessageAndCauseMessages;
import static com.predic8.membrane.core.util.ExceptionUtil.hasCauseMatching;
import static com.predic8.membrane.core.util.URIUtil.toLocalPath;
import static java.nio.file.Files.notExists;

public class ConnectionFactory {

    private static final Logger log = LoggerFactory.getLogger(ConnectionFactory.class);

    private static final String[] HTTP2_PROTOCOLS = new String[]{"h2"};
    private static final String[] HTTP1_PROTOCOLS = new String[]{};

    private final ConnectionManager connectionManager;
    private final Http2ClientPool http2ClientPool;
    private final HttpClientConfiguration config;
    private final SSLContext proxySSLContext;
    private final SSLContext sslContext;

    @GuardedBy("ConnectionFactory.class")
    private static SSLProvider defaultSSLProvider;

    public ConnectionFactory(HttpClientConfiguration config, TimerManager timerManager) {
        this.config = config;
        if (config.getProxy() != null)
            config.getProxy().validate();
        this.http2ClientPool = getHttp2ClientPool(config);
        this.proxySSLContext = getProxySSLContext(config);
        this.sslContext = getSSLContext(config);
        connectionManager = new ConnectionManager(config.getConnection().getKeepAliveTimeout(), timerManager);
    }

    public OutgoingConnectionType getConnection(Exchange exc, HostColonPort target, int attempts) throws IOException {

        var sslProvider = getOutboundSSLProvider(exc, target);
        var sniServerName = exc.getProperty(SNI_SERVER_NAME, String.class);
        var proxy = getProxy(target);
        var con = getExchangeAttachedConnection(exc, attempts, target, sslProvider, sniServerName, proxy);

        boolean usingHttp2 = false;

        Http2Client h2c = null;

        if (con == null && config.isUseExperimentalHttp2()) {
            h2c = http2ClientPool.reserveStream(target.host(), target.port(), sslProvider, sniServerName, proxy, proxySSLContext);
            if (h2c != null) {
                con = h2c.getConnection();
                usingHttp2 = true;
            }
        }

        if (con == null) {
            con = connectionManager.getConnection(target.host(), target.port(), config.getConnection().getLocalAddr(), sslProvider, config.getConnection().getTimeout(),
                    sniServerName, proxy, proxySSLContext, getApplicationProtocols());
            if (config.isUseExperimentalHttp2() && Http2TlsSupport.isHttp2(con.socket))
                usingHttp2 = true;
            else
                exc.setTargetConnection(con); // TODO Question: HTTP2 Connection is never set to exchange
            con.setKeepAttachedToExchange(usingHttp2 || exc.getRequest().isBindTargetConnectionToIncoming()); // e.g. for NTML
        }
        log.debug("HTTP/2: {}, ssl: {}, sni: {}",usingHttp2,sslProvider,sniServerName);
        return new OutgoingConnectionType(con, usingHttp2, sslProvider, h2c, sniServerName);
    }

    private @Nullable ProxyConfiguration getProxy(HostColonPort target) {
        var proxy = config.getProxy();
        if (proxy == null || proxy.isBypassed(target.host()))
            return null;
        return proxy;
    }

    /**
     * E.g. for protocols like NTLM, an outbound TCP connection gets bound to an inbound TCP connection. This
     * is realized by binding the TCP connection to the Exchange here, and binding it to the next Exchange in
     * {@link HttpServerHandler}.
     */
    private static @Nullable Connection getExchangeAttachedConnection(Exchange exc, int counter, HostColonPort target, SSLProvider sslProvider, String sniServerName, ProxyConfiguration proxy) {
        Connection con = null;
        if (counter == 0) {
            con = exc.getTargetConnection();
            if (con != null) {
                if (!con.isSame(target.host(), target.port(), sslProvider, sniServerName, proxy)) {
                    try {
                        con.close();
                    } catch (IOException e) {
                        // close() releases the socket anyway, so the request can still use a new connection
                        log.debug("Could not close the bound connection that does not match the request.", e);
                    }
                    con = null;
                } else {
                    con.setKeepAttachedToExchange(true);
                }
            }
        }
        return con;
    }

    /**
     * The flow can choose another backend than the target the SSL_CONTEXT was configured for, so the scheme of the
     * destination decides whether TLS is used. The destination of a CONNECT request has no scheme.
     */
    private SSLProvider getOutboundSSLProvider(Exchange exc, HostColonPort hcp) {
        if (!hcp.useSSL() && !exc.getRequest().isCONNECTRequest())
            return null;
        SSLProvider sslPropObj = exc.getProperty(SSL_CONTEXT, SSLProvider.class);
        if (sslPropObj != null)
            return sslPropObj;
        if (hcp.useSSL())
            return sslContext != null ? sslContext : getDefaultSSLProvider();
        return null;
    }

    private static synchronized SSLProvider getDefaultSSLProvider() {
        if (defaultSSLProvider == null)
            defaultSSLProvider = new StaticSSLContext(new SSLParser(), null, null);
        return defaultSSLProvider;
    }

    private static @Nullable SSLContext getProxySSLContext(@NotNull HttpClientConfiguration configuration) {
        final var proxy = configuration.getProxy();
        if (proxy == null || proxy.getSslParser() == null)
            return null;
        try {
            return new StaticSSLContext(proxy.getSslParser(), new ResolverMap(), configuration.getBaseLocation());
        } catch (RuntimeException e) {
            // A file that exists but cannot be loaded, e.g. because of a wrong password or missing read permission,
            // must not be replaced by another one.
            if (configuration.getBaseLocation() == null || !hasCauseMatching(e, ConnectionFactory::isMissingResource))
                throw e;
            return getProxySSLContextFromWorkingDirectory(proxy.getSslParser(), e);
        }
    }

    /**
     * A {@link ResourceRetrievalException} alone does not tell: a file that cannot be opened causes the same exception
     * as a missing one.
     */
    private static boolean isMissingResource(Throwable throwable) {
        if (!(throwable instanceof ResourceRetrievalException e))
            return false;
        final var file = toLocalPath(e.getUrl()); // null for other schemes, e.g. classpath:
        return file == null || notExists(file);
    }

    /**
     * Up to 7.10.1 the locations were relative to the working directory. Still supported for existing configurations.
     */
    private static @NotNull SSLContext getProxySSLContextFromWorkingDirectory(SSLParser sslParser, RuntimeException notFound) {
        final SSLContext context;
        try {
            context = new StaticSSLContext(sslParser, new ResolverMap(), null);
        } catch (RuntimeException e) {
            throw notFound; // names the location the user should fix
        }
        log.warn("The locations in the ssl configuration of the proxy in httpClientConfig are relative to the working directory. This is deprecated. Make them relative to the configuration file. {}",
                concatMessageAndCauseMessages(notFound));
        return context;
    }

    private String[] getApplicationProtocols() {
        if (config.isUseExperimentalHttp2()) {
            return HTTP2_PROTOCOLS;
        }
        return HTTP1_PROTOCOLS;
    }

    private static @Nullable SSLContext getSSLContext(@NotNull HttpClientConfiguration configuration) {
        if (configuration.getSslParser() == null)
            return null;
        if (configuration.getBaseLocation() == null)
            throw new RuntimeException("Cannot find keystores as base location is unknown");
        return new StaticSSLContext(configuration.getSslParser(), new ResolverMap(), configuration.getBaseLocation());

    }

    private @Nullable Http2ClientPool getHttp2ClientPool(@NotNull HttpClientConfiguration configuration) {
        if (configuration.isUseExperimentalHttp2())
            return new Http2ClientPool(configuration.getConnection().getKeepAliveTimeout());
        return null;
    }

    public SSLContext getProxySSLContext() {
        return proxySSLContext;
    }

    public Http2ClientPool getHttp2ClientPool() {
        return http2ClientPool;
    }

    public ConnectionManager getConnectionManager() {
        return connectionManager;
    }

    public record OutgoingConnectionType(Connection con, boolean usingHttp2, SSLProvider sslProvider, Http2Client h2c,
                                         String sniServerName) {
    }
}
