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

package com.predic8.membrane.core.transport.http.client.protocol;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.tunnel.TCPInterceptor;
import com.predic8.membrane.core.interceptor.tunnel.WebSocketInterceptor;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.transport.http.*;
import com.predic8.membrane.core.transport.http.ConnectionFactory.OutgoingConnectionType;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.predic8.membrane.core.util.Util;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.predic8.membrane.annot.Constants.NOT_APPLICABLE;
import static com.predic8.membrane.core.exceptions.ProblemDetails.gateway;
import static com.predic8.membrane.core.exchange.Exchange.ALLOW_TCP;
import static com.predic8.membrane.core.exchange.Exchange.ALLOW_WEBSOCKET;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Request.METHOD_CONNECT;
import static com.predic8.membrane.core.http.Response.fromStream;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.transport.http.MessageTracer.trace;
import static com.predic8.membrane.core.transport.http.client.protocol.TcpProtocolHandler.TCP;
import static com.predic8.membrane.core.transport.http.client.protocol.WebSocketProtocolHandler.WEBSOCKET;
import static java.lang.Boolean.TRUE;
import static java.lang.Math.min;
import static java.lang.System.currentTimeMillis;

public class Http1ProtocolHandler extends AbstractProtocolHandler {

    private static final Logger log = LoggerFactory.getLogger(Http1ProtocolHandler.class.getName());

    /**
     * Upper bound for the idle timeout a backend may request via {@code Keep-Alive: timeout=...}.
     * Far above realistic server settings; keeps a bogus value from pooling a connection forever
     * or overflowing when converted to milliseconds.
     */
    private static final long MAX_KEEP_ALIVE_TIMEOUT_SECONDS = 3600;

    ResponseReader responseReader = (ext, ct) -> fromStream(ct.con().in, !ext.getRequest().isHEADRequest());

    public Http1ProtocolHandler(HttpClientConfiguration hcc, ConnectionFactory cf) {
        super(hcc, cf);
    }

    @Override
    public void handle(Exchange exchange, OutgoingConnectionType ct, HostColonPort target) throws Exception {

        // Also for a CONNECT, which goes to a proxy if one is configured
        replaceConnectionOptions(exchange.getRequest());

        final boolean bodyUnsent;
        try {
            // 100 - Continue
            if (answerConnectRequest(exchange, ct))
                return;

            // TODO only for HTTP1 ?
            ct.con().socket.setSoTimeout(configuration.getConnection().getSoTimeout());

            trace(exchange.getRequest());

            exchange.getRequest().write(ct.con().out, retainBodyForRetry());

            // TODO only for HTTP1 ?
            exchange.setTimeReqSent(currentTimeMillis());

            http10ShutDown(exchange, ct.con());

            exchange.setResponse(responseReader.read(exchange, ct));

            trace(exchange.getResponse());

            bodyUnsent = readFinalResponse(exchange, ct.con());
        } catch (Exception e) {
            // The request or the response is cut off, e.g. a response rejected while its header fields are read or a
            // read that timed out. What is left of it would be read as the response to the next request on the
            // connection: by a retry, or by the next request of a client connection the target connection is bound to.
            // A failed CONNECT through a proxy sets up no tunnel, so nothing else would close the connection.
            detachAndClose(exchange, ct.con());
            throw e;
        }
        exchange.getResponse().removeFieldsNamedInConnection();
        closeIfContentLeftUnread(exchange, ct.con());
        closeAfterResponseIfContentLeftUnsent(exchange.getRequest(), bodyUnsent, ct.con());

        // Only HTTP 1?
        exchange.setReceived();
        exchange.setTimeResReceived(currentTimeMillis());

        // Only HTTP 1?
        checkUpgradeResponse(exchange);
        rejectSwitchNotAskedFor(exchange, ct.con());
    }

