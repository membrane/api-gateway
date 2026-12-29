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

package com.predic8.membrane.core.exchange;

import com.predic8.membrane.core.http.BodyCollectingMessageObserver;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.proxies.SSLableProxy;
import com.predic8.membrane.core.transport.http.AbstractHttpHandler;
import com.predic8.membrane.core.transport.http.Connection;
import com.predic8.membrane.core.util.HttpUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.List;
import java.util.Map;

import static java.util.stream.Collectors.toMap;

public class Exchange extends AbstractExchange {

    /* Exchange Properties */
    public static final String HTTP_SERVLET_REQUEST = "membrane.servlet.request";
    public static final String ALLOW_WEBSOCKET = "membrane.use.websocket";
    public static final String ALLOW_TCP = "membrane.use.tcp";
    /**
     * Please note that this is a relic from RFC7540 and has been removed in RFC9113. It is present for backward
     * compatibility (i.e. for Java's internal HTTP client).
     */
    public static final String ALLOW_H2 = "membrane.use.h2";
    public static final String SSL_CONTEXT = "membrane.ssl.context";
    public static final String OAUTH2 = "membrane.oauth2";
    public static final String SNI_SERVER_NAME = "membrane.sni.server.name";
    public static final String WS_ORIGINAL_EXCHANGE = "membrane.ws.original.exchange";
    public static final String SECURITY_SCHEMES = "membrane.security.schemes";
    /**
     * Set to {@link Boolean#TRUE} by an interceptor that turns the client connection into a tunnel without sending
     * an HTTP response, like the stompClient after a CONNECT or STOMP frame. The handler then writes no response,
     * and the tunnel starts when the exchange is completed.
     */
    public static final String TUNNELED_WITHOUT_RESPONSE = "membrane.tunneled.without.response";

    private AbstractHttpHandler handler;

    private String originalHostHeader = "";

    private static final Logger log = LoggerFactory.getLogger(Exchange.class);

    private Connection targetConnection;
    private String responseDestination;

    /**
     * No property, because the flow can read those, e.g. with <code>${toJSON(property)}</code>.
     */
    private AbstractServiceProxy proxyWithoutTarget;

    private long id;

    public Exchange(AbstractHttpHandler handler) {
        this.handler = handler;
        this.id = hashCode();
    }

    /**
     * For HttpResendRunnable
     *
     * @param original Exchange
     */
    public Exchange(Exchange original, AbstractHttpHandler handler) {
        super(original);
        this.handler = handler;
        originalHostHeader = original.originalHostHeader;
        proxyWithoutTarget = original.proxyWithoutTarget;
        id = hashCode();
    }

    public AbstractHttpHandler getHandler() {
        return handler;
    }

    public String getOriginalHostHeaderHost() {
        return originalHostHeader.replaceFirst(":.*", "");
    }

    public String getOriginalHostHeaderPort() {
        int pos = originalHostHeader.indexOf(':');
        if (pos == -1) {
            return "";
        } else {
            return originalHostHeader.substring(pos + 1);
        }
    }

    public String getOriginalHostHeader() {
        return originalHostHeader;
    }

    public void setOriginalHostHeader(String hostHeader) {
        originalHostHeader = hostHeader;
    }

    @Override
    public void setRequest(Request req) {
        super.setRequest(req);
        if (req != null)
            setOriginalHostHeader(req.getHeader().getHost());
    }

    /**
     * The destination of the attempt that returned the response, or null before a backend call succeeds.
     * Remains available after the response body has released the connection.
     */
    public String getResponseDestination() {
        return responseDestination;
    }

    public void setResponseDestination(String responseDestination) {
        this.responseDestination = responseDestination;
    }

    public Connection getTargetConnection() {
        return targetConnection;
    }

    public void setTargetConnection(Connection con) {
        targetConnection = con;
    }

    public void collectStatistics() {
        // proxy is null when a request is rejected before routing (e.g. invalid method).
        if (proxy != null)
            proxy.getStatisticCollector().collect(this);
    }

    /**
     * Returns the relative original URI.
     * <p>
     * "original" meaning "as received by Membrane's transport".
     * <p>
     * To be used, for example, when generating self-referring web pages.
     */
    public String getOriginalRelativeURI() {
        if (HttpUtil.isAbsoluteURI(getOriginalRequestUri())) {
            try {
                return new URL(getOriginalRequestUri()).getFile();
            } catch (MalformedURLException e) {
                throw new RuntimeException("Request has a malformed URI: "
                                           + getOriginalRequestUri(), e);
            }
        }
        return getOriginalRequestUri();
    }

    /**
     * Replaces the destinations, e.g. from a script. They no longer depend on a target then, see
     * {@link #getProxyWithoutTarget()}.
     */
    @Override
    public void setDestinations(final List<String> destinations) {
        super.setDestinations(destinations);
        proxyWithoutTarget = null;
    }

    /**
     * The proxy that should have determined the destination but has no target, so that the destination is only a
     * placeholder without a host. With internal routing that is not {@link #getProxy()}.
     *
     * @return null if the destination comes from a target or was set by the flow
     */
    public AbstractServiceProxy getProxyWithoutTarget() {
        return proxyWithoutTarget;
    }

    /**
     * @param proxyWithoutTarget null if the destination does not depend on a missing target
     */
    public void setProxyWithoutTarget(final AbstractServiceProxy proxyWithoutTarget) {
        this.proxyWithoutTarget = proxyWithoutTarget;
    }

    public Map<String, String> getStringProperties() {
        return properties.entrySet().stream()
                .filter(entry -> entry.getValue() instanceof String)
                .collect(toMap(Map.Entry::getKey, e -> (String) e.getValue()));
    }

    @Override
    public void detach() {
        super.detach();
        handler = null;
        proxyWithoutTarget = null;
    }

    /**
     * Detaches the target connection and closes it. Used to reclaim a connection that would otherwise
     * be orphaned when an exception skipped the normal hand-over. It must not go back to the pool
     * either: the request body may have been written to it only partially.
     *
     * @return whether a connection was still attached
     */
    public boolean closeTargetConnection() {
        Connection con = targetConnection;
        if (con == null)
            return false;
        targetConnection = null;
        try {
            con.close();
        } catch (IOException e) {
            log.debug("Closing target connection.", e);
        }
        return true;
    }

    public boolean canKeepConnectionAlive() {
        return canKeepAlive(getRequest()) && canKeepAlive(getResponse());
    }

    /**
     * A message whose body read failed leaves the connection desynchronized: the rest of the body is
     * still in the stream and would be parsed as the beginning of the next message. Keep-alive headers
     * alone are therefore not enough to decide that a connection may be reused.
     */
    private static boolean canKeepAlive(Message m) {
        return m.isKeepAlive() && !m.getBody().hasFailed();
    }

    @Override
    public long getId() {
        return id;
    }

    @Override
    public Exchange createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
        Exchange exc = updateCopy(this, new Exchange(null), bodyUpdatedCallback, strategy, limit);
        exc.setId(this.getId());
        return exc;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getInboundProtocol() {
        Proxy rule = getProxy();
        if (!(rule instanceof SSLableProxy sp))
            return "http";
        if (sp.getSslInboundContext() == null)
            return "http";
        else
            return "https";
    }
}
