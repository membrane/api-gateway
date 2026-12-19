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

import com.predic8.membrane.core.transport.http.EOFWhileReadingFirstLineException;
import com.predic8.membrane.core.transport.http.LineTooLongException;
import com.predic8.membrane.core.transport.http.NoMoreRequestsException;
import com.predic8.membrane.core.util.EndOfStreamException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.time.Duration;

import static com.predic8.membrane.annot.Constants.CRLF;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML;
import static com.predic8.membrane.core.http.Request.*;
import static com.predic8.membrane.core.util.HttpTestUtil.convertMessage;
import static com.predic8.membrane.core.util.StringTestUtil.inputStreamFrom;
import static com.predic8.membrane.test.TestUtil.getResourceAsStream;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

public class RequestTest {

    private static final String GET = """
            GET /foo HTTP/1.1
            X-Bar: 42
            
            """;
    private static final String POST = """
            POST /operation/call HTTP/1.1
            Host: service-repository.com:80
            Connection: keep-alive
            Content-Length: 168
            Content-Type: application/x-www-form-urlencoded
            
            endpoint=http%3A%2F%2Fwww.thomas-bayer.com%3A80%2Faxis2%2Fservices%2FBLZService&xpath%3A%2FgetBank%2Fblz=38070024&id=65657&operation=getBank&portType=BLZServicePortType""";

    private static final String CHUNKED = """
            POST /axis2/services/BLZService HTTP/1.1
            Content-Type: application/soap+xml; charset=UTF-8; action="http://thomas-bayer.com/blz/BLZServicePortType/getBankRequest"
            Host: localhost:7000
            Transfer-Encoding: chunked
            
            ff
            <?xml version='1.0' encoding='UTF-8'?><soapenv:Envelope xmlns:soapenv="http://www.w3.org/2003/05/soap-envelope"><soapenv:Body><ns1:getBank xmlns:ns1="http://thomas-bayer.com/blz/"><ns1:blz>66762332</ns1:blz></ns1:getBank></soapenv:Body></soapenv:Envelope>
            0""";

    private static final String POST_EMPTY_BODY = """
            POST /operation/call HTTP/1.1
            Host: api.predic8.de:443
            
            """;

    private static final String PATCH_EMPTY_BODY = """
            PATCH /operation/call HTTP/1.1
            Host: api.predic8.de:443
            
            """;

    private static final String EMPTY_BODY_CONTENT_LENGTH = """
            POST /operation/call HTTP/1.1
            Host: api.predic8.de:443
            Content-Length: 0
            
            """;
    private static final String EMPTY_BODY_CONTENT_TYPE = """
            POST /operation/call HTTP/1.1
            Host: api.predic8.de:443
            Content-Type: application/json
            
            """;
    // Trailing line is needed for chunked parsing
    private static final String NO_CHUNKS = """
            POST /resource HTTP/1.1
            Host: example.com
            Transfer-Encoding: chunked
            
            0
            
            """;

    private static final String http10NoBody = """
            POST /operation/call HTTP/1.0
            Host: api.predic8.de
            
            """;

    private static final String http10Body = """
            POST /operation/call HTTP/1.0
            Host: api.predic8.de
            
            Foo""";

    private Request request;
    private InputStream getReq;
    private InputStream inPost;
    private InputStream inPostEmptyBody;
    private InputStream inPatchEmptyBody;
    private InputStream inEmptyBodyContentLength;
    private InputStream inEmptyBodyContentType;
    private InputStream inNoChunks;
    private InputStream inChunked;
    private ByteArrayOutputStream tempOut;
    private InputStream tempIn;
    private InputStream inHttp10NoBody;
    private InputStream inHttp10Body;

    private static void shouldBodyBeRead(String message, boolean expect) throws IOException, EndOfStreamException {
        Request req = new Request();
        req.read(new ByteArrayInputStream(message.getBytes(UTF_8)), true);
        assertEquals(expect, !req.shouldNotContainBody());
    }

    @BeforeEach
    void setUp() {
        request = new Request();
        getReq = convertMessage(GET);
        inPost = convertMessage(POST);
        inPostEmptyBody = convertMessage(POST_EMPTY_BODY);
        inPatchEmptyBody = convertMessage(PATCH_EMPTY_BODY);
        inEmptyBodyContentLength = convertMessage(EMPTY_BODY_CONTENT_LENGTH);
        inEmptyBodyContentType = convertMessage(EMPTY_BODY_CONTENT_TYPE);
        inNoChunks = convertMessage(NO_CHUNKS);
        inChunked = convertMessage(CHUNKED);

        inHttp10NoBody = convertMessage(http10NoBody);
        inHttp10Body = convertMessage(http10Body);
    }

    @AfterEach
    void tearDown() {
        closeQuietly(getReq);
        closeQuietly(inPost);
        closeQuietly(inPostEmptyBody);
        closeQuietly(inEmptyBodyContentLength);
        closeQuietly(inEmptyBodyContentType);
        closeQuietly(inNoChunks);
        closeQuietly(inChunked);
        closeQuietly(tempIn);
        closeQuietly(tempOut);
        closeQuietly(inHttp10Body);
        closeQuietly(inHttp10NoBody);
    }

