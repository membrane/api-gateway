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
package com.predic8.membrane.core.interceptor;

import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exceptions.ProblemDetails;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;
import com.predic8.membrane.core.router.Router;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.EnumSet;

import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.exchange.Exchange.SNI_SERVER_NAME;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.resolver.ResolverMap.combine;

/**
 * @description This interceptor adds the destination specified in the target
 * element to the list of destinations of the exchange object. It
 * must be placed into the transport to make Service Proxies Work
 * properly. It has to be placed after the ruleMatching
 * interceptor. The ruleMatching interceptor looks up a service
 * proxy for an incoming request and places it into the exchange
 * object. The dispatching interceptor needs the service proxy to
 * get information about the target.
 */
@MCElement(name = "dispatching", excludeFromFlow = true)
public class DispatchingInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(DispatchingInterceptor.class);

    public DispatchingInterceptor() {
        name = "dispatching interceptor";
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        if (exc.getProxy() instanceof AbstractServiceProxy asp) {
            exc.getDestinations().clear();
            try {
                exc.getDestinations().add(getForwardingDestination(exc));
            } catch (IllegalArgumentException | URISyntaxException e) {
                setInvalidPathResponse(exc, e, router);
                return ABORT;
            } catch (Exception e) {
                internal(router.getConfiguration().isProduction(), getDisplayName())
                        .detail("Could not get forwarding destination to dispatch request.")
                        .exception(e)
                        .buildAndSetResponse(exc);
                return ABORT;
            }
            setSNIPropertyOnExchange(exc, asp);
            return CONTINUE;
        }
        exc.getDestinations().add(exc.getRequest().getUri());
        return CONTINUE;
    }

    /**
     * Answers a request whose URI can't be parsed by {@link #getTargetAddress}.
     */
    static void setInvalidPathResponse(Exchange exc, Exception e, Router router) {
        final var pd = createInvalidCharacterProblemDetails(exc, router);
        if (e instanceof URISyntaxException use) {
            pd.detail(getMessageForURISyntaxException(use)).internal("destination", use.getInput());
            if (use.getIndex() >= 0)
                pd.internal("index", use.getIndex());
        } else {
            pd.detail(e.getMessage());
        }
        pd.buildAndSetResponse(exc);
    }

    private static ProblemDetails createInvalidCharacterProblemDetails(Exchange exc, Router router) {
        return user(router.getConfiguration().isProduction(), "invalid-path")
            .title("Request path contains an invalid character.")
             .internal("path", exc.getRequest().getUri());
    }

    private static @NotNull String getMessageForURISyntaxException(URISyntaxException e) {
        // The index refers to the input. The original URI of the client may be another one, if a flow changed it.
        final var uri = e.getInput();
        if (e.getIndex() >= 0 && e.getIndex() < uri.length()) {
            return "The request path contains an invalid character '%s' at pos %d".formatted(uri.charAt(e.getIndex()), e.getIndex());
        }
        return "Invalid request URI";
    }

    private void setSNIPropertyOnExchange(Exchange exc, AbstractServiceProxy asp) {
        if (asp.getTargetSSL() == null)
            return;

        String sni = asp.getTargetSSL().getServerName();
        if (sni == null)
            return;

        exc.setProperty(SNI_SERVER_NAME, sni);
    }

    private String getForwardingDestination(Exchange exc) throws Exception {
        String urlResult = getAddressFromTargetElement(exc);
        log.debug("destination: {}", urlResult);
        return urlResult != null ? urlResult : exc.getRequest().getUri();
    }

    protected String getAddressFromTargetElement(Exchange exc) throws MalformedURLException, URISyntaxException {
        if (!(exc.getProxy() instanceof AbstractServiceProxy asp))
            return null;
        return getTargetAddress(exc, asp, asp.getTargetScheme(), router);
    }

    /**
     * The address of the target for the current request URI.
     *
     * @param scheme used for a target with host and port, a URL has its own
     * @return null if the proxy has no target
     */
    static @Nullable String getTargetAddress(Exchange exc, AbstractServiceProxy asp, String scheme, Router router) throws MalformedURLException, URISyntaxException {
        if (asp.getTargetURL() != null) {
            var targetURL = asp.getTargetURL();
            if (asp.getTarget().isUrlUsedAsIs())
                return targetURL;
            return combine(router.getConfiguration().getUriFactory(),targetURL,asPathReference(getUri(exc, router)));
        }
        if (asp.getTargetHost() != null) {
            return new URL(scheme, asp.getTargetHost(), asp.getTargetPort(), getUri(exc, router)).toString();
        }

        // That's fine. Maybe it is a <soapProxy> without a target
        return null;
    }

    private static String getUri(Exchange exc, Router router) throws URISyntaxException {
        if (exc.getRequest().isCONNECTRequest()) {
            return exc.getRequest().getUri();
        }
        final var uri = exc.getRequest().getUri();
        // A URI parser takes a leading "//" as the start of an authority, so "//x/admin" would lose "x".
        // The request target is a path, so it is parsed behind a dummy authority.
        if (uri.startsWith("//"))
            return router.getConfiguration().getUriFactory().create("http://localhost" + uri).getPathWithQuery();
        return router.getConfiguration().getUriFactory().create(uri).getPathWithQuery();
    }

    /**
     * Resolved against the target URL, a path starting with "//" would be a network-path reference
     * (RFC 3986 4.2) and replace the host of the target: "//x/admin" would lead to http://x/admin.
     * The dot-segment "/." keeps it a path, it is removed again when the reference is resolved.
     */
    private static String asPathReference(String path) {
        return path.startsWith("//") ? "/." + path : path;
    }

    @Override
    public EnumSet<Flow> getAppliedFlow() {
        return REQUEST_FLOW;
    }
}