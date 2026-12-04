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

package com.predic8.membrane.core.http;

import com.google.common.collect.Sets;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.transport.http.AbstractHttpHandler;
import com.predic8.membrane.core.transport.http.EOFWhileReadingFirstLineException;
import com.predic8.membrane.core.transport.http.EOFWhileReadingLineException;
import com.predic8.membrane.core.transport.http.LineTooLongException;
import com.predic8.membrane.core.transport.http.NoMoreRequestsException;
import com.predic8.membrane.core.transport.http.RequestLineTooLongException;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.predic8.membrane.core.util.HttpUtil;
import com.predic8.membrane.core.util.StompUtil;
import com.predic8.membrane.core.util.URIFactory;
import com.predic8.membrane.core.util.URLUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.util.HashSet;

import static com.predic8.membrane.annot.Constants.CRLF;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_XML;
import static com.predic8.membrane.core.util.HttpUtil.containsWhitespace;
import static com.predic8.membrane.core.util.HttpUtil.isToken;
import static com.predic8.membrane.core.util.StompUtil.COMMAND_STOMP;
import static com.predic8.membrane.core.util.StompUtil.STOMP_VERSION;
import static com.predic8.membrane.core.util.URIUtil.toRoutingPath;
import static com.predic8.membrane.core.util.URIValidationUtil.isDigit;
import static com.predic8.membrane.core.util.URIValidationUtil.validateDigits;
import static com.predic8.membrane.core.util.URIValidationUtil.validateHost;
import static java.nio.charset.StandardCharsets.UTF_8;

public class Request extends Message {

    private static final Logger log = LoggerFactory.getLogger(Request.class);

    private static final String HTTP_VERSION_PREFIX = "HTTP/";

    /**
     * How many empty lines before the request line are ignored, see {@link #readFirstNonEmptyLine(InputStream)}.
     */
    private static final int MAX_LEADING_EMPTY_LINES = 10;

    public static final String METHOD_GET = "GET";
    public static final String METHOD_QUERY = "QUERY";
    public static final String METHOD_POST = "POST";
    public static final String METHOD_PATCH = "PATCH";
    public static final String METHOD_HEAD = "HEAD";
    public static final String METHOD_DELETE = "DELETE";
    public static final String METHOD_PUT = "PUT";
    @SuppressWarnings("unused")
    public static final String METHOD_TRACE = "TRACE";
    public static final String METHOD_CONNECT = "CONNECT";
    public static final String METHOD_OPTIONS = "OPTIONS";

    private static final HashSet<String> methodsWithoutBody = Sets.newHashSet(METHOD_GET, METHOD_HEAD, METHOD_CONNECT);

    private String method;
    private String uri;

    private RoutingPath routingPath; // Cache for getRoutingPath(), see RoutingPath

    /**
     * Caches the result of {@link #getRoutingPath()}. It is asked for repeatedly during one request: by the
     * RuleManager, by APIProxyKey.complexMatch() once per candidate API, and for path parameters. Without the cache,
     * every call would derive the path again.
     * The URI is kept next to the path, so a changed URI is detected, also when it is set without setUri(), like in
     * parseStartLine(). Both live in one immutable object, so a path can never be paired with the wrong URI.
     *
     * @param uri  the URI the path was derived from, compared by identity to detect a change
     * @param path the routing path derived from <code>uri</code>, see {@link #getRoutingPath()}. Null if
     *             <code>uri</code> is null.
     */
    private record RoutingPath(String uri, String path) {}

    @Override
    protected void parseStartLine(InputStream in) throws IOException {
        try {
            final var firstLine = readFirstNonEmptyLine(in);
            if (firstLine.isEmpty())
                throw new NoMoreRequestsException(); // too many empty lines, see readFirstNonEmptyLine()
            if (isStompConnectCommand(firstLine)) {
                method = firstLine;
                uri = "";
                version = STOMP_VERSION;
                return;
            }
            parseHttpStartLine(firstLine);
        } catch (EOFWhileReadingLineException e) {
            if (e.getLineSoFar().isEmpty())
                throw new NoMoreRequestsException(); // happens regularly at the end of a keep-alive connection
            throw new EOFWhileReadingFirstLineException(e.getLineSoFar());
        } catch (LineTooLongException e) {
            throw new RequestLineTooLongException(e.getMessage());
        }
    }