    @Test
    void get() throws Exception {
        request.parseStartLine(getReq);
        assertInstanceOf(EmptyBody.class, request.getBody());
    }

    @Test
    void parseStartLineChunked() throws IOException {
        request.parseStartLine(inChunked);
        assertTrue(request.isPOSTRequest());
        assertEquals("/axis2/services/BLZService", request.getUri());
        assertEquals("1.1", request.getVersion());
    }

    @Test
    void readChunked() throws Exception {
        request.read(inChunked, true);
        assertNotNull(request.getBodyAsStream());
    }

    @Test
    void readPost() throws Exception {
        request.read(inPost, true);
        assertEquals(METHOD_POST, request.getMethod());
        assertEquals("/operation/call", request.getUri());
        assertNotNull(request.getBody());
        assertEquals(168, request.getBody().getLength());
    }

    @Test
    void noChunks() throws Exception {
        request.read(inNoChunks, true);
        assertNotNull(request.getBody());
        assertEquals(0, request.getBody().getLength());
    }

    @Test
    void emptyBody() throws Exception {
        testForEmptyBody(inPostEmptyBody);
    }

    @Test
    void emptyBodyPatch() throws Exception {
        testForEmptyBody(inPatchEmptyBody);
    }

    @Test
    void emptyBodyContentLength() throws Exception {
        testForEmptyBody(inEmptyBodyContentLength);
    }

    @Test
    void emptyBodyContentType() throws Exception {
        testForEmptyBody(inEmptyBodyContentType);
    }

    private void testForEmptyBody(InputStream is) throws IOException, EndOfStreamException {
        request.read(is, true);
        assertInstanceOf(EmptyBody.class, request.getBody());
    }

    @Test
    void writePost() throws Exception {
        request.read(inPost, true);

        tempOut = new ByteArrayOutputStream();
        request.write(tempOut, true);

        tempIn = new ByteArrayInputStream(tempOut.toByteArray());

        Request reqTemp = new Request();
        reqTemp.read(tempIn, true);

        assertEquals(request.getUri(), reqTemp.getUri());
        assertEquals(request.getMethod(), reqTemp.getMethod());

        assertArrayEquals(request.getBody().getContent(), reqTemp.getBody().getContent());
        assertArrayEquals(request.getBody().getRaw(), reqTemp.getBody().getRaw());
    }

    /**
     * RFC 9112 6.2: a sender must not send Content-Length in a message with Transfer-Encoding. A
     * chunked request that still carries a Content-Length, e.g. one built with a known length and
     * then switched to chunked, is written without it, so that the next hop - Membrane among them -
     * does not reject it for carrying both.
     */
    @Test
    void writingChunkedRequestDropsContentLength() throws Exception {
        Request chunked = post("http://example.com/products")
                .body(5, new ByteArrayInputStream("hello".getBytes(UTF_8)))
                .header(Header.TRANSFER_ENCODING, Header.CHUNKED)
                .build();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        chunked.write(out, true);

        Request written = new Request();
        written.read(new ByteArrayInputStream(out.toByteArray()), true);
        assertFalse(written.getHeader().hasContentLength(), out.toString(UTF_8));
        assertInstanceOf(ChunkedBody.class, written.getBody());
        assertEquals("hello", written.getBodyAsStringDecoded());
    }

    /**
     * A request whose Content-Length and Transfer-Encoding were removed, e.g. by a headerFilter, or that never had
     * them, e.g. an HTTP/2 request without content-length, must still tell the next hop where its body ends.
     * Otherwise the body is read as the next request on the connection.
     */
    @Nested
    class FramingIsAddedOnWrite {

        private static final String SMUGGLED = "GET /admin HTTP/1.1\r\nHost: backend\r\n\r\n";

        @Test
        void streamedBodyIsSentChunked() throws Exception {
            final var request = post("http://example.com/products")
                    .body(new ByteArrayInputStream(SMUGGLED.getBytes(UTF_8)))
                    .build();

            final var written = writeAndReadBack(request);

            assertTrue(written.getHeader().isChunked());
            assertEquals(SMUGGLED, written.getBodyAsStringDecoded());
        }

        @Test
        void bodyThatWasReadGetsContentLength() throws Exception {
            final var request = post("http://example.com/products").body(SMUGGLED).build();
            request.getHeader().removeFields(Header.CONTENT_LENGTH);

            final var written = writeAndReadBack(request);

            assertEquals(SMUGGLED.length(), written.getHeader().getContentLength());
            assertEquals(SMUGGLED, written.getBodyAsStringDecoded());
        }

        @Test
        void http10RequestGetsContentLength() throws Exception {
            final var request = post("http://example.com/products")
                    .version("1.0")
                    .body(new ByteArrayInputStream(SMUGGLED.getBytes(UTF_8)))
                    .build();

            final var written = writeAndReadBack(request);

            assertFalse(written.getHeader().isChunked());
            assertEquals(SMUGGLED.length(), written.getHeader().getContentLength());
        }

