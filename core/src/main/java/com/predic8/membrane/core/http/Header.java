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

import com.predic8.membrane.annot.Constants;
import com.predic8.membrane.core.http.cookie.Cookies;
import com.predic8.membrane.core.http.cookie.MimeHeaders;
import com.predic8.membrane.core.http.cookie.ServerCookie;
import com.predic8.membrane.core.util.EndOfStreamException;
import com.predic8.membrane.core.util.HttpUtil;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.ParseException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.InvalidParameterException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.MimeType.isBinary;
import static com.predic8.membrane.core.util.HttpUtil.*;
import static com.predic8.membrane.core.util.StringList.parseToList;
import static com.predic8.membrane.core.util.text.StringUtil.*;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Arrays.stream;
import static java.util.Collections.unmodifiableList;
import static java.util.Locale.ROOT;
import static java.util.regex.Pattern.CASE_INSENSITIVE;
import static java.util.regex.Pattern.compile;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toSet;
import static java.util.stream.Collectors.toUnmodifiableSet;
import static org.apache.commons.codec.binary.Base64.encodeBase64;

/**
 * The headers of an HTTP message.
 */
public class Header {

    private static final Logger log = LoggerFactory.getLogger(Header.class.getName());

    /**
     * The most fields an HTTP/1 header section read from a stream may have, see {@link #Header(InputStream, boolean)},
     * and the most fields the trailer section of a chunked body may have. Each line is already limited by
     * {@link com.predic8.membrane.core.util.HttpUtil#MAX_LINE_LENGTH}, so this bounds the memory such a section takes.
     * Set with the system property <code>membrane.core.http.header.maxfields</code>; zero or less means no limit.
     */
    public static final int MAX_HEADER_FIELDS = Integer.getInteger("membrane.core.http.header.maxfields", 100);

    public static final String TRANSFER_ENCODING = "Transfer-Encoding";

    /**
     * <p>
     * The Content-Encoding header indicates what compression or transfer encoding
     * has been applied to the message body. This is NOT the same as character
     * encoding (charset).
     * <p>
     * Common Values:
     * - gzip: GNU zip compression
     * - deflate: zlib compression
     * <p>
     * Important Distinction:
     * - Content-Encoding: How the content is compressed (e.g., "gzip")
     * - Charset: How characters are encoded (e.g., "UTF-8")
     * <p>
     *
     * @see <a href="https://www.rfc-editor.org/rfc/rfc9110#name-content-encoding">RFC 9110 Section 8.4</a>
     */
    public static final String CONTENT_ENCODING = "Content-Encoding";
    public static final String CONTENT_TRANSFER_ENCODING = "Content-Transfer-Encoding";

    public static final String CONTENT_LENGTH = "Content-Length";
    public static final String CONTENT_TYPE = "Content-Type";
    public static final String CONTENT_DISPOSITION = "Content-Disposition";
    public static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";
    public static final String X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";
    public static final String CONNECTION = "Connection";
    public static final String PROXY_CONNECTION = "Proxy-Connection";
    public static final String HOST = "Host";
    public static final String EXPECT = "Expect";
    public static final String ALLOW = "Allow";
    public static final String X_FORWARDED_FOR = "X-Forwarded-For";
    public static final String X_FORWARDED_PROTO = "X-Forwarded-Proto";
    public static final String X_FORWARDED_HOST = "X-Forwarded-Host";
    public static final String PROXY_AUTHORIZATION = "Proxy-Authorization";
    public static final String SOAP_ACTION = "SOAPAction";
    public static final String ACCEPT = "Accept";
    public static final String ACCEPT_ENCODING = "Accept-Encoding";
    public static final String LOCATION = "Location";
    public static final String ETAG = "ETag";
    public static final String IF_NONE_MATCH = "If-None-Match";
    public static final String AUTHORIZATION = "Authorization";
    public static final String SET_COOKIE = "Set-Cookie";
    public static final String COOKIE = "Cookie";
    public static final String DESTINATION = "Destination";
    public static final String VALIDATION_ERROR_SOURCE = "X-Validation-Error-Source";
    public static final String USER_AGENT = "User-Agent";
    public static final String X_REQUESTED_WITH = "X-Requested-With";
    public static final String EXPIRES = "Expires";
    public static final String RETRY_AFTER = "Retry-After";
    public static final String KEEP_ALIVE = "Keep-Alive";

    public static final String SERVER = "Server";

    public static final String PRAGMA = "Pragma";

    public static final String CACHE_CONTROL = "Cache-Control";

    public static final String UPGRADE = "Upgrade";

    public static final String LAST_MODIFIED = "Last-Modified";

    public static final String IF_MODIFIED_SINCE = "If-Modified-Since";

    public static final String VARY = "Vary";

    public static final String WWW_AUTHENTICATE = "WWW-Authenticate";

    public static final String ACCESS_CONTROL_ALLOW_ORIGIN = "Access-Control-Allow-Origin";

    public static final String ORIGIN = "Origin";

    public static final String SEC_FETCH_SITE = "Sec-Fetch-Site";

    public static final String X_HTTP_METHOD_OVERRIDE = "X-HTTP-Method-Override";

    public static final String SEC_WEBSOCKET_ACCEPT = "Sec-WebSocket-Accept";

    public static final String SEC_WEBSOCKET_KEY = "Sec-WebSocket-Key";

