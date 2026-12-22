/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.lang.jsonpath;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.lang.AbstractExchangeExpressionTest;
import com.predic8.membrane.core.lang.ExchangeExpression.InterceptorAdapter;
import com.predic8.membrane.core.lang.ExchangeExpression.Language;
import com.predic8.membrane.core.lang.ExchangeExpressionException;
import com.predic8.membrane.core.router.JsonLimits;
import com.predic8.membrane.core.util.json.JsonReadLimits;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;

import static com.predic8.membrane.core.http.Header.CONTENT_TYPE;
import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.http.Request.get;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.lang.ExchangeExpression.Language.JSONPATH;
import static com.predic8.membrane.core.lang.ExchangeExpression.expression;
import static java.lang.Boolean.FALSE;
import static java.nio.charset.StandardCharsets.UTF_16BE;
import static org.junit.jupiter.api.Assertions.*;

class JsonpathExchangeExpressionTest extends AbstractExchangeExpressionTest {

    @Override
    protected Language getLanguage() {
        return JSONPATH;
    }

    @Override
    protected Request.Builder getRequestBuilder() throws URISyntaxException {
        return post("/foo?city=Paris")
                .body("""
                {
                    "id": 747,
                    "name": "Jelly Fish",
                    "fish": true,
                    "insect": false,
                    "wings": null,
                    "tags": ["animal","water"],
                    "world": {
                        "country": "US",
                        "continent": "Europe"
                    },
                    "numbers": [1,2,3],
                    "objects": [
                        {"foo": "bar"},
                        {"foo": "baz"},
                        {"foo": "qux"}
                    ]
                }
                """);
    }

    @Test
    void field() {
        assertEquals("747", evalString("$.id"));
    }

    @Test
    void configuredJsonLimitsApply() {
        final var limits = new JsonLimits();
        limits.setMaxStringLength(5);
        JsonReadLimits.apply(limits);
        try {
            assertThrows(ExchangeExpressionException.class, () -> evalString("$.id"));
        } finally {
            JsonReadLimits.reset();
        }
        assertEquals("747", evalString("$.id"));
    }

    @Test
    void accessNonExistingProperty() {
        assertNull(evalString("$.unknown"));
    }

    @Test
    void truth() {
        assertTrue(evalBool("$.id"));
        assertTrue(evalBool("$.fish"));
        assertFalse(evalBool("$.insect"));
        assertFalse(evalBool("$.wings"));
    }

    @Test
    void filterWithoutMatchIsFalse() throws URISyntaxException {
        assertFalse(evalBool("$.animals[?(@.species == 'cat')]", """
                {"animals":[{"species":"dog"}]}"""));
    }

    @Test
    void filterWithMatchIsTrue() throws URISyntaxException {
        assertTrue(evalBool("$.animals[?(@.species == 'cat')]", """
                {"animals":[{"species":"dog"},{"species":"cat"}]}"""));
    }

    @Test
    void wildcardWithoutMatchIsFalse() throws URISyntaxException {
        assertFalse(evalBool("$.animals[*].name", """
                {"animals":[]}"""));
    }

    @Test
    void existingEmptyArrayIsTrue() throws URISyntaxException {
        // A definite path selects the property itself, so an existing but empty array still counts
        assertTrue(evalBool("$.animals", """
                {"animals":[]}"""));
    }

    @Test
    void evalString() {
        assertEquals("747", evalString("$.id"));
        
        var tags = evalString("$.tags");
        assertTrue(tags.contains("animal"));
        assertTrue(tags.contains("water"));

        // The behavior is different from XPath where you get the value of the first node as String. But
        // it is consistent with most JSONPath implementations.
        var numbes = evalString("$.numbers");
        assertTrue(numbes.contains("1"));
        assertTrue(numbes.contains("2"));
        assertTrue(numbes.contains("3"));

        var objects = evalString("$.objects");
        assertTrue(objects.contains("foo"));
        assertTrue(objects.contains("baz"));
        assertTrue(objects.contains("qux"));
    }

    @Test
    void list() {
        Object o = evalObject("$.tags");
        if (!(o instanceof List<?> l)) {
            fail();
            return;
        }
        assertEquals(2, l.size());
        assertEquals("animal", l.get(0));
        assertEquals("water", l.get(1));
    }

    @Test
    void map() {
        Object o = evalObject("$.world");
        if (!(o instanceof Map<?,?> m)) {
            fail();
            return;
        }
        assertEquals("US",m.get("country"));
        assertEquals("Europe",m.get("continent"));
    }

    @Test
    void emptyBodyForObject() throws URISyntaxException {
        // Same as a JSON body without the field
        assertEquals(expression(new InterceptorAdapter(router), JSONPATH, "$.a").evaluate(post("/foo").json("{}").buildExchange(), REQUEST, Object.class),
                evaluateWithEmptyBodyFor(Object.class));
    }

    @Test
    void emptyBodyForString() throws URISyntaxException {
        assertNull(evaluateWithEmptyBodyFor(String.class));
    }