    /**
     * A server may only switch to a protocol the request asked for (RFC 9110, section 7.8), and Membrane only relays
     * the upgrades the API allows. What follows any other 101 is not HTTP, so the connection is closed: read as the
     * response to the next request, it would answer a request it does not belong to.
     */
    private static void rejectSwitchNotAskedFor(Exchange exchange, Connection connection) {
        if (exchange.getResponse().getStatusCode() != 101 || exchange.getProperty(UPGRADED_PROTOCOL) != null)
            return;
        detachAndClose(exchange, connection);
        throw new MalformedHeaderException("The backend switched to a protocol the request did not ask for or that the API does not allow.");
    }

    /**
     * Sends the request with Membrane's own options for the backend connection instead of the client's (RFC 9110,
     * section 7.6.1). A proxy behind Membrane would otherwise remove the fields the client named, among them fields
     * Membrane added, such as <code>X-Forwarded-For</code>. An upgrade reaching this point was allowed, so it is sent
     * on.
     * <p>
     * The request then shows what the backend got, which is also what decides whether the backend connection is
     * kept. The client's own options were read when the request arrived, see
     * {@link com.predic8.membrane.core.transport.http.HttpServerHandler}.
     */
    private static void replaceConnectionOptions(Request request) {
        if (request.getHeader().getUpgradeProtocol() != null)
            request.getHeader().replaceConnection(UPGRADE);
        else
            request.getHeader().replaceConnection();
    }

    /**
     * The flags only say that the API allows an upgrade. The request that was sent must still ask for it: a plugin
     * after the one that set the flag may have removed or changed the upgrade.
     */
    @Override
    public void checkUpgradeResponse(Exchange exchange) {
        if (isUpgradeTo(exchange, WEBSOCKET) &&
            exchange.getProperty(ALLOW_WEBSOCKET) == TRUE) {
            exchange.setProperty(UPGRADED_PROTOCOL, WEBSOCKET);
            return;
        }
        if (isUpgradeTo(exchange, TCP) &&
            exchange.getProperty(ALLOW_TCP) == TRUE) {
            exchange.setProperty(UPGRADED_PROTOCOL, TCP);
        }
    }

    private static boolean isUpgradeTo(Exchange exchange, String protocol) {
        return exchange.getResponse().getStatusCode() == 101 &&
               protocol.equalsIgnoreCase(exchange.getResponse().getHeader().getUpgradeProtocol()) &&
               protocol.equalsIgnoreCase(exchange.getRequest().getHeader().getUpgradeProtocol());
    }

    @Override
    public void cleanup(Exchange exchange) {
        if (exchange.getRequest().isCONNECTRequest())
            return;

        Connection tc = exchange.getTargetConnection();
        if (tc != null) {
            applyKeepAliveHeader(exchange.getResponse(), tc);
            // Decided now: the fields that tell are removed below, or replaced when the response is sent on
            tc.setReusable(exchange.canKeepConnectionAlive());
            // Before the observer is added: a body that is already complete, e.g. of a 204, notifies it at once
            tc.setExchange(exchange);
            exchange.getResponse().addObserver(tc);
        }
        final var acceptedUpgrades = upgradesTheApiAccepts(exchange);
        // Read for the backend connection by now. Connection stays until the response is sent on: a close also closes
        // the client connection, see HttpServerHandler.
        exchange.getResponse().getHeader().removeHopByHopFieldsExcept(CONNECTION);
        if (!acceptedUpgrades.isEmpty())
            exchange.getResponse().getHeader().add(UPGRADE, String.join(", ", acceptedUpgrades));
    }

    /**
     * A 426 lists the protocols the client has to upgrade to (RFC 9110, section 15.5.22). <code>Upgrade</code> is
     * hop-by-hop, though: only the protocols the API accepts for an upgrade on the client connection are passed on.
     * The <code>Connection</code> option is added when the response is sent, see
     * {@link com.predic8.membrane.core.transport.http.HttpServerHandler}.
     *
     * @return the protocols of the backend's <code>Upgrade</code> that the API accepts, empty unless the status is 426
     */
    private static List<String> upgradesTheApiAccepts(Exchange exchange) {
        if (exchange.getResponse().getStatusCode() != 426)
            return List.of();
        return exchange.getResponse().getHeader().getSingleValues(UPGRADE)
                .filter(protocol -> acceptsUpgradeTo(exchange.getProxy(), protocol))
                .toList();
    }