    public static final String SEC_WEBSOCKET_EXTENSIONS = "Sec-WebSocket-Extensions";

    /**
     * Please note that this is a relic from RFC7540 and has been removed in RFC9113. It is present for backward
     * compatibility (i.e. for Java's internal HTTP client).
     */
    public static final String HTTP2_SETTINGS = "HTTP2-Settings";

    /**
     * Fields that apply to one connection only: the hop-by-hop fields of RFC 9110, section 7.6.1, and
     * <code>Trailer</code>, which announces the trailer fields of a chunked body.
     */
    public static final List<String> HOP_BY_HOP_HEADERS = List.of(
            CONNECTION, KEEP_ALIVE, PROXY_CONNECTION, "TE", "Trailer", UPGRADE
    );

    /**
     * Lower-case names of the fields {@link #removeFieldsNamedInConnection()} keeps: the fixed hop-by-hop fields
     * describe Membrane's own connections, <code>Content-Length</code> and <code>Transfer-Encoding</code> frame the
     * body that was already read, and <code>Host</code> routes the request.
     * <p>
     * The forwarding fields are kept too, a deliberate deviation from RFC 9110, section 7.6.1: Membrane and the
     * backend base trust decisions on them, and a front proxy that passes the client's <code>Connection</code> on
     * unchanged would otherwise let the client remove the fields the proxy added.
     */
    private static final Set<String> KEPT_WHEN_NAMED_IN_CONNECTION = Stream.concat(
                    HOP_BY_HOP_HEADERS.stream(),
                    Stream.of(CONTENT_LENGTH, TRANSFER_ENCODING, HOST,
                            X_FORWARDED_FOR, X_FORWARDED_HOST, X_FORWARDED_PROTO, "Forwarded"))
            .map(name -> name.toLowerCase(ROOT))
            .collect(toUnmodifiableSet());

    // Header field values
    public static final String CHUNKED = "chunked";

    public static final String TIMEOUT = "timeout";
    public static final String MAX = "max";

    public static final String CLOSE = "close";

    private static final Pattern timeoutPattern = compile("timeout\\s*=\\s*(\\d+)", CASE_INSENSITIVE);
    private static final Pattern maxPattern = compile("max\\s*=\\s*(\\d+)", CASE_INSENSITIVE);
    private static final Pattern NON_ALPHANUMERIC = compile("[^A-Za-z0-9]");

    private final List<HeaderField> fields = new ArrayList<>();

    public Header() {
    }

    /**
     * Constructs a Header by reading and parsing HTTP header lines from the provided input stream.
     *
     * <p>This constructor reads the input stream line by line until an empty line is encountered,
     * creating and adding a HeaderField for each non-empty line.</p>
     *
     * @param in the input stream containing HTTP header lines
     * @throws IOException              if an I/O error occurs while reading the stream
     * @throws EndOfStreamException     if the stream ends unexpectedly before a complete header is read
     * @throws MalformedHeaderException if a line is not a valid field line
     * @throws TooManyHeaderFieldsException if there are more than {@link #MAX_HEADER_FIELDS} fields
     */
    public Header(InputStream in) throws IOException, EndOfStreamException {
        this(in, false);
    }

    /**
     * Like {@link #Header(InputStream)}, but optionally strips whitespace between a field name and
     * the colon instead of rejecting the message, as RFC 9112 &sect;5.1 requires a proxy to do for
     * a response.
     *
     * @param stripWhitespaceBeforeColon true when parsing a response, false when parsing a request
     */
    public Header(InputStream in, boolean stripWhitespaceBeforeColon) throws IOException, EndOfStreamException {
        this(in, stripWhitespaceBeforeColon, MAX_HEADER_FIELDS);
    }

    /**
     * @param maxFields the most fields the header section may have; zero or less means no limit
     * @see #Header(InputStream, boolean)
     */
    Header(final InputStream in, final boolean stripWhitespaceBeforeColon, final int maxFields) throws IOException, EndOfStreamException {
        String line;
        while (!(line = readLine(in)).isEmpty()) {
            if (maxFields > 0 && fields.size() >= maxFields)
                throw tooManyFields(maxFields);
            add(parseFieldLine(line, stripWhitespaceBeforeColon));
        }
    }

    private static TooManyHeaderFieldsException tooManyFields(final int maxFields) {
        log.info("Header section with more than {} fields. Rejecting the message.", maxFields);
        return new TooManyHeaderFieldsException("More than %d header fields.".formatted(maxFields));
    }

