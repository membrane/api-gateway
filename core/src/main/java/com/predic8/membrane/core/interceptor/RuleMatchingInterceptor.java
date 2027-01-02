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

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.transport.http.HttpServerHandler;
import com.predic8.membrane.core.transport.ssl.SSLContext;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLSocket;
import java.net.URISyntaxException;

import static com.predic8.membrane.core.exceptions.ProblemDetails.user;
import static com.predic8.membrane.core.exchange.Exchange.SSL_CONTEXT;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.HttpUtil.isAbsoluteURI;
import static com.predic8.membrane.core.util.StompUtil.isSTOMPConnectFrame;
import static com.predic8.membrane.core.util.URIUtil.containsAmbiguousPathParameters;
import static com.predic8.membrane.core.util.URIUtil.normalizeRequestTarget;
import static com.predic8.membrane.core.util.URIUtil.toDecodedDelimiterRoutingPaths;

/**
 * @description Selects and assigns the matching proxy rule for incoming requests; optionally adds/extends X-Forwarded-* headers.
 */
@SuppressWarnings("unused")
@MCElement(name="ruleMatching", excludeFromFlow = true)
public class RuleMatchingInterceptor extends AbstractInterceptor {

	private static final Logger log = LoggerFactory.getLogger(RuleMatchingInterceptor.class.getName());

	private boolean xForwardedForEnabled = true;
	private int maxXForwardedForHeaders = 20;

	public RuleMatchingInterceptor() {
		name = "rule matching interceptor";
		setAppliedFlow(REQUEST_FLOW);
	}