        /**
         * A servlet container hands over every request with a body stream, even a GET without a body.
         */
        @Test
        void getWithEmptyStreamGetsNoFraming() throws Exception {
            final var request = Request.get("http://example.com/products")
                    .body(new ByteArrayInputStream(new byte[0]))
                    .build();

            final var out = new ByteArrayOutputStream();
            request.write(out, true);

            assertFalse(request.getHeader().isChunked(), out.toString(UTF_8));
            assertFalse(request.getHeader().hasContentLength(), out.toString(UTF_8));
            assertTrue(out.toString(UTF_8).endsWith("\r\n\r\n"));
        }

        private static Request writeAndReadBack(Request request) throws Exception {
            final var out = new ByteArrayOutputStream();
            request.write(out, true);

            final var in = new ByteArrayInputStream(out.toByteArray());
            final var written = new Request();
            written.read(in, true);
            written.getBody().getContent();
            assertEquals(0, in.available(), () -> "Bytes after the request: " + out.toString(UTF_8));
            return written;
        }
    }

    @Test
    void isHTTP11() {
        assertTrue(request.isHTTP11());
    }

    @Test
    void isHTTP11Chunked() {
        assertTrue(request.isHTTP11());
    }

    @Test
    void isKeepAlive() {
        assertTrue(request.isKeepAlive());
    }

    @Test
    void isKeepAliveChunked() {
        assertTrue(request.isKeepAlive());
    }

    @Test
    void isEmpty() throws IOException, URISyntaxException {
        assertTrue(new Builder().body("").build().isBodyEmpty());
        assertTrue(new Builder().body("".getBytes(UTF_8)).build().isBodyEmpty());
        assertTrue(Request.get("/foo").build().isBodyEmpty());
    }

    @Test
    void isNotEmpty() throws IOException, URISyntaxException {
        assertFalse(post("/foo").body("ABC").build().isBodyEmpty());
    }

    @Test
    void createFromStream() throws IOException {
        Header header = new Header();
        header.add("Content-Length", "1");
        var req = create("POST", "http://test", "HTTP/", header, getResourceAsStream(this, "/getBank.xml"));
        assertFalse(req.isBodyEmpty());
    }

    @Test
    void createFromStreamMethodGETDoNotSupportBody() throws IOException {
        var req = create(METHOD_GET, "http://test", "HTTP/", new Header(), getResourceAsStream(this, "/getBank.xml"));
        assertTrue(req.isBodyEmpty());
    }

    @Test
    void createFromStreamMethodHEADDoNotSupportBody() throws IOException {
        var req = create(METHOD_HEAD, "http://test", "HTTP/", new Header(), getResourceAsStream(this, "/getBank.xml"));
        assertTrue(req.isBodyEmpty());
    }

    @Test
    void addHeaderToExisting() throws IOException, EndOfStreamException {
        Request req = new Request();
        req.read(inputStreamFrom("""
                GET / HTTP/1.1
                Foo: 1
                Foo: 2
                
                """), true);
        req.getHeader().add("Foo", "3"); // Now add a third and see if the sequence is kept.

        assertEquals("1,2,3", req.getHeader().getNormalizedValue("Foo"));
    }

    /**
     * If we replace the body, the original body should be read, to make sure there is nothing left
     * in the inputStream that can be read as part of the next message in an keep alive session.
     */
    @Test
    void setBodyShouldReadTheOriginalBody() throws EndOfStreamException, IOException {
        AbstractBody originalBody = readMessageAndGetBody();
        request.setBody(new Body("ABC".getBytes(UTF_8))); // Replace body with a different one
        assertTrue(originalBody.isRead()); // Assert that the original body is read
    }

    @Test
    void optionsWithBodyContentLength() throws EndOfStreamException, IOException {
        shouldBodyBeRead("""
                OPTIONS /products HTTP/1.1
                Content-Length: 5
                Origin: https://predic8.de
                
                Dummy
                """, true);
    }

    @Test
    void optionsWithBody() throws EndOfStreamException, IOException {
        shouldBodyBeRead("""
                OPTIONS /products HTTP/1.1
                Transfer-Encoding: chunked
                Origin: https://predic8.de
                
                Dummy
                """, true);
    }

    @Test
    void optionsWithoutBody() throws EndOfStreamException, IOException {
        shouldBodyBeRead("""
                OPTIONS /products HTTP/1.1
                Origin: https://predic8.de

                """, false);
    }

    @Test
    void getWithBodyContentLength() throws EndOfStreamException, IOException {
        shouldBodyBeRead("""
                GET /products HTTP/1.1
                Content-Length: 5
                Origin: https://predic8.de

                Dummy
                """, true);
    }

    @Test
    void getWithBodyChunked() throws EndOfStreamException, IOException {
        shouldBodyBeRead("""
                GET /products HTTP/1.1
                Transfer-Encoding: chunked
                Origin: https://predic8.de

                Dummy
                """, true);
    }

