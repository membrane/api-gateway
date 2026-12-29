/* Copyright 2009, 2011 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.util.text.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.net.*;
import java.util.stream.*;

import static com.predic8.membrane.core.util.URLParamUtil.DuplicateKeyOrInvalidFormStrategy.*;
import static com.predic8.membrane.core.util.URLParamUtil.*;
import static com.predic8.membrane.core.util.URLUtil.*;
import static com.predic8.membrane.core.util.text.SerializationUtil.pathEncode;
import static org.junit.jupiter.api.Assertions.*;

public class URLUtilTest {

    @ParameterizedTest
    @CsvSource({
            "http://user:secret@example.com:8080/orders?id=1, http://example.com:8080/orders?id=1",
            "http://user@example.com, http://example.com",
            "http://user:p@ss@example.com/a, http://example.com/a",
            "http://example.com/a@b?mail=x@example.com, http://example.com/a@b?mail=x@example.com",
            "http://example.com, http://example.com",
            "example.com:443, example.com:443",
    })
    void removeUserInfoTest(String url, String expected) {
        assertEquals(expected, removeUserInfo(url));
    }


    @ParameterizedTest
    @CsvSource({
            "http://example.com/a, true",
            "HTTPS://example.com, true",
            "internal://orders, true",
            "/a, false",
            "a, false",
            "*, false",
            "//example.com/a, false",
            "example.com:8080/a, false",
            "a?url=http://example.com, false",
            "'', false",
    })
    void absoluteUrl(String url, boolean expected) {
        assertEquals(expected, isAbsoluteUrl(url));
    }

    @Test
    void schemeAndAuthority() {
        assertEquals("", getSchemeAndAuthority(""));
        assertEquals("", getSchemeAndAuthority("/x//y"));
        assertEquals("", getSchemeAndAuthority("x/https://y"));
        assertEquals("", getSchemeAndAuthority("?a=//b"));
        assertEquals("", getSchemeAndAuthority("1http://y"));
        assertEquals("//y", getSchemeAndAuthority("//y/z"));
        assertEquals("\\/y", getSchemeAndAuthority("\\/y?z"));
        assertEquals("///y", getSchemeAndAuthority("///y#z"));
        assertEquals("https://y", getSchemeAndAuthority("https://y/z"));
        assertEquals("https:y", getSchemeAndAuthority("https:y"));
        assertEquals("https:/", getSchemeAndAuthority("https:/"));
        assertEquals("https://u@y:1", getSchemeAndAuthority("https://u@y:1/z"));
        // a backslash ends the host only in a browser, other clients take everything up to '/' as the authority
        assertEquals("https://y\\@z", getSchemeAndAuthority("https://y\\@z/"));
    }

    @Test
    void slash() {
        assertTrue(isSlash("a/", 1));
        assertTrue(isSlash("a\\", 1));
        assertFalse(isSlash("a/", 0));
        assertFalse(isSlash("a/", 2));
        assertFalse(isSlash("", 0));
    }

    @Test
    void scheme() {
        assertEquals(6, schemeLength("https://y"));
        assertEquals(6, schemeLength("https:"));
        assertEquals(12, schemeLength("a1+b-c.d-e2:x"));
        assertEquals(0, schemeLength(""));
        assertEquals(0, schemeLength(":x"));
        assertEquals(0, schemeLength("1a:x"));
        assertEquals(0, schemeLength("https"));
        assertEquals(0, schemeLength("ht_tps:x"));
        assertEquals(0, schemeLength("/a:b"));
    }

    @Test
    void authority() {
        assertEquals("a", getAuthority("internal:a"));
        assertEquals("a", getAuthority("internal://a"));
        assertEquals("a", getAuthority("a"));
        assertEquals("a", getAuthority("a/b"));
        assertEquals("a", getAuthority("internal:a/b"));
        assertEquals("a", getAuthority("internal://a/b"));
        assertEquals("localhost", getAuthority("http://localhost"));
        assertEquals("localhost:8080", getAuthority("http://localhost:8080"));
        assertEquals("localhost:80", getAuthority("http://localhost:80/foo"));
    }

    @Test
    void authorityEndsAtQueryOrFragment() {
        assertEquals("a", getAuthority("internal://a?x=1"));
        assertEquals("a", getAuthority("internal:a?x=1"));
        assertEquals("a", getAuthority("internal://a#f"));
        assertEquals("a", getAuthority("internal://a?x=/b"));
        assertEquals("a", getAuthority("internal://a/b?x=1"));
        assertEquals("host", getAuthority("http://host?wsdl"));
        assertEquals("host:8080", getAuthority("http://host:8080?wsdl#f"));
        assertEquals("my api", getAuthority("internal://my api?x=1"));
    }

    @Test
    void testCreateQueryString() {
        assertEquals("endpoint=http%3A%2F%2Fnode1.clustera&cluster=c1",
                createQueryString("endpoint", "http://node1.clustera",
                        "cluster", "c1"));
    }

    @Test
    void testParseQueryString() {
        assertEquals("http://node1.clustera", parseQueryString("endpoint=http%3A%2F%2Fnode1.clustera&cluster=c1", ERROR).get("endpoint"));
        assertEquals("c1", parseQueryString("endpoint=http%3A%2F%2Fnode1.clustera&cluster=c1", ERROR).get("cluster"));
    }

    @Test
    void testParamsWithoutValueString() {
        assertEquals("jim", parseQueryString("name=jim&male", ERROR).get("name"));
        assertEquals("", parseQueryString("name=jim&male", ERROR).get("male"));
        assertEquals("", parseQueryString("name=anna&age=", ERROR).get("age"));
    }

    @Test
    void testDecodePath() throws Exception {
        URI u = new com.predic8.membrane.core.util.URI( "/path/to%20my/resource",true);
        assertEquals("/path/to my/resource", u.getPath());
        assertEquals("/path/to%20my/resource", u.getRawPath());
    }

    @Test
    void getPortFromURLTest() throws MalformedURLException {
        assertEquals(2000, getPortFromURL(new URL("http://localhost:2000")));
        assertEquals(80, getPortFromURL(new URL("http://localhost")));
        assertEquals(443, getPortFromURL(new URL("https://api.predic8.de")));
    }

    @Test
    void testGetNameComponent() throws Exception {
        assertEquals("", getNameComponent(new URIFactory(), ""));
        assertEquals("", getNameComponent(new URIFactory(), "/"));
        assertEquals("foo", getNameComponent(new URIFactory(), "foo"));
        assertEquals("foo", getNameComponent(new URIFactory(), "/foo"));
        assertEquals("bar", getNameComponent(new URIFactory(), "/foo/bar"));
        assertEquals("bar", getNameComponent(new URIFactory(), "foo/bar"));
        assertEquals("", getNameComponent(new URIFactory(), "foo/bar/"));
    }

    @Nested
    class PathSeg {

        record Case(Object in, String expected) {
        }

        static Stream<Case> cases() {
            return Stream.of(
                    // null + empties
                    new Case(null, ""),
                    new Case("", ""),

                    // unreserved kept
                    new Case("AZaz09-._~", "AZaz09-._~"),

                    // common reserved characters
                    new Case(" ", "%20"),
                    new Case("a b", "a%20b"),
                    new Case("&", "%26"),
                    new Case("a&b", "a%26b"),
                    new Case("/", "%2F"),
                    new Case("a/b", "a%2Fb"),
                    new Case("?", "%3F"),
                    new Case("#", "%23"),
                    new Case("=", "%3D"),
                    new Case(":", "%3A"),
                    new Case("@", "%40"),
                    new Case(";", "%3B"),
                    new Case(",", "%2C"),
                    new Case("+", "%2B"),

                    // traversal-like input should not create subpaths
                    new Case("../", "..%2F"),
                    new Case("../../admin", "..%2F..%2Fadmin"),

                    // percent must be encoded (prevents smuggling pre-encoded delimiters)
                    new Case("%", "%25"),
                    new Case("%2F", "%252F"),
                    new Case("100% legit", "100%25%20legit"),

                    // control characters (log safety)
                    new Case("a\nb", "a%0Ab"),
                    new Case("a\rb", "a%0Db"),
                    new Case("\t", "%09"),

                    // quotes and braces
                    new Case("\"", "%22"),
                    new Case("'", "%27"),
                    new Case("{", "%7B"),
                    new Case("}", "%7D"),

                    // utf-8
                    new Case("ä", "%C3%A4"),
                    new Case("€", "%E2%82%AC"),
                    new Case("😀", "%F0%9F%98%80"),
                    new Case("日本", "%E6%97%A5%E6%9C%AC"),

                    // non-string object
                    new Case(123, "123")
            );
        }

        @ParameterizedTest(name = "[{index}] in={0} => {1}")
        @MethodSource("cases")
        @DisplayName("pathSeg encodes as RFC3986 path segment")
        void encodesExpected(Case c) {
            assertEquals(c.expected(),  pathEncode(c.in()));
        }

        record AllowedCase(Object in) {
        }

        static Stream<AllowedCase> allowedCases() {
            return Stream.of(
                    new AllowedCase("simple"),
                    new AllowedCase("a/b c?d=e&f#g"),
                    new AllowedCase("../../admin"),
                    new AllowedCase("100% legit"),
                    new AllowedCase("äöü😀\n\r\t")
            );
        }

        @ParameterizedTest(name = "[{index}] allowed charset for in={0}")
        @MethodSource("allowedCases")
        @DisplayName("pathSeg output contains only unreserved characters or percent-escapes")
        void outputAllowedCharactersOnly(AllowedCase c) {
            var out = pathEncode(c.in());
            assertTrue(out.matches("[A-Za-z0-9\\-._~%]*"), out);

            // If '%' appears, it must be followed by two hex digits
            for (int i = 0; i < out.length(); i++) {
                if (out.charAt(i) == '%') {
                    assertTrue(i + 2 < out.length(), "Dangling % at end: " + out);
                    assertTrue(isHex(out.charAt(i + 1)) && isHex(out.charAt(i + 2)),
                            "Invalid percent-escape at pos " + i + ": " + out);
                    i += 2;
                }
            }
        }

        private static boolean isHex(char ch) {
            return (ch >= '0' && ch <= '9') ||
                   (ch >= 'A' && ch <= 'F') ||
                   (ch >= 'a' && ch <= 'f');
        }
    }
}
