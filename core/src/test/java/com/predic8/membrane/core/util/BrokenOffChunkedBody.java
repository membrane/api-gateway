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

import com.predic8.membrane.core.http.ChunkedBody;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.router.DummyTestRouter;

import java.io.ByteArrayInputStream;
import java.util.List;

import static com.predic8.membrane.core.http.Header.CONTENT_LENGTH;
import static com.predic8.membrane.core.http.Header.TRANSFER_ENCODING;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML_UTF8;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Chunked bodies without Content-Encoding whose connection closes within the second chunk, and the
 * answer to a message that has one: the sender's error for a request (400), an invalid response of the
 * backend for a response (502). For tests of the interceptors that read the body.
 */
public enum BrokenOffChunkedBody {

    /**
     * Breaks off within the document. A parser that reads the stream directly takes this for a premature
     * end of the document.
     */
    WITHIN_DOCUMENT {
        @Override
        String firstChunk(String body) {
            return body.substring(0, body.length() / 2);
        }
    },

    /**
     * Breaks off behind the document. A parser that reads the stream directly stops before that and does
     * not notice.
     */
    AFTER_DOCUMENT {
        @Override
        String firstChunk(String body) {
            return body;
        }
    };

    abstract String firstChunk(String body);

    /** Replaces the body of the message with a chunked one that breaks off within or after the given one. */
    public <T extends Message> T applyTo(T message, String body) {
        final var chunk = firstChunk(body);
        message.setBody(new ChunkedBody(new ByteArrayInputStream(
                "%x\r\n%s\r\n10\r\n ".formatted(chunk.getBytes(UTF_8).length, chunk).getBytes(UTF_8))));
        message.getHeader().removeFields(CONTENT_LENGTH);
        message.getHeader().setValue(TRANSFER_ENCODING, "chunked");
        message.getHeader().setContentType(TEXT_XML_UTF8);
        return message;
    }

    /**
     * @param interceptor initialized interceptor
     * @param body        a body the interceptor accepts if it is complete
     */
    public void assertRequestIsRejected(Interceptor interceptor, String body) throws Exception {
        final var exc = Request.post("/").buildExchange();
        applyTo(exc.getRequest(), body);

        assertEquals(ABORT, new DummyTestRouter().getFlowController().invokeRequestHandlers(exc, List.of(interceptor)));
        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertEquals(400, exc.getResponse().getStatusCode(), problem);
        assertTrue(problem.contains("Stream ended after 1 of 16 expected bytes"), problem);
    }

    /**
     * @param interceptor initialized interceptor
     * @param body        a body the interceptor accepts if it is complete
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
