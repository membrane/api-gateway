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

import com.predic8.membrane.core.http.AbstractBody;
import com.predic8.membrane.core.http.Body;
import com.predic8.membrane.core.http.ChunkedBody;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.router.DummyTestRouter;

import java.io.ByteArrayInputStream;
import java.util.List;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.Header.CONTENT_LENGTH;
import static com.predic8.membrane.core.http.Header.TRANSFER_ENCODING;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML_UTF8;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Bodies without content that are labelled as gzip, as some servers do. An empty body is not a gzip
 * stream, so a reader has to recognise it before decoding it. For tests of the interceptors that read
 * the body.
 */
public enum EmptyGzipBody {

    /** Content-Length: 0 */
    DECLARED_LENGTH {
        @Override
        void setOn(Message message) {
            message.setBodyContent(new byte[0]);
        }
    },

    /** Only the last chunk. The body has to be read to tell that it is empty. */
    CHUNKED {
        @Override
        void setOn(Message message) {
            message.getHeader().setValue(TRANSFER_ENCODING, "chunked");
            setUnread(message, new ChunkedBody(new ByteArrayInputStream("0\r\n\r\n".getBytes(US_ASCII))));
        }
    },

    /** Ends with the connection. The body has to be read to tell that it is empty. */
    UNTIL_CLOSE {
        @Override
        void setOn(Message message) {
            setUnread(message, new Body(new ByteArrayInputStream(new byte[0])));
        }
    };

    abstract void setOn(Message message);

    private static void setUnread(Message message, AbstractBody body) {
        message.setBody(body);
        message.getHeader().removeFields(CONTENT_LENGTH); // else the header tells that the body is empty
    }

    /** Replaces the body of the message with this one. */
    public <T extends Message> T applyTo(T message) {
        setOn(message);
        message.getHeader().setContentType(TEXT_XML_UTF8);
        message.getHeader().setValue(CONTENT_ENCODING, "gzip"); // after setBodyContent(), which removes it
        return message;
    }

    /**
     * @param interceptor initialized interceptor
     */
    public void assertRequestIsPassedOn(Interceptor interceptor) throws Exception {
        final var exc = Request.post("/").buildExchange();
        applyTo(exc.getRequest());

        assertEquals(CONTINUE, new DummyTestRouter().getFlowController().invokeRequestHandlers(exc, List.of(interceptor)));
        assertEquals(0, exc.getRequest().getBody().getLength());
    }

    /**
     * @param interceptor initialized interceptor
     */
    public void assertResponseIsPassedOn(Interceptor interceptor) throws Exception {
        final var exc = Request.get("/").buildExchange();
        exc.setResponse(applyTo(ok().build()));

        assertEquals(CONTINUE, new DummyTestRouter().getFlowController().invokeResponseHandlers(exc, List.of(interceptor)));
        assertEquals(200, exc.getResponse().getStatusCode());
        assertEquals(0, exc.getResponse().getBody().getLength());
    }
}