    @Test
    void emptyBodyForBoolean() throws URISyntaxException {
        assertEquals(FALSE, evaluateWithEmptyBodyFor(Boolean.class));
    }

    @Test
    void wrongContentType() throws URISyntaxException {
        assertNull(expression(new InterceptorAdapter(router), JSONPATH, "$.a")
                .evaluate(post("/foo").contentType(TEXT_XML).body("<a/>").buildExchange(), REQUEST, String.class));
    }

    @Nested
    class Body {

        /**
         * A backend may parse the body as JSON whatever its Content-Type says, so a guard must see the
         * JSON too.
         */
        @Test
        void foreignContentTypeWithJsonIsParsed() throws URISyntaxException {
            assertTrue(eval("$.a", post("/foo").contentType(TEXT_XML).body("{\"a\":1}").buildExchange()));
            assertTrue(eval("$[0]", post("/foo").contentType(APPLICATION_OCTET_STREAM).body(" \n[1]").buildExchange()));
        }

        @Test
        void foreignContentTypeWithMalformedJsonIsABodyError() throws URISyntaxException {
            var e = assertThrows(ExchangeExpressionException.class,
                    () -> eval("$.a", post("/foo").contentType(TEXT_XML).body("{\"a\":").buildExchange()));
            assertTrue(e.isBodyError());
        }

        @Test
        void formDataWithMalformedJsonIsABodyError() throws URISyntaxException {
            var e = assertThrows(ExchangeExpressionException.class,
                    () -> eval("$.a", post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("{\"a\":").buildExchange()));
            assertTrue(e.isBodyError());
        }

        @Test
        void formDataWithJsonScalarIsParsed() throws URISyntaxException {
            assertEquals(42, evalRoot(post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("42").buildExchange()));
            assertEquals(false, evalRoot(post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("false").buildExchange()));
            assertEquals("admin", evalRoot(post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("\"admin\"").buildExchange()));
        }

        @Test
        void foreignContentTypeWithJsonScalarIsParsed() throws URISyntaxException {
            assertEquals(42, evalRoot(post("/foo").contentType(APPLICATION_OCTET_STREAM).body(" 42").buildExchange()));
            assertEquals("admin", evalRoot(post("/foo").contentType(TEXT_XML).body("\"admin\"").buildExchange()));
        }

        /**
         * A form body may start with a JSON scalar, but is only JSON if nothing follows it.
         */
        @Test
        void formDataStartingWithJsonScalarIsAnEmptyDocument() throws URISyntaxException {
            assertEquals(Map.of(), evalRoot(post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("true&x=1").buildExchange()));
            assertEquals(Map.of(), evalRoot(post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("null=1&b=2").buildExchange()));
        }

        /**
         * The body null is valid JSON but no document Jayway can query, so it must not end up as a 500.
         */
        @Test
        void nullBodyIsAnEmptyDocument() throws URISyntaxException {
            for (var contentType : new String[]{APPLICATION_JSON, TEXT_PLAIN, APPLICATION_X_WWW_FORM_URLENCODED, APPLICATION_OCTET_STREAM}) {
                var exc = post("/foo").contentType(contentType).body("null").buildExchange();
                assertFalse(eval("$.a", exc), contentType);
                assertEquals(Map.of(), evalRoot(exc), contentType);
            }
        }

        /**
         * JPEG starts with 0xFF and gRPC with 0x00, like a byte order mark or UTF-16 text, but neither is JSON.
         */
        @Test
        void binaryBodyIsAnEmptyDocument() throws URISyntaxException {
            var jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F'};
            var grpc = new byte[]{0x00, 0x00, 0x00, 0x00, 0x05, 0x08, 0x01, 0x10, 0x02, 0x00};
            assertEquals(Map.of(), evalRoot(post("/foo").contentType("image/jpeg").body(jpeg).buildExchange()));
            assertEquals(Map.of(), evalRoot(post("/foo").contentType("application/grpc").body(grpc).buildExchange()));
        }

        /**
         * Bytes that are no text in any encoding JSON allows are a broken body, not an error of the gateway.
         */
        @Test
        void undecodableJsonIsABodyError() throws URISyntaxException {
            var e = assertThrows(ExchangeExpressionException.class,
                    () -> eval("$.a", post("/foo").contentType(APPLICATION_JSON).body(new byte[]{0x00, 0x00, 0x00, 0x00, 0x05, 0x08, 0x01, 0x10, 0x02, 0x00}).buildExchange()));
            assertTrue(e.isBodyError());
        }

        @Test
        void foreignContentTypeWithUtf16JsonIsParsed() throws URISyntaxException {
            assertTrue(eval("$.a", post("/foo").contentType(APPLICATION_OCTET_STREAM).body("﻿{\"a\":1}".getBytes(UTF_16BE)).buildExchange()));
        }

        /**
         * Lenient backends accept single quotes, so the guard must not fall back to an empty document.
         */
        @Test
        void formDataWithLenientJsonIsABodyError() throws URISyntaxException {
            var e = assertThrows(ExchangeExpressionException.class,
                    () -> eval("$.role", post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("{'role':'admin'}").buildExchange()));
            assertTrue(e.isBodyError());
        }

