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
package com.predic8.membrane.core.lang;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExchangeExpressionExceptionTest {

    private Exchange exchange;

    @BeforeEach
    void setUp() throws Exception {
        exchange = new Request.Builder().post("/foo").body("{").buildExchange();
        exchange.setResponse(Response.ok().body("{").build());
    }

    @Test
    void requestBodyErrorIsTheClients() {
        final var e = new ExchangeExpressionException("$.a", "Body is not valid JSON").bodyError(exchange.getRequest());
        assertTrue(e.isBodyError());
        assertEquals(400, e.problemDetails(false, "test", exchange).getStatus());
    }

    @Test
    void responseBodyErrorIsTheGateways() {
        final var e = new ExchangeExpressionException("$.a", "Body is not valid JSON").bodyError(exchange.getResponse());
        assertTrue(e.isBodyError());
        assertEquals(500, e.problemDetails(false, "test", exchange).getStatus());
    }

    @Test
    void expressionErrorIsTheGateways() {
        final var e = new ExchangeExpressionException("$.a[", "Invalid JSONPath.");
        assertFalse(e.isBodyError());
        assertEquals(500, e.problemDetails(false, "test", exchange).getStatus());
    }

    @Test
    void bodyErrorNeedsTheMessage() {
        final var e = new ExchangeExpressionException("$.a", "Body is not valid JSON");
        assertThrows(NullPointerException.class, () -> e.bodyError(null));
    }
}