    /**
     * Skips up to {@link #MAX_LEADING_EMPTY_LINES} empty lines and returns the line after them. RFC 9112 2.2: a server
     * should ignore at least one empty line received before the request line. Some clients send a CRLF after a
     * request body that Content-Length doesn't count, which would otherwise end the keep-alive connection.
     * After more empty lines, an empty line is returned, which ends the connection as before.
     */
    private static String readFirstNonEmptyLine(InputStream in) throws IOException {
        var line = HttpUtil.readLine(in);
        for (var skipped = 0; line.isEmpty() && skipped < MAX_LEADING_EMPTY_LINES; skipped++)
            line = HttpUtil.readLine(in);
        return line;
    }

    /**
     * A first line of CONNECT or STOMP opens a STOMP session, see {@link StompUtil#isSTOMPConnectFrame(Request)}.
     */
    private static boolean isStompConnectCommand(final String line) {
        return METHOD_CONNECT.equals(line) || COMMAND_STOMP.equals(line);
    }

    /**
     * Parses {@code method SP request-target SP HTTP-version} (RFC 9112 3). The method must be a token (RFC 9110
     * 9.1), the request-target must not be empty or contain whitespace, and the version must be
     * {@code HTTP/DIGIT.DIGIT} (RFC 9112 2.3). Whether the method is supported is decided later by the transport's
     * MethodValidator (501).
     *
     * @throws MalformedHeaderException        if the line does not have this form (400)
     * @throws UnsupportedHttpVersionException if the major version is not 1 (505)
     */
    private void parseHttpStartLine(final String line) {
        final var methodEnd = line.indexOf(' ');
        final var targetEnd = line.lastIndexOf(' ');
        if (methodEnd <= 0 || targetEnd <= methodEnd + 1)
            throw invalidRequestLine();
        final var requestMethod = line.substring(0, methodEnd);
        final var target = line.substring(methodEnd + 1, targetEnd);
        if (!isToken(requestMethod) || containsWhitespace(target))
            throw invalidRequestLine();
        method = requestMethod;
        uri = target;
        version = parseVersion(line.substring(targetEnd + 1));
    }

    /**
     * Returns the version without the "HTTP/" prefix, e.g. "1.1".
     */
    private static String parseVersion(final String httpVersion) {
        if (httpVersion.length() != HTTP_VERSION_PREFIX.length() + 3
            || !httpVersion.startsWith(HTTP_VERSION_PREFIX)
            || !isDigit(httpVersion.charAt(5))
            || httpVersion.charAt(6) != '.'
            || !isDigit(httpVersion.charAt(7)))
            throw invalidRequestLine();
        if (httpVersion.charAt(5) != '1')
            throw new UnsupportedHttpVersionException("HTTP version not supported.");
        return httpVersion.substring(HTTP_VERSION_PREFIX.length());
    }

    private static MalformedHeaderException invalidRequestLine() {
        return new MalformedHeaderException("Invalid request line.");
    }

    public String getMethod() {
        return method;
    }

    public void setMethod(String method) {
        this.method = method;
    }

    /**
     * Returns the request-target of the request line (RFC 9112 3.2): origin-form, absolute-form, authority-form or "*".
     * <p>
     * Once the RuleMatchingInterceptor has run, this is no longer what the client sent. An absolute-form target is
     * reduced to origin-form (except for a forward proxy), percent-encoded unreserved characters are decoded and
     * dot-segments are resolved. Path parameters (";...") and the query are kept:
     * <pre>
     * sent by the client               getUri()
     * /a/../admin                      /admin
     * /%61dmin                         /admin
     * http://example.com/admin?x=1     /admin?x=1
     * /api;jsessionid=1/admin?x=1      /api;jsessionid=1/admin?x=1
     * /api//admin                      /api//admin
     * </pre>
     * Be careful when comparing this value with a path, e.g. for routing or access decisions: servlet containers
     * ignore path parameters and many servers merge duplicate slashes, so "/api;x/admin" and "/api//admin" reach
     * "/api/admin" there although they do not start with it.
     * Use {@link #getRoutingPath()} for such comparisons.
     * Before the RuleMatchingInterceptor has run, this is still the target the client sent. Its path and query stay
     * available afterwards from {@link com.predic8.membrane.core.exchange.Exchange#getOriginalRelativeURI()}.
     */
    public String getUri() {
        return uri;
    }

    public void setUri(String uri) {
        this.uri = uri;
    }

