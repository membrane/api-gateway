/*
 *  Copyright 2026 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.openapi.validators;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.ChunkedBody;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Response;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.openapi.util.Utils.getOpenapiValidatorRequest;
import static com.predic8.membrane.core.openapi.util.Utils.getOpenapiValidatorResponse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether a body is empty is only checked where the validation result depends on it: reading a streamed body
 * waits for its first chunk, e.g. the first event of a Server-Sent Events response.
 */
class BodyNotReadTest extends AbstractValidatorTest {

    @Override
    protected String getOpenAPIFileName() {
        return "/openapi/specs/body-not-read.yml";
    }

    @Test
    void responseWithoutSchemaIsNotRead() throws Exception {
        final var exc = get("/events").buildExchange();
        final var response = Response.ok().contentType("text/event-stream").build();
        streamUnreadableBody(response);
        exc.setResponse(response);

        assertTrue(validator.validateResponse(getOpenapiValidatorRequest(exc), getOpenapiValidatorResponse(exc)).isEmpty());
    }

    @Test
    void optionalRequestBodyWithoutSchemaIsNotRead() throws Exception {
        final var exc = post("/notes").contentType("text/plain").buildExchange();
        streamUnreadableBody(exc.getRequest());

        assertTrue(validator.validate(getOpenapiValidatorRequest(exc)).isEmpty());
    }

    private static void streamUnreadableBody(Message message) {
        message.getHeader().removeFields(CONTENT_LENGTH);
        message.getHeader().add(TRANSFER_ENCODING, CHUNKED);
        message.setBody(new ChunkedBody(new InputStream() {
            @Override
            public int read() {
                throw new AssertionError("The body must not be read.");
            }
        }));
    }
}