    /**
     * Parses one line of an HTTP header block into a field.
     * <p>
     * A line without a field name terminated by a colon is rejected rather than skipped. Such a
     * line is most often an obsolete folded continuation, which RFC 9112 &sect;5.2 requires a
     * server to reject or to unfold into the preceding field - never to interpret as it stands.
     * Dropping it would forward the message with a header silently missing or truncated, so that
     * Membrane and the backend disagree on what the message said, which is the disagreement HTTP
     * request smuggling relies on. A MIME part header is the opposite case, where folding is still
     * legal and is joined back together instead, see {@link #unfold(String)}.
     * <p>
     * A field name that is not an RFC 9110 &sect;5.6.2 token is rejected for the same reason. Such a
     * name no longer matches the field it resembles, while a parser that trims or ignores the stray
     * character - whitespace, a control character such as VT, FF or CR - still recognizes it: a
     * "Content-Length&lt;VT&gt;: 6" field is invisible to Membrane but declares a body to a backend
     * that trims with C's isspace(). Validating the whole name closes every such variant rather than
     * the ones we thought of.
     * <p>
     * The one exception is whitespace between the field name and the colon in a response, which RFC
     * 9112 &sect;5.1 requires a proxy to remove rather than reject. A request must still be
     * rejected, as that section requires of a server: a proxy in front of Membrane may not have
     * recognized the field, so trimming it could make Membrane read a different body length than
     * that proxy did. A backend at the end of the chain leaves nobody to disagree with.
     *
     * <p>
     * A field value with NUL is rejected as RFC 9110 &sect;5.5 allows: a backend that reads the value
     * as a C string ends it there. Other control characters are kept, which that section permits.
     *
     * @throws MalformedHeaderException if the line carries no field name followed by a colon, if
     *                                  the field name is not a token, or if the value carries NUL
     */
    static HeaderField parseFieldLine(String line, boolean stripWhitespaceBeforeColon) {
        final int colon = line.indexOf(':');
        if (colon < 1)
            throw malformedFieldLine(null, "it carries no field name followed by a colon. Rejecting the message rather than dropping the line, which would forward it with a header silently missing.");
        // Strips SP and HTAB only, the whitespace RFC 9112 5.1 means. Any other trailing character
        // stays part of the name, so that the token check rejects it.
        int end = colon;
        if (stripWhitespaceBeforeColon)
            while (end > 0 && isOptionalWhitespace(line.charAt(end - 1)))
                end--;
        if (!isToken(line, end))
            throw malformedFieldLine(line.substring(0, colon), "its field name carries a character a field name must not contain, such as whitespace or a control character. Rejecting the message rather than forwarding it, because a parser that trims or ignores the character reads a different header than Membrane does.");
        if (line.indexOf('\0', colon + 1) >= 0)
            throw malformedFieldLine(line.substring(0, colon), "its field value carries a NUL character. Rejecting the message, because a parser that ends the value at the NUL reads a different value than Membrane does.");
        if (end == colon)
            return new HeaderField(line);
        log.debug("Stripping whitespace between field name and colon in header line \"{}\".", maskNonPrintableCharacters(truncateAfter(line.substring(0, colon), 80)));
        return new HeaderField(line.substring(0, end) + line.substring(colon));
    }

    /**
     * Builds the rejection message, which is logged and handed to the client in the 400 response.
     * It names the offending field at most, never the field-line value, which may carry a
     * credential: everything up to the first colon is the field name and the characters that make
     * it malformed, so it is safe to quote, while a line without a colon has no name to separate
     * from a value and is reported with neither. The name is echoed untrimmed, because a trailing
     * character may be the defect being reported.
     *
     * @param fieldName the field name as it arrived, or null if the line carries none
     */
    private static MalformedHeaderException malformedFieldLine(@Nullable String fieldName, String reason) {
        final String message = fieldName == null
                ? "Malformed header line: " + reason
                : "Malformed header line \"%s\": %s".formatted(maskNonPrintableCharacters(truncateAfter(fieldName, 80)), reason);
        log.info(message);
        return new MalformedHeaderException(message);
    }

    /**
     * Parses a header block, as it is handed over by a MIME parser for one part of a multipart
     * message.
     *
     * @throws IOException if a line is neither a field nor the continuation of a folded one
     */
    public Header(String header) throws IOException {
        this(unfold(header).stream().map(HeaderField::new).toList());
    }

    /**
     * Joins the continuation lines of a folded header block back onto the field they belong to.
     * A MIME part header may still be folded (RFC 5322, 2.2.3) even though HTTP has retired the
     * practice, and a continuation line is not a field of its own: it carries no name and no colon.
     * Unfolding drops the line break and keeps the leading whitespace, as the RFC prescribes.
     */
    private static List<String> unfold(String header) throws IOException {
        List<String> fields = new ArrayList<>();
        for (String line : header.split("\r?\n")) {
            if (line.isEmpty())
                continue;
            if (!isContinuation(line)) {
                if (line.indexOf(':') < 0)
                    throw new IOException("Malformed multipart part header: a line has no colon.");
                fields.add(line);
            } else if (!fields.isEmpty())
                fields.set(fields.size() - 1, fields.getLast() + line);
            // A continuation before any field belongs to nothing and is dropped.
        }
        return fields;
    }

    private static boolean isContinuation(String line) {
        return line.charAt(0) == ' ' || line.charAt(0) == '\t';
    }

    public Header(Header header) {
        this(header.fields.stream().map(HeaderField::new).toList());
    }

    public Header(List<HeaderField> fields) {
        this.fields.addAll(fields);
    }

    public void add(String key, String val) {
        fields.add(new HeaderField(key, val));
    }

    /**
     * Adds the specified header field to this Header.
     *
     * @param field the header field to add
     */
    public void add(HeaderField field) {
        fields.add(field);
    }

    /**
     * Adds all header fields from the given list to this header.
     *
     * @param fields the list of header fields to add
     */
    public void addAll(List<HeaderField> fields) {
        this.fields.addAll(fields);
    }

    /**
     * Removes the specified header field from this header.
     *
     * @param field the header field to remove
     */
    public void remove(HeaderField field) {
        fields.remove(field);
    }