    /**
     * Returns the request target that selects an API: {@link #getUri()} without path parameters (";...") and with
     * merged duplicate slashes. The query is kept, other forms than origin-form are returned unchanged:
     * <pre>
     * getUri()                         getRoutingPath()
     * /api;jsessionid=1/admin?x=1      /api/admin?x=1
     * //api//admin                     /api/admin
     * </pre>
     * Routing, the base paths of an API and path parameters all use this value, so they agree on the path.
     * It is derived from the current URI and follows any change made by {@link #setUri(String)}. It is cached,
     * since routing asks for it once per candidate API.
     * The forwarded request keeps {@link #getUri()}.
     */
    public String getRoutingPath() {
        // Read each field once, so the check and the result refer to the same values
        final var current = uri;
        var cached = routingPath;

        // Recompute if nothing is cached yet or the URI was replaced since. Identity is enough: an equal new String
        // only costs a recomputation
        if (cached == null || cached.uri() != current) {
            cached = new RoutingPath(current, current == null ? null : toRoutingPath(current));
            routingPath = cached;
        }

        // Path and URI come from the same record, so the path always belongs to the URI it was checked against
        return cached.path();
    }

    @Override
    public String getStartLine() {
        return method + " " + uri + " HTTP/" + version + CRLF;
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public boolean isHEADRequest() {
        return METHOD_HEAD.equals(method);
    }

    public boolean isGETRequest() {
        return METHOD_GET.equals(method);
    }

    public boolean isPOSTRequest() {
        return METHOD_POST.equals(method);
    }

    public boolean isDELETERequest() {
        return METHOD_DELETE.equals(method);
    }

    public boolean isCONNECTRequest() {
        return METHOD_CONNECT.equals(method);
    }

    public boolean isOPTIONSRequest() {
        return METHOD_OPTIONS.equals(method);
    }

    @Override
    public String getName() {
        return uri;
    }

    /**
     * Per RFC 9112 &sect;6.3 a request whose <tt>Transfer-Encoding</tt> does not end in
     * <tt>chunked</tt> has no reliably determinable body length. Reject it before selecting a body,
     * rather than falling back to reading until EOF, which would hang a keep-alive connection and
     * open the door to request smuggling.
     * <p>
     * A request that is chunked-framed and also carries a <tt>Content-Length</tt> is rejected as
     * well, and so is one with a transfer coding other than <tt>chunked</tt>, see
     * {@link #rejectInvalidFraming()}.
     */
    @Override
    protected void createBody(InputStream in) throws IOException {
        rejectInvalidFraming();
        super.createBody(in);
    }

    /**
     * RFC 9112, section 3.2: a server answers 400 to an HTTP/1.1 request without <code>Host</code>, and to any request
     * with more than one <code>Host</code> line or a value that is not <code>uri-host [ ":" port ]</code>. An empty
     * value is valid. A STOMP frame is not an HTTP request and is not checked.
     *
     * @throws MalformedHeaderException if the request has to be rejected
     */
    public void rejectInvalidHost() throws MalformedHeaderException {
        if (STOMP_VERSION.equals(version))
            return;
        final var count = header.getNumberOf(HOST);
        if (count == 0 && isHTTP11())
            throw new MalformedHeaderException("HTTP/1.1 request without Host header.");
        if (count > 1)
            throw new MalformedHeaderException("Request with more than one Host header.");
        if (count == 1 && !isValidHostValue(header.getHost()))
            throw new MalformedHeaderException("Request with an invalid Host header.");
    }

    /**
     * @param host the value of a Host field: <code>uri-host [ ":" port ]</code>, where the port may be empty
     */
    static boolean isValidHostValue(String host) {
        if (host.isEmpty())
            return true;
        final var portStart = host.startsWith("[") ? host.indexOf(']') + 1 : host.lastIndexOf(':');
        if (portStart <= 0) // no closing bracket, or a name without port
            return portStart < 0 && !host.startsWith("[") && isValidHostName(host, false);
        final var name = host.substring(0, portStart);
        final var rest = host.substring(portStart);
        if (!rest.isEmpty() && !isValidPort(rest))
            return false;
        if (name.startsWith("["))
            return name.length() > 2 && isValidHostName(name.substring(1, name.length() - 1), true);
        return isValidHostName(name, false);
    }

    /**
     * @param colonAndPort the part after the host name, beginning with ':'
     */
    private static boolean isValidPort(String colonAndPort) {
        if (colonAndPort.charAt(0) != ':')
            return false;
        try {
            validateDigits(colonAndPort.substring(1));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * A reg-name or IPv4 address, or the inside of an IP literal, whose brackets the caller removed. Only an IP
     * literal may contain colons.
     */
    private static boolean isValidHostName(String name, boolean ipLiteral) {
        if (name.indexOf('[') >= 0 || name.indexOf(']') >= 0 || (!ipLiteral && name.indexOf(':') >= 0))
            return false;
        try {
            validateHost(name);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * The next hop finds the end of the body only through Content-Length or chunked Transfer-Encoding: without them,
     * an HTTP/1.1 request has no body (RFC 9112 6.3), and the body would be read as the next request. A request that
     * has a body but neither field, e.g. because a headerFilter removed them or an HTTP/2 request had no
     * content-length, gets them here. A body that is already read, or of an HTTP/1.0 request or a method without a
     * body, is measured; any other body is sent chunked, so it can still be streamed.
     */
    @Override
    protected boolean prepareBodyForWrite() {
        if (body instanceof EmptyBody || header.hasContentLength() || header.getFirstValue(TRANSFER_ENCODING) != null)
            return true;

        if (body.isRead() || isHTTP10() || methodsWithoutBody.contains(method)) {
            final var length = body.getLength();
            if (length > 0)
                header.setContentLength(length);
            return true;
        }

        header.setValue(TRANSFER_ENCODING, CHUNKED);
        return true;
    }

    @Override
    protected String getMessageType() {
        return "request";
    }

    @Override
    public boolean shouldNotContainBody() {
        if (header.hasContentLength())
            return header.getContentLength() == 0;
        if (header.getFirstValue(TRANSFER_ENCODING) != null)
            return false;
        if (methodsWithoutBody.contains(method)) // GET, HEAD, CONNECT
            return true;
        return !isHTTP10();
    }

    /**
     * NTLM and SPNEGO authentication schemes authorize HTTP connections, not single requests.
     * We therefore have to "bind" the targetConnection to the incoming connection to ensure
     * the same targetConnection is used again for further requests.
     */
    public boolean isBindTargetConnectionToIncoming() {
        String auth = header.getFirstValue(AUTHORIZATION);
        return auth != null && (auth.startsWith("NTLM") || auth.startsWith("Negotiate"));
    }

    @Override
    public int estimateHeapSize() {
        return super.estimateHeapSize() +
               12 +
               (method != null ? 2 * method.length() : 0) +
               (uri != null ? 2 * uri.length() : 0);
    }

    @Override
    public <T extends Message> T createSnapshot(Runnable bodyUpdatedCallback, BodyCollectingMessageObserver.Strategy strategy, long limit) {
        var result = createMessageSnapshot(new Request(), bodyUpdatedCallback, strategy, limit);
        result.setUri(getUri());
        result.setMethod(getMethod());
        return (T) result;
    }

    public void changeMethod(String newMethod) {
        if (method.equalsIgnoreCase(newMethod))
            return;

        log.debug("Changing method from {} to {}", this.method, newMethod);
        this.method = newMethod;

        if (methodsWithoutBody.contains(newMethod.toUpperCase()))
            emptyBody();
    }

    /**
     * Reads the command and the headers of a STOMP frame, the counterpart of {@link #writeSTOMP(OutputStream, boolean)}.
     * The command becomes the method and the version is {@link StompUtil#STOMP_VERSION}. Any command is accepted. The body is not read.
     */
    public void readSTOMP(InputStream in) throws IOException, EndOfStreamException {
        final var command = HttpUtil.readLine(in);
        if (command.isEmpty())
            throw new IOException("Empty STOMP command.");
        method = command;
        uri = "";
        version = STOMP_VERSION;
        header = new Header(in);
    }

    public final void writeSTOMP(OutputStream out, boolean retainBody) throws IOException {
        out.write(getMethod().getBytes(UTF_8));
        out.write(10);
        for (HeaderField hf : header.getAllHeaderFields())
            out.write(("%s:%s\n".formatted(hf.getHeaderName().toString(), hf.getValue())).getBytes(UTF_8));
        out.write(10);
        body.write(new PlainBodyTransferer(out), retainBody);
    }

    public static Builder get(String url) throws URISyntaxException {
        return new Builder().get(url);
    }

    public static Builder put(String url) throws URISyntaxException {
        return new Builder().put(url);
    }

    public static Builder post(String url) throws URISyntaxException {
        return new Builder().post(url);
    }

    public static Builder delete(String url) throws URISyntaxException {
        return new Builder().delete(url);
    }

    public static Builder options(String url) throws URISyntaxException {
        return new Builder().options(url);
    }

    public static Builder connect(String url) throws URISyntaxException {
        return new Builder().connect(url);
    }

    public static class Builder {
        private final Request req;
        private String fullURL;

        public Builder() {
            req = new Request();
            req.setVersion("1.1");
        }

        public Request build() {
            return req;
        }

        public Exchange buildExchange() {
            return buildExchange(null);
        }

        public Exchange buildExchange(AbstractHttpHandler handler) {
            Exchange exc = new Exchange(handler);
            Request req = build();
            exc.setRequest(req);
            exc.getDestinations().add(fullURL);
            exc.setOriginalRequestUri(req.getUri());
            return exc;
        }

        public Builder method(String method) {
            req.setMethod(method);
            return this;
        }

        public Builder url(URIFactory uriFactory, String url) throws URISyntaxException {
            fullURL = url;
            req.setUri(URLUtil.getPathQuery(uriFactory, url));
            return this;
        }

        public Builder uri(String uri) {
            req.setUri(uri);
            return this;
        }

        public Builder version(String version) {
            req.setVersion(version);
            return this;
        }

        public Builder authorization(String username, String password) {
            req.getHeader().setAuthorization(username, password);
            return this;
        }

        public Builder header(String headerName, String headerValue) {
            req.getHeader().add(headerName, headerValue);
            return this;
        }

        public Builder contentType(String value) {
            req.getHeader().setContentType(value);
            return this;
        }

        public Builder header(Header headers) {
            req.setHeader(headers);
            return this;
        }

        public Builder body(String body) {
            req.setBodyContent(body.getBytes(UTF_8));
            return this;
        }

        public Builder body(InputStream is) {
            req.setBody(new Body(is));
            return this;
        }

        public Builder body(byte[] body) {
            req.setBodyContent(body);
            return this;
        }

        public Builder body(long contentLength, InputStream body) {
            req.body = new Body(body, contentLength);
            Header header = req.getHeader();
            header.removeFields(CONTENT_ENCODING);
            header.removeFields(TRANSFER_ENCODING);
            header.setContentLength(contentLength);
            return this;
        }

        public Builder json(String body) {
            req.setBodyContent(body.getBytes(UTF_8));
            req.header.setContentType(APPLICATION_JSON);
            return this;
        }

        public Builder xml(String body) {
            req.setBodyContent(body.getBytes(UTF_8));
            req.header.setContentType(APPLICATION_XML);
            return this;
        }

        public Builder post(URIFactory uriFactory, String url) throws URISyntaxException {
            return method(Request.METHOD_POST).url(uriFactory, url);
        }

        /**
         * For tests and special cases where URIs do not contain weird characters.
         * @param url
         * @return
         * @throws URISyntaxException
         */
        public Builder post(String url) throws URISyntaxException {
            return post(new URIFactory(), url);
        }

        public Builder get(URIFactory uriFactory, String url) throws URISyntaxException {
            return method(METHOD_GET).url(uriFactory, url);
        }

        /**
         * Sets the request's method to "GET" and the URI to the parameter. Uses a standard {@link URIFactory}.
         */
        public Builder get(String url) throws URISyntaxException {
            return get(new URIFactory(), url);
        }

        public Builder delete(URIFactory uriFactory, String url) throws URISyntaxException {
            return method(Request.METHOD_DELETE).url(uriFactory, url);
        }

        public Builder delete(String url) throws URISyntaxException {
            return delete(new URIFactory(), url);
        }

        public Builder put(URIFactory uriFactory, String url) throws URISyntaxException {
            return method(Request.METHOD_PUT).url(uriFactory, url);
        }

        public Builder put(String url) throws URISyntaxException {
            return put(new URIFactory(), url);
        }

        public Builder options(String url) throws URISyntaxException {
            return options(new URIFactory(), url);
        }

        public Builder connect(String url) throws URISyntaxException {
            req.setMethod(METHOD_CONNECT);
            req.setUri(new URIFactory().create(url).getAuthority());
            return this;
        }

        public Builder options(URIFactory uriFactory, String url) throws URISyntaxException {
            return method(Request.METHOD_OPTIONS).url(uriFactory, url);
        }
    }
}
