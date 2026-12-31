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

import java.util.List;

import static com.predic8.membrane.core.http.Header.CONTENT_TYPE;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Content-Types that tell neither the media type nor the charset of a message, and the answer to a
 * message that has one: the sender's error for a request (400), an invalid response of the backend for
 * a response (502). For tests of the interceptors that read the body.
 */
public enum InvalidContentType {

    /** The first field alone parses. A recipient that keeps the last one reassembles XOP. */
    SEVERAL_FIELDS("text/xml", "multipart/related; type=\"application/xop+xml\"; start=\"<a>\"; boundary=x"),

    /** Not parsable by type and subtype alone: the parameters that do not parse declare a charset. */
    UNPARSABLE("text/xml; charset=utf-8; a=b/c");

    private final List<String> fields;

    InvalidContentType(String... fields) {
        this.fields = List.of(fields);
    }

    /** Replaces the Content-Type of the message. */
    public <T extends Message> T applyTo(T message) {
        message.getHeader().removeFields(CONTENT_TYPE);
        fields.forEach(field -> message.getHeader().add(CONTENT_TYPE, field));
        return message;
    }

    /**
     * @param interceptor initialized interceptor
     * @param body        a body the interceptor accepts if the Content-Type is valid
     */
    public void assertRequestIsRejected(Interceptor interceptor, String body) throws Exception {
        final var exc = Request.post("/").body(body).buildExchange();
        applyTo(exc.getRequest());

        assertEquals(ABORT, new DummyTestRouter().getFlowController().invokeRequestHandlers(exc, List.of(interceptor)));
        assertEquals(400, exc.getResponse().getStatusCode());
        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(problem.contains("Content-Type header could not be parsed"), problem);
    }

    /**
     * @param interceptor initialized interceptor
     * @param body        a body the interceptor accepts if the Content-Type is valid
     */
    public void assertResponseIsRejected(Interceptor interceptor, String body) throws Exception {
        final var exc = Request.get("/").buildExchange();
        exc.setResponse(applyTo(ok().body(body).build()));

        assertEquals(ABORT, new DummyTestRouter().getFlowController().invokeResponseHandlers(exc, List.of(interceptor)));
        assertEquals(502, exc.getResponse().getStatusCode());
        final var problem = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(problem.contains("Could not read the response body from the backend."), problem);
    }
}
