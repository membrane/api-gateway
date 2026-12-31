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
package com.predic8.membrane.core.util;

import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.router.DummyTestRouter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML_UTF8;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bodies that cannot be decoded with their Content-Encoding, and the answer to a message that has one:
 * the sender's error for a request (400), an invalid response of the backend for a response (502). For
 * tests of the interceptors that read the body.
 */
public enum UndecodableBody {

    /** Fails when the decoded stream is opened. */
    NOT_GZIP {
        @Override
        byte[] encode(String body) {
            return body.getBytes(UTF_8);
        }
    },

    /** Fails while the decoded stream is read, i.e. inside the parser. */
    TRUNCATED_GZIP {
        @Override
        byte[] encode(String body) throws IOException {
            return truncatedGzip(body);
        }
    },

    /** Fails while the XOP package is reassembled, i.e. before the parser gets a stream. */
    TRUNCATED_GZIP_XOP {
        @Override
        byte[] encode(String body) throws IOException {
            return truncatedGzip("""
                    --xop\r
                    Content-Type: application/xop+xml; charset=UTF-8; type="text/xml"\r
                    Content-ID: <root@example.com>\r
                    \r
                    %s\r
                    --xop--\r
                    """.formatted(body));
        }

        @Override
        String contentType() {
            return "multipart/related; type=\"application/xop+xml\"; boundary=xop; start=\"<root@example.com>\"";
        }
    };

    abstract byte[] encode(String body) throws IOException;

    String contentType() {
        return TEXT_XML_UTF8;
    }

    private static byte[] truncatedGzip(String body) throws IOException {
        final var compressed = new ByteArrayOutputStream();
        try (final var gzip = new GZIPOutputStream(compressed)) {
            gzip.write(body.getBytes(UTF_8));
        }
        return Arrays.copyOf(compressed.toByteArray(), compressed.size() / 2);
    }

    /** Replaces the body of the message with the undecodable form of the given one. */
    public <T extends Message> T applyTo(T message, String body) throws IOException {
        message.setBodyContent(encode(body));
        message.getHeader().setContentType(contentType());
        message.getHeader().setValue(CONTENT_ENCODING, "gzip"); // after setBodyContent(), which removes it
        return message;
    }

    /**
     * @param interceptor initialized interceptor
     * @param body        a body the interceptor accepts if it can be decoded
     */
    public void assertRequestIsRejected(Interceptor interceptor, String body) throws Exception {
        final var exc = Request.post("/").buildExchange();
        applyTo(exc.getRequest(), body);

        assertEquals(ABORT, new DummyTestRouter().getFlowController().invokeRequestHandlers(exc, List.of(interceptor)));
        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(400, exc.getResponse().getStatusCode(), problem);
        assertTrue(problem.contains("user/body-decoding"), problem);
        assertTrue(problem.contains("Request body could not be decoded"), problem);
    }

    /**
     * @param interceptor initialized interceptor
     * @param body        a body the interceptor accepts if it can be decoded
     */
    public void assertResponseIsRejected(Interceptor interceptor, String body) throws Exception {
        final var exc = Request.get("/").buildExchange();
        exc.setResponse(applyTo(ok().build(), body));

        assertEquals(ABORT, new DummyTestRouter().getFlowController().invokeResponseHandlers(exc, List.of(interceptor)));
        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(502, exc.getResponse().getStatusCode(), problem);
        assertTrue(problem.contains("Could not read the response body from the backend."), problem);
    }
}