    /**
     * Looks at the configured plugins rather than at {@link Exchange#ALLOW_WEBSOCKET} and {@link Exchange#ALLOW_TCP}:
     * those are only set for a request that asks for an upgrade, while a 426 usually answers one that does not.
     * <p>
     * The whole protocol token is compared, as for a request: a protocol with a version, such as
     * <code>websocket/13</code>, would be refused when the client asks for it.
     */
    private static boolean acceptsUpgradeTo(Proxy proxy, String protocol) {
        if (proxy == null)
            return false;
        if (WEBSOCKET.equalsIgnoreCase(protocol))
            return WebSocketInterceptor.findIn(proxy).isPresent();
        if (TCP.equalsIgnoreCase(protocol))
            return proxy.getFlow().stream().anyMatch(TCPInterceptor.class::isInstance);
        return false;
    }

    private void applyKeepAliveHeader(Response response, Connection con) {
        String value = response.getHeader().getFirstValue(KEEP_ALIVE);
        if (value == null)
            return;

        long timeoutSeconds = Header.parseKeepAliveHeader(value, TIMEOUT);
        if (timeoutSeconds != -1)
            con.setTimeout(min(timeoutSeconds, MAX_KEEP_ALIVE_TIMEOUT_SECONDS) * 1000);

        long max = Header.parseKeepAliveHeader(value, MAX);
        if (max != -1 && max < con.getMaxExchanges())
            con.setMaxExchanges((int) max);
    }

    private void http10ShutDown(Exchange exchange, Connection connection) throws IOException {
        if (!exchange.getRequest().isHTTP10())
            return;
        exchange.getHandler().shutdownInput();
        Util.shutdownOutput(connection.socket);
    }

    /**
     * RFC 9110 §15.2: a 1xx other than 101 is followed by the final response on the same connection.
     * Membrane does not relay interim responses, so they are dropped. The first 100 Continue releases a
     * body held back by <code>Expect: 100-continue</code>, whatever interim responses came before it.
     *
     * @return whether a body held back by <code>Expect: 100-continue</code> was never sent, because the final response
     *         came without a 100 Continue
     */
    private boolean readFinalResponse(Exchange exchange, Connection c) throws IOException, EndOfStreamException {
        Response response = exchange.getResponse();
        boolean bodyPending = exchange.getRequest().getHeader().is100ContinueExpected();
        while (isInterim(response.getStatusCode())) {
            if (response.getStatusCode() == 100 && bodyPending) {
                exchange.getRequest().getBody().write(getBodyTransferer(exchange, c), retainBodyForRetry());
                c.out.flush();
                bodyPending = false;
            } else {
                log.debug("Skipping interim response {}.", response.getStatusCode());
            }
            response.read(c.in, !exchange.getRequest().isHEADRequest());
        }
        return bodyPending;
    }

    private static boolean isInterim(int status) {
        return status >= 100 && status < 200 && status != 101;
    }

    /**
     * The request announced content that was held back by <code>Expect: 100-continue</code> and never sent, as the
     * backend answered with a final status instead of 100 Continue. The backend may still read that content (RFC 9110,
     * section 10.1.1), and would take the beginning of the next request on the connection for it. So the
     * connection is closed once the response is complete.
     */
    private static void closeAfterResponseIfContentLeftUnsent(Request request, boolean bodyUnsent, Connection c) {
        if (bodyUnsent && !request.shouldNotContainBody())
            c.closeAfterResponse();
    }

    /**
     * The response was read without the content its framing announced, see {@link Response#hasUnreadContent()},
     * so the connection is out of sync.
     */
    private static void closeIfContentLeftUnread(Exchange exchange, Connection c) {
        if (!exchange.getResponse().hasUnreadContent())
            return;
        detachAndClose(exchange, c);
    }

    /**
     * Closes a connection that is out of sync. It is detached before closing, as {@link Connection#close()} already
     * hands it back to the connection manager. A failing close must not replace the outcome of the exchange: the
     * complete response, or the exception that cut it off.
     */
    private static void detachAndClose(Exchange exchange, Connection c) {
        exchange.setTargetConnection(null);
        try {
            c.close();
        } catch (IOException e) {
            log.debug("Could not close connection that is out of sync: {}", e.getMessage());
        }
    }

