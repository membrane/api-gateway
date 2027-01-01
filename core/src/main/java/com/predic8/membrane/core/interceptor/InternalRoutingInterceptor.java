/*
 *  Copyright 2024 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.proxies.*;
import org.jetbrains.annotations.*;
import org.slf4j.*;

import java.net.*;
import java.util.*;

import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.exchange.Exchange.*;
import static com.predic8.membrane.core.interceptor.FlowController.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static com.predic8.membrane.core.util.URLUtil.*;

/**
 * @description Routes a request to another proxy configured in the same router when its current
 * destination is an <code>internal://</code> URI, running that proxy's interceptor chain in-process
 * instead of over the network. If an interceptor along that chain returns early, the corresponding
 * response handlers are invoked on the way back before control returns to the original proxy's flow.
 */
@MCElement(name = "internalRouting")
public class InternalRoutingInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(InternalRoutingInterceptor.class.getName());
    public static final String REVERSE_INTERCEPTOR_LIST = "membrane.routing.back.interceptors";

    @Override
    public Outcome handleRequest(Exchange exchange) {
        if (!isTargetInternal(exchange))
            return CONTINUE;

        Proxy currentProxy = exchange.getProxy(); // Store current rule (an internal API if it was started by a schedule)

        if (hasOwnTargetSettings(currentProxy)) {
            exchange.getProperties().remove(SSL_CONTEXT);
            exchange.getProperties().remove(SNI_SERVER_NAME);
        }

        Outcome outcome;
        try {
         outcome = routeService(exchange);
            if (outcome == RETURN) { // An interceptor returned RETURN, so shortcut flow and return
                outcome = getFlowController().invokeResponseHandlers(exchange, takeBackInterceptors(exchange));
                if (outcome == CONTINUE) {
                    outcome = RETURN; // Signal that the flow reversed, even when during response flow an interceptor returns CONTINUE
                }
            } else if (outcome == ABORT) { // An interceptor returned ABORT, so shortcut flow and abort
                handleAbort(exchange);
            }
        } catch (Exception e) {
            String detail = "Could not invoke request handler for internal route.";
            log.error(detail, e); // Most should be handled inside the interceptors
            recordAbortionReason(exchange, e);
            internal(router.getConfiguration().isProduction(),getDisplayName())
                    .flow(Flow.REQUEST)
                    .detail(detail)
                    .exception(e)
                    .buildAndSetResponse(exchange);
            handleAbort(exchange); // Unwind the services entered before the failure
            exchange.setProxy(currentProxy); // So that the abort handlers of the calling rule are invoked
            return ABORT;
        }

        exchange.setProxy(currentProxy); // Restore current rule, so that the response interceptors of that rule could be invoked
        return outcome;
    }

    @Override
    public void handleAbort(Exchange exc) {
        getFlowController().invokeAbortHandlers(exc, takeBackInterceptors(exc));
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        try {
            return getFlowController().invokeResponseHandlers(exc, takeBackInterceptors(exc));
        } catch (Exception e) {
            String detail = "Could not invoke response handler for internal route.";
            log.error(detail, e); // Most should be handled inside the interceptors
            internal(router.getConfiguration().isProduction(),getDisplayName())
                    .flow(Flow.RESPONSE)
                    .detail(detail)
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }
    }

    /**
     * Route to service.
     *
     * @param exchange
     * @return Outcome
     * @throws Exception
     */
    private @Nullable Outcome routeService(Exchange exchange) throws Exception {
        AbstractServiceProxy service = getRuleByDest(exchange);
        final var serviceName = getAuthority(exchange.getDestinations().getFirst());
        // Read before assignRule() replaces them
        final var callerSslContext = exchange.getProperty(SSL_CONTEXT);
        final var callerServerName = exchange.getProperty(SNI_SERVER_NAME);
        RuleMatchingInterceptor.assignRule(exchange, service);
        if (service.getTargetSSL() != null)
            setOrRemoveProperty(exchange, SNI_SERVER_NAME, service.getTargetSSL().getServerName());
        updateRequestPath(exchange);
        // The caller may have set an unmodifiable list, but plugins change the list in place
        exchange.setDestinations(new ArrayList<>(exchange.getDestinations()));
        addRequestPathToDestination(exchange, serviceName);
        Outcome outcome = callInterceptors(exchange, service.getFlow());
        final var useTarget = !hasFlowChosenBackend(exchange, service, serviceName);
        if (outcome == ABORT || outcome == RETURN) {
            // Not called, but ReverseProxyingInterceptor needs it to recognize a redirect to the target
            if (useTarget)
                setDestination(exchange, getTargetWithoutRequestPath(exchange, service));
            return outcome;
        }
        if (useTarget) {
            try {
                setDestination(exchange, getTargetAddress(exchange, service));
            } catch (IllegalArgumentException | URISyntaxException e) {
                // The flow may have set an invalid request URI, e.g. from a value of the client
                log.debug("Invalid request URI for the target of {}.", service.getName(), e);
                recordAbortionReason(exchange, e);
                DispatchingInterceptor.setInvalidPathResponse(exchange, e, router);
                return ABORT;
            }
        }
        if (isTargetInternal(exchange)) {
            if (hasOwnTargetSettings(service)) {
                setOrRemoveProperty(exchange, SSL_CONTEXT, callerSslContext);
                setOrRemoveProperty(exchange, SNI_SERVER_NAME, callerServerName);
            }
            return routeService(exchange); // Service calls service, so continue recursively
        }
        return outcome;
    }

    /**
     * The ssl of an internal API is only for its own backend. The ssl of other APIs is passed on to the next API.
     */
    private static boolean hasOwnTargetSettings(Proxy proxy) {
        return proxy instanceof InternalProxy api && api.getTargetSSL() != null;
    }

    private static void setOrRemoveProperty(Exchange exchange, String key, @Nullable Object value) {
        if (value != null)
            exchange.setProperty(key, value);
        else
            exchange.getProperties().remove(key);
    }

    /**
     * Call the interceptors of the service(s) and store them in a list, so that they can be invoked on the way back again
     *
     * @param exchange
     * @param interceptors
     * @return Outcome
     */
    private @NotNull Outcome callInterceptors(Exchange exchange, List<Interceptor> interceptors) {

        var backInterceptors = getBackInterceptors(exchange);

        for (Interceptor interceptor : interceptors) {
            if (!interceptor.handlesRequests()) {
                backInterceptors.add(interceptor);
                continue;
            }

            try {
                Outcome o = interceptor.handleRequest(exchange);
                if (o == ABORT)
                    recordAbort(exchange, interceptor, Flow.REQUEST);
                if (o == RETURN || o == ABORT) {
                    return o;
                }
                backInterceptors.add(interceptor);
            } catch (Exception e) {
                log.debug("Error from interceptor {}. Aborting. Reason {}.", interceptor.getClass().getSimpleName(), e.getMessage());
                getFlowController().setErrorResponse(exchange, interceptor.getDisplayName(), Flow.REQUEST, e);
                recordAbortionReason(exchange, e);
                return ABORT;
            } catch (Error e) {
                // Abort instead of letting it escape, so that the abort handlers release their resources.
                log.warn("Error from interceptor {}. Aborting.", interceptor.getDisplayName(), e);
                recordAbortionReason(exchange, e);
                return ABORT;
            }
        }
        return CONTINUE;
    }

    /**
     * During its flow, a service sees the internal:// destination it was called with, because plugins take the request
     * path from there. A path alone, or another path of the same service, is no backend: the target is used then.
     */
    private boolean hasFlowChosenBackend(Exchange exchange, AbstractServiceProxy service, String serviceName) {
        final var destinations = exchange.getDestinations();
        if (destinations.isEmpty() || destinations.getFirst().startsWith("/"))
            return false;
        return !isTargetInternal(exchange) || !isSameService(getAuthority(destinations.getFirst()), service, serviceName);
    }

    /**
     * A service can be called by its id and by its name. The name it was called with is compared first, because after a
     * reload of the configuration the lookup finds another object.
     */
    private boolean isSameService(String idOrName, AbstractServiceProxy service, String serviceName) {
        return idOrName.equals(serviceName) || router.getRuleManager().getRuleByIdOrName(idOrName, Proxy.class) == service;
    }

    private boolean isTargetInternal(Exchange exc) {
        return isInternal(exc.getDestinations().getFirst());
    }

    private static boolean isInternal(String url) {
        return url.startsWith("internal:");
    }

    private AbstractServiceProxy getRuleByDest(Exchange exchange) {
        Proxy proxy = router.getRuleManager().getRuleByIdOrName(getAuthority(exchange.getDestinations().getFirst()), Proxy.class);
        if (proxy == null)
            throw new RuntimeException("No api found for destination " + exchange.getDestinations().getFirst());
        if (!proxy.isActive())
            throw new RuntimeException("API %s is not active. Its initialization failed.".formatted(proxy.getName()));
        if (proxy instanceof AbstractServiceProxy sp)
            return sp;
        throw new RuntimeException("Not a service proxy: " + proxy.getClass().getSimpleName());
    }

    /**
     * Type List is used to keep it compatible with the functions from FlowController
     *
     * @param exc
     * @return
     */
    private static List<Interceptor> getBackInterceptors(Exchange exc) {
        Object o = exc.getProperty(REVERSE_INTERCEPTOR_LIST);
        if (o != null)
            return (List<Interceptor>) o;

        var l = new ArrayList<Interceptor>();
        exc.setProperty(REVERSE_INTERCEPTOR_LIST, l);
        return l;
    }

    /**
     * Removes the interceptors from the exchange, so that they are unwound only once: with internalRouting in a flow,
     * several InternalRoutingInterceptors are called on the way back, and one of them can be in the list itself.
     */
    private static List<Interceptor> takeBackInterceptors(final Exchange exc) {
        final var interceptors = getBackInterceptors(exc);
        exc.getProperties().remove(REVERSE_INTERCEPTOR_LIST);
        return interceptors;
    }

    /**
     * Takes path and query over as they are. The rule was matched on the encoded path, so it must not be decoded here.
     */
    private static void updateRequestPath(Exchange exchange) throws URISyntaxException {
        final var destination = new URI(exchange.getDestinations().getFirst());
        final var path = destination.getRawPath();
        if (path != null && !path.isEmpty()) {
            final var query = destination.getRawQuery();
            exchange.getRequest().setUri(query == null ? path : path + "?" + query);
        }
    }

    /**
     * If an internal API calls another one, the destination may have no path, see getTargetAddress(). Plugins such as
     * the rewriter take the request path from the destination.
     */
    private static void addRequestPathToDestination(Exchange exchange, String serviceName) throws URISyntaxException {
        final var destinations = exchange.getDestinations();
        final var path = new URI(destinations.getFirst()).getPath();
        final var requestUri = exchange.getRequest().getUri();
        // Without the leading slash, the request URI would change the name of the service
        if ((path == null || path.isEmpty()) && requestUri.startsWith("/"))
            destinations.set(0, "internal://" + serviceName + requestUri);
    }

    private static void setDestination(Exchange exchange, String destination) {
        // The flow may have set an unmodifiable list
        exchange.setDestinations(new ArrayList<>(List.of(destination)));
    }

    /**
     * Does not read the request URI, which may be invalid if the flow did not continue.
     */
    private static String getTargetWithoutRequestPath(Exchange exchange, AbstractServiceProxy service) {
        if (service.getTargetURL() != null)
            return service.getTargetURL();
        if (service.getTargetHost() != null)
            return "%s://%s:%d".formatted(getScheme(exchange), service.getTargetHost(), service.getTargetPort());
        return "/";
    }

    /**
     * For a target with host and port. Without own ssl, the one of the calling API is used.
     */
    private static String getScheme(Exchange exchange) {
        return exchange.getProperty(SSL_CONTEXT) != null ? "https" : "http";
    }

    private String getTargetAddress(Exchange exchange, AbstractServiceProxy service) throws MalformedURLException, URISyntaxException {
        final var url = service.getTargetURL();
        // Without a path in the destination, the next API gets the request URI unchanged, see updateRequestPath()
        if (url != null && isInternal(url) && !service.getTarget().isUrlUsedAsIs())
            return "internal://" + getAuthority(url);

        final var address = DispatchingInterceptor.getTargetAddress(exchange, service, getScheme(exchange), router);
        return address != null ? address : "/";
    }

    @Override
    public String getDisplayName() {
        return "Internal routing";
    }
}