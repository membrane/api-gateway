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

import com.predic8.membrane.core.exchange.Exchange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageExceptionTest {

    private Exchange exchange;

    @BeforeEach
    void setUp() throws Exception {
        exchange = new Request.Builder().post("/foo").body("{}").buildExchange();
        exchange.setResponse(Response.ok().body("{}").build());
    }

    @Test
    void belongsToItsSourceOnly() {
        final var failure = new MessageException("Broken header", exchange.getRequest());
        assertTrue(failure.belongsTo(exchange.getRequest()));
        assertFalse(failure.belongsTo(exchange.getResponse()));
        assertFalse(failure.belongsTo(null));
    }

    @Test
    void withoutSourceBelongsToNoMessage() {
        final var failure = new MessageException("Broken header", null);
        assertFalse(failure.belongsTo(exchange.getRequest()));
        assertFalse(failure.belongsTo(exchange.getResponse()));
    }

    @Test
    void wrappingKeepsTheSource() {
        final var inner = new MessageException("Broken header", exchange.getResponse());
        assertTrue(new ReadingBodyException(inner).belongsTo(exchange.getResponse()));
    }

    @Test
    void requestFailureIsTheSendersOnly() {
        assertTrue(new MessageException("Broken header", exchange.getRequest()).isRequestFailure(exchange));
        assertFalse(new MessageException("Broken header", exchange.getResponse()).isRequestFailure(exchange));
        assertFalse(new MessageException("Broken header", null).isRequestFailure(exchange));
    }

    @Test
    void messageExplainsAFailureWithoutCause() {
        assertTrue(new MessageException("Broken header", null).exceptionMessageIsSufficient());
        assertTrue(new MessageException(new IOException("Connection reset"), null).exceptionMessageIsSufficient());
        assertFalse(new MessageException(new IllegalStateException("bug"), null).exceptionMessageIsSufficient());
    }
}
