/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.multipart;

import com.predic8.membrane.core.http.Response;
import jakarta.mail.internet.ParseException;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class MultipartUtilTest {

    private static final String BOUNDARY = "test-boundary-123";
    private static final String CRLF = "\r\n";

    @Test
    void formFieldsReturnsAllValuesOfTheWantedFields() throws Exception {
        final var message = Response.ok().contentType("multipart/form-data; boundary=b").body(
                formPart("a", "1") + formPart("b", "2") + formPart("a", "\u00fc") + "--b--" + CRLF).build();
        assertEquals(Map.of("a", List.of("1", "\u00fc")), MultipartUtil.getFormFields(message, "a"::equals));
    }

    private static String formPart(String name, String content) {
        return "--b" + CRLF + "Content-Disposition: form-data; name=\"" + name + "\"" + CRLF + CRLF + content + CRLF;
    }

    @Test
    void decodedTraversalPreservesRawBinaryParts() throws Exception {
        byte[] binary = {0, (byte) 0xff, (byte) 0x80};
        for (String encoding : new String[]{"binary", "7bit", "8bit"}) {
            var body = new java.io.ByteArrayOutputStream();
            body.write(("--" + BOUNDARY + CRLF + "Content-Transfer-Encoding: " + encoding + CRLF + CRLF).getBytes(UTF_8));
            body.write(binary);
            body.write((CRLF + "--" + BOUNDARY + "--" + CRLF).getBytes(UTF_8));
            var message = Response.ok().contentType("multipart/mixed; boundary=" + BOUNDARY).body(body.toByteArray()).build();
            var parts = new ArrayList<Part>();
            assertTrue(MultipartUtil.allDecodedPartsMatch(message, 32, parts::add));
            assertEquals(1, parts.size());
            assertArrayEquals(binary, parts.getFirst().getBody());
        }
    }

    @Test
    void decodedTraversalDecodesFoldedBase64() throws Exception {
        var message = response(multipartBody("Content-Transfer-Encoding: base64" + CRLF + CRLF
                + "MDEy MzQ1" + CRLF + "\tNjc4OQ=="));
        var parts = new ArrayList<Part>();
        assertTrue(MultipartUtil.allDecodedPartsMatch(message, 64, parts::add));
        assertEquals("0123456789", new String(parts.getFirst().getBody(), UTF_8));
    }

    @Test
    void decodedTraversalRejectsInvalidBase64Characters() {
        for (String invalid : new String[]{"MDEy*MzQ1", "MDEyäMzQ1", "MDEy\fMzQ1"}) {
            var message = response(multipartBody("Content-Transfer-Encoding: base64" + CRLF + CRLF + invalid));
            var error = assertThrows(IOException.class,
                    () -> MultipartUtil.allDecodedPartsMatch(message, 64, part -> true));
            assertEquals("Invalid Content-Transfer-Encoding: base64", error.getMessage());
        }
    }

    @Test
    void decodedTraversalEnforcesPartSize() {
        var message = response(multipartBody("Content-Type: text/plain" + CRLF + CRLF + "12345"));
        assertThrows(PartTooLargeException.class,
                () -> MultipartUtil.allDecodedPartsMatch(message, 4, part -> true));
    }

    @Test
    void decodedTraversalEnforcesNestingLimit() {
        String body = "Content-Type: text/plain" + CRLF + CRLF + "leaf";
        for (int i = 0; i < 16; i++) {
            String boundary = "level-" + i;
            body = "Content-Type: multipart/mixed; boundary=" + boundary + CRLF + CRLF
                    + "--" + boundary + CRLF + body + CRLF + "--" + boundary + "--" + CRLF;
        }
        var message = response(multipartBody(body));
        var error = assertThrows(IOException.class,
                () -> MultipartUtil.allDecodedPartsMatch(message, 10000, part -> true));
        assertEquals("Multipart nesting limit exceeded", error.getMessage());
    }

    @Test
    void decodedTraversalEnforcesPartCount() {
        String part = "Content-Type: text/plain" + CRLF + CRLF + "data";
        String[] parts = new String[1001];
        java.util.Arrays.fill(parts, part);
        var message = response(multipartBody(parts));
        var visited = new AtomicInteger();
        var error = assertThrows(IOException.class, () -> MultipartUtil.allDecodedPartsMatch(message, 32, p -> {
            visited.incrementAndGet();
            return true;
        }));
        assertEquals("Multipart part count limit exceeded", error.getMessage());
        assertEquals(1000, visited.get());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Builds a Response with the given multipart body and boundary. */
    private static Response response(String body) {
        return response(body, BOUNDARY);
    }

    private static Response response(String body, String boundary) {
        byte[] bytes = body.getBytes(UTF_8);
        return Response.ok()
                .header("Content-Type", "multipart/form-data; boundary=\"" + boundary + "\"")
                .header("Content-Length", String.valueOf(bytes.length))
                .body(bytes)
                .build();
    }

    /**
     * Builds a minimal multipart body.
     * Each {@code part} string should contain headers + blank line + body,
     * e.g. {@code "Content-Disposition: form-data; name=\"x\"\r\n\r\nvalue"}.
     */
    private static String multipartBody(String... parts) {
        var sb = new StringBuilder();
        for (String part : parts) {
            sb.append("--").append(BOUNDARY).append(CRLF);
            sb.append(part).append(CRLF);
        }
        sb.append("--").append(BOUNDARY).append("--").append(CRLF);
        return sb.toString();
    }

    private static String formField(String name, String value) {
        return "Content-Disposition: form-data; name=\"" + name + "\"" + CRLF + CRLF + value;
    }

    // -------------------------------------------------------------------------
    // split(Message) — auto-reads boundary from Content-Type
    // -------------------------------------------------------------------------

    @Test
    void twoFormFieldsAreReturnedInOrder() throws IOException, ParseException {
        var parts = MultipartUtil.split(response(multipartBody(
                formField("username", "alice"),
                formField("message", "Hello World")
        )));

        assertEquals(2, parts.size());
        assertEquals("username", parts.get(0).getName());
        assertEquals("alice",    parts.get(0).getBodyAsString());
        assertEquals("message",  parts.get(1).getName());
        assertEquals("Hello World", parts.get(1).getBodyAsString());
    }

    @Test
    void fileUploadPartExposesFilenameAndContentType() throws IOException, ParseException {
        String part = "Content-Disposition: form-data; name=\"upload\"; filename=\"photo.jpg\"" + CRLF
                    + "Content-Type: image/jpeg" + CRLF
                    + CRLF
                    + "JFIF";

        var parts = MultipartUtil.split(response(multipartBody(part)));

        assertEquals(1, parts.size());
        assertEquals("upload",     parts.get(0).getName());
        assertEquals("photo.jpg",  parts.get(0).getFilename());
        assertEquals("image/jpeg", parts.get(0).getContentType());
        assertArrayEquals("JFIF".getBytes(UTF_8), parts.get(0).getBody());
    }

    @Test
    void partWithContentIdIsAccessible() throws IOException, ParseException {
        String part = "Content-Type: application/octet-stream" + CRLF
                    + "Content-ID: <abc-123@example.com>" + CRLF
                    + CRLF
                    + "binary";

        var parts = MultipartUtil.split(response(multipartBody(part)));

        assertEquals("<abc-123@example.com>", parts.get(0).getContentID());
    }

    @Test
    void binaryBodyIsPreservedExactly() throws IOException, ParseException {
        byte[] payload = {0, 1, 2, (byte) 0xFF, (byte) 0xFE};
        String header = "Content-Type: application/octet-stream" + CRLF + CRLF;
        byte[] partBytes = (header).getBytes(UTF_8);
        byte[] fullPart = new byte[partBytes.length + payload.length];
        System.arraycopy(partBytes, 0, fullPart, 0, partBytes.length);
        System.arraycopy(payload, 0, fullPart, partBytes.length, payload.length);

        // Build body manually to embed raw bytes
        byte[] prefix = ("--" + BOUNDARY + CRLF).getBytes(UTF_8);
        byte[] suffix = (CRLF + "--" + BOUNDARY + "--" + CRLF).getBytes(UTF_8);
        byte[] body = new byte[prefix.length + fullPart.length + suffix.length];
        System.arraycopy(prefix, 0, body, 0, prefix.length);
        System.arraycopy(fullPart, 0, body, prefix.length, fullPart.length);
        System.arraycopy(suffix, 0, body, prefix.length + fullPart.length, suffix.length);

        byte[] msgBytes = body;
        var msg = Response.ok()
                .header("Content-Type", "multipart/form-data; boundary=\"" + BOUNDARY + "\"")
                .header("Content-Length", String.valueOf(msgBytes.length))
                .body(msgBytes)
                .build();

        var parts = MultipartUtil.split(msg);
        assertArrayEquals(payload, parts.get(0).getBody());
    }

    // -------------------------------------------------------------------------
    // split(Message, boundary) — explicit boundary overload
    // -------------------------------------------------------------------------

    @Test
    void explicitBoundaryOverloadProducesSameResult() throws IOException {
        var body = multipartBody(formField("x", "42"));
        byte[] bytes = body.getBytes(UTF_8);
        var msg = Response.ok()
                .header("Content-Type", "multipart/form-data; boundary=\"other\"") // intentionally wrong
                .header("Content-Length", String.valueOf(bytes.length))
                .body(bytes)
                .build();

        // Pass the correct boundary explicitly — Content-Type boundary is ignored
        var parts = MultipartUtil.split(msg, BOUNDARY);

        assertEquals(1, parts.size());
        assertEquals("x",  parts.get(0).getName());
        assertEquals("42", parts.get(0).getBodyAsString());
    }

    // -------------------------------------------------------------------------
    // Real-world resource: XOP multipart from ReassembleTest
    // -------------------------------------------------------------------------

    private static Response xopResponse() throws IOException {
        byte[] body = IOUtils.toByteArray(MultipartUtilTest.class.getResourceAsStream("/multipart/embedded-byte-array.txt"));
        return Response.ok()
                .header("Content-Type", "multipart/related; "
                        + "type=\"application/xop+xml\"; "
                        + "boundary=\"uuid:168683dc-43b3-4e71-8e66-efb633ef406b\"; "
                        + "start=\"<root.message@cxf.apache.org>\"; "
                        + "start-info=\"text/xml\"")
                .header("Content-Length", String.valueOf(body.length))
                .body(body)
                .build();
    }

    @Test
    void xopResourceSplitsIntoTwoParts() throws IOException {
        var parts = MultipartUtil.split(xopResponse(), "uuid:168683dc-43b3-4e71-8e66-efb633ef406b");

        assertEquals(2, parts.size());
        assertEquals("<root.message@cxf.apache.org>",                parts.get(0).getContentID());
        assertEquals("<a416c16d-a50e-44ca-a6d7-3e8a61480afa-2@cxf.apache.org>", parts.get(1).getContentID());
        assertEquals("application/xop+xml; charset=UTF-8; type=\"text/xml\";", parts.get(0).getContentType());
        assertEquals("application/octet-stream",                      parts.get(1).getContentType());
    }

    /** split() shares the traversal with forEachPart(), so it rejects nested multipart alike. */
    @Test
    void splitRejectsNestedMultipart() {
        var msg = response(multipartBody(
                "Content-Disposition: form-data; name=\"nested\"" + CRLF
                + "Content-Type: multipart/mixed; boundary=inner" + CRLF + CRLF + "..."));

        assertThrows(IOException.class, () -> MultipartUtil.split(msg));
    }

    // -------------------------------------------------------------------------
    // Error cases
    // -------------------------------------------------------------------------

    @Test
    void missingContentTypeThrows() {
        byte[] bytes = "body".getBytes(UTF_8);
        var msg = Response.ok()
                .header("Content-Length", String.valueOf(bytes.length))
                .body(bytes)
                .build();

        assertThrows(IOException.class, () -> MultipartUtil.split(msg));
    }

    @Test
    void missingBoundaryParameterThrows() {
        byte[] bytes = "body".getBytes(UTF_8);
        var msg = Response.ok()
                .header("Content-Type", "multipart/form-data")   // no boundary=
                .header("Content-Length", String.valueOf(bytes.length))
                .body(bytes)
                .build();

        assertThrows(IOException.class, () -> MultipartUtil.split(msg));
    }

    @Test
    void unsupportedContentTransferEncodingThrows() {
        String part = "Content-Disposition: form-data; name=\"x\"" + CRLF
                    + "Content-Transfer-Encoding: quoted-printable" + CRLF
                    + CRLF
                    + "value";

        assertThrows(IOException.class,
                () -> MultipartUtil.split(response(multipartBody(part))));
    }
}