	@Override
	public Outcome handleRequest(Exchange exc) {
		if (exc.getProxy() != null ) return CONTINUE;

		// Canonicalize once, so that routing, the flow and the backend agree on the path
		final var request = exc.getRequest();
		final var received = request.getUri();
		// Only an absolute-form target replaces the Host header
		final var absoluteForm = isAbsoluteURI(received);
		final var receivedHost = absoluteForm ? request.getHeader().getHost() : null;
		try {
			reduceToOriginForm(request);
			request.setUri(normalizeRequestTarget(request.getUri()));
		} catch (URISyntaxException | IllegalArgumentException e) {
			request.setUri(received);
			if (absoluteForm)
				restoreHost(request, receivedHost);
			// A forward proxy passes the absolute URI on unchanged and does not route by its path, so it need not parse
			if (absoluteForm && getRule(exc) instanceof ProxyRule forwardProxy) {
				assignRule(exc, forwardProxy);
				return checkClientAuthentication(exc, forwardProxy);
			}
			log.info("Rejected request with malformed request target.");
			log.debug("Malformed request target: {} ({})", received, e.getMessage());
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid request target")
					.detail("The request target could not be parsed.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (!isSupportedRequestTarget(request)) {
			log.info("Rejected request with unsupported request target.");
			log.debug("Unsupported request target: {}", received);
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid request target")
					.detail("The request target must be a path starting with '/' or an absolute URI starting with 'http://' or 'https://'.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		Proxy proxy = getRule(exc);
		if (proxy instanceof ProxyRule) {
			// A forward proxy needs the absolute URI and passes on the Host it received
			request.setUri(received);
			if (absoluteForm)
				restoreHost(request, receivedHost);
		}
		assignRule(exc, proxy);

		if (checkClientAuthentication(exc, proxy) == ABORT)
			return ABORT;

		if (request.isCONNECTRequest() && !acceptsConnect(proxy)) {
			log.info("Rejected CONNECT request that is not routed to a forward proxy.");
			log.debug("CONNECT request target: {}", received);
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid request target")
					.detail("CONNECT is only supported by a forward proxy.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (!(proxy instanceof ProxyRule) && containsAmbiguousPathParameters(request.getUri())) {
			log.info("Rejected request with ambiguous path parameters.");
			log.debug("Request target with ambiguous path parameters: {}", request.getUri());
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid path")
					.detail("The request path contains path parameters on a dot-segment like '..;' or on an empty segment like '/;'.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (!(proxy instanceof ProxyRule) && hasBackslashInPath(received)) {
			log.info("Rejected request with a backslash in the path.");
			log.debug("Request target with a backslash: {}", received);
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid path")
					.detail("The request path contains a backslash. Send it percent-encoded as %5C.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (!(proxy instanceof ProxyRule) && hasFragment(received)) {
			log.info("Rejected request with a fragment in the request target.");
			log.debug("Request target with a fragment: {}", received);
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid request target")
					.detail("The request target contains a '#'. Send it percent-encoded as %23.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (!(proxy instanceof ProxyRule) && !(proxy instanceof NullProxy) && decodedDelimitersSelectAnotherApi(exc, proxy)) {
			log.info("Rejected request with an encoded ;, / or \\ that selects another API when decoded.");
			log.debug("Rejected path: {}", request.getUri());
			user(router.getConfiguration().isProduction(), "invalid-path")
					.status(400)
					.title("Invalid path")
					.detail("The request path contains an encoded ';', '/' or '\\' that selects another API when it is decoded.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (proxy instanceof NullProxy) {
			// Do not log. 404 is too common
            user(router.getConfiguration().isProduction(), "routing")
                    .status(404)
                    .title("Invalid path or method")
                    .detail("The requested path or HTTP method is not supported.")
					.buildAndSetResponse(exc);
			return ABORT;
		}

		if (xForwardedForEnabled && (proxy instanceof AbstractServiceProxy))
			insertXForwardedFor(exc);

		return CONTINUE;
	}

	public static void assignRule(Exchange exc, Proxy proxy) {
		exc.setProxy(proxy);
		if (!(proxy instanceof SSLableProxy sp))
			return;

		if(sp.isOutboundSSL()){
			exc.setProperty(SSL_CONTEXT, sp.getSslOutboundContext());
		}
	}

	/**
	 * Reduces an absolute-form request target (RFC 9112 3.2.2) like <code>http://host:port/path?q</code> to the
	 * origin-form <code>/path?q</code> (RFC 9112 3.2.1), so that it is routed by its path. The received Host header is
	 * replaced by <code>host:port</code> of the target, since RFC 9112 3.2.2 requires to ignore it, so that routing,
	 * the flow and the backend see the same host.
	 * A request with another form is left as it is.
	 *
	 * @throws URISyntaxException or {@link IllegalArgumentException} if an absolute-form target cannot be parsed
	 */
	private void reduceToOriginForm(Request request) throws URISyntaxException {
		if (!isAbsoluteURI(request.getUri()))
			return;
		final var parsed = router.getConfiguration().getUriFactory().create(request.getUri());
		// Not the authority, which may contain user info
		request.getHeader().setHost(parsed.getPort() == -1 ? parsed.getHost() : parsed.getHost() + ":" + parsed.getPort());
		request.setUri(parsed.getPathWithQuery());
	}

	/**
	 * Puts back the Host header that was received, or removes it if none was received. Of several Host headers, which
	 * RFC 9112 3.2 does not allow, only the first is put back.
	 */
	private static void restoreHost(Request request, String receivedHost) {
		if (receivedHost == null)
			request.getHeader().removeFields(HOST);
		else
			request.getHeader().setHost(receivedHost);
	}

	/**
	 * Tells whether the request target has one of the forms of RFC 9112 3.2 that are routed by the same path that is
	 * forwarded: the origin-form <code>/path?q</code>, to which an absolute-form target was already reduced, the
	 * authority-form <code>host:port</code> of CONNECT and the asterisk-form <code>*</code> of OPTIONS.
	 * Other targets like <code>admin</code> or <code>x:/admin</code> are not normalized and do not match the path of
	 * an API, but the DispatchingInterceptor would still forward them as <code>/admin</code>.
	 * A CONNECT passes with any target, since the proxy it is routed to decides, see {@link #acceptsConnect(Proxy)}.
	 * The CONNECT or STOMP frame of STOMP has no target.
	 */
	private static boolean isSupportedRequestTarget(Request request) {
		final var uri = request.getUri();
		return uri.startsWith("/")
			   || request.isCONNECTRequest()
			   || isSTOMPConnectFrame(request)
			   || (request.isOPTIONSRequest() && "*".equals(uri));
	}

	/**
	 * Rejects the request if the TLS handshake of the connection did not perform the client authentication of the
	 * proxy, see {@link #lacksClientAuthenticationOf}. Every path that assigns a proxy must call it.
	 * <p>
	 * An API answers 421, which RFC 9110 15.5.20 allows a gateway acting on behalf of the origin server. A forward
	 * proxy answers 403: "A proxy MUST NOT generate a 421 response", and the retry on another connection it invites
	 * would go to the origin itself, around the proxy.
	 */
	private Outcome checkClientAuthentication(Exchange exc, Proxy proxy) {
		if (!lacksClientAuthenticationOf(exc, proxy))
			return CONTINUE;
		log.info("Rejected request to API '{}', whose client authentication the TLS handshake of the connection did not perform. The handshake was done by the TLS configuration of another API on the same port, the first whose certificate covers the host name the client sent, or the default one without SNI.", proxy.getName());
		if (proxy instanceof ProxyRule) {
			user(router.getConfiguration().isProduction(), "client-authentication-required")
					.status(403)
					.title("Client authentication required")
					.detail("The TLS connection does not meet the client authentication this proxy requires.")
					.buildAndSetResponse(exc);
			return ABORT;
		}
		user(router.getConfiguration().isProduction(), "misdirected-request")
				.status(421)
				.title("Misdirected request")
				.detail("The TLS connection does not meet the client authentication this API requires.")
				.buildAndSetResponse(exc);
		return ABORT;
	}

	/**
	 * Several APIs can share a TLS port: the TLS context of the handshake is selected by the SNI, the API by the Host
	 * header. A request must not reach an API that requires a client certificate over a connection whose handshake did
	 * not ask for one or validated it with another trust store, see {@link SSLContext#admitsSessionOf}.
	 */
	private static boolean lacksClientAuthenticationOf(Exchange exc, Proxy proxy) {
		if (!(proxy instanceof SSLableProxy sp) || sp.getSslInboundContext() == null)
			return false;
		if (!(exc.getHandler() instanceof HttpServerHandler handler) || !(handler.getSourceSocket() instanceof SSLSocket socket))
			return false;
		return !sp.getSslInboundContext().admitsSessionOf(socket.getSession());
	}

	/**
	 * CONNECT asks for a tunnel to the host and port in the request target (RFC 9110 9.3.6), so only a forward proxy
	 * accepts it. An API would open the tunnel as well, and the requests sent through it would bypass routing and the
	 * flow of every API. A STOMP proxy gets the CONNECT frame of STOMP, which does not ask for a tunnel.
	 */
	private static boolean acceptsConnect(Proxy proxy) {
		return proxy instanceof ProxyRule || proxy instanceof STOMPProxy;
	}

	/**
	 * A backslash is not allowed in a URI (RFC 3986), but some servers treat it like "/". Correcting it would let a
	 * crafted request target pass security filters (RFC 9112 3.2), so it is rejected instead.
	 * Checks the target as received, since parsing an absolute-form target escapes a backslash to %5C.
	 * The query is not checked, since browsers send a backslash in the query unencoded.
	 */
	private static boolean hasBackslashInPath(String target) {
		final var queryStart = target.indexOf('?');
		return (queryStart == -1 ? target : target.substring(0, queryStart)).indexOf('\\') != -1;
	}

	/**
	 * RFC 9112 3.2 does not allow a fragment in a request target. It is not forwarded, so the backend would get another
	 * path than the one used for routing. E.g. "/orders/5#x" does not match an API for "/orders/{id}", but the backend
	 * would get "/orders/5". An encoded "#" like in "/orders/5%23x" is no fragment.
	 * Checks the target as received, since reducing an absolute-form target removes the fragment.
	 */
	private static boolean hasFragment(String target) {
		return target.indexOf('#') != -1;
	}

	private Proxy getRule(Exchange exc) {
		return router.getRuleManager().getMatchingRule(exc);
	}

	/**
	 * Membrane keeps "%3B", "%2F" and "%5C" encoded, but a backend may decode them before it removes path parameters,
	 * resolves dot-segments or treats "\" like "/". E.g. "/api%3bx=1/admin" is routed to an API for "/api", but such a
	 * backend serves "/api/admin". Encoded characters are fine as long as decoding them selects the same API, like in
	 * "/projects/group%2Fproject".
	 * Routes each way of decoding them once more, see {@link com.predic8.membrane.core.util.URIUtil#toDecodedDelimiterRoutingPaths(String)},
	 * with the URI swapped for that call only, so that every part of the rule matching sees it. A path that selects no
	 * API when decoded does not dodge one.
	 */
	private boolean decodedDelimitersSelectAnotherApi(Exchange exc, Proxy proxy) {
		final var request = exc.getRequest();
		final var uri = request.getUri();
		if (uri.indexOf('%') == -1) // Nothing encoded, so the common case costs a single scan
			return false;

		for (final var decoded : toDecodedDelimiterRoutingPaths(uri)) {
			request.setUri(decoded);
			try {
				final var other = getRule(exc);
				if (other != proxy && !(other instanceof NullProxy) && !(other instanceof ProxyRule))
					return true;
			} finally {
				request.setUri(uri);
			}
		}
		return false;
	}

	private void insertXForwardedFor(AbstractExchange exc) {
		Header h = exc.getRequest().getHeader();
		if (h.getNumberOf(X_FORWARDED_FOR) > maxXForwardedForHeaders) {
			throw new RuntimeException(getFloodedErrorMessage(X_FORWARDED_FOR, exc.getRequest()));
		}
		if (h.getNumberOf(X_FORWARDED_PROTO) > maxXForwardedForHeaders) {
            throw new RuntimeException(getFloodedErrorMessage(X_FORWARDED_PROTO, exc.getRequest()));
		}
		if (h.getNumberOf(Header.X_FORWARDED_HOST) > maxXForwardedForHeaders) {
			throw new RuntimeException(getFloodedErrorMessage(X_FORWARDED_HOST, exc.getRequest()));
		}

		h.setXForwardedFor(getXForwardedForHeaderValue(exc));
		h.setXForwardedProto(getXForwardedProtoHeaderValue(exc));
		h.setXForwardedHost(getXForwardedHostHeaderValue(exc));
	}

	private static @NotNull String getFloodedErrorMessage(String header, Request request) {
		return "Request caused %s flood: %s".formatted(header, request.getStartLine() +
															   request.getHeader().toString());
	}

	private String getXForwardedHostHeaderValue(AbstractExchange exc) {
		if(getXForwardedHost(exc) != null)
			return getXForwardedHost(exc) + ", " + exc.getRequest().getHeader().getHost();
		return exc.getRequest().getHeader().getHost();
	}

	/**
	 * @return all X-Forwarded-Host field lines joined by commas, since they are replaced by a single line
	 */
	private String getXForwardedHost(AbstractExchange exc) {
		return exc.getRequest().getHeader().getNormalizedValue(X_FORWARDED_HOST);
	}

	private String getXForwardedForHeaderValue(AbstractExchange exc) {
		if (getXForwardedFor(exc) != null )
			return getXForwardedFor(exc) + ", " + exc.getRemoteAddrIp();

		return exc.getRemoteAddrIp();
	}

	private String getXForwardedProtoHeaderValue(AbstractExchange exc) {
		if (getXForwardedProto(exc) != null )
			return getXForwardedProto(exc);

		return exc.getProxy().getProtocol();
	}

	/**
	 * @return all X-Forwarded-For field lines joined by commas, since they are replaced by a single line
	 */
	private String getXForwardedFor(AbstractExchange exc) {
		return exc.getRequest().getHeader().getNormalizedValue(X_FORWARDED_FOR);
	}

	/**
	 * @return all X-Forwarded-Proto field lines joined by commas, since they are replaced by a single line
	 */
	private String getXForwardedProto(AbstractExchange exc) {
		return exc.getRequest().getHeader().getNormalizedValue(X_FORWARDED_PROTO);
	}

	@Override
	public String toString() {
		return "RuleMatchingInterceptor";
	}

	@SuppressWarnings("unused")
	public boolean isxForwardedForEnabled() {
		return xForwardedForEnabled;
	}

	/**
	 * @description Whether <code>X-Forwarded-For</code>, <code>X-Forwarded-Proto</code>, and
	 * <code>X-Forwarded-Host</code> headers are added to requests matched to a service proxy.
	 * @default true
	 */
	@MCAttribute
	public void setxForwardedForEnabled(boolean xForwardedForEnabled) {
		this.xForwardedForEnabled = xForwardedForEnabled;
	}

	@SuppressWarnings("unused")
	public int getMaxXForwardedForHeaders() {
		return maxXForwardedForHeaders;
	}

	/**
	 * @description Maximum number of existing <code>X-Forwarded-For</code>/<code>-Proto</code>/<code>-Host</code>
	 * header occurrences allowed on an incoming request before it is rejected as flooded.
	 * @default 20
	 */
	@MCAttribute
	public void setMaxXForwardedForHeaders(int maxXForwardedForHeaders) {
		this.maxXForwardedForHeaders = maxXForwardedForHeaders;
	}

}
