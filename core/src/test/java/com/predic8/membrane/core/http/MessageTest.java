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
package com.predic8.membrane.core.http;

import com.predic8.membrane.core.util.BrokenOffChunkedBody;
import com.predic8.membrane.core.util.EmptyGzipBody;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.util.zip.GZIPOutputStream;

import static com.predic8.membrane.core.http.BodyLengthCheck.TOO_LONG;
import static com.predic8.membrane.core.http.BodyLengthCheck.WITHIN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class MessageTest {

    @Test
    void isContentEncodingDecodedOnlyForTheCodingsThatAreDecoded() throws Exception {
        for (final var coding : new String[]{"gzip", "deflate", "br", "GZIP"})
            assertTrue(requestWithContentEncoding(coding).isContentEncodingDecoded(), coding);
        for (final var coding : new String[]{"unknown", "identity", "gzip, br"})
            assertFalse(requestWithContentEncoding(coding).isContentEncodingDecoded(), coding);
        assertFalse(Request.post("/").body("plain").build().isContentEncodingDecoded());
    }

    @Nested
    class CheckBodyLength {

        @Test
        void bodyWithinItsDeclaredLengthIsNotRead() throws Exception {
            final var request = Request.post("/").build();
            request.setBody(new Body(new ByteArrayInputStream("small".getBytes(UTF_8)), 5));

            assertEquals(WITHIN, request.checkBodyLength(5));
            assertFalse(request.getBody().isRead());
        }

        @Test
        void bodyOnTheWireIsAbandoned() throws Exception {
            final var request = Request.post("/").build();
            request.setBody(new Body(new ByteArrayInputStream("too long".getBytes(UTF_8))));

            assertEquals(TOO_LONG, request.checkBodyLength(5));
            assertTrue(request.getBody().hasFailed());
        }

        @Test
        void decodedBodyTooLongStaysReadable() throws Exception {
            final var gzip = gzip("a".repeat(1000));
            final var request = Request.post("/").header("Content-Encoding", "gzip").build();
            request.setBody(new Body(new ByteArrayInputStream(gzip)));

            assertEquals(TOO_LONG, request.checkBodyLength(100));
            assertArrayEquals(gzip, request.getBody().getContent());
        }

        @Test
        void compressedBodyIsKeptEncoded() throws Exception {
            final var gzip = gzip("small");
            final var request = Request.post("/").header("Content-Encoding", "gzip").build();
            request.setBody(new Body(new ByteArrayInputStream(gzip)));

            assertEquals(WITHIN, request.checkBodyLength(100));
            assertEquals("gzip", request.getHeader().getContentEncoding());
            assertArrayEquals(gzip, request.getBody().getContent());
        }

        @Test
        void emptyBodyLabelledGzipIsWithin() throws Exception {
            final var request = Request.post("/").header("Content-Encoding", "gzip").build();

            assertEquals(WITHIN, request.checkBodyLength(0));
        }

        /**
         * The declared length is within the limit, but the body ended early: the failure is reported, not
         * passed off as within the limit.
         */
        @Test
        void failedBodyIsNotWithin() throws Exception {
            final var request = Request.post("/").build();
            request.setBody(new Body(new ByteArrayInputStream("four".getBytes(UTF_8)), 10));
            final var failure = assertThrows(ReadingBodyException.class, () -> request.getBody().read());

            assertSame(failure, assertThrows(ReadingBodyException.class, () -> request.checkBodyLength(100)));
        }

        @Test
        void discardedBodyIsNotWithin() throws Exception {
            final var request = Request.post("/").build();
            request.setBody(new Body(new ByteArrayInputStream("content".getBytes(UTF_8)), "content".length()));
            request.getBody().discard();

            assertThrows(IllegalStateException.class, () -> request.checkBodyLength(100));
        }

        @Test
        void bodyInMemoryWithinItsDeclaredLengthIsWithin() throws Exception {
            final var request = Request.post("/").build();
            request.setBody(new Body(new ByteArrayInputStream("small".getBytes(UTF_8)), 5));
            request.getBody().read();

            assertEquals(WITHIN, request.checkBodyLength(5));
            assertEquals(TOO_LONG, request.checkBodyLength(4));
        }
    }

    /**
     * RFC 9110 5.3: "Content-Encoding: gzip" plus "Content-Encoding: br" means "gzip, br", which
     * Membrane does not decode. Empty list elements do not count (RFC 9110 5.6.1).
     */
    @Test
    void codingsAreReadFromAllFieldLines() throws Exception {
        assertFalse(requestWithContentEncoding("gzip", "br").isGzip());
        assertFalse(requestWithContentEncoding("gzip", "br").isContentEncodingDecoded());
        assertFalse(requestWithContentEncoding("br", "gzip").isContentEncodingDecoded());
        assertFalse(requestWithContentEncoding("deflate", "deflate").isDeflate());
        assertTrue(requestWithContentEncoding(", gzip,").isGzip());
        assertTrue(requestWithContentEncoding("", "br").isBrotli());
        assertTrue(requestWithContentEncoding("", "deflate", ",").isDeflate());
    }

    @Test
    void isEncodedOnlyWithACoding() throws Exception {
        assertTrue(requestWithContentEncoding("", "unknown").isEncoded());
        assertFalse(requestWithContentEncoding(",", "").isEncoded());
    }

    @ParameterizedTest
    @EnumSource
    void emptyBodyIsEmptyOnceRead(EmptyGzipBody empty) {
        assertTrue(empty.applyTo(Response.ok().build()).isEmptyOnceRead());
    }

    @Test
    void isBodyEmptyDoesNotReadTheBody() {
        final var response = EmptyGzipBody.CHUNKED.applyTo(Response.ok().build());

        assertFalse(response.isBodyEmpty());
        assertFalse(response.getBody().isRead());
    }

    /** The empty content is encoded, so there is something to decode. */
    @Test
    void encodedEmptyContentIsNotEmpty() throws Exception {
        final var response = Response.ok().build();
        response.setBodyContent(gzip(""));
        response.getHeader().setValue("Content-Encoding", "gzip");

        assertFalse(response.isEmptyOnceRead());
    }

    @ParameterizedTest
    @EnumSource
    void brokenOffBodyIsNotReportedAsEmpty(BrokenOffChunkedBody brokenOff) {
        final var response = brokenOff.applyTo(Response.ok().build(), "<foo/>");

        assertThrows(ReadingBodyException.class, response::isEmptyOnceRead);
    }

    private static Message requestWithContentEncoding(String... fieldLines) throws URISyntaxException {
        final var builder = Request.post("/").body(new byte[]{1});
        for (final var fieldLine : fieldLines)
            builder.header("Content-Encoding", fieldLine);
        return builder.build();
    }

    private static byte[] gzip(String content) throws IOException {
        final var out = new ByteArrayOutputStream();
        try (final var gzip = new GZIPOutputStream(out)) {
            gzip.write(content.getBytes(UTF_8));
        }
        return out.toByteArray();
    }
}