    /**
     * RFC 9112 6.3: if a Transfer-Encoding is present in a request and "chunked" is not the final
     * coding, the body length cannot be determined - the request must be rejected rather than read.
     */
    @Test
    void transferEncodingNotEndingInChunkedIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: gzip

                """));
    }

    @Test
    void transferEncodingNotEndingInChunkedIsRejectedDespiteContentLength() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: gzip
                Content-Length: 0

                """));
    }

    @Test
    void transferEncodingWithChunkedNotFinalIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: chunked, gzip

                """));
    }

    /**
     * The two field lines combine to "gzip, chunked", which ends in "chunked" and is therefore
     * valid chunked framing - exactly like the single-field form in
     * {@link #transferCodingOtherThanChunkedIsRejected()}, so it is rejected for its gzip coding
     * (#3789), not for its framing. Reading the first field line alone would reject it as
     * unframed, reading the last one alone would accept it (#3327).
     */
    @Test
    void transferCodingOtherThanChunkedAcrossSeveralFieldsIsRejected() {
        assertThrowsExactly(UnsupportedTransferCodingException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: gzip
                Transfer-Encoding: chunked

                0

                """));
    }

    /**
     * RFC 9112 6.3: the Transfer-Encoding field is present, so its coding list determines the
     * framing - and an empty list does not end in "chunked". Reading the field as absent and
     * falling back to the Content-Length lets Membrane and the backend disagree about where the
     * body ends, which is what request smuggling relies on.
     */
    @Test
    void emptyTransferEncodingIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding:
                Content-Length: 3

                abc
                """));
    }

    /**
     * The smuggling guard in Request.createBody must not be walked past by moving "chunked" into
     * its own field line: combined the codings are "chunked, identity", whose final coding is not
     * "chunked", so the body length cannot be determined and the request must be rejected.
     */
    @Test
    void transferEncodingWithChunkedNotFinalAcrossSeveralFieldsIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: chunked
                Transfer-Encoding: identity

                """));
    }

    /**
     * RFC 9112 6.1: a request with both Content-Length and Transfer-Encoding may be rejected. Taking
     * "Content-Length: 0" to mean an empty body would leave the chunked bytes unread on the
     * connection, where they would be parsed as the next request - request smuggling.
     */
    @Test
    void chunkedWithContentLengthIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: chunked
                Content-Length: 0

                5
                abcde
                0

                """));
    }

    @Test
    void chunkedAcrossSeveralFieldsWithContentLengthIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: gzip
                Transfer-Encoding: chunked
                Content-Length: 3

                0

                """));
    }

    /**
     * Membrane decodes only "chunked": plugins would read the gzip-coded bytes as content (#3789).
     */
    @Test
    void transferCodingOtherThanChunkedIsRejected() {
        assertThrowsExactly(UnsupportedTransferCodingException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: gzip, chunked

                0

                """));
    }

    /**
     * RFC 9112 7.1: a sender must not apply "chunked" more than once. Decoding it once would leave
     * the inner chunked framing in the content. The request is malformed, not using a coding
     * Membrane does not understand, so it is not an UnsupportedTransferCodingException (501).
     */
    @Test
    void chunkedAppliedTwiceIsRejected() {
        assertThrowsExactly(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: chunked, chunked

                0

                """));
    }

    /**
     * Coding names are case-insensitive and empty list elements are ignored (RFC 9110 5.6.1.2).
     */
    @Test
    void chunkedWithEmptyListElementsIsAccepted() throws Exception {
        assertInstanceOf(ChunkedBody.class, readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                Transfer-Encoding: , Chunked,

                0

                """).getBody());
    }

    /**
     * RFC 9112 5.2: a server must reject obsolete line folding or unfold it into the preceding
     * field. Membrane used to log the continuation line and drop it, forwarding the request with a
     * header silently truncated - a disagreement between gateway and backend that request
     * smuggling relies on.
     */
    @Test
    void foldedHeaderLineIsRejected() {
        assertThrows(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                X-Folded: first
                \tsecond

                """));
    }

    @Test
    void headerLineWithoutColonIsRejected() {
        assertThrows(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                ThisIsNotAFieldLine

                """));
    }

    /**
     * A field name is a token and must not be empty, so a line starting with the colon is
     * malformed. It used to pass as a field with an empty name, because only a missing colon
     * happened to throw.
     */
    @Test
    void headerLineWithEmptyFieldNameIsRejected() {
        assertThrows(MalformedHeaderException.class, () -> readRequest("""
                POST /products HTTP/1.1
                Host: example.com
                : value

                """));
    }

    /**
     * The message ends up in the 400 response body, so the echoed field name must not carry
     * control characters of the client's choosing.
     */
    @Test
    void rejectionMessageMasksTheOffendingFieldName() {
        MalformedHeaderException e = assertThrows(MalformedHeaderException.class, () -> readRequest(
                "POST /products HTTP/1.1\nHost: example.com\nX-Bad\007Name : value\n\n"));

        assertTrue(e.getMessage().contains("X-Bad_Name"), e.getMessage());
        assertFalse(e.getMessage().contains("\007"));
    }

    private static Request readRequest(String message) throws IOException, EndOfStreamException {
        Request req = new Request();
        req.read(convertMessage(message), true);
        return req;
    }

    @Test
    void getWithoutBody() throws EndOfStreamException, IOException {
        shouldBodyBeRead("""
                GET /products HTTP/1.1
                Origin: https://predic8.de

                """, false);
    }

    /**
     * Same as setBodyShouldReadTheOriginalBody test but with Request.setBodyContent
     */
    @Test
    void setBodyContentShouldReadTheOriginalBody() throws EndOfStreamException, IOException {
        AbstractBody originalBody = readMessageAndGetBody();
        request.setBodyContent("ABC".getBytes(UTF_8));
        assertTrue(originalBody.isRead()); // Assert that the original body is read
        assertEquals(0, inPost.available()); // Check that all bytes are read from the stream
    }

    @Test
    void connectUsesAuthorityForm() throws URISyntaxException {
        assertEquals("CONNECT example.com:443 HTTP/1.1" + CRLF, connect("https://example.com:443").build().getStartLine());
    }

    @Test
    void isXML() throws URISyntaxException {
        assertTrue(post("/foo").contentType(TEXT_XML).build().isXML());
        assertTrue(post("/foo").contentType("text/xml; charset=utf-8").build().isXML());
        assertTrue(post("/foo").header("Content-Type", "text/xml; charset=utf-8").build().isXML());
    }

    @Test
    void isEncoded() throws URISyntaxException {
        assertFalse(post("/foo").contentType(TEXT_XML).build().isEncoded());
        assertTrue(post("/foo").header("Content-Encoding", "gzip").build().isEncoded());
        // Not one of the codecs MessageUtil can decode, but still not plain bytes.
        assertTrue(post("/foo").header("Content-Encoding", "zstd").build().isEncoded());
        assertTrue(post("/foo").contentType("multipart/related; boundary=b").build().isEncoded());
    }

    /**
     * Baseline of the current start-line parsing, including its quirks listed in #3378: anything
     * that is not {@code <method> <uri> HTTP/<version>} falls back to STOMP, and an empty line
     * followed by the end of the stream reads as the end of a keep-alive connection.
     */
    @Nested
    class ParseStartLine {

        @Test
        void originForm() throws IOException {
            assertStartLine("GET /foo HTTP/1.1", "GET", "/foo", "1.1");
        }

        @Test
        void queryIsPartOfUri() throws IOException {
            assertStartLine("GET /foo?a=1&b=%20 HTTP/1.1", "GET", "/foo?a=1&b=%20", "1.1");
        }

        @Test
        void absoluteForm() throws IOException {
            assertStartLine("GET http://example.com:8080/foo HTTP/1.1", "GET", "http://example.com:8080/foo", "1.1");
        }

        @Test
        void authorityForm() throws IOException {
            assertStartLine("CONNECT example.com:443 HTTP/1.1", "CONNECT", "example.com:443", "1.1");
        }

        @Test
        void asteriskForm() throws IOException {
            assertStartLine("OPTIONS * HTTP/1.1", "OPTIONS", "*", "1.1");
        }

        @Test
        void http10() throws IOException {
            assertStartLine("POST /foo HTTP/1.0", "POST", "/foo", "1.0");
        }

        @Test
        void extensionMethod() throws IOException {
            assertStartLine("QUERY /foo HTTP/1.1", "QUERY", "/foo", "1.1");
        }

        @Test
        void methodCaseIsKept() throws IOException {
            assertStartLine("get /foo HTTP/1.1", "get", "/foo", "1.1");
        }

        /**
         * RFC 9110 2.5: a higher minor version of a supported major version is accepted.
         */
        @Test
        void higherMinorVersion() throws IOException {
            assertStartLine("GET /foo HTTP/1.2", "GET", "/foo", "1.2");
        }

        /**
         * RFC 9112 3: request-line = method SP request-target SP HTTP-version, the request-target contains no
         * whitespace, and RFC 9112 2.3: HTTP-version = HTTP-name "/" DIGIT "." DIGIT.
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "GET /foo HTTP/abc",
                "GET /foo HTTP/1",
                "GET /foo HTTP/1.",
                "GET /foo HTTP/1.10",
                "GET /foo HTTP/11.1",
                "GET /foo HTTP/1.a",
                "GET /foo HTTP/1.1 ",
                "GET /foo HTTP/1.1\t",
                "GET /foo HTTP/1.1 HTTP/2",
                "GET /foo http/1.1",
                "GET /foo HTTPS/1.1",
                "GET /foo HTTP/",
                "GET /foo",
                "GET",
                "GET /a b HTTP/1.1",
                "GET /a\tb HTTP/1.1",
                "GET  /foo HTTP/1.1",
                "GET /foo  HTTP/1.1",
                "X GET /foo HTTP/1.1",
                " GET /foo HTTP/1.1",
                "GET\t/foo HTTP/1.1",
                "GET /foo\tHTTP/1.1",
                "GET  HTTP/1.1",
                "/foo HTTP/1.1",
                "SEND",
                "connect",
                "CONNECT ",
        })
        void invalidLineIsRejected(String line) {
            assertRejected(line);
        }

        /**
         * RFC 9110 9.1: method = token. A method that is not a token makes the request line invalid (400); whether a
         * valid token is a supported method is decided later by the MethodValidator (501).
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "G@T /foo HTTP/1.1",
                "G(T) /foo HTTP/1.1",
                "\"GET\" /foo HTTP/1.1",
                "GÄT /foo HTTP/1.1",
                "G\u0001T /foo HTTP/1.1",
        })
        void methodThatIsNotATokenIsRejected(String line) {
            assertRejected(line);
        }

        @Test
        void extensionMethodTokenIsAccepted() throws IOException {
            assertStartLine("M-SEARCH.v1!~ /foo HTTP/1.1", "M-SEARCH.v1!~", "/foo", "1.1");
        }

        /**
         * RFC 9110 15.6.6: 505 for a major version the server does not support. HTTP/2 is negotiated with TLS
         * (ALPN) and never reaches parseStartLine; "PRI * HTTP/2.0" is the cleartext HTTP/2 connection preface.
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "GET /foo HTTP/2.0",
                "GET /foo HTTP/3.0",
                "GET /foo HTTP/0.9",
                "PRI * HTTP/2.0",
        })
        void unsupportedMajorVersionIsRejected(String line) {
            assertThrowsExactly(UnsupportedHttpVersionException.class, () -> parse((line + "\r\n").getBytes(UTF_8)));
        }

        @Test
        void bytesAreReadAsLatin1() throws IOException {
            Request req = parse("GET /ä HTTP/1.1\r\n".getBytes(UTF_8));
            assertEquals(new String("/ä".getBytes(UTF_8), ISO_8859_1), req.getUri());
        }

        @Test
        void lfLineEnding() throws IOException {
            Request req = parse("GET /foo HTTP/1.1\nHost: example.com\n".getBytes(UTF_8));
            assertEquals("/foo", req.getUri());
            assertEquals("1.1", req.getVersion());
        }

        @Test
        void consumesOnlyTheStartLine() throws IOException {
            InputStream in = new ByteArrayInputStream("GET /foo HTTP/1.1\r\nHost: example.com\r\n".getBytes(UTF_8));
            new Request().parseStartLine(in);
            assertEquals("Host: example.com\r\n", new String(in.readAllBytes(), UTF_8));
        }

        @Test
        void longUri() throws IOException {
            String uri = "/" + "a".repeat(8000);
            assertStartLine("GET " + uri + " HTTP/1.1", "GET", uri, "1.1");
        }

        @Test
        void manySpacesWithoutVersionDoNotBacktrack() {
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> assertRejected("a ".repeat(4000)));
        }

        @Test
        void manySpacesWithEmptyVersionDoNotBacktrack() {
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> assertRejected("a ".repeat(3990) + "HTTP/"));
        }

        /**
         * Byte 0x85 is NEL, a line terminator for regex. The former regex parser stopped there and dropped or misread
         * the parts around it.
         */
        @Test
        void nextLineInVersionIsRejected() {
            assertRejected("GET / HTTP/1.\u00851");
        }

        @Test
        void nextLineAfterVersionIsRejected() {
            assertRejected("GET / HTTP/1.0\u0085");
        }

        @Test
        void nextLineInUriIsRejected() {
            assertRejected("GET /a\u0085b HTTP/1.1");
        }

        @Test
        void nextLineInMethodIsRejected() {
            assertRejected("X\u0085GET / HTTP/1.1");
        }

        @Test
        void lineTooLong() {
            assertThrows(LineTooLongException.class, () -> parse(("GET /" + "a".repeat(9000) + " HTTP/1.1\r\n").getBytes(UTF_8)));
        }

        /**
         * A first line of CONNECT or STOMP opens a STOMP session (StompUtil.isSTOMPConnectFrame). Any other line
         * that is not a request line is rejected.
         */
        @ParameterizedTest
        @ValueSource(strings = {"CONNECT", "STOMP"})
        void stompConnectFrame(String command) throws IOException {
            assertStartLine(command, command, "", "STOMP");
        }

        /**
         * RFC 9112 2.2: a server should ignore at least one empty line received before the request line.
         */
        @Nested
        class LeadingEmptyLines {

            private static final String REQUEST_LINE = "GET /foo HTTP/1.1\r\n";

            @Test
            void emptyLineIsIgnored() throws IOException {
                assertParsedAsGetFoo(parse(("\r\n" + REQUEST_LINE).getBytes(UTF_8)));
            }

            @Test
            void bareLfIsIgnored() throws IOException {
                assertParsedAsGetFoo(parse(("\n" + REQUEST_LINE).getBytes(UTF_8)));
            }

            @Test
            void tenEmptyLinesAreIgnored() throws IOException {
                assertParsedAsGetFoo(parse(("\r\n".repeat(10) + REQUEST_LINE).getBytes(UTF_8)));
            }

            @Test
            void moreThanTenEmptyLinesEndTheConnection() {
                assertThrows(NoMoreRequestsException.class, () -> parse(("\r\n".repeat(11) + REQUEST_LINE).getBytes(UTF_8)));
            }

            @Test
            void consumesOnlyTheEmptyLinesAndTheStartLine() throws IOException {
                final var in = new ByteArrayInputStream(("\r\n\r\n" + REQUEST_LINE + "Host: example.com\r\n").getBytes(UTF_8));
                new Request().parseStartLine(in);
                assertEquals("Host: example.com\r\n", new String(in.readAllBytes(), UTF_8));
            }

            private static void assertParsedAsGetFoo(Request req) {
                assertEquals("GET", req.getMethod());
                assertEquals("/foo", req.getUri());
                assertEquals("1.1", req.getVersion());
            }
        }

        @Nested
        class EndOfStream {

            @Test
            void emptyStream() {
                assertThrows(NoMoreRequestsException.class, () -> parse(new byte[0]));
            }

            @Test
            void emptyLine() {
                assertThrows(NoMoreRequestsException.class, () -> parse("\r\n".getBytes(UTF_8)));
            }

            @Test
            void eofInsideLine() {
                EOFWhileReadingFirstLineException e = assertThrows(EOFWhileReadingFirstLineException.class,
                        () -> parse("GET /foo HT".getBytes(UTF_8)));
                assertEquals("GET /foo HT", e.getLineSoFar());
            }
        }

        private static void assertStartLine(String startLine, String method, String uri, String version) throws IOException {
            Request req = parse((startLine + "\r\n").getBytes(UTF_8));
            assertEquals(method, req.getMethod());
            assertEquals(uri, req.getUri());
            assertEquals(version, req.getVersion());
        }

        private static void assertRejected(String startLine) {
            assertThrowsExactly(MalformedHeaderException.class, () -> parse((startLine + "\r\n").getBytes(ISO_8859_1)));
        }

        private static Request parse(byte[] startLine) throws IOException {
            Request req = new Request();
            req.parseStartLine(new ByteArrayInputStream(startLine));
            return req;
        }
    }

    @Nested
    class ReadSTOMP {

        @Test
        void anyCommandIsAccepted() throws Exception {
            final var in = new ByteArrayInputStream("SEND\ndestination:/a\n\nhello".getBytes(UTF_8));
            final var req = new Request();
            req.readSTOMP(in);
            assertEquals("SEND", req.getMethod());
            assertEquals("", req.getUri());
            assertEquals("STOMP", req.getVersion());
            assertEquals("/a", req.getHeader().getFirstValue("destination"));
            assertEquals("hello", new String(in.readAllBytes(), UTF_8));
        }

        /**
         * The header field limit is an HTTP/1 limit, not a STOMP one.
         */
        @Test
        void moreHeadersThanTheHttpFieldLimitAreRead() throws Exception {
            final var fieldCount = Header.MAX_HEADER_FIELDS + 1;
            final var frame = new StringBuilder("SEND\n");
            for (var i = 0; i < fieldCount; i++)
                frame.append("x-%d:%d\n".formatted(i, i));
            frame.append('\n');
            final var req = new Request();
            req.readSTOMP(new ByteArrayInputStream(frame.toString().getBytes(UTF_8)));
            assertEquals(fieldCount, req.getHeader().getAllHeaderFields().length);
        }

        @Test
        void emptyCommandIsRejected() {
            assertThrows(IOException.class, () -> new Request().readSTOMP(new ByteArrayInputStream("\ndestination:/a\n\n".getBytes(UTF_8))));
        }
    }

    @Nested
    class Http10 {

        @Test
        void noBody() throws Exception {
            request.read(inHttp10NoBody, true);

            // We do not know if there is a body or not. Therefore prepare just in case
            assertInstanceOf(Body.class, request.getBody());
            assertEquals(0, request.getBody().getLength());
        }

        @Test
        void body() throws Exception {
            request.read(inHttp10Body,true);
            assertInstanceOf(Body.class, request.getBody());
            assertEquals(3, request.getBody().getLength());
            assertEquals("Foo", request.getBodyAsStringDecoded());
        }

    }

    private AbstractBody readMessageAndGetBody() throws IOException, EndOfStreamException {
        request.read(inPost, true);
        assertFalse(request.getBody().isRead());
        return request.getBody();
    }

    public Request create(String method, String uri, String protocol, Header header, InputStream in) throws IOException {
        var r = new Request();
        r.setMethod(method);
        r.setUri(uri);
        if (!protocol.startsWith("HTTP/"))
            throw new RuntimeException("Unknown protocol '" + protocol + "'");
        r.version = protocol.substring(5);
        r.header = header;

        r.createBody(in);
        return r;
    }

    private void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignore) {
            }
        }
    }

    /**
     * RFC 9112, section 3.2: a server answers 400 to an HTTP/1.1 request without Host, and to any request with more
     * than one Host line or a Host that is not <code>uri-host [ ":" port ]</code>.
     */
    @Nested
    class RejectInvalidHost {

        @Test
        void validHost() throws Exception {
            assertDoesNotThrow(readRequest("GET / HTTP/1.1\nHost: localhost:2000\n\n")::rejectInvalidHost);
        }

        @Test
        void invalidHost() throws Exception {
            final var request = readRequest("GET / HTTP/1.1\nHost: user@example.com\n\n");
            assertThrowsExactly(InvalidHostException.class, request::rejectInvalidHost);
        }

        @Test
        void malformedPercentEncoding() throws Exception {
            final var request = readRequest("GET / HTTP/1.1\nHost: a%GG.example\n\n");
            assertThrowsExactly(InvalidHostException.class, request::rejectInvalidHost);
        }

        @Test
        void severalHostLines() throws Exception {
            final var request = readRequest("GET / HTTP/1.1\nHost: a.example\nHost: b.example\n\n");
            assertThrowsExactly(InvalidHostException.class, request::rejectInvalidHost);
        }

        @Test
        void severalHostLinesInHttp10() throws Exception {
            final var request = readRequest("GET / HTTP/1.0\nHost: a.example\nHost: b.example\n\n");
            assertThrowsExactly(InvalidHostException.class, request::rejectInvalidHost);
        }

        @Test
        void http11WithoutHost() throws Exception {
            final var request = readRequest("GET / HTTP/1.1\nAccept: */*\n\n");
            assertThrowsExactly(InvalidHostException.class, request::rejectInvalidHost);
        }

        /**
         * RFC 9110, section 6.2: a later minor version is handled like the highest one Membrane implements, 1.1.
         */
        @Test
        void laterHttp1MinorVersionWithoutHost() throws Exception {
            final var request = readRequest("GET / HTTP/1.2\nAccept: */*\n\n");
            assertThrowsExactly(InvalidHostException.class, request::rejectInvalidHost);
        }

        @Test
        void http10WithoutHost() throws Exception {
            assertDoesNotThrow(readRequest("GET / HTTP/1.0\nAccept: */*\n\n")::rejectInvalidHost);
        }
    }

    @Nested
    class RoutingPath {

        @Test
        void removesPathParametersAndMergesSlashes() {
            assertEquals("/api/admin?x=//y;z", routingPathOf("//api;jsessionid=1//admin?x=//y;z"));
        }

        @Test
        void keepsPlainPath() {
            assertEquals("/api/admin?x=1", routingPathOf("/api/admin?x=1"));
        }

        @Test
        void keepsOtherFormsThanOriginForm() {
            assertEquals("http://example.com//a;b", routingPathOf("http://example.com//a;b"));
            assertEquals("example.com:443", routingPathOf("example.com:443"));
            assertEquals("*", routingPathOf("*"));
        }

        @Test
        void followsChangedUri() {
            final var req = new Request();
            req.setUri("/a;x/b");
            assertEquals("/a/b", req.getRoutingPath());
            req.setUri("/c//d");
            assertEquals("/c/d", req.getRoutingPath());
        }

        @Test
        void isComputedOncePerUri() {
            final var req = new Request();
            req.setUri("/a;x/b");
            assertSame(req.getRoutingPath(), req.getRoutingPath());
        }

        @Test
        void followsParsedStartLine() throws IOException {
            final var req = new Request();
            req.parseStartLine(new ByteArrayInputStream("GET /a;x//b HTTP/1.1\r\n".getBytes(ISO_8859_1)));
            assertEquals("/a/b", req.getRoutingPath());
            assertEquals("/a;x//b", req.getUri());
        }

        private static String routingPathOf(String uri) {
            final var req = new Request();
            req.setUri(uri);
            return req.getRoutingPath();
        }
    }

    /**
     * Auth schemes are case-insensitive (RFC 9110 §11.1), and any <code>Authorization</code> line may carry one.
     */
    @Nested
    class BindTargetConnectionToIncoming {

        @ParameterizedTest
        @ValueSource(strings = {"NTLM TlRMTVNTUAAB", "ntlm TlRMTVNTUAAB", "Negotiate YIIB", "NEGOTIATE YIIB", "  Ntlm TlRMTVNTUAAB"})
        void connectionAuthenticationSchemes(String authorization) throws Exception {
            assertTrue(Request.get("/foo").header("Authorization", authorization).build().isBindTargetConnectionToIncoming());
        }

        @Test
        void schemeOnALaterLine() throws Exception {
            assertTrue(Request.get("/foo")
                    .header("Authorization", "Basic dXNlcjpwYXNz")
                    .header("Authorization", "ntlm TlRMTVNTUAAB")
                    .build().isBindTargetConnectionToIncoming());
        }

        @ParameterizedTest
        @ValueSource(strings = {"Basic dXNlcjpwYXNz", "Bearer abc", "NTLMx abc", "Negotiated abc"})
        void otherSchemes(String authorization) throws Exception {
            assertFalse(Request.get("/foo").header("Authorization", authorization).build().isBindTargetConnectionToIncoming());
        }

        @Test
        void noAuthorization() throws Exception {
            assertFalse(Request.get("/foo").build().isBindTargetConnectionToIncoming());
        }
    }
}
