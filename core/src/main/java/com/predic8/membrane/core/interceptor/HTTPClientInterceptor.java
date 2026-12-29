/* Copyright 2011, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MalformedHeaderException;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.http.TooManyHeaderFieldsException;
import com.predic8.membrane.core.http.UnsupportedTransferCodingException;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;
import com.predic8.membrane.core.transport.http.*;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.transport.http2.HeaderListTooLargeException;
import com.predic8.membrane.core.util.URLUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.*;

import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.util.HttpUtil.MAX_LINE_LENGTH;
import static com.predic8.membrane.core.util.URLParamUtil.uriForLog;
import static com.predic8.membrane.core.util.URLUtil.isAbsoluteUrl;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

/**
 * @description The <i>httpClient</i> sends the request of an exchange to a Web
 * Server using the HTTP protocol. Usually it will be globally used
 * inside the transport. However, it is also possible to use it
 * inside a proxy to give the proxy an individual configuration for
 * its outgoing HTTP connection that is different from the global
 * configuration in the transport.
 */
@MCElement(name = "httpClient", excludeFromFlow = true)
public class HTTPClientInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(HTTPClientInterceptor.class.getName());

    private static final String PROXIES_HINT = " Maybe the target is only reachable over an HTTP proxy server. Please check proxy settings in apis.yaml or proxies.xml.";

    // null => inherit from HttpClientConfiguration unless explicitly set here
    private Boolean failOverOn5XX;

    private HttpClientConfiguration httpClientConfig;

    private HttpClient httpClient;

    public HTTPClientInterceptor() {}

    public HTTPClientInterceptor(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public void init() {
        name = "http client";
        setAppliedFlow(REQUEST_FLOW);

        super.init();

        if (httpClientConfig == null) httpClientConfig = router.getHttpClientConfig();

        // Overwrite httpClientConfiguration with local value
        if (failOverOn5XX != null) {
            httpClientConfig.getRetryHandler().setFailOverOn5XX(failOverOn5XX);
        }

        if (httpClient == null) {
            httpClient = router.getHttpClientFactory().createClient(httpClientConfig);
        }

        httpClient.setStreamPumpStats(getRouter().getStatistics().getStreamPumpStats());
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        try {
            applyTargetModifications(exc);
            httpClient.call(exc);
            return RETURN;
        } catch (ConnectException e) {
            var msg = "Target %s is not reachable.".formatted(uriForLog(getDestination(exc)));
            log.warn("{} {}", msg, PROXIES_HINT);
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Bad Gateway")
                    .addSubSee("connect")
                    .status(502)
                    .detail(msg)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (SocketException e) {
            badGateway(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("socket-exception")
                    .detail("Error communicating with target %s. Reason: %s".formatted(uriForLog(getDestination(exc)), e.getMessage()))
                    .exception(e)
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (EOFWhileReadingLineException e) {
            badGateway(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("Backend closed the connection before the response was complete.")
                    .addSubSee("socket-closed")
                    .internal("target", uriForLog(getDestination(exc)))
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (SocketTimeoutException e) {
            // Name the phase: a connect timeout means the target never accepted the connection, a read
            // timeout means it accepted but did not answer. Both used to be logged as
            // "is not reachable.", which is also what a refused connection logs, so the three were
            // indistinguishable in the log.
            boolean whileConnecting = e instanceof ConnectTimeoutException;
            var msg = "Target %s timed out %s.".formatted(uriForLog(getDestination(exc)),
                    whileConnecting ? "while the connection was being established, no request was sent"
                                    : "while waiting for the response, the request had already been sent");
            log.info("{} Reason: {}", msg, e.getMessage());
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Gateway Timeout")
                    .status(504)
                    .addSubSee(whileConnecting ? "connect-timeout" : "socket-timeout")
                    .detail(msg)
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (UnknownHostException e) {
            String msg = "Target host %s of API %s is unknown. DNS was unable to resolve host name.".formatted(URLUtil.getAuthority(getDestination(exc)), exc.getProxy().getName());
            log.warn("{} {}", msg, PROXIES_HINT);
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("unknown-host")
                    .status(502)
                    .detail(msg)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (MalformedURLException e) {
            if (isBackendMissingInConfiguration(exc)) {
                createNoTargetResponse(exc);
                return ABORT;
            }
            log.info("Malformed URL. Requested path is: {} {}", escapeControlCharsForLog(exc.getRequest().getUri()), escapeControlCharsForLog(e.getMessage()));
            log.debug("", e);
            user(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Request path or 'Host' header is malformed")
                    .addSubSee("malformed-url")
                    .internal("proxy", exc.getProxy().getName())
                    .internal("url", exc.getRequest().getUri())
                    .internal("hostHeader", exc.getRequest().getHeader().getHost())
                    .detail(e.getMessage())
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (ProtocolUpgradeDeniedException e) {
            log.debug("Denied protocol upgrade request. uri={} protocol={}", exc.getRequest().getUri(), e.getProtocol());
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .status(403)
                    .title("Protocol upgrade has been denied.")
                    .addSubSee("denied-protocol-upgrade")
                    .internal("hint", "Protocol upgrades are supported by Membrane for 'websocket' and 'tcp', but have to be allowed in the configuration explicitly.")
                    .internal("proxy", exc.getProxy().getName())
                    .internal("url", exc.getRequest().getUri())
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (UnableToTunnelException e) {
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Network error")
                    .detail(e.getMessage())
                    .internal("proxy", exc.getProxy().getName())
                    .internal("url", exc.getRequest().getUri())
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (UnsupportedTransferCodingException e) {
            // The backend response has a transfer coding Membrane does not decode, e.g. "gzip, chunked".
            log.warn("Backend {} returned a response with an unsupported transfer coding: {}", uriForLog(getDestination(exc)), escapeControlCharsForLog(e.getMessage()));
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Bad Gateway")
                    .status(502)
                    .addSubSee("unsupported-transfer-coding")
                    .detail(e.getMessage())
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (TooManyHeaderFieldsException e) {
            // RetryHandler logs it with the node that sent the response.
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Bad Gateway")
                    .status(502)
                    .addSubSee("header-fields-too-large")
                    .detail(e.getMessage())
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (LineTooLongException e) {
            // RetryHandler logs it with the node that sent the response.
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Bad Gateway")
                    .status(502)
                    .addSubSee("header-fields-too-large")
                    .detail("A line of the backend response has %d characters or more.".formatted(MAX_LINE_LENGTH))
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (MalformedHeaderException e) {
            // The backend response has invalid framing (e.g. conflicting Content-Length),
            // RFC 9112 §6.3. We cannot safely forward it, so reject with 502 Bad Gateway.
            log.warn("Backend {} returned a response with invalid framing: {}", uriForLog(getDestination(exc)), escapeControlCharsForLog(e.getMessage()));
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Bad Gateway")
                    .status(502)
                    .addSubSee("invalid-framing")
                    .detail(e.getMessage())
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (HeaderListTooLargeException e) {
            // The backend's HTTP/2 SETTINGS_MAX_HEADER_LIST_SIZE refuses the request on every node tried, so nothing
            // was sent. RetryHandler logs it with the node.
            gateway(router.getConfiguration().isProduction(), getDisplayName())
                    .title("Bad Gateway")
                    .status(502)
                    .addSubSee("header-fields-too-large")
                    .detail("The request header fields exceed the size the backend accepts.")
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        } catch (MessageException e) {
            // Not a problem with the backend: the request body could not be read, e.g. the client stopped
            // sending or it exceeded a limit. The flow controller describes it, see BodyFailureProblems.bodyFailure().
            throw e;
        } catch (Exception e) {
            log.error("", e);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("Error sending request to backend.")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    /**
     * Without a target the destination is the request URI, see DispatchingInterceptor, or "/", see
     * InternalRoutingInterceptor. A destination set by the flow can lack a host, too. In both cases the configuration is
     * wrong and not the request. That is different for a forward proxy, which is no AbstractServiceProxy, and for a target
     * with an expression: there the host can come from the request.
     */
    private boolean isBackendMissingInConfiguration(Exchange exc) {
        return exc.getProxy() instanceof AbstractServiceProxy asp
               && !asp.getTarget().isUrlIsTemplate()
               && !isAbsoluteUrl(getDestination(exc));
    }

    private void createNoTargetResponse(Exchange exc) {
        final var msg = "The flow of %s ended without a response, and the destination '%s' names no host to send the request to. End the flow with 'return', configure a 'target' with a 'url' or 'host', or set a 'destination' with a complete URL. If an internal API is called, check its flow and target as well."
                .formatted(exc.getProxy().getName(), uriForLog(getDestination(exc)));
        log.warn(msg);
        internal(router.getConfiguration().isProduction(), getDisplayName())
                .title("No target configured")
                .addSubSee("no-target")
                .internal("proxy", exc.getProxy().getName())
                .internal("url", uriForLog(exc.getRequest().getUri()))
                .detail(msg)
                .buildAndSetResponse(exc);
    }

    // Used to update the httpClientConfig in tests
    public void updateHttpClientConfig(HttpClientConfiguration httpClientConfig) {
        this.httpClient = null;
        this.httpClientConfig = httpClientConfig;
        init();
    }

    /**
     * Manipulates the target URL according to the target (change of method, URL expression)
     *
     * @param exc
     */
    void applyTargetModifications(Exchange exc) {
        if (!(exc.getProxy() instanceof AbstractServiceProxy asp) || asp.getTarget() == null)
            return;

        asp.getTarget().applyModifications(exc);
    }

    /**
     * The destination of the last attempt, which is the one that failed. With several destinations, e.g. for load
     * balancing or failover, the RetryHandler may have tried other nodes before. Falls back to the first destination
     * if no attempt was made.
     */
    private String getDestination(Exchange exc) {
        final var used = exc.getUsedDestination();
        return used != null ? used : exc.getDestinations().getFirst();
    }

    public boolean isFailOverOn5XX() {
        return failOverOn5XX;
    }

    /**
     * @description Whether to retry again (possibly the next node, when load
     * balancing is active) after a HTTP status code
     * 500&lt;=<i>x</i>&lt;600 was received.
     * @default false
     */
    @MCAttribute
    public void setFailOverOn5XX(boolean failOverOn5XX) {
        this.failOverOn5XX = failOverOn5XX;
    }

    public HttpClientConfiguration getHttpClientConfig() {
        return httpClientConfig;
    }

    /**
     * @description Connection pooling, timeout, retry, and proxy settings for outgoing HTTP connections made by
     * this element. When omitted, the router's global <code>httpClientConfig</code> applies.
     */
    @MCChildElement
    public void setHttpClientConfig(HttpClientConfiguration httpClientConfig) {
        this.httpClientConfig = httpClientConfig;
        // Force init() to rebuild httpClient from the new config instead of keeping a stale one.
        this.httpClient = null;
    }
}