    public void removeFields(String name) {
        fields.removeIf(hf -> hf.getHeaderName().hasName(name));
    }

    /**
     * Removes the fields with any of the given names, ignoring case, in one pass over the fields.
     *
     * @param names names of the fields; repeated names count once
     */
    public void removeFields(Collection<String> names) {
        if (names.isEmpty())
            return;
        final var lowerCaseNames = names.stream().map(name -> name.toLowerCase(ROOT)).collect(toSet());
        fields.removeIf(hf -> lowerCaseNames.contains(hf.getHeaderName().toString().toLowerCase(ROOT)));
    }

    /**
     * Removes the fields named {@code name}, ignoring case, and those that only differ from it in characters
     * other than letters and digits, like "X_User" or "X.User" for "X-User".
     * <p>
     * CGI (RFC 3875 4.1.18), and following it PHP and many WSGI servers, turn "-" into "_", so "X-User" and
     * "X_User" become the same variable. lighttpd turns every character other than a letter or digit into "_".
     * Before Membrane sets a header that a backend trusts, such as the identity of a logged-in user, it must remove
     * every spelling a client could have sent, or the backend may see the client's value.
     */
    public void removeFieldsAndUnderscoreAliases(String name) {
        final var canonical = toCgiVariableName(name);
        fields.removeIf(hf -> toCgiVariableName(hf.getHeaderName().toString()).equalsIgnoreCase(canonical));
    }

    private static String toCgiVariableName(String headerName) {
        return NON_ALPHANUMERIC.matcher(headerName).replaceAll("_");
    }

    /**
     * Retrieves all header fields whose name matches the specified header name.
     *
     * @param headerName the header name used to filter header fields
     * @return a list of header fields that match the provided header name; returns an empty list if none are found
     */
    public List<HeaderField> getValues(HeaderName headerName) {
        return fields.stream()
                .filter(field -> field.getHeaderName().equals(headerName))
                .toList();
    }

    public String getValuesAsString(String name) {
        var list = filterByHeaderName(name).map(HeaderField::getValue).toList();
        if (list.isEmpty()) return null;
        return String.join(", ", list);
    }

    private @NotNull Stream<HeaderField> filterByHeaderName(String name) {
        return fields.stream().filter(hf -> hf.getHeaderName().hasName(name));
    }

    /**
     * Retrieves the first header value corresponding to the specified header name.
     * <p>
     * Iterates through the header fields and returns the value of the first field that matches the given name.
     * If no matching header is found, returns {@code null}.
     *
     * @param name the header name to search for
     * @return the value of the matching header field, or {@code null} if not present
     */
    public String getFirstValue(String name) {
        return filterByHeaderName(name)
                .findFirst()
                .map(HeaderField::getValue)
                .orElse(null);
    }

    public String getFirstValue(HeaderName name) {
        return getFirstValue(name.toString());
    }

    public HeaderField[] getAllHeaderFields() {
        return fields.toArray(new HeaderField[0]);
    }

    public boolean contains(String header) {
        return filterByHeaderName(header).findAny().isPresent();
    }

    public boolean contains(HeaderName header) {
        return contains(header.toString());
    }

    /**
     * Since {@link HttpUtil#readLine(InputStream)} assembles the String byte-by-byte
     * converting it to char-by-char, we use ISO-8859-1 for output here.
     */
    public void write(OutputStream out) throws IOException {
        byte[] bytes = fields.stream()
                .map(f -> "%s: %s%s".formatted(f.getHeaderName(), f.getValue(), Constants.CRLF))
                .collect(joining()).getBytes(ISO_8859_1);
        out.write(bytes);
    }