    private static @NotNull AbstractBodyTransferer getBodyTransferer(Exchange exchange, Connection c) {
        return exchange.getRequest().getHeader().isChunked() ? new ChunkedBodyTransferer(c.out) : new PlainBodyTransferer(c.out);
    }

    /**
     * @return true if the request was a CONNECT and has been answered, so no further exchange with the
     *         target is needed
     */
    private boolean answerConnectRequest(Exchange exchange, OutgoingConnectionType ct) throws IOException, EndOfStreamException {
        if (!exchange.getRequest().isCONNECTRequest())
            return false;

        if (ct.con().getProxyConfiguration() != null) {
            exchange.getRequest().write(ct.con().out, retainBodyForRetry());
            Response response = readConnectResponse(ct.con());
            // Only a 2xx sets up a tunnel (RFC 9110, section 9.3.6).
            if (!response.isOk()) {
                log.info("Proxy did not accept CONNECT request, status code {}.", response.getStatusCode());
                gateway(isProduction(exchange), "proxy")
                        .title("Bad Gateway")
                        .addSubSee("connect")
                        .status(502)
                        .detail("Could not connect to proxy server")
                        .internal("proxy-status", response.getStatusCode())
                        .buildAndSetResponse(exchange);
                // No tunnel was established: do not mark the exchange as upgraded and
                // close the connection to the proxy, as nobody else will.
                detachAndClose(exchange, ct.con());
                return true;
            }
        }
        exchange.getRequest().setUri(NOT_APPLICABLE); // TODO Why?
        exchange.setResponse(ok().build());
        exchange.setProperty(UPGRADED_PROTOCOL, METHOD_CONNECT);
        return true;
    }

    // A TLS record can take multiple socket reads. Enforce one deadline independently of read progress.
    private Response readConnectResponse(Connection connection) throws IOException, EndOfStreamException {
        var settings = configuration.getConnection();
        int timeout = settings.getSoTimeout() > 0 ? settings.getSoTimeout() : settings.getTimeout();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout > 0 ? timeout : 10_000);
        var socket = connection.socket;
        var pending = new AtomicBoolean(true);
        var timer = Thread.startVirtualThread(() -> {
            try {
                TimeUnit.NANOSECONDS.sleep(deadline - System.nanoTime());
                if (pending.getAndSet(false))
                    socket.close();
            } catch (InterruptedException ignored) {
                // Response processing finished.
            } catch (IOException e) {
                log.debug("Could not close timed out proxy socket", e);
            }
        });
        Response response;
        try {
            response = readProxyHeaders(connection);
        } catch (IOException | EndOfStreamException | RuntimeException e) {
            if (pending.getAndSet(false)) {
                timer.interrupt();
                throw e;
            }
            throw connectTimeout(e);
        }
        // Only the winner may use the socket. Interrupting the timer alone would race with close().
        if (!pending.getAndSet(false))
            throw connectTimeout(null);
        timer.interrupt();
        if (deadline - System.nanoTime() <= 0)
            throw connectTimeout(null);
        return response;
    }

    private static SocketTimeoutException connectTimeout(Exception cause) {
        var failure = new SocketTimeoutException("Timed out waiting for the proxy CONNECT response");
        failure.initCause(cause);
        return failure;
    }

    private static Response readProxyHeaders(Connection connection) throws IOException, EndOfStreamException {
        var response = fromStream(connection.in, false);
        while (isInterim(response.getStatusCode())) {
            try {
                response = fromStream(connection.in, false);
            } catch (NoResponseException e) {
                // The proxy closed before the final response. Reject the tunnel below.
                break;
            }
        }
        return response;
    }

    /**
     * The HTTP client also runs without a router, e.g. on its own or with a {@link FakeHttpHandler}. Then
     * production mode is assumed.
     */
    private static boolean isProduction(Exchange exchange) {
        final var handler = exchange.getHandler();
        if (handler == null || handler.getTransport() == null)
            return true;
        return handler.getTransport().getRouter().getConfiguration().isProduction();
    }
}
