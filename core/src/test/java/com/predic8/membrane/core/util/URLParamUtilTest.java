/* Copyright 2023 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.*;
import java.net.*;
import java.util.*;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.util.URLParamUtil.DuplicateKeyOrInvalidFormStrategy.*;
import static com.predic8.membrane.core.util.URLParamUtil.*;
import static com.predic8.membrane.test.TestAppender.captureLog;
import static org.junit.jupiter.api.Assertions.*;

public class URLParamUtilTest {

    Exchange excNormal;
    Exchange dupExc;

    @BeforeEach
    void setUp() throws URISyntaxException {
        excNormal = Request.get("foo?a=1&b=2&c=abc").buildExchange();
        dupExc = Request.get("foo?a=2&a=3").buildExchange();

    }

    @Test
    void hasNoFormParamsNoEncoding() throws URISyntaxException, IOException {
        Exchange exc = new Request.Builder().post("/dummy").body("foo=7&bar&baz").header(CONTENT_TYPE, APPLICATION_X_WWW_FORM_URLENCODED).buildExchange();
        assertFalse(hasNoFormParams(exc));
    }

    @Test
    void hasNoFormParamsWithEncoding() throws URISyntaxException, IOException {
        Exchange exc = new Request.Builder().post("/dummy").body("foo=7&bar&baz").header(CONTENT_TYPE, APPLICATION_X_WWW_FORM_URLENCODED + "; charset=ISO-8859-1").buildExchange();
        assertFalse(hasNoFormParams(exc));
    }

    @Test
    void queryAndFormParamsAreMerged() throws Exception {
        final var exc = new Request.Builder().post("/dummy?a=1&b=2").body("a=3&c=4").header(CONTENT_TYPE, APPLICATION_X_WWW_FORM_URLENCODED).buildExchange();
        assertEquals(Map.of("a", List.of("1", "3"), "b", List.of("2"), "c", List.of("4")), getQueryAndFormParams(new URIFactory(), exc));
    }

    @Test
    void queryAndFormParamsReadABodyWithoutContentTypeIfItIsAForm() throws Exception {
        final var form = new Request.Builder().post("/dummy?a=1").body("a=3").buildExchange();
        assertEquals(Map.of("a", List.of("1", "3")), getQueryAndFormParams(new URIFactory(), form));

        final var other = new Request.Builder().post("/dummy?a=1").body("a=3&b=50% off").buildExchange();
        assertEquals(Map.of("a", List.of("1")), getQueryAndFormParams(new URIFactory(), other));
    }

    @Test
    void queryAndFormParamsIgnoreOtherBodies() throws Exception {
        final var exc = new Request.Builder().post("/dummy?a=1").body("a=3").header(CONTENT_TYPE, TEXT_PLAIN).buildExchange();
        assertEquals(Map.of("a", List.of("1")), getQueryAndFormParams(new URIFactory(), exc));
    }

    @Test
    void testGetParams() throws Exception {
        Map<String, String> params = getParams(new URIFactory(), excNormal, ERROR);
        assertEquals(3, params.size());
        assertEquals("1", params.get("a"));
        assertEquals("2", params.get("b"));
        assertEquals("abc", params.get("c"));
    }

    @Test
    void getParamsDuplicateErrorStrategy() {
        assertThrows(RuntimeException.class, () -> getParams(new URIFactory(), dupExc, ERROR));
    }

    @Test
    void getParamsDuplicateMergeStrategy() throws Exception {
        assertEquals("2,3", getParams(new URIFactory(), dupExc, MERGE_USING_COMMA).get("a"));
    }

    @Test
    void testParseQueryStringStrat() {
        var x = parseQueryString("", ERROR);
        assertNotNull(x);
        assertEquals(0, x.size());
    }

    @Test
    void testParseQueryStringWithNullStrat() {
        var x = parseQueryString(null, ERROR);
        assertNotNull(x);
        assertEquals(0, x.size());
    }

    @Test
    void testParseQueryString() {
        var x = parseQueryString("");
        assertNotNull(x);
        assertEquals(0, x.size());
    }

    /**
     * A form body may carry a raw CR or LF in a value. The WHATWG form parser keeps it, so the pair must not be lost.
     */
    @ParameterizedTest
    @ValueSource(strings = {"a\nb", "a\rb", "a\r\nb"})
    void valueWithLineBreakIsKept(String value) {
        assertEquals(List.of(value), parseQueryString("x=1&q=" + value).get("q"));
        assertEquals(value, parseQueryString("x=1&q=" + value, ERROR).get("q"));
    }

    @Test
    void testParseQueryStringWithNull() {
        var x = parseQueryString(null);
        assertNotNull(x);
        assertEquals(0, x.size());
    }

    @Test
    void maskQueryValuesKeepsNamesAndMasksValues() {
        assertEquals("/foo?api-key=***&api-key=***", maskQueryValues("/foo?api-key=secret&api-key=secret"));
        assertEquals("/foo?a=***&***&&b=***", maskQueryValues("/foo?a=1&secret&&b="));
        assertEquals("/foo?", maskQueryValues("/foo?"));
        assertEquals("/foo", maskQueryValues("/foo"));
        assertNull(maskQueryValues(null));
    }

    @Test
    void maskQueryValuesMasksUserInfo() {
        assertEquals("http://***@example.com/foo?a=***", maskQueryValues("http://user:password@example.com/foo?a=1"));
        assertEquals("http://***@example.com", maskQueryValues("http://user:p@ss@example.com"));
        assertEquals("http://***@example.com?a=***", maskQueryValues("http://user:password@example.com?a=1"));
        assertEquals("http://example.com/foo@bar?a=***", maskQueryValues("http://example.com/foo@bar?a=1"));
        assertEquals("/foo?url=***", maskQueryValues("/foo?url=http://user:password@example.com"));
        assertEquals("/foo://user@bar", maskQueryValues("/foo://user@bar"));
    }

    @Test
    void uriForLogMasksAndEscapes() {
        assertEquals("/foo\\n?api-key=***", uriForLog("/foo\n?api-key=secret"));
        assertEquals("http://***@example.com/foo", uriForLog("http://user:password@example.com/foo"));
        assertNull(uriForLog(null));
    }

    @Test
    void unparsableUriIsLoggedWithoutQueryValues() throws Exception {
        final var exc = Request.get("/foo").buildExchange();
        exc.getRequest().setUri("/foo?api-key=secret#a\nb"); // only a line break in the fragment fails the URI pattern
        final var log = captureLog(() -> assertThrows(URISyntaxException.class, () -> getParams(new URIFactory(), exc, ERROR)));
        assertTrue(log.contains("URI: /foo?api-key=***"), log.getMessages().toString());
        assertFalse(log.contains("secret"), log.getMessages().toString());
    }

    @Test
    void lineBreakBeforeQueryIsLoggedEscaped() throws Exception {
        final var exc = Request.get("/foo").buildExchange();
        exc.getRequest().setUri("/foo#a\n?api-key=secret"); // the line break stays in the logged part, masking keeps it
        final var log = captureLog(() -> assertThrows(URISyntaxException.class, () -> getParams(new URIFactory(), exc, ERROR)));
        assertTrue(log.contains("URI: /foo#a\\n?api-key=***"), log.getMessages().toString());
        assertTrue(log.getMessages().stream().noneMatch(m -> m.contains("\n")), log.getMessages().toString());
        assertFalse(log.contains("secret"), log.getMessages().toString());
    }
}