        @Test
        void textPlainIsParsed() throws URISyntaxException {
            assertTrue(eval("$.a", post("/foo").contentType(TEXT_PLAIN).body("{\"a\":1}").buildExchange()));
        }

        @Test
        void missingContentTypeIsParsed() throws URISyntaxException {
            assertTrue(eval("$.a", post("/foo").body("{\"a\":1}").buildExchange()));
        }

        /**
         * Recipients may read the body by different lines, so it is rejected as the sender's error (RFC 9110,
         * section 5.3) instead of read by one of them.
         */
        @Test
        void severalContentTypesAreRejected() throws URISyntaxException {
            final var exc = post("/foo").contentType("image/png").body("{\"a\":1}").buildExchange();
            exc.getRequest().getHeader().add(CONTENT_TYPE, APPLICATION_JSON);
            final var e = assertThrows(com.predic8.membrane.core.http.InvalidContentTypeException.class, () -> eval("$.a", exc));
            assertTrue(e.belongsTo(exc.getRequest()));
        }

        @Test
        void formDataWithJsonIsParsed() throws URISyntaxException {
            assertTrue(eval("$.a", post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("{\"a\":1}").buildExchange()));
        }

        @Test
        void formDataThatIsNotJsonIsAnEmptyDocument() throws URISyntaxException {
            assertFalse(eval("$.a", post("/foo").contentType(APPLICATION_X_WWW_FORM_URLENCODED).body("a=1&b=2").buildExchange()));
        }

        @Test
        void malformedJsonIsABodyError() throws URISyntaxException {
            final var request = post("/foo").contentType(APPLICATION_JSON).body("{\"a\":").buildExchange();
            var e = assertThrows(ExchangeExpressionException.class, () -> eval("$.a", request));
            assertTrue(e.isBodyError());
            assertEquals(400, e.problemDetails(false, "test", request).getStatus());

            final var response = get("/foo").buildExchange();
            response.setResponse(Response.ok().contentType(APPLICATION_JSON).body("{\"a\":").build());
            final var r = assertThrows(ExchangeExpressionException.class,
                    () -> expression(new InterceptorAdapter(router), JSONPATH, "$.a").evaluate(response, RESPONSE, Boolean.class));
            assertTrue(r.isBodyError());
            assertEquals(500, r.problemDetails(false, "test", response).getStatus());
        }

        @Test
        void textPlainThatIsNotJsonIsABodyError() throws URISyntaxException {
            var e = assertThrows(ExchangeExpressionException.class,
                    () -> eval("$.a", post("/foo").contentType(TEXT_PLAIN).body("hello").buildExchange()));
            assertTrue(e.isBodyError());
        }

        /**
         * Only the parameters do not parse: the type still decides.
         */
        @Test
        void textPlainWithBrokenParametersThatIsNotJsonIsABodyError() throws URISyntaxException {
            final var e = assertThrows(ExchangeExpressionException.class,
                    () -> eval("$.a", post("/foo").contentType("text/plain;;foo=bar").body("hello").buildExchange()));
            assertTrue(e.isBodyError());
        }

        /**
         * Unlike an XPath comparison, a JSONPath filter with != matches an object that lacks the field.
         */
        @Test
        void notEqualsFilterOnEmptyBodyMatches() throws URISyntaxException {
            assertTrue(eval("$[?(@.a != 'admin')]", get("/foo").buildExchange()));
        }

        @Test
        void rootOfEmptyBodyExists() throws URISyntaxException {
            assertTrue(eval("$", get("/foo").buildExchange()));
        }

        private boolean eval(String jsonpath, Exchange exc) {
            return expression(new InterceptorAdapter(router), JSONPATH, jsonpath).evaluate(exc, REQUEST, Boolean.class);
        }

        private Object evalRoot(Exchange exc) {
            return expression(new InterceptorAdapter(router), JSONPATH, "$").evaluate(exc, REQUEST, Object.class);
        }
    }

    @Test
    void array() throws URISyntaxException {
        var expr = expression( new InterceptorAdapter(router), JSONPATH, "$[0]");
        assertEquals(1, expr.evaluate(post("/foo").json("[1,2,3]").buildExchange(), REQUEST, Integer.class));
    }

    @Test
    void number() throws URISyntaxException {
        var expr = expression(new InterceptorAdapter(router), JSONPATH, "$");
        assertEquals(314, expr.evaluate(post("/foo").json("314").buildExchange(), REQUEST, Integer.class));
    }

    private boolean evalBool(String jsonpath, String json) throws URISyntaxException {
        return expression(new InterceptorAdapter(router), JSONPATH, jsonpath).evaluate(post("/foo").json(json).buildExchange(), REQUEST, Boolean.class);
    }

    private <T> T evaluateWithEmptyBodyFor(Class<T> type) throws URISyntaxException {
        return expression(new InterceptorAdapter(router), JSONPATH, "$.a").evaluate(get("/foo").buildExchange(), REQUEST, type);
    }
}