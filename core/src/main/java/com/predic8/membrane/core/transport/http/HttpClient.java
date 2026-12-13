/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http.client.RetryableCall;
import com.predic8.membrane.core.transport.http.client.protocol.ProtocolHandler;
import com.predic8.membrane.core.transport.http.client.protocol.ProtocolHandlerFactory;
import com.predic8.membrane.core.transport.http.streampump.StreamPump;
import com.predic8.membrane.core.util.TimerManager;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.net.MalformedURLException;

import static com.predic8.membrane.core.http.Header.PROXY_AUTHORIZATION;
import static com.predic8.membrane.core.transport.http.client.protocol.ProtocolHandler.UPGRADED_PROTOCOL;
import static com.predic8.membrane.core.util.HttpUtil.getPathAndQueryString;

/**
 * HTTP client supporting:
 * - HTTP1
 * - HTTP/2
 * - proxy connections
 * - auto-retries with failover to other destinations
 * - connection pooling.
 *
 * <p>The HttpClient is designed to be thread-safe and can be used concurrently
 * from multiple threads.</p>
 */
public class HttpClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(HttpClient.class);

    private final HttpClientConfiguration configuration;
    private final ConnectionFactory connectionFactory;
    private final ProtocolHandlerFactory protocolHandlerFactory;

    private StreamPump.StreamPumpStats streamPumpStats;

    public HttpClient() {
        this(null, null);
    }

    public HttpClient(@Nullable HttpClientConfiguration configuration) {
        this(configuration, null);
    }

    public HttpClient(@Nullable HttpClientConfiguration clientConfiguration, @Nullable TimerManager timerManager) {
        configuration = clientConfiguration != null ? clientConfiguration : new HttpClientConfiguration();
        connectionFactory = new ConnectionFactory(this.configuration, timerManager);
        protocolHandlerFactory = new ProtocolHandlerFactory(configuration, connectionFactory);
    }

    public void call(Exchange exc) throws Exception {
        final var upgrade = exc.getRequest().getHeader().getUpgradeProtocol();
        protocolHandlerFactory.getHandler(exc, upgrade).checkUpgradeRequest(exc);
        // Each attempt starts from the request's own Proxy-Authorization, whatever an earlier attempt set.
        // Restored afterwards as well, so the proxy credentials do not stay on the exchange.
        final var call = new BackendCall(exc.getRequest().getHeader().getFirstValue(PROXY_AUTHORIZATION));
        try {
            configuration.getRetryHandler().executeWithRetries(exc, call);
        } finally {
            restoreInboundProxyAuthorization(exc, call.inboundProxyAuthorization);
        }
        // A successful upgrade hands the connection to the stream pumps.
        if (exc.getProperty(UPGRADED_PROTOCOL) == null)
            call.responseHandler.cleanup(exc);
    }

    /**
     * Keeps the handler of the final attempt for cleanup. The requested upgrade may have been dropped (h2c)
     * or declined by the backend, and a retry may use a different protocol.
     */
    private final class BackendCall implements RetryableCall {
        private final String inboundProxyAuthorization;
        private ProtocolHandler responseHandler;

        private BackendCall(@Nullable String inboundProxyAuthorization) {
            this.inboundProxyAuthorization = inboundProxyAuthorization;
        }

        @Override
        public boolean execute(Exchange exc, String target, int attempt) throws Exception {
            exc.setResponseDestination(null);
            setAuthorizationHeader(exc);
            var hcp = getHostColonPort(exc, target);
            adjustHostHeader(exc, hcp);
            var outConType = connectionFactory.getConnection(exc, hcp, attempt);
            setRequestURI(exc.getRequest(), target, outConType.con());

            var proxy = outConType.con().getProxyConfiguration();
            if (proxy != null && proxy.isAuthentication() && outConType.sslProvider() == null) {
                // if we use a proxy for a plain HTTP (=non-HTTPS) request, attach the proxy credentials.
                exc.getRequest().getHeader().setProxyAuthorization(proxy.getCredentials());
            } else {
                restoreInboundProxyAuthorization(exc, inboundProxyAuthorization);
            }

            responseHandler = protocolHandlerFactory.getHandlerForConnection(exc, outConType);
            responseHandler.handle(exc, outConType, hcp);
            exc.setResponseDestination(target);

            if (exc.getNodeStatusTracker() != null)
                exc.getNodeStatusTracker().setNodeStatusCode(attempt, exc.getResponse().getStatusCode());

            // Check for protocol upgrades
            var upgradedProtocol = exc.getProperty(UPGRADED_PROTOCOL, String.class);
            if (upgradedProtocol == null)
                return false;

            log.debug("Upgrading to {}", upgradedProtocol);

            StreamPump.setupConnectionForwarding(exc, outConType.con(), upgradedProtocol, streamPumpStats);
            outConType.con().setExchange(exc);
            return true;
        }
    }

    protected void adjustHostHeader(Exchange exc, HostColonPort target) {
        if (configuration.isAdjustHostHeader() && (exc.getProxy() == null || exc.getProxy().isTargetAdjustHostHeader())) {
            exc.getRequest().getHeader().setHost(target.toString());
        }
    }

    // A retry can go direct (noProxy) or through a TLS tunnel after a proxied plain HTTP attempt, which
    // replaced the header with the proxy credentials.
    private static void restoreInboundProxyAuthorization(Exchange exc, @Nullable String inboundProxyAuthorization) {
        final var header = exc.getRequest().getHeader();
        if (inboundProxyAuthorization == null)
            header.removeFields(PROXY_AUTHORIZATION);
        else
            header.setProxyAuthorization(inboundProxyAuthorization);
    }

    private void setAuthorizationHeader(Exchange exc) {
        if (configuration.getAuthentication() != null)
            exc.getRequest().getHeader().setAuthorization(configuration.getAuthentication().getUsername(), configuration.getAuthentication().getPassword());
    }

    /**
     * @param exc Exchange
     * @param dest URL for normal requests and host:port for CONNECT requests
     * @return HostColonPort
     */
    protected @NotNull HostColonPort getHostColonPort(Exchange exc, String dest) throws MalformedURLException {
        if (exc.getRequest().isCONNECTRequest())
            return new HostColonPort(false, dest);

        try {
            return HostColonPort.parse(dest);
        } catch (MalformedURLException e) {
            throw new MalformedURLException("""
                    The exchange's destination URI %s is not valid. Specify a 'target' within
                    the API configuration or make sure the exchanges destinations list contains a valid URI.
                    """.formatted(dest));
        }
    }

    public void setStreamPumpStats(StreamPump.StreamPumpStats streamPumpStats) {
        this.streamPumpStats = streamPumpStats;
    }

    @Override
    public void close() {
        connectionFactory.getConnectionManager().shutdownWhenDone();
        if (connectionFactory.getHttp2ClientPool() != null)
            connectionFactory.getHttp2ClientPool().shutdownWhenDone();
    }

    /** Closes pooled connections without depending on a later timer tick. */
    public void closeImmediately() {
        connectionFactory.getConnectionManager().closeAll();
        if (connectionFactory.getHttp2ClientPool() != null)
            connectionFactory.getHttp2ClientPool().closeAll();
    }

    public ConnectionFactory getConnectionFactory() {
        return connectionFactory;
    }

    void setRequestURI(Request req, String dest, @NotNull Connection con) throws MalformedURLException {
        // Only on none TLS connections
        if (req.isCONNECTRequest()) {
            req.setUri(getHostColonPort(dest));
            return;
        }

        // Use complete URL with protocol and host. The proxy needs to know where to forward
        if (con.getProxyConfiguration() != null && !con.isTunneled()) {
            req.setUri(dest);
            return;
        }
        if (!dest.startsWith("http")) {
            throw new MalformedURLException("""
                    The exchange's destination URI %s does not start with 'http'. Specify a 'target' within
                    the API configuration or make sure the exchanges destinations list contains a valid URI.
                    """.formatted(dest));
        }
        req.setUri(getPathAndQueryString(dest));
    }

    protected static @NotNull String getHostColonPort(String dest) throws MalformedURLException {
        return dest.startsWith("http")
                ? HostColonPort.parse(dest).toString()
                : dest;
    }

    // TODO Remove once directly constructed clients are closed explicitly. Clients from
    //  HttpClientFactory must not be closed by their users; the factory closes them in closeAll().
    @Override
    protected void finalize() {
        close();
    }
}