    /**
     * Sets the value of the header field, ensuring a single occurrence.
     *
     * <p>If one or more header fields with the specified name exist, the first match is updated with the new value
     * and any additional occurrences are removed. If no matching field is found, a new header field is added.</p>
     *
     * @param name  the header field name
     * @param value the new value to set for the header field
     */
    public void setValue(String name, String value) {
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).getHeaderName().hasName(name)) {
                fields.get(i).setValue(value);
                fields.subList(i + 1, fields.size()).removeIf(f -> f.getHeaderName().hasName(name));
                return;
            }
        }
        fields.add(new HeaderField(name, value));
    }

    public void setHost(String value) {
        setValue(HOST, value);
    }

    public void setContentLength(long length) {
        setValue(CONTENT_LENGTH, "" + length);
    }

    public void setProxyAuthorization(String value) {
        setValue(PROXY_AUTHORIZATION, value);
    }

    /**
     * Whether the message body uses chunked transfer framing.
     * <p>
     * Per RFC 9112 section 6.1 the body is chunked-framed if "chunked" is the
     * <em>final</em> transfer-coding. Transfer-coding names are case-insensitive,
     * and codings may be combined in a comma-separated list (e.g. "gzip, chunked"),
     * so this looks at the last coding case-insensitively rather than requiring an
     * exact "chunked" match. Empty list elements are legal and are ignored
     * (RFC 9110 5.6.1.2), so "chunked," is still chunked-framed.
     * <p>
     * Repeated field lines carry one coding list between them and are combined before the
     * final coding is taken, so "chunked" in a field line that is not the last one does
     * <em>not</em> make the body chunked-framed.
     */
    public boolean isChunked() {
        String value = getNormalizedValue(TRANSFER_ENCODING);
        if (value == null)
            return false;
        return CHUNKED.equalsIgnoreCase(getLastNonEmptyOfCommaSeparatedString(value));
    }

    /**
     * Returns the declared message body length from the {@code Content-Length}
     * header(s), or {@code -1} if none is present.
     * <p>
     * Enforces RFC 9112 &sect;6.3: a message received with multiple
     * {@code Content-Length} field values that do not all agree, or with a value
     * that is not a valid non-negative integer, has invalid framing. Multiple
     * values may appear as repeated header fields <em>or</em> as a
     * comma-separated list within a single field; both forms are checked.
     * Rather than silently taking the first value (which would enable HTTP
     * request smuggling when an upstream and a downstream disagree on the body
     * boundary) such a message is rejected.
     *
     * @throws MalformedHeaderException if the {@code Content-Length} values
     *                                  conflict or are not valid non-negative integers
     */
    public long getContentLength() {
        Long length = null;
        for (HeaderField field : filterByHeaderName(CONTENT_LENGTH).toList()) {
            for (String token : field.getValue().split(",", -1)) {
                long value = parseContentLengthValue(token);
                if (length == null) {
                    length = value;
                } else if (length != value) {
                    throw new MalformedHeaderException("Conflicting Content-Length header values. The message declares more than one body length; rejecting to prevent request smuggling.");
                }
            }
        }
        return length == null ? -1 : length;
    }

    private static long parseContentLengthValue(String token) {
        String trimmed = token.trim();
        if (!trimmed.isEmpty() && trimmed.chars().allMatch(c -> c >= '0' && c <= '9')) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored) {
                // Falls through: value is all digits but exceeds the long range.
            }
        }
        // The value is not quoted: the message is logged and returned in problem details, and the peer, e.g. an
        // untrusted backend, may have echoed a credential into the header.
        throw new MalformedHeaderException("Invalid Content-Length header value.");
    }

    public String getContentType() {
        return getFirstValue(CONTENT_TYPE);
    }

    /**
     * Returns {@code true} if the {@code Content-Type} header starts with {@code multipart/}
     * (e.g. {@code multipart/form-data}, {@code multipart/related}, {@code multipart/mixed}).
     */
    public boolean isMultipart() {
        String ct = getContentType();
        return ct != null && ct.regionMatches(true, 0, "multipart/", 0, 10);
    }

    public String getUserAgent() {
        return getFirstValue(USER_AGENT);
    }

    /**
     * @return An object describing the value of the "Content-Type" HTTP header.
     * Null, if the header is not present.
     * @throws ParseException if the value of the header could not be parsed.
     */
    public ContentType getContentTypeObject() throws ParseException {
        String contentType = getContentType();
        return contentType == null ? null : new ContentType(contentType);
    }

    public void setContentType(String type) {
        setValue(CONTENT_TYPE, type);
    }

    public void setLocation(String location) {
        setValue(LOCATION, location);
    }

    public String getLocation() {
        return getFirstValue(LOCATION);
    }

    public void setSOAPAction(String value) {
        setValue(SOAP_ACTION, value);
    }

    public String getAccept() {
        return getFirstValue(ACCEPT);
    }

    public void setAccept(String value) {
        add(ACCEPT, value);
    }

    public String getConnection() {
        return getFirstValue(CONNECTION);
    }

    public void setConnection(String connection) {
        setValue(CONNECTION, connection);
    }

    public void setWwwAuthenticate(String realm) {
        setValue(WWW_AUTHENTICATE, "Basic realm=\""+realm +"\"");
    }

    /**
     * Whether any <code>Proxy-Connection</code> field line lists the option <code>close</code>.
     */
    public boolean isProxyConnectionClose() {
        return getSingleValues(PROXY_CONNECTION).anyMatch(CLOSE::equalsIgnoreCase);
    }

    /**
     * Whether any <code>Connection</code> field line lists the option <code>close</code>. The field value is a
     * comma-separated list of options (RFC 9110, section 7.6.1), e.g. <code>close, X-Foo</code>.
     */
    public boolean isConnectionClose() {
        return getSingleValues(CONNECTION).anyMatch(CLOSE::equalsIgnoreCase);
    }

    public boolean hasContentLength() {
        return getFirstValue(CONTENT_LENGTH) != null;
    }

    public String getHost() {
        return getFirstValue(HOST);
    }

    public boolean is100ContinueExpected() {
        return "100-continue".equalsIgnoreCase(getFirstValue(EXPECT));
    }

    @Override
    public String toString() {
        return fields.stream()
                .map(HeaderField::toString)
                .collect(joining());
    }

    /**
     * Sets the HTTP "Authorization" header using Basic Authentication.
     *
     * <p>This method concatenates the given username and password with a colon, encodes the resulting
     * string in Base64 using UTF-8, and prepends "Basic " to form the header value.</p>
     *
     * @param user     the username for authentication
     * @param password the password for authentication
     */
    public void setAuthorization(String user, String password) {
        setValue("Authorization", "Basic "
                                  + new String(encodeBase64((user + ":" + password)
                .getBytes(UTF_8)), UTF_8));
    }

    /**
     * Sets the X-Forwarded-For header field to the specified value, replacing any existing value.
     *
     * @param value the new header value, typically representing the originating client IP address.
     */
    public void setXForwardedFor(String value) {
        setValue(X_FORWARDED_FOR, value);
    }

    public String getXForwardedFor() {
        return getFirstValue(X_FORWARDED_FOR);
    }

    public void setXForwardedProto(String value) {
        setValue(X_FORWARDED_PROTO, value);
    }

    public String getXForwardedProto() {
        return getFirstValue(X_FORWARDED_PROTO);
    }

    /**
     * Returns the value of the first <tt>Content-Encoding</tt> field line only, which misses codings
     * on further field lines.
     *
     * @deprecated Use {@link #getContentCodings()}. To be removed in 8.0.
     */
    @Deprecated(forRemoval = true)
    public String getContentEncoding() {
        return getFirstValue(CONTENT_ENCODING);
    }

    /**
     * Returns the content codings of all <tt>Content-Encoding</tt> field lines, in the order they
     * were applied. Several field lines form one list (RFC 9110 &sect;5.3), so
     * <tt>Content-Encoding: gzip</tt> plus <tt>Content-Encoding: br</tt> yields <tt>[gzip, br]</tt>.
     * Empty list elements are dropped (RFC 9110 &sect;5.6.1).
     *
     * @return an immutable list, empty if the message has no content coding
     */
    public List<String> getContentCodings() {
        return List.copyOf(parseToList(getNormalizedValue(CONTENT_ENCODING)));
    }

    public String getCharset() {
        if (getContentType() == null)
            return null;

        try {
            return new ContentType(getContentType()).getParameter("charset").toUpperCase(ROOT);
        } catch (Exception e) {
            log.debug("Failed to parse Content-Type: {}", getContentType());
            return null;
        }
    }

    public void addCookieSession(String cookieName, String value) {
        addRawCookieSession(cookieName + "=" + value);
    }

    public void addRawCookieSession(String cookie) {
        add(SET_COOKIE, cookie);
    }

    public String getFirstCookie(String cookieName) {
        Cookies c = new Cookies(new MimeHeaders(this));
        for (int i = 0; i < c.getCookieCount(); i++) {
            ServerCookie sc = c.getCookie(i);
            if (sc.getName().toString().equals(cookieName))
                return sc.getValue().toString();
        }
        return null;
    }

    /**
     * Removes every cookie with the given name from the <i>Cookie</i> header fields and leaves the rest of each field
     * unchanged. A field that holds no cookie afterwards is removed.
     * <p>
     * Cookies are separated by ";" and by ",", as the parser of {@link #getFirstCookie} does, and characters that
     * cannot start a name are skipped, e.g. in <i>theme=dark, SESSIONID=abc</i>. Every field is filtered, also one in
     * which that parser does not find the cookie (it misses one after a cookie with an empty value): another field may
     * hold the cookie the gateway reads. If the cookie is still found after the removal when separators inside quotes
     * count, too, the whole field is removed, as recipients disagree on them. So no spelling they accept reaches the
     * backend.
     */
    public void removeCookie(String cookieName) {
        removeCookies(Set.of(cookieName));
    }

    /**
     * Like {@link #removeCookie}, but removes the cookies with any of the names and reads each field only once.
     */
    public void removeCookies(Set<String> cookieNames) {
        final var names = CookieNames.of(cookieNames);
        for (final var field : getValues(new HeaderName(COOKIE))) {
            final var value = withoutCookies(field.getValue(), names);
            if (value.isEmpty() || holdsCookieIgnoringQuotes(value, names))
                remove(field);
            else if (!value.equals(field.getValue()))
                field.setValue(value);
        }
    }

    /**
     * Cuts the pairs with one of the given names out of the value of a <i>Cookie</i> field.
     *
     * @return the rest, or an empty string if it holds no cookie
     */
    private static String withoutCookies(String cookieFieldValue, CookieNames names) {
        final var rest = new StringBuilder();
        var holdsPair = false;
        var removed = false;
        var first = true;
        // Between two kept pairs ";" wins over ",": not every recipient separates cookies at ","
        var separator = ',';
        for (final var pair : splitCookiePairs(cookieFieldValue)) {
            if (pair.separatorBefore() == ';')
                separator = ';';
            if (names.matches(pair.text())) {
                removed = true;
                continue;
            }
            if (!first)
                rest.append(separator);
            rest.append(pair.text());
            first = false;
            separator = ',';
            holdsPair |= !pair.text().isBlank();
        }
        if (!holdsPair)
            return "";
        return removed ? rest.toString().trim() : cookieFieldValue;
    }

    /**
     * Does not use the parser of {@link #getFirstCookie}, which throws an exception for characters outside of printable
     * ASCII. They are common in cookies of other applications.
     */
    private static boolean holdsCookieIgnoringQuotes(String cookieFieldValue, CookieNames names) {
        return Arrays.stream(cookieFieldValue.split("[;,]")).anyMatch(names::matches);
    }

    /**
     * @param separatorBefore the separator in front of the pair; "," for the first one, which has none
     */
    private record CookiePair(char separatorBefore, String text) {
    }

    /**
     * Splits at ";" and ",", but not inside a quoted value.
     */
    private static List<CookiePair> splitCookiePairs(String cookieFieldValue) {
        final var pairs = new ArrayList<CookiePair>();
        var separatorBefore = ',';
        var quoted = false;
        var start = 0;
        for (int i = 0; i < cookieFieldValue.length(); i++) {
            final var c = cookieFieldValue.charAt(i);
            if (c == '"')
                quoted = !quoted;
            else if (c == '\\' && quoted)
                i++;
            else if (!quoted && (c == ';' || c == ','))  {
                pairs.add(new CookiePair(separatorBefore, cookieFieldValue.substring(start, i)));
                separatorBefore = c;
                start = i + 1;
            }
        }
        pairs.add(new CookiePair(separatorBefore, cookieFieldValue.substring(start)));
        return pairs;
    }

    /**
     * @param startingWithSeparator those of the names that start with a character that cannot start a name, e.g.
     *                              <i>/SESSIONID</i>. Usually there are none.
     */
    private record CookieNames(Set<String> all, List<String> startingWithSeparator) {

        static CookieNames of(Set<String> names) {
            return new CookieNames(names, names.stream().filter(name -> !name.isEmpty() && !isTchar(name.charAt(0))).toList());
        }

        /**
         * Whether a cookie pair has one of the names. Characters before the name that cannot start one, also "=", are
         * skipped. Does not copy the pair at each of them, as there can be thousands.
         */
        boolean matches(String pair) {
            var start = 0;
            while (start < pair.length() && !isTchar(pair.charAt(start))) {
                for (final var name : startingWithSeparator)
                    if (isNameAt(pair, start, name))
                        return true;
                start++;
            }
            return all.contains(pair.substring(start).split("=", 2)[0].trim());
        }

        private static boolean isNameAt(String pair, int start, String name) {
            if (!pair.startsWith(name, start))
                return false;
            var end = start + name.length();
            while (end < pair.length() && pair.charAt(end) <= ' ')
                end++;
            return end == pair.length() || pair.charAt(end) == '=';
        }
    }

    public int estimateHeapSize() {
        return 10 + fields.stream()
                .map(f -> 4 + f.estimateHeapSize())
                .reduce(0, Integer::sum);
    }

    /**
     * Whether recipients may disagree on the Content-Type: there are several Content-Type lines
     * (a sender must not generate them, RFC 9110, section 5.3), or the only line does not parse, so each
     * recipient's parser decides what it means, e.g. <code>image/png,application/json</code>. Parameters
     * that do not parse don't count unless the line declares a charset or a multipart type, see
     * {@link MimeType#isParsable(String)}.
     */
    public boolean isContentTypeAmbiguous() {
        return switch (getNumberOf(CONTENT_TYPE)) {
            case 0 -> false;
            case 1 -> !MimeType.isParsable(getContentType());
            default -> true;
        };
    }

    public int getNumberOf(String headerName) {
        return (int) filterByHeaderName(headerName).count();
    }

    /**
     * @param keepAliveHeaderValue the value of the <a href="http://www.w3.org/Protocols/HTTP/1.1/draft-ietf-http-v11-spec-01.html#Keep-Alive">Keep-Alive</a> header
     * @param paramName            either {@link #TIMEOUT} or {@link #MAX}.
     * @return the extracted parameter value of the "Keep-Alive" header, or -1 if it is absent or too large
     */
    public static long parseKeepAliveHeader(String keepAliveHeaderValue, String paramName) {
        Pattern p = choosePattern(paramName);
        Matcher m = p.matcher(keepAliveHeaderValue);
        if (!m.find())
            return -1;
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return -1; // Value does not fit into a long
        }
    }

    private static @NotNull Pattern choosePattern(String paramName) {
        if (paramName.equals(TIMEOUT)) {
            return timeoutPattern;
        } else if (paramName.equals(MAX)) {
            return maxPattern;
        } else {
            throw new InvalidParameterException("paramName must be one of Header.TIMEOUT and .MAX .");
        }
    }

    public void clear() {
        fields.clear();
    }

    public void setNoCacheResponseHeaders() {
        setValue(EXPIRES, "Tue, 03 Jul 2001 06:00:00 GMT");
        setValue(CACHE_CONTROL, "no-store, no-cache, must-revalidate, max-age=0");
        add(CACHE_CONTROL, "post-check=0, pre-check=0");
        add(PRAGMA, "no-cache");
    }

    public String getAuthorization() {
        return getFirstValue(AUTHORIZATION);
    }

    public String getWwwAuthenticate() {
        return getFirstValue(WWW_AUTHENTICATE);
    }

    public String getNormalizedValue(String headerName) {
        var s = filterByHeaderName(headerName)
                .map(HeaderField::getValue)
                .collect(joining(","));
        return s.isEmpty() ? null : s;
    }

    public boolean isBinaryContentType() {
        return isBinary(getContentType());
    }

    public String getXForwardedHost() {
        return getFirstValue(X_FORWARDED_HOST);
    }

    public void setXForwardedHost(String xForwardedHostHeaderValue) {
        setValue(X_FORWARDED_HOST, xForwardedHostHeaderValue);
    }

    /**
     * Method can be used from Groovy or Javascripts
     */
    @SuppressWarnings("unused")
    public boolean isUserAgentSupportsSNI() {
        // a mostly conservative approximation of http://en.wikipedia.org/wiki/Server_Name_Indication#Support
        String ua = getUserAgent();
        if (ua == null)
            return false;
        if (getBrowserVersion(ua, "Firefox") >= 2)
            return true;
        if (getBrowserVersion(ua, "Opera") >= 8)
            return true;
        if (getBrowserVersion(ua, "Safari") >= 522)
            return getBrowserVersion(ua, "Windows NT") >= 6 || getBrowserVersion(ua, "Mac OS X 10") >= 6;
        if (getBrowserVersion(ua, "MSIE") >= 7 || getBrowserVersion(ua, "Trident") >= 5)
            return getBrowserVersion(ua, "Windows NT") >= 6;
        if (getBrowserVersion(ua, "Chrome") > 0) {
            int windows = getBrowserVersion(ua, "Windows NT");
            return windows >= 6 || windows == -1;
        }
        return false;
    }


    /**
     * Extracts the major version for the given browser token from a User-Agent.
     * Returns:
     * -1 if the token is absent or not followed by ' ', '/' or '_' and digits,
     * 0 if the token is present but no digits follow the separator (e.g. "Chrome Safari"),
     * >=1 for the parsed major version (e.g. "Chrome/90.0" -> 90).
     */
    int getBrowserVersion(String userAgent, String browserID) {
        int p = userAgent.indexOf(browserID);
        if (p < 0) return -1;
        p += browserID.length();
        if (p >= userAgent.length())
            return -1;
        char c = userAgent.charAt(p++);
        if (c != ' ' && c != '/' && c != '_')
            return -1;
        int version = 0;
        while (p < userAgent.length()) {
            c = userAgent.charAt(p++);
            if (c < '0' || c > '9')
                break;
            version = version * 10 + (c - '0');
        }
        return version;
    }

    public Stream<String> getSingleValues(String headerName) {
        return getValues(new HeaderName(headerName)).stream()
                .flatMap(v -> stream(v.getValue().split(",")))
                .map(String::trim);
    }

    public void keepOnly(String headerName, Predicate<String> valueFilter) {
        List<String> valuesToKeep = getSingleValues(headerName).filter(valueFilter).toList();
        removeFields(headerName);
        valuesToKeep.forEach(value -> add(headerName, value));
    }

    public String getUpgradeProtocol() {
        if (getSingleValues(CONNECTION).noneMatch(v -> v.equalsIgnoreCase(UPGRADE)))
            return null;
        return getFirstValue(UPGRADE);
    }

    /**
     * Removes the fields the <code>Connection</code> header names, as RFC 9110, section 7.6.1 asks of an
     * intermediary: they apply to the connection the message arrived on. Call it when the message arrives, before
     * Membrane adds fields of its own, so that a sender can only remove fields it sent itself.
     * <p>
     * <code>Connection</code> itself stays, as do the other fields Membrane reads itself and the forwarding fields
     * (see {@link #KEPT_WHEN_NAMED_IN_CONNECTION}).
     */
    public void removeFieldsNamedInConnection() {
        removeFields(getSingleValues(CONNECTION)
                .filter(name -> !name.isEmpty() && !KEPT_WHEN_NAMED_IN_CONNECTION.contains(name.toLowerCase(ROOT)))
                .toList());
    }

    /**
     * Removes the fixed hop-by-hop fields (see {@link #HOP_BY_HOP_HEADERS}) except the given ones. Call it when a
     * message arrives: the fields describe the connection it arrived on, while those a plugin sets later are meant
     * for the next one. <code>Connection</code> is usually kept until the connection's fate is decided, and then
     * replaced with {@link #replaceConnection(String...)}.
     *
     * @param kept names of fields to keep, ignoring case
     */
    public void removeHopByHopFieldsExcept(String... kept) {
        HOP_BY_HOP_HEADERS.stream()
                .filter(name -> stream(kept).noneMatch(name::equalsIgnoreCase))
                .forEach(this::removeFields);
    }

    /**
     * Replaces every <code>Connection</code> field with one that lists the given options, or removes them if there
     * are none: an HTTP/1.1 connection without <code>Connection</code> is persistent.
     */
    public void replaceConnection(String... options) {
        removeFields(CONNECTION);
        if (options.length > 0)
            add(CONNECTION, String.join(", ", options));
    }

    /**
     * Lower-case names of the fixed hop-by-hop fields and of the fields the <code>Connection</code> header names.
     */
    public Set<String> getHopByHopHeaders() {
        return Stream.concat(HOP_BY_HOP_HEADERS.stream(), getSingleValues(CONNECTION))
                .map(name -> name.toLowerCase(ROOT))
                .collect(toUnmodifiableSet());
    }

    public int size() {
        return fields.size();
    }

    public boolean isEmpty() {
        return fields.isEmpty();
    }

    /**
     * Retrieves an unmodifiable list of header fields contained in this header.
     * The state of this class should not be modified directly.
     *
     * @return an unmodifiable list of HeaderField objects representing the header fields
     */
    public List<HeaderField> getFields() {
        return unmodifiableList(fields);
    }

    /**
     * Returns a set of all unique header field names present in this header.
     * The order of names in the set is not guaranteed.
     *
     * @return a set containing the unique header field names
     */
    public Set<String> getUniqueHeaderNames() {
        // First Set to use the equals method of HeaderField to get unique header names even if they differ in case.
        // Then the HeaderNames are turned into Strings
        return fields.stream().map(HeaderField::getHeaderName)
                .collect(toSet()).stream().map(HeaderName::getName).collect(toSet());
    }
}
