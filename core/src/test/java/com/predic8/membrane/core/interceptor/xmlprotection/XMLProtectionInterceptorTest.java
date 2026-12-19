/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.xmlprotection;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.DecodingException;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.interceptor.protection.AbstractBodyProtectionInterceptor.OtherContentTypes;
import com.predic8.membrane.core.router.DefaultRouter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.GZIPOutputStream;

import static com.predic8.membrane.core.http.Header.CONTENT_TYPE;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_XML;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.protection.AbstractBodyProtectionInterceptor.OtherContentTypes.SKIP;
import static com.predic8.membrane.core.interceptor.xmlprotection.XMLProtectionInterceptor.X_PROTECTION;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Does not test that a rewritten part cannot smuggle the message's own MIME boundary past the
 * rebuild - that defense lives in {@link com.predic8.membrane.core.multipart.PartRewriter} and is
 * exercised directly, byte for byte, by
 * {@link com.predic8.membrane.core.multipart.PartRewriterTest#aReplacementCarryingTheBoundaryIsRejected()}.
 * An end-to-end version of that test used to live here, built by having {@link XMLProtector} strip a
 * DTD from a part whose element text held the boundary as {@code &#xD;&#xA;} character references,
 * expecting the rewrite to re-serialise them as a literal {@code CRLF--boundary}. Whether that
 * happens depends on which {@code javax.xml.stream.XMLOutputFactory} wins
 * {@code XMLOutputFactory.newInstance()}'s classpath-based provider lookup: the JDK's built-in writer
 * emits the raw bytes, but Woodstox - pulled onto this module's test classpath transitively via
 * {@code org.apache.cxf:cxf-core:test} - always re-escapes a bare {@code \r} back into a character
 * reference, in element text, in attribute values, and left untouched inside CDATA. That made the
 * "attack" inert before it ever reached {@link com.predic8.membrane.core.multipart.PartRewriter},
 * regardless of which StAX provider is on the classpath, so it belongs at that layer.
 */
class XMLProtectionInterceptorTest {

    /**
     * Configuration is read in {@link XMLProtectionInterceptor#init()}, so every test builds and
     * initialises its own interceptor instead of reconfiguring a shared one.
     */
    private static XMLProtectionInterceptor interceptor(Consumer<XMLProtectionInterceptor> configuration) {
        XMLProtectionInterceptor interceptor = new XMLProtectionInterceptor();
        configuration.accept(interceptor);
        interceptor.init(new DefaultRouter());
        return interceptor;
    }

    private static XMLProtectionInterceptor interceptor() {
        return interceptor(i -> {
        });
    }

    private static Exchange xml(String body) throws Exception {
        return post("/").contentType(APPLICATION_XML).body(body).buildExchange();
    }

    private static Exchange xmlFrom(String resource) throws Exception {
        try (var is = XMLProtectionInterceptorTest.class.getResourceAsStream(resource)) {
            assertNotNull(is, "Test resource not found: " + resource);
            return post("/").contentType(APPLICATION_XML).body(is.readAllBytes()).buildExchange();
        }
    }

    private static String bodyOf(Exchange exc) {
        return exc.getResponse().getBodyAsStringDecoded();
    }

    @Test
    void wellformedXmlPasses() throws Exception {
        Exchange exc = xmlFrom("/customer.xml");
        assertEquals(CONTINUE, interceptor().handleRequest(exc));
    }

    @Test
    void emptyBodyIsNotScanned() throws Exception {
        Exchange exc = post("/").contentType(APPLICATION_XML).body("").buildExchange();
        assertEquals(CONTINUE, interceptor().handleRequest(exc));
    }

    @Test
    @DisplayName("A Content-Type other than XML is discarded")
    void nonXmlContentTypeIsDiscarded() throws Exception {
        Exchange exc = post("/").contentType(APPLICATION_JSON).body("{\"a\": 1}").buildExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(415, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("is not XML"));
    }

    @Test
    @DisplayName("Malformed XML is a policy violation, reported with the parser's reason")
    void notWellformedIsRejected() throws Exception {
        Exchange exc = xmlFrom("/xml/not-wellformed.xml");

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("Not well-formed XML"));
    }

    @Test
    @DisplayName("A malformed XML declaration hit while probing the encoding is a policy violation naming the encoding, not a server error")
    void malformedXmlDeclarationIsRejected() throws Exception {
        Exchange exc = post("/")
                .contentType(APPLICATION_XML) // no charset - forces the encoding probe to run
                .body("<?xml version=\"1.0\" encoding=\"not-a-real-charset\"?><foo/>")
                .buildExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("invalid or unsupported encoding"), bodyOf(exc));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-real-charset", "bad name"})
    void unsupportedCharsetInContentTypeIsRejected(String charset) throws Exception {
        final var exc = post("/")
                .contentType("application/xml; charset=\"%s\"".formatted(charset))
                .body("<foo/>")
                .buildExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("Unsupported charset"), bodyOf(exc));
    }

    /**
     * A body that cannot be read is not this plugin's to answer for, so the exception travels on
     * rather than becoming an XML verdict. Who it is reported to, and as what, is decided centrally
     * by {@link com.predic8.membrane.core.exceptions.BodyFailureProblems#bodyFailure} and covered
     * end-to-end - through a router, which this test does not have - in
     * {@code RequestBodyDecodingTest}.
     */
    @Test
    @DisplayName("A body that cannot even be decoded is not answered as a policy violation")
    void undecodableBodyEscapesInsteadOfBecomingAnXmlVerdict() throws Exception {
        Exchange exc = post("/")
                .contentType(APPLICATION_XML)
                .body("<foo/>") // announced as gzip below, but is not
                .header("Content-Encoding", "gzip") // after body(), which clears Content-Encoding
                .buildExchange();

        DecodingException decoding = decodingFailureOf(exc);
        assertEquals("gzip", decoding.getContentEncoding());
        assertTrue(decoding.getMessage().contains("GZIP"), decoding.getMessage());
    }

    /**
     * The other half of {@link #undecodableBodyEscapesInsteadOfBecomingAnXmlVerdict}: a body whose
     * gzip header is valid but whose compressed data stops short fails on a read from the decoder
     * rather than when the decoder is built. Both are the same kind of failure and must travel the
     * same way, so that where the stream happens to break does not decide the answer.
     */
    @Test
    @DisplayName("A gzip body that fails mid-stream escapes too, not as a policy violation")
    void truncatedGzipBodyEscapesInsteadOfBecomingAnXmlVerdict() throws Exception {
        Exchange exc = post("/")
                // Charset given explicitly: without it the encoding probe reads the body first, and
                // this test is about the failure surfacing from the scan.
                .contentType("application/xml; charset=UTF-8")
                .body(truncatedGzip("<foo/>"))
                .header("Content-Encoding", "gzip") // after body(), which clears Content-Encoding
                .buildExchange();

        assertEquals("gzip", decodingFailureOf(exc).getContentEncoding());
    }

    /**
     * Asserts that inspecting the body raises a decoding failure instead of setting a response, and
     * hands back the cause so the test can check what it says. A response left on the exchange would
     * mean the plugin answered a transport failure as an XML one.
     */
    private static DecodingException decodingFailureOf(Exchange exc) {
        ReadingBodyException failure = assertThrows(ReadingBodyException.class,
                () -> interceptor().handleRequest(exc));
        assertNull(exc.getResponse());
        return assertInstanceOf(DecodingException.class, failure.getCause());
    }

    /**
     * Keeps the 10-byte gzip header - all {@code GZIPInputStream}'s constructor validates - plus two
     * bytes of compressed data, so decoding starts and only the first read runs out of input.
     */
    private static byte[] truncatedGzip(String document) throws IOException {
        var compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) {
            gzip.write(document.getBytes(UTF_8));
        }
        return Arrays.copyOf(compressed.toByteArray(), 12);
    }

    @Test
    void removesDTD() throws Exception {
        Exchange exc = xml("""
                <?xml  version="1.0" encoding="ISO-8859-1"?>
                <!DOCTYPE foo [
                     <!ELEMENT foo ANY >
                   ]>
                <foo/>
                """);

        assertEquals(CONTINUE, interceptor().handleRequest(exc));

        // Should still contain the XML, but not the DTD
        assertTrue(exc.getRequest().getBodyAsStringDecoded().contains("<foo"));
        assertFalse(exc.getRequest().getBodyAsStringDecoded().contains("DOCTYPE"));
    }

    @Test
    @DisplayName("Removing a DTD does not force UTF-8 decoding over the document's own declared encoding")
    void removesDTDPreservesDeclaredNonUtf8Encoding() throws Exception {
        String body = """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <!DOCTYPE foo [
                     <!ELEMENT foo ANY >
                   ]>
                <foo>café</foo>
                """;
        // No charset in Content-Type - the request declares its encoding only via the XML declaration
        Exchange exc = post("/").contentType(APPLICATION_XML).body(body.getBytes(ISO_8859_1)).buildExchange();

        assertEquals(CONTINUE, interceptor().handleRequest(exc));

        String result = new String(exc.getRequest().getBodyAsStreamDecoded().readAllBytes(), ISO_8859_1);
        assertTrue(result.contains("café"), result);
        assertFalse(result.contains("DOCTYPE"), result);
    }

    @Test
    @DisplayName("A rewritten document's XML declaration matches the charset it was actually written in, not the one the document declared")
    void rewrittenDeclarationMatchesActualCharsetNotDeclaredOne() throws Exception {
        // The HTTP charset (UTF-8) takes precedence over the document's own declared encoding
        // (ISO-8859-1) per resolveCharset() - the bytes below are UTF-8 despite what the declaration says.
        String body = """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <!DOCTYPE foo [
                     <!ELEMENT foo ANY >
                   ]>
                <foo>café</foo>
                """;
        Exchange exc = post("/")
                .contentType("application/xml; charset=UTF-8")
                .body(body.getBytes(UTF_8))
                .buildExchange();

        assertEquals(CONTINUE, interceptor().handleRequest(exc));

        String result = new String(exc.getRequest().getBodyAsStreamDecoded().readAllBytes(), UTF_8);
        assertTrue(result.contains("café"), result);
        assertTrue(result.matches("(?s).*encoding=['\"]UTF-8['\"].*"), result);
        assertFalse(result.contains("ISO-8859-1"), result);
    }

    @Test
    @DisplayName("A document nothing was removed from is forwarded byte for byte")
    void acceptedDocumentIsNotRewritten() throws Exception {
        // Single quotes and the spacing survive only if the body is passed through rather than
        // re-serialised by the XMLEventWriter
        String body = "<?xml version='1.0'?><foo a='1'  b='2'><bar/></foo>";
        Exchange exc = xml(body);

        assertEquals(CONTINUE, interceptor().handleRequest(exc));
        assertEquals(body, exc.getRequest().getBodyAsStringDecoded());
    }

    @Test
    void keepsDTDWhenRemovalIsSwitchedOff() throws Exception {
        Exchange exc = xml("""
                <?xml version="1.0"?>
                <!DOCTYPE foo [
                     <!ELEMENT foo ANY >
                   ]>
                <foo/>
                """);

        assertEquals(CONTINUE, interceptor(i -> i.setRemoveDTD(false)).handleRequest(exc));
        assertTrue(exc.getRequest().getBodyAsStringDecoded().contains("DOCTYPE"));
    }

    @Test
    @DisplayName("An external entity is a security violation, not a gateway error - even while DTDs are being removed")
    void externalEntityIsRejected() throws Exception {
        Exchange exc = xmlFrom("/xml/entity-external.xml");

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("External entity"));
    }

    @Test
    @DisplayName("An internal entity is a security violation, even while DTDs are being removed")
    void internalEntityIsRejected() throws Exception {
        final var exc = xml("""
                <?xml version="1.0"?>
                <!DOCTYPE foo [
                     <!ENTITY e "expanded">
                   ]>
                <foo a="&e;"/>
                """);

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("Entity declaration"));
    }

    @Test
    void tooLongElementNameIsRejected() throws Exception {
        Exchange exc = xmlFrom("/xml/long-element-name.xml");

        assertEquals(ABORT, interceptor(i -> i.setMaxElementNameLength(100)).handleRequest(exc));
        assertRejectedByPolicy(exc);
    }

    @Test
    void tooLongAttributeNameIsRejected() throws Exception {
        Exchange exc = xml("<foo %s=\"1\"/>".formatted("a".repeat(200)));

        assertEquals(ABORT, interceptor(i -> i.setMaxAttributeNameLength(100)).handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("Attribute name of 200 characters"));
    }

    @Test
    void attributeCountAtLimitPasses() throws Exception {
        Exchange exc = xml("""
                <foo a="1" b="2" c="3" d="to much"/>""");

        assertEquals(CONTINUE, interceptor(i -> i.setMaxAttributeCount(4)).handleRequest(exc));
    }

    @Test
    void tooManyAttributesIsRejected() throws Exception {
        Exchange exc = xml("""
                <foo a="1" b="2" c="3" d="to much"/>""");

        assertEquals(ABORT, interceptor(i -> i.setMaxAttributeCount(3)).handleRequest(exc));
        assertRejectedByPolicy(exc);
    }

    @Test
    void nestingAtLimitPasses() throws Exception {
        assertEquals(CONTINUE, interceptor(i -> i.setMaxDepth(4)).handleRequest(xml(nested(4))));
    }

    @Test
    void tooDeeplyNestedIsRejected() throws Exception {
        Exchange exc = xml(nested(4));

        assertEquals(ABORT, interceptor(i -> i.setMaxDepth(3)).handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("nesting depth"));
    }

    @Test
    void unlimitedDepthDisablesCheck() throws Exception {
        assertEquals(CONTINUE, interceptor(i -> i.setMaxDepth(-1)).handleRequest(xml(nested(500))));
    }

    // --- Multipart / attachments -------------------------------------------------------------

    @Test
    void xmlPartOfMultipartIsInspected() throws Exception {
        Exchange exc = multipartExchange(part("data", APPLICATION_XML, "<averylongelementname/>"));

        assertEquals(ABORT, interceptor(i -> i.setMaxElementNameLength(5)).handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("Element name"), bodyOf(exc));
        assertTrue(bodyOf(exc).contains("data"), "should name the offending part: " + bodyOf(exc));
    }

    @Test
    void benignMultipartPasses() throws Exception {
        Exchange exc = multipartExchange(part("data", APPLICATION_XML, "<foo/>"));

        assertEquals(CONTINUE, interceptor().handleRequest(exc));
        assertNull(exc.getResponse());
    }

    @Test
    void everyXmlPartIsInspected() throws Exception {
        Exchange exc = multipartExchange(
                part("first", APPLICATION_XML, "<foo/>"),
                part("second", APPLICATION_XML, "<averylongelementname/>"));

        assertEquals(ABORT, interceptor(i -> i.setMaxElementNameLength(5)).handleRequest(exc));
        assertTrue(bodyOf(exc).contains("second"), bodyOf(exc));
    }

    @Test
    void nonXmlPartIsRejectedByDefault() throws Exception {
        Exchange exc = multipartExchange(part("logo", "image/png", "PNG"));

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(415, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("is not XML"), bodyOf(exc));
        assertTrue(bodyOf(exc).contains("logo"), "should name the offending part: " + bodyOf(exc));
    }

    @Test
    void nonXmlPartIsSkippedWhenConfigured() throws Exception {
        Exchange exc = multipartExchange(
                part("logo", "image/png", "PNG"),
                part("data", APPLICATION_XML, "<foo/>"));

        assertEquals(CONTINUE, interceptor(i -> i.setOtherContentTypes(SKIP)).handleRequest(exc));
        assertNull(exc.getResponse());
    }

    /**
     * Recipients may disagree on which Content-Type line counts, so neither is trusted, whatever
     * otherContentTypes says. Identical lines are no exception.
     */
    @ParameterizedTest
    @EnumSource(OtherContentTypes.class)
    void bodyWithSeveralContentTypesIsRejected(OtherContentTypes otherContentTypes) throws Exception {
        final var exc = post("/").contentType(APPLICATION_XML).body("<foo/>").buildExchange();
        exc.getRequest().getHeader().add(CONTENT_TYPE, APPLICATION_XML);

        assertEquals(ABORT, interceptor(i -> i.setOtherContentTypes(otherContentTypes)).handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    /**
     * Nobody can tell the type of such content, so it is rejected, whatever otherContentTypes says.
     */
    @ParameterizedTest
    @ValueSource(strings = {"image/png,application/xml", "image/png; charset=utf-8,application/xml"})
    void bodyWithUnparsableContentTypeIsRejectedWhenSkipping(String contentType) throws Exception {
        final var exc = post("/").contentType(contentType).body("<foo/>").buildExchange();

        assertEquals(ABORT, interceptor(i -> i.setOtherContentTypes(SKIP)).handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    @Test
    void bodyWithUnparsableContentTypeIsRejectedAsClientError() throws Exception {
        final var exc = post("/").contentType("application/xml; charset=utf-8; a=b/c").body("<foo/>").buildExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"image/png,application/xml", "image/png; charset=utf-8,application/xml"})
    void partWithUnparsableContentTypeIsRejectedWhenSkipping(String contentType) throws Exception {
        final var exc = multipartExchange(part("data", contentType, "<foo/>"));

        assertEquals(ABORT, interceptor(i -> i.setOtherContentTypes(SKIP)).handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    @ParameterizedTest
    @EnumSource(OtherContentTypes.class)
    void partWithSeveralContentTypesIsRejected(OtherContentTypes otherContentTypes) throws Exception {
        final var exc = multipartExchange(partWithContentTypes("data", List.of(APPLICATION_XML, APPLICATION_XML), "<foo/>"));

        assertEquals(ABORT, interceptor(i -> i.setOtherContentTypes(otherContentTypes)).handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    /**
     * Jakarta Activation accepts the empty parameter name, Jakarta Mail does not and so reads no charset,
     * while other parsers may decode the body with the declared one.
     */
    @Test
    void xmlBodyWithCharsetAndBrokenParametersIsRejected() throws Exception {
        final var exc = post("/").contentType("application/xml; charset=ISO-8859-1; =b").body(DTD_DOCUMENT).buildExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    /**
     * SOAP 1.2 with an unquoted action: the parameters don't parse, but the type is XML.
     */
    @Test
    void xmlBodyWithBrokenParametersIsInspected() throws Exception {
        final var exc = post("/").contentType("application/soap+xml; action=http://x/y").body(DTD_DOCUMENT).buildExchange();

        assertEquals(CONTINUE, interceptor().handleRequest(exc));
        assertFalse(exc.getRequest().getBodyAsStringDecoded().contains("DOCTYPE"));
    }

    /**
     * SOAP 1.2 with an unquoted action: the parameters don't parse, but the type is XML.
     */
    @Test
    void xmlPartWithBrokenParametersIsInspected() throws Exception {
        final var exc = multipartExchange(part("soap", "application/soap+xml; action=http://x/y", DTD_DOCUMENT));

        assertEquals(CONTINUE, interceptor().handleRequest(exc));
        assertFalse(exc.getRequest().getBodyAsStringDecoded().contains("DOCTYPE"));
    }

    /**
     * Other parsers may skip the broken parameters and decode the part with the declared charset, as
     * Spring's does for <code>application/xml;;charset=ISO-8859-1</code>. The type and subtype alone carry
     * no charset, so the charset is ambiguous.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application/xml;;charset=ISO-8859-1", "application/xml; charset=ISO-8859-1; action=http://x/y"})
    void xmlPartWithCharsetAndBrokenParametersIsRejected(String contentType) throws Exception {
        final var exc = multipartExchange(part("soap", contentType, DTD_DOCUMENT));

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    /**
     * A recipient that ignores quotes reads the charset that this plugin takes for part of a quoted value.
     */
    @Test
    void xmlPartWithUnterminatedQuoteIsRejected() throws Exception {
        final var exc = multipartExchange(part("soap", "application/xml; a=\"x; charset=ISO-8859-1", DTD_DOCUMENT));

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    /**
     * A recipient that keeps the first charset decodes the body differently from this plugin, which
     * keeps the last.
     */
    @Test
    void bodyWithConflictingCharsetsIsRejected() throws Exception {
        final var exc = post("/")
                .contentType("application/xml; charset=utf-8; charset=iso-8859-1")
                .body("<foo/>")
                .buildExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    /**
     * A recipient that keeps the first boundary splits the body into other parts than this plugin,
     * which keeps the last, and would receive a part that was never inspected.
     */
    @ParameterizedTest
    @EnumSource(OtherContentTypes.class)
    void multipartWithConflictingBoundariesIsRejected(OtherContentTypes otherContentTypes) throws Exception {
        final var exc = multipartExchange(part("soap", APPLICATION_XML, DTD_DOCUMENT));
        exc.getRequest().getHeader().setContentType("multipart/form-data; boundary=other; boundary=" + BOUNDARY);

        assertEquals(ABORT, interceptor(i -> i.setOtherContentTypes(otherContentTypes)).handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Ambiguous Content-Type"), bodyOf(exc));
    }

    @Test
    @DisplayName("A part without a Content-Type defaults to text/plain per RFC 2045 and is therefore not XML")
    void partWithoutContentTypeIsNotXml() throws Exception {
        Exchange exc = multipartExchange(part("data", null, "<foo/>"));

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(415, exc.getResponse().getStatusCode());
    }

    @Test
    @DisplayName("A body without a Content-Type is still discarded, unlike in jsonProtection")
    void bodyWithoutContentTypeIsStillRejected() throws Exception {
        Exchange exc = post("/").body("<foo/>").buildExchange();
        exc.getRequest().getHeader().removeFields("Content-Type");

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(415, exc.getResponse().getStatusCode());
    }

    @Test
    @DisplayName("A multipart body nothing was removed from reaches the backend as the client sent it")
    void multipartBodyIsNotModifiedWhenNothingIsRewritten() throws Exception {
        Exchange exc = multipartExchange(part("data", APPLICATION_XML, "<foo  a='1'/>"));
        byte[] before = exc.getRequest().getBodyAsStreamDecoded().readAllBytes();

        assertEquals(CONTINUE, interceptor().handleRequest(exc));
        assertArrayEquals(before, exc.getRequest().getBodyAsStreamDecoded().readAllBytes());
    }

    @Test
    @DisplayName("A DTD is taken out of an XML part and the rebuilt body keeps every other part intact")
    void dtdIsStrippedFromAnXmlPart() throws Exception {
        Exchange exc = multipartExchange(
                part("logo", "image/png", "PNG-not-really"),
                part("data", APPLICATION_XML, DTD_DOCUMENT));

        assertEquals(CONTINUE, interceptor(i -> i.setOtherContentTypes(SKIP)).handleRequest(exc));

        String rebuilt = exc.getRequest().getBodyAsStringDecoded();
        assertFalse(rebuilt.contains("DOCTYPE"), rebuilt);
        assertTrue(rebuilt.contains("<foo"), rebuilt);
        assertTrue(rebuilt.contains("PNG-not-really"), "the untouched part must survive: " + rebuilt);
        assertTrue(rebuilt.contains("name=\"logo\""), "part headers must survive: " + rebuilt);
        assertEquals(rebuilt.getBytes(UTF_8).length, exc.getRequest().getHeader().getContentLength());
    }

    /**
     * Part headers are copied through as bytes, so neither a raw UTF-8 filename (RFC 7578) nor a
     * folded continuation line is mangled or made to throw by the rebuild.
     */
    @Test
    void partHeadersSurviveTheRewriteByteForByte() throws Exception {
        String unusual = "Content-Disposition: form-data; name=\"logo\"; filename=\"Grüße.png\"\r\n"
                         + "X-Folded: first\r\n\tsecond\r\n"
                         + "Content-Type: image/png\r\n\r\nPNG";
        Exchange exc = multipartExchange(unusual, part("data", APPLICATION_XML, DTD_DOCUMENT));

        assertEquals(CONTINUE, interceptor(i -> i.setOtherContentTypes(SKIP)).handleRequest(exc));

        byte[] rebuilt = exc.getRequest().getBodyAsStreamDecoded().readAllBytes();
        assertTrue(indexOf(rebuilt, unusual.getBytes(UTF_8)) >= 0,
                "the part must be copied through byte for byte: " + new String(rebuilt, UTF_8));
    }

    @Test
    void nestedMultipartIsRejected() throws Exception {
        Exchange exc = multipartExchange(part("inner", "multipart/mixed; boundary=inner", "whatever"));

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("Nested multipart"), bodyOf(exc));
    }

    // --- Size limit --------------------------------------------------------------------------

    @Test
    void maxSizeRejectsAnOversizedDocument() throws Exception {
        Exchange exc = xml("<foo>" + "x".repeat(20000) + "</foo>");

        assertEquals(ABORT, interceptor(i -> i.setMaxSize(500)).handleRequest(exc));
        assertRejectedByPolicy(exc);
        assertTrue(bodyOf(exc).contains("maximum size"), bodyOf(exc));
    }

    @Test
    void documentAtTheSizeLimitPasses() throws Exception {
        assertEquals(CONTINUE, interceptor(i -> i.setMaxSize(5000)).handleRequest(xml("<foo/>")));
    }

    /** maxSize is per document, so an oversized part must be rejected without being buffered whole. */
    @Test
    void oversizedPartIsRejected() throws Exception {
        Exchange exc = multipartExchange(part("data", APPLICATION_XML, "<foo>" + "x".repeat(20000) + "</foo>"));

        assertEquals(ABORT, interceptor(i -> i.setMaxSize(500)).handleRequest(exc));
        assertEquals(400, exc.getResponse().getStatusCode());
        assertTrue(bodyOf(exc).contains("maximum size"), bodyOf(exc));
        assertTrue(bodyOf(exc).contains("data"), bodyOf(exc));
    }

    /** Skipping a non-XML part needs its header only, so its body is never buffered. */
    @Test
    void oversizedNonXmlPartIsSkippedWithoutBuffering() throws Exception {
        Exchange exc = multipartExchange(part("logo", "image/png", "x".repeat(20000)));

        assertEquals(CONTINUE, interceptor(i -> {
            i.setOtherContentTypes(SKIP);
            i.setMaxSize(500);
        }).handleRequest(exc));
        assertNull(exc.getResponse());
    }

    // --- XOP / MTOM --------------------------------------------------------------------------

    /**
     * An XOP message is traversed as its raw parts rather than reassembled, so the root part is
     * inspected as the XML it declares itself to be and the binary attachments follow the
     * otherContentTypes policy.
     */
    @Test
    void xopRootPartIsInspected() throws Exception {
        assertEquals(ABORT, interceptor(i -> {
            i.setOtherContentTypes(SKIP);
            i.setMaxElementNameLength(3);
        }).handleRequest(xopExchange()));
    }

    @Test
    void xopAttachmentIsSkippedWhenConfigured() throws Exception {
        Exchange exc = xopExchange();

        assertEquals(CONTINUE, interceptor(i -> i.setOtherContentTypes(SKIP)).handleRequest(exc));
        assertNull(exc.getResponse());
    }

    @Test
    void xopAttachmentIsRejectedByDefault() throws Exception {
        Exchange exc = xopExchange();

        assertEquals(ABORT, interceptor().handleRequest(exc));
        assertEquals(415, exc.getResponse().getStatusCode());
    }

    private static Exchange xopExchange() throws Exception {
        try (var is = XMLProtectionInterceptorTest.class.getResourceAsStream("/multipart/embedded-byte-array.txt")) {
            assertNotNull(is, "Test resource not found");
            return post("/")
                    .contentType("multipart/related; type=\"application/xop+xml\"; "
                                 + "boundary=\"uuid:168683dc-43b3-4e71-8e66-efb633ef406b\"; "
                                 + "start=\"<root.message@cxf.apache.org>\"; start-info=\"text/xml\"")
                    .body(is.readAllBytes())
                    .buildExchange();
        }
    }

    private static final String BOUNDARY = "----MembraneTestBoundary";

    private static final String DTD_DOCUMENT =
            "<?xml version=\"1.0\"?><!DOCTYPE foo [ <!ELEMENT foo ANY > ]><foo/>";

    private static String part(String name, String contentType, String body) {
        return "Content-Disposition: form-data; name=\"" + name + "\"\r\n"
               + (contentType == null ? "" : "Content-Type: " + contentType + "\r\n")
               + "\r\n" + body;
    }

    /**
     * A part with a Content-Type line for each of {@code contentTypes}.
     */
    private static String partWithContentTypes(String name, List<String> contentTypes, String body) {
        return "Content-Disposition: form-data; name=\"" + name + "\"\r\n"
               + contentTypes.stream().map(type -> "Content-Type: " + type + "\r\n").collect(joining())
               + "\r\n" + body;
    }

    private static Exchange multipartExchange(String... parts) throws Exception {
        StringBuilder body = new StringBuilder();
        for (String part : parts)
            body.append("--").append(BOUNDARY).append("\r\n").append(part).append("\r\n");
        body.append("--").append(BOUNDARY).append("--\r\n");

        return post("/")
                .contentType("multipart/form-data; boundary=" + BOUNDARY)
                .body(body.toString().getBytes(UTF_8))
                .buildExchange();
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++)
                if (haystack[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static void assertRejectedByPolicy(Exchange exc) {
        assertEquals(400, exc.getResponse().getStatusCode());
        assertEquals("Content violates XML security policy", exc.getResponse().getHeader().getFirstValue(X_PROTECTION));
    }

    private static String nested(int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append("<a>");
        for (int i = 0; i < depth; i++) sb.append("</a>");
        return sb.toString();
    }
}
