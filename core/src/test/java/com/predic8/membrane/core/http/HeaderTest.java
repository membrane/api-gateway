/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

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

import jakarta.activation.MimeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.TEXT_XML;
import static com.predic8.membrane.core.http.MimeType.isBinary;
import static com.predic8.membrane.core.util.HttpTestUtil.convertMessage;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class HeaderTest {

    private final Header header = new Header();

    private Header h1;

    @BeforeEach
    void setUp() {
        header.setContentType("text/xml; charset=utf-8");
        header.add(HOST, "127.0.0.1:2000");
        header.setAccept("application/soap+xml, application/dime, multipart/related, text/*");
        header.setAuthorization("alice", "secret");
        header.add("X-Multiple","foo");
        header.add("X-Multiple","bar");
        header.add("X-Multiple","baz");

        h1 = new Header();

        h1.add(X_FORWARDED_FOR, "192.3.14.1");
        h1.add(X_FORWARDED_FOR, "10.0.0.1");
        h1.add(X_FORWARDED_FOR, "2001:db8:85a3:8d3:1319:8a2e:370:7348");
    }

    @Test
    void getHeader() {
        assertNotNull(header.getFirstValue("ACCEPT"));
        assertNotNull(header.getFirstValue("accept"));
        assertEquals("127.0.0.1:2000", header.getFirstValue("host"));
    }

    @Test
    void authorization() {
        assertEquals("Basic YWxpY2U6c2VjcmV0",
                header.getFirstValue(AUTHORIZATION));
    }

    @Test
    void removeFieldsRemovesAllMatchingFieldsIgnoringCase() {
        var h = new Header();
        h.add("X-Foo", "1");
        h.add("Host", "example.com");
        h.add("x-foo", "2");
        h.add("X-FOO", "3");

        h.removeFields("X-Foo");

        assertNull(h.getFirstValue("X-Foo"));
        assertEquals(1, h.getAllHeaderFields().length);
        assertEquals("example.com", h.getFirstValue("Host"));
    }

    @Test
    void removeFieldsWithSeveralNamesRemovesEveryMatchIgnoringCase() {
        final var h = new Header();
        h.add("X-Foo", "1");
        h.add("Host", "example.com");
        h.add("x-bar", "2");
        h.add("X-FOO", "3");

        h.removeFields(List.of("x-foo", "X-Bar", "X-FOO", "X-Absent"));

        assertEquals(1, h.getAllHeaderFields().length);
        assertEquals("example.com", h.getFirstValue("Host"));
    }

    @Test
    void removeFieldsWithNoNamesKeepsEveryField() {
        final var h = new Header();
        h.add("X-Foo", "1");

        h.removeFields(List.of());

        assertEquals("1", h.getFirstValue("X-Foo"));
    }

    /**
     * RFC 9110 5.3: several field lines form one list, in order. RFC 9110 5.6.1: empty list
     * elements do not count.
     */
    @Test
    void getContentCodingsCombinesFieldLinesAndDropsEmptyElements() {
        assertEquals(List.of(), new Header().getContentCodings());

        final var h = new Header();
        h.add(CONTENT_ENCODING, "");
        h.add(CONTENT_ENCODING, ", gzip,");
        h.add("content-encoding", "br");

        assertEquals(List.of("gzip", "br"), h.getContentCodings());
        assertThrows(UnsupportedOperationException.class, () -> h.getContentCodings().add("zstd"));
    }

    @Test
    void removeFieldsAndUnderscoreAliasesRemovesEverySpelling() {
        var h = new Header();
        h.add("X-Auth-User", "1");
        h.add("X_Auth_User", "2");
        h.add("x-auth_user", "3");
        h.add("X.Auth.User", "4");
        h.add("X~Auth-User", "5");
        h.add("X-AuthUser", "kept");
        h.add("Host", "example.com");

        h.removeFieldsAndUnderscoreAliases("X-Auth-User");

        assertEquals(List.of("X-AuthUser", "Host"), Arrays.stream(h.getAllHeaderFields()).map(f -> f.getHeaderName().toString()).toList());
    }

    @Test
    void getMimeType() throws Exception {
        assertTrue(new MimeType(header.getContentType()).match(TEXT_XML));
    }

    @Test
    @DisplayName("Find containing headers")
    void headerContains() {
        var header = new Header();
        header.setValue("X-Foo", "123");

        assertTrue(header.contains("x-foo"));
        assertFalse(header.contains("x-bar"));
    }

    @Test
    void getCharsetNull() {
        Header header = new Header();
        header.setContentType(TEXT_XML);
        assertNull(header.getCharset());
    }

    @Test
    void stringCharset() {
        Header header = new Header();
        header.setContentType("text/xml ;charset=\"UTF-8\"");
        assertEquals(UTF_8.name(), header.getCharset());
    }

    @Test
    void getCharsetCTNull() {
        assertNull(new Header().getCharset());
    }

    @Test
    void getCharset() {
        header.setContentType("text/xml; charset=utf-8");
        assertEquals(UTF_8.name(), header.getCharset());
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "octet-stream"})
    void isBinaryContentTypeSubtypes(String subtype) {
        assertTrue(isBinary("foo/" + subtype), subtype);
    }

    @ParameterizedTest
    @ValueSource(strings = {"audio", "image", "video"})
    void isBinaryContentTypePrimaryTypes(String primary) {
        assertTrue(isBinary(primary + "/foo"), primary);
    }

    @Test
    void getNormalizedValueFromMultipleHeaders() {
        assertEquals("192.3.14.1,10.0.0.1,2001:db8:85a3:8d3:1319:8a2e:370:7348", h1.getNormalizedValue(X_FORWARDED_FOR));
    }

    @Test
    void getNormalizedValueFromOneHeader() {
        assertEquals("192.3.14.1,10.0.0.1,2001:db8:85a3:8d3:1319:8a2e:370:7348", h1.getNormalizedValue(X_FORWARDED_FOR));
    }

    @Test
    void multipleHeaderWithSameNameNormalized() {
        Header h = new Header();
        h.add("Foo", "1");
        h.add("Foo", "2");
        h.add("Foo", "3");
        assertEquals("1,2,3", h.getNormalizedValue("Foo"));
    }

    @ParameterizedTest
    @CsvSource({
            "'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36', 'Chrome', 90",
            "'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36 Edg/90.0.818.49', 'Chrome', 90",
            "'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36 OPR/75.0.3969.149 SNI/hostname.example.com', 'Chrome', 90",
            "'Mozilla/5.0 (iPhone; CPU iPhone OS 14_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Brave/1.23.1 Chrome/89.0.4389.105', 'Chrome', 89",
            "'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_14_6) AppleWebKit/537.36 (KHTML, like Gecko) Brave Chrome/81.0.4044.113 Safari/537.36', 'Chrome', 81",
            "'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.93 Safari/537.36', 'Chrome', 90",
            "'Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/63.0.3239.132 AOL/11.0 AOLBUILD/11.0.1839 Safari/537.36', 'Chrome', 63",
            "'Mozilla/5.0 (Linux; Android 10; SM-A205U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/89.0.4389.105 Mobile Safari/537.36', 'Chrome', 89",
            "'Mozilla/5.0 (SMART-TV; Linux; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/2.2 Chrome/56.0.2924.0 TV Safari/537.36', 'Chrome', 56",
            "'Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:88.0) Gecko/20100101 Firefox/88.0', 'Firefox', 88",
            "'Mozilla/5.0 (X11; Linux x86_64; rv:88.0) Gecko/20100101 Firefox/88.0', 'Firefox', 88",
            "'Mozilla/5.0 (iPhone; CPU iPhone OS 14_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.0 Mobile/15E148 Safari/604.1', 'Safari', 604",
            "'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.0 Safari/605.1.15 SNI/hostname.example.com', 'Safari', 605",
            "'Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1', 'Safari', 604",
            "'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36 Edg/90.0.818.49', 'Edg', 90",
            "'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36 OPR/75.0.3969.149 SNI/hostname.example.com', 'OPR', 75",
            "'Mozilla/5.0 (iPhone; CPU iPhone OS 14_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.0 Mobile/15E148 Safari/604.1', 'Version', 14",
            "'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.0 Safari/605.1.15 SNI/hostname.example.com', 'Version', 14",
            "'Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1', 'Version', 13",
            "'Mozilla/5.0 (SMART-TV; Linux; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/2.2 Chrome/56.0.2924.0 TV Safari/537.36', 'SamsungBrowser', 2",
            "'Mozilla/5.0 (iPhone; CPU iPhone OS 14_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Brave/1.23.1 Chrome/89.0.4389.105', 'Brave', 1",
            "'Mozilla/5.0 (compatible; BLEXBot/1.0; +https://help.seranking.com/en/blex-crawler)', 'Chrome', -1",
            "'Mozilla/5.0+(compatible; UptimeRobot/2.0; http://www.uptimerobot.com/)', 'Firefox', -1",
            "'Feedbin feed-id:355650 - 1 subscribers', 'Safari', -1",
            "'curl/7.64.1', 'Chrome', -1",
            "'Mozilla/5.0 Chrome Safari', 'Chrome', 0",
            "'Mozilla/5.0 Firefox Gecko', 'Firefox', 0",
            "'Mozilla/5.0 Chrome@90.0 Safari', 'Chrome', -1",
            "'Mozilla/5.0 Firefox#88.0 Gecko', 'Firefox', -1",
            "'Mozilla/5.0 Safari/537.36 Chrome', 'Chrome', -1"
    })
    void getBrowserVersion(String userAgent, String browserID, int expectedVersion) {
        Header h = new Header();
        assertEquals(expectedVersion, h.getBrowserVersion(userAgent, browserID));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:88.0) Gecko/20100101 Firefox/88.0",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36 Edg/90.0.818.49",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.85 Safari/537.36 OPR/75.0.3969.149 SNI/hostname.example.com",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 14_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Brave/1.23.1 Chrome/89.0.4389.105",
            "Mozilla/5.0 (X11; Linux x86_64; rv:88.0) Gecko/20100101 Firefox/88.0",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.0 Safari/605.1.15 SNI/hostname.example.com",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_14_6) AppleWebKit/537.36 (KHTML, like Gecko) Brave Chrome/81.0.4044.113 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/90.0.4430.93 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/63.0.3239.132 AOL/11.0 AOLBUILD/11.0.1839 Safari/537.36"
    })
    void isUserAgentSupportsSNITrue(String userAgent) {
        Header h = new Header();
        h.add(USER_AGENT, userAgent);
        assertTrue(h.isUserAgentSupportsSNI());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mozilla/5.0 (iPhone; CPU iPhone OS 14_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.0 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0 (Linux; Android 10; SM-A205U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/89.0.4389.105 Mobile Safari/537.36",
            "Mozilla/5.0 (SMART-TV; Linux; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/2.2 Chrome/56.0.2924.0 TV Safari/537.36",
            "Mozilla/5.0 (compatible; BLEXBot/1.0; +https://help.seranking.com/en/blex-crawler)",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0+(compatible; UptimeRobot/2.0; http://www.uptimerobot.com/)",
            "Feedbin feed-id:355650 - 1 subscribers",
            "Mozilla/5.0 (Linux; Android 7.0;) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36 (compatible; PetalBot;+https://webmaster.petalsearch.com/site/petalbot)"
    })
    void isUserAgentSupportsSNIFalse(String userAgent) {
        Header h = new Header();
        h.add(USER_AGENT, userAgent);
        assertFalse(h.isUserAgentSupportsSNI());
    }

    @Test
    void isUserAgentSupportsSNIMinimalUserAgent() {
        Header h = new Header();
        h.add(USER_AGENT, "curl/7.64.1");
        assertFalse(h.isUserAgentSupportsSNI());
    }

    @Test
    void isUserAgentSupportsSNIEmptyUserAgent() {
        Header h = new Header();
        h.add(USER_AGENT, "");
        assertFalse(h.isUserAgentSupportsSNI());
    }

    @Test
    void cookieRead() {
        Header h = new Header();
        h.add(COOKIE, "SESSION=abc;");
        assertEquals("abc", h.getFirstCookie("SESSION"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"$Version; SESSION=abc", "$Version, SESSION=abc"})
    void versionWithoutValueIsIgnored(String cookie) {
        final var h = new Header();
        h.add(COOKIE, cookie);
        assertEquals("abc", h.getFirstCookie("SESSION"));
    }

    @Test
    void onlyVersionWithoutValue() {
        final var h = new Header();
        h.add(COOKIE, "$Version");
        assertNull(h.getFirstCookie("SESSION"));
    }

    @Test
    void missingCookie() {
        assertNull(new Header().getFirstCookie("MISSING"));
    }

    @Test
    void multipleCookies() {
        Header h = new Header();
        h.add(COOKIE, "TOKEN=xyz; PATH=/");
        assertEquals("xyz", h.getFirstCookie("TOKEN"));
        assertEquals("/", h.getFirstCookie("PATH"));
    }

    @Test
    void headerNames() {
        assertEquals(new HashSet<>(List.of(CONTENT_TYPE, HOST, ACCEPT, AUTHORIZATION, "X-Multiple")), header.getUniqueHeaderNames());
    }

    @Test
    void valuesAsString() {
        assertEquals("foo, bar, baz", header.getValuesAsString("X-Multiple"));
    }

    @Test
    void unique() {
        Header h = new Header();
        h.add("x-foo", "1");
        h.add("X-Foo", "2");
        h.add("X-Bar", "3");
        h.add("x-Bar","4");
        assertEquals(2, h.getUniqueHeaderNames().size());
        assertEquals("1, 2", h.getValuesAsString("X-Foo"));
        assertEquals("3, 4", h.getValuesAsString("X-BAR"));
    }

    @Nested
    class IsMultipart {
        @Test
        void formDataIsMultipart() {
            var h = new Header();
            h.add("Content-Type", "multipart/form-data; boundary=abc");
            assertTrue(h.isMultipart());
        }

        @Test
        void relatedIsMultipart() {
            var h = new Header();
            h.add("Content-Type", "multipart/related; boundary=abc");
            assertTrue(h.isMultipart());
        }

        @Test
        void mixedIsMultipart() {
            var h = new Header();
            h.add("Content-Type", "multipart/mixed; boundary=abc");
            assertTrue(h.isMultipart());
        }

        @Test
        void isCaseInsensitive() {
            var h = new Header();
            h.add("Content-Type", "Multipart/Form-Data; boundary=abc");
            assertTrue(h.isMultipart());
        }

        @Test
        void jsonIsNotMultipart() {
            var h = new Header();
            h.add("Content-Type", "application/json");
            assertFalse(h.isMultipart());
        }

        @Test
        void missingContentTypeIsNotMultipart() {
            assertFalse(new Header().isMultipart());
        }
    }

    @Nested
    class IsContentTypeAmbiguous {
        @ParameterizedTest
        @ValueSource(strings = {"application/json", "text/xml; charset=utf-8", "multipart/form-data; boundary=abc"})
        void singleParsableTypeIsNotAmbiguous(String contentType) {
            final var h = new Header();
            h.add(CONTENT_TYPE, contentType);
            assertFalse(h.isContentTypeAmbiguous());
        }

        @Test
        void missingContentTypeIsNotAmbiguous() {
            assertFalse(new Header().isContentTypeAmbiguous());
        }

        /**
         * The parameters do not parse, but they change nothing about the content: the type and subtype
         * decide.
         */
        @ParameterizedTest
        @ValueSource(strings = {"application/soap+xml; action=http://x/y", "application/json;;foo=bar", "application/xml; utf-8", "application/json; charset"})
        void typeWithBrokenParametersIsNotAmbiguous(String contentType) {
            final var h = new Header();
            h.add(CONTENT_TYPE, contentType);
            assertFalse(h.isContentTypeAmbiguous());
        }

        @ParameterizedTest
        @ValueSource(strings = {"image/png,application/json", "image/png; charset=utf-8,application/json", "json", "application/", "multipart/form-data;;boundary=abc"})
        void unparsableTypeIsAmbiguous(String contentType) {
            final var h = new Header();
            h.add(CONTENT_TYPE, contentType);
            assertTrue(h.isContentTypeAmbiguous());
        }

        /**
         * Other parsers may skip the broken parameters and keep the charset, which the type and subtype
         * alone do not carry, as Spring's does for <code>application/json;;charset=utf-8</code>.
         */
        @ParameterizedTest
        @ValueSource(strings = {"application/json;;charset=utf-8", "application/xml; charset=ISO-8859-1; action=http://x/y"})
        void charsetAmongBrokenParametersIsAmbiguous(String contentType) {
            final var h = new Header();
            h.add(CONTENT_TYPE, contentType);
            assertTrue(h.isContentTypeAmbiguous());
        }

        @Test
        void severalLinesAreAmbiguous() {
            final var h = new Header();
            h.add(CONTENT_TYPE, "application/json");
            h.add(CONTENT_TYPE, "application/json");
            assertTrue(h.isContentTypeAmbiguous());
        }
    }

    @Nested
    class IsChunked {
        @Test
        void plainChunked() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "chunked");
            assertTrue(h.isChunked());
        }

        @Test
        void caseInsensitive() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "Chunked");
            assertTrue(h.isChunked());
        }

        @Test
        void chunkedAsFinalCoding() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "gzip, chunked");
            assertTrue(h.isChunked());
        }

        @Test
        void chunkedNotFinalCodingIsNotChunkedFramed() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "chunked, gzip");
            assertFalse(h.isChunked());
        }

        @Test
        void otherCodingIsNotChunked() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "gzip");
            assertFalse(h.isChunked());
        }

        @Test
        void missingTransferEncodingIsNotChunked() {
            assertFalse(new Header().isChunked());
        }

        /**
         * RFC 9112 5.2/6.1: repeated field lines are combined into one comma-separated list before
         * the final transfer coding is determined. "chunked, identity" does not end in "chunked",
         * so splitting the two codings over two field lines must not make the message chunked-framed.
         */
        @Test
        void chunkedNotFinalCodingAcrossSeveralFieldsIsNotChunkedFramed() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "chunked");
            h.add(TRANSFER_ENCODING, "identity");
            assertFalse(h.isChunked());
        }

        @Test
        void chunkedAsFinalCodingAcrossSeveralFields() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "gzip");
            h.add(TRANSFER_ENCODING, "chunked");
            assertTrue(h.isChunked());
        }

        /**
         * RFC 9110 5.6.1.2: empty list elements are legal and are ignored, so a trailing
         * separator does not hide the "chunked" in front of it.
         */
        @Test
        void trailingSeparatorIsIgnored() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "gzip, chunked,");
            assertTrue(h.isChunked());
        }

        @Test
        void interiorEmptyCodingIsIgnored() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "gzip,, chunked");
            assertTrue(h.isChunked());
        }

        /**
         * An empty field line contributes an empty list element once the field lines are
         * combined; it must not turn a chunked-framed message into an unframed one.
         */
        @Test
        void emptyFieldAfterChunkedIsIgnored() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "chunked");
            h.add(TRANSFER_ENCODING, "");
            assertEquals("chunked,", h.getNormalizedValue(TRANSFER_ENCODING));
            assertTrue(h.isChunked());
        }

        /**
         * Only empty elements are skipped: "gzip" stays the final coding.
         */
        @Test
        void trailingSeparatorDoesNotSkipANonEmptyFinalCoding() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "chunked, gzip,");
            assertFalse(h.isChunked());
        }

        /**
         * A field line without a value parses into a field whose value is the empty string. It is
         * present, so getValuesAsString reports it, while getNormalizedValue cannot tell it apart
         * from a missing field - which is why Message.rejectIfBodyLengthUndeterminable uses the
         * former.
         */
        @Test
        void emptyFieldIsPresentButCarriesNoCoding() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, "");
            assertEquals("", h.getValuesAsString(TRANSFER_ENCODING));
            assertNull(h.getNormalizedValue(TRANSFER_ENCODING));
            assertFalse(h.isChunked());
        }

        @Test
        void separatorsOnlyIsNotChunked() {
            var h = new Header();
            h.add(TRANSFER_ENCODING, ",");
            assertFalse(h.isChunked());
        }
    }

    @Nested
    class GetContentLength {

        @Test
        void noContentLengthReturnsMinusOne() {
            assertEquals(-1, new Header().getContentLength());
        }

        @Test
        void singleValue() {
            Header h = new Header();
            h.add(CONTENT_LENGTH, "42");
            assertEquals(42, h.getContentLength());
        }

        @Test
        void zero() {
            Header h = new Header();
            h.add(CONTENT_LENGTH, "0");
            assertEquals(0, h.getContentLength());
        }

        @Test
        void duplicateFieldsWithSameValueAreAccepted() {
            Header h = new Header();
            h.add(CONTENT_LENGTH, "42");
            h.add(CONTENT_LENGTH, "42");
            assertEquals(42, h.getContentLength());
        }

        @Test
        void commaListWithSameValueIsAccepted() {
            Header h = new Header();
            h.add(CONTENT_LENGTH, "42, 42");
            assertEquals(42, h.getContentLength());
        }

        @Test
        void duplicateFieldsWithDifferentValuesAreRejected() {
            Header h = new Header();
            h.add(CONTENT_LENGTH, "42");
            h.add(CONTENT_LENGTH, "43");
            assertThrows(MalformedHeaderException.class, h::getContentLength);
        }

        @Test
        void commaListWithDifferentValuesIsRejected() {
            Header h = new Header();
            h.add(CONTENT_LENGTH, "42, 43");
            assertThrows(MalformedHeaderException.class, h::getContentLength);
        }

        @ParameterizedTest
        @ValueSource(strings = {"", " ", "abc", "4a2", "-1", "+42", "0x10", "4.2"})
        void invalidValuesAreRejected(String value) {
            Header h = new Header();
            h.add(CONTENT_LENGTH, value);
            assertThrows(MalformedHeaderException.class, h::getContentLength);
        }

        /**
         * The message is logged and returned in problem details, and a backend may echo a credential as the value.
         */
        @Test
        void invalidValueIsNotQuotedInMessage() {
            final var h = new Header();
            h.add(CONTENT_LENGTH, "secret-token");
            final var e = assertThrows(MalformedHeaderException.class, h::getContentLength);
            assertFalse(e.getMessage().contains("secret-token"), e.getMessage());
        }
    }

    @Nested
    @DisplayName("Parsing a header block, as it arrives on the wire")
    class ParsingAWireHeader {

        /**
         * RFC 9112 5.1: a message whose field line carries whitespace between the field name and
         * the colon must be rejected. The whitespace stays part of the name, so a
         * "Content-Length : 6" field no longer matches Content-Length: Membrane treats the message
         * as body-less while a backend that trims the whitespace reads the declared bytes as a
         * body, and Membrane then parses those same bytes as the next message on the connection.
         */
        @ParameterizedTest
        @ValueSource(strings = {"Content-Length : 6", "Content-Length\t: 6", "Content-Length  : 6"})
        void whitespaceBeforeTheColonIsRejected(String fieldLine) {
            assertThrows(MalformedHeaderException.class, () -> new Header(convertMessage("""
                    %s

                    """.formatted(fieldLine))));
        }

        /**
         * RFC 9112 5.1: a proxy must remove whitespace before the colon from a response instead of
         * rejecting it, so the field is recognized under its real name.
         */
        @ParameterizedTest
        @ValueSource(strings = {"Content-Length : 6", "Content-Length\t: 6", "Content-Length  : 6"})
        void whitespaceBeforeTheColonIsStrippedInAResponse(String fieldLine) throws Exception {
            Header header = new Header(convertMessage("""
                    %s

                    """.formatted(fieldLine)), true);

            assertEquals("6", header.getFirstValue(CONTENT_LENGTH));
            assertEquals(CONTENT_LENGTH, header.getFields().getFirst().getHeaderName().toString());
        }

        /**
         * Stripping only covers whitespace before the colon: a folded continuation line is still
         * rejected in a response, which RFC 9112 5.2 permits a gateway to do.
         */
        @Test
        void lineWithoutAColonIsRejectedInAResponse() {
            assertThrows(MalformedHeaderException.class, () -> new Header(convertMessage("""
                    X-Foo: bar
                    \tbaz

                    """), true));
        }

        /**
         * A field name must be an RFC 9110 token as a whole, not merely free of whitespace before
         * the colon: "Content-Length&lt;VT&gt;" misses Content-Length in Membrane, while a backend
         * that trims with C's isspace() still reads it as one and expects a body.
         */
        @ParameterizedTest
        @ValueSource(strings = {"Content-Length\u000B: 6", "Content-Length\f: 6", "Content-Length\u0000: 6", "X Foo: bar", "X-F\u00F6: bar"})
        void fieldNameThatIsNotATokenIsRejected(String fieldLine) {
            assertThrows(MalformedHeaderException.class, () -> new Header(convertMessage("""
                    %s

                    """.formatted(fieldLine))));
        }

        /**
         * A response only has SP and HTAB stripped before the colon, as RFC 9112 5.1 prescribes;
         * any other stray character still fails the token check.
         */
        @ParameterizedTest
        @ValueSource(strings = {"Content-Length\u000B: 6", "Content-Length\u000B : 6"})
        void fieldNameThatIsNotATokenIsRejectedInAResponse(String fieldLine) {
            assertThrows(MalformedHeaderException.class, () -> new Header(convertMessage("""
                    %s

                    """.formatted(fieldLine)), true));
        }

        @Test
        void fieldNameWithPunctuationTcharsIsAccepted() throws Exception {
            assertEquals("v", new Header(convertMessage("""
                    X-A!#$%&'*+.^_`|~: v

                    """)).getFirstValue("X-A!#$%&'*+.^_`|~"));
        }

        /**
         * The rejection message is logged and echoed in the 400 response, so it must not carry
         * the field-line value: a malformed "Authorization : Basic ..." would leak the credential
         * into the log and back to the client.
         */
        @Test
        void rejectionMessageDoesNotCarryTheFieldValue() {
            MalformedHeaderException e = assertThrows(MalformedHeaderException.class,
                    () -> new Header(convertMessage("""
                            Authorization : Basic c2VjcmV0

                            """)));

            assertFalse(e.getMessage().contains("c2VjcmV0"), e.getMessage());
            assertTrue(e.getMessage().contains("Authorization"), e.getMessage());
        }

        /**
         * A line without a colon has no field name to separate from a value, so nothing of it is
         * echoed - a folded continuation of an Authorization field arrives this way.
         */
        @Test
        void rejectionMessageDoesNotCarryALineWithoutAColon() {
            MalformedHeaderException e = assertThrows(MalformedHeaderException.class,
                    () -> new Header(convertMessage("""
                            Authorization: Basic c2VjcmV0
                            \tbW9yZQ==

                            """)));

            assertFalse(e.getMessage().contains("c2VjcmV0"), e.getMessage());
            assertFalse(e.getMessage().contains("bW9yZQ=="), e.getMessage());
        }

        /**
         * RFC 9110 5.5: a field value with NUL is rejected. A backend that reads the value as a C
         * string ends it at the NUL and sees a different value than Membrane does.
         */
        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void nulInAFieldValueIsRejected(boolean response) {
            final var e = assertThrows(MalformedHeaderException.class, () -> new Header(convertMessage("""
                    X-Api-Key: secret\u0000more

                    """), response));

            assertTrue(e.getMessage().contains("X-Api-Key"), e.getMessage());
            assertFalse(e.getMessage().contains("secret"), e.getMessage());
        }

        @Test
        void maxHeaderFieldsAreAccepted() throws Exception {
            assertEquals(MAX_HEADER_FIELDS, new Header(fields(MAX_HEADER_FIELDS)).getAllHeaderFields().length);
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void moreThanMaxHeaderFieldsAreRejected(boolean response) {
            assertThrows(TooManyHeaderFieldsException.class, () -> new Header(fields(MAX_HEADER_FIELDS + 1), response));
        }

        /**
         * Zero or less turns the limit off, as for the maximum line length.
         */
        @ParameterizedTest
        @ValueSource(ints = {0, -1})
        void noLimitWithZeroOrLessMaxFields(int maxFields) throws Exception {
            assertEquals(MAX_HEADER_FIELDS + 1, new Header(fields(MAX_HEADER_FIELDS + 1), false, maxFields).getAllHeaderFields().length);
        }

        private static InputStream fields(int count) {
            final var sb = new StringBuilder();
            for (var i = 0; i < count; i++)
                sb.append("X-%d: v\n".formatted(i));
            return convertMessage(sb.append("\n").toString());
        }

        /**
         * RFC 9110 5.5 allows a recipient to keep other control characters.
         */
        @Test
        void otherControlCharacterInAFieldValueIsAccepted() throws Exception {
            assertEquals("a\u001Bb", new Header(convertMessage("""
                    X-Foo: a\u001Bb

                    """)).getFirstValue("X-Foo"));
        }

        /**
         * Whitespace after the colon is the optional whitespace RFC 9112 5.1 allows, so rejecting
         * the whitespace before the colon must not start rejecting this too.
         */
        @Test
        void whitespaceAfterTheColonIsAccepted() throws Exception {
            assertEquals("example.com", new Header(convertMessage("""
                    Host:\texample.com

                    """)).getFirstValue(HOST));
        }
    }

    @Nested
    @DisplayName("Parsing a header block, as a MIME parser hands it over")
    class ParsingABlock {

        @Test
        void fieldsAreReadInOrder() throws IOException {
            Header parsed = new Header("Content-Type: image/png\r\nX-Other: value\r\n\r\n");

            assertEquals(2, parsed.getAllHeaderFields().length);
            assertEquals("image/png", parsed.getContentType());
            assertEquals("value", parsed.getFirstValue("X-Other"));
        }

        @Test
        @DisplayName("A folded field is joined back together instead of throwing")
        void foldedFieldIsUnfolded() throws IOException {
            Header parsed = new Header("X-Folded: first\r\n\tsecond\r\nX-Other: value\r\n\r\n");

            assertEquals(2, parsed.getAllHeaderFields().length);
            assertEquals("first\tsecond", parsed.getFirstValue("X-Folded"));
            assertEquals("value", parsed.getFirstValue("X-Other"));
        }

        @Test
        void aFoldedFieldCanSpanSeveralLines() throws IOException {
            Header parsed = new Header("Content-Disposition: form-data;\r\n name=\"logo\";\r\n filename=\"a.png\"\r\n\r\n");

            assertEquals(1, parsed.getAllHeaderFields().length);
            assertEquals("form-data; name=\"logo\"; filename=\"a.png\"",
                    parsed.getFirstValue("Content-Disposition"));
        }

        @Test
        @DisplayName("A continuation line before any field belongs to nothing and is dropped")
        void leadingContinuationIsDropped() throws IOException {
            Header parsed = new Header(" orphaned\r\nX-Other: value\r\n\r\n");

            assertEquals(1, parsed.getAllHeaderFields().length);
            assertEquals("value", parsed.getFirstValue("X-Other"));
        }

        @Test
        @DisplayName("A line that is neither a field nor a continuation is rejected")
        void lineWithoutColonIsRejected() {
            final var e = assertThrows(IOException.class, () -> new Header("X-Other: value\r\ngarbage\r\n\r\n"));

            assertEquals("Malformed multipart part header: a line has no colon.", e.getMessage());
        }
    }

    @Test
    void sanitization() {
        Header h = new Header();

        h.add("X-CRLF", "value\r\nInjected: evil");
        h.add("X-CR", "value\rInjected: evil");
        h.add("X-LF", "value\nInjected: evil");
        h.add("X-NUL", "value\u0000Injected");
        assertEquals("value\\r\\nInjected: evil", h.getFirstValue("X-CRLF"));
        assertEquals("value\\rInjected: evil", h.getFirstValue("X-CR"));
        assertEquals("value\\nInjected: evil", h.getFirstValue("X-LF"));
        assertEquals("value\\0Injected", h.getFirstValue("X-NUL"));

        h.add("X-Bar", "ok");
        h.setValue("X-Bar", "evil\r\nInjected: x");
        assertEquals("evil\\r\\nInjected: x", h.getFirstValue("X-Bar"));

        HeaderField field = h.getAllHeaderFields()[0];
        field.setValue("evil\r\nInjected: x");
        assertEquals("evil\\r\\nInjected: x", field.getValue());

        h.add("X-Normal", "regular value");
        assertEquals("regular value", h.getFirstValue("X-Normal"));
    }

    @Nested
    class SetValue {

        @Test
        void collapsingDuplicatesPreservesOrderOfOtherFields() {
            Header h = new Header();
            h.add("A", "a");
            h.add("Dup", "1");
            h.add("B", "b");
            h.add("Dup", "2");
            h.add("C", "c");
            h.add("D", "d");

            h.setValue("Dup", "new");

            assertEquals(List.of("A: a", "Dup: new", "B: b", "C: c", "D: d"), fields(h));
        }

        @Test
        void collapsingTrailingDuplicatesPreservesOrderOfOtherFields() {
            Header h = new Header();
            h.add("Dup", "1");
            h.add("A", "a");
            h.add("Dup", "2");
            h.add("Dup", "3");
            h.add("B", "b");
            h.add("C", "c");

            h.setValue("Dup", "new");

            assertEquals(List.of("Dup: new", "A: a", "B: b", "C: c"), fields(h));
        }

        /**
         * RFC 9110 §5.3: the order of field lines with the same name is significant.
         */
        @Test
        void collapsingDuplicatesPreservesOrderOfSameNamedFields() {
            Header h = new Header();
            h.add("Dup", "1");
            h.add("Dup", "2");
            h.add("Set-Cookie", "a=1");
            h.add("Set-Cookie", "b=2");

            h.setValue("Dup", "new");

            assertEquals(List.of("Dup: new", "Set-Cookie: a=1", "Set-Cookie: b=2"), fields(h));
        }

        private static List<String> fields(Header h) {
            return Arrays.stream(h.getAllHeaderFields())
                    .map(f -> f.getHeaderName() + ": " + f.getValue())
                    .toList();
        }
    }

    @Nested
    class IsConnectionClose {

        @ParameterizedTest
        @ValueSource(strings = {"close", "Close", "close, X-Foo", "keep-alive, close", "X-Foo,close"})
        void closeAmongTheOptions(String value) {
            final var h = new Header();
            h.add(CONNECTION, value);
            assertTrue(h.isConnectionClose());
        }

        @ParameterizedTest
        @ValueSource(strings = {"keep-alive", "X-Foo", "closed", "keep-alive, X-Close"})
        void noCloseOption(String value) {
            final var h = new Header();
            h.add(CONNECTION, value);
            assertFalse(h.isConnectionClose());
        }

        @Test
        void noConnectionField() {
            assertFalse(new Header().isConnectionClose());
        }

        @Test
        void closeInALaterLine() {
            final var h = new Header();
            h.add(CONNECTION, "X-Foo");
            h.add(CONNECTION, "close");
            assertTrue(h.isConnectionClose());
        }

        @ParameterizedTest
        @ValueSource(strings = {"close", "close, X-Foo", "keep-alive, close"})
        void proxyConnectionClose(String value) {
            final var h = new Header();
            h.add(PROXY_CONNECTION, value);
            assertTrue(h.isProxyConnectionClose());
        }

        @Test
        void proxyConnectionKeepAlive() {
            final var h = new Header();
            h.add(PROXY_CONNECTION, "keep-alive");
            assertFalse(h.isProxyConnectionClose());
        }
    }

    @Nested
    class RemoveFieldsNamedInConnection {

        @Test
        void removesNamedFieldsOfEveryConnectionLineIgnoringCase() {
            final var h = new Header();
            h.add(CONNECTION, "close, X-Hop");
            h.add(CONNECTION, "x-other");
            h.add("x-hop", "1");
            h.add("X-Other", "2");
            h.add("X-Other", "3");
            h.add("X-Kept", "4");

            h.removeFieldsNamedInConnection();

            assertNull(h.getFirstValue("X-Hop"));
            assertNull(h.getFirstValue("X-Other"));
            assertEquals("4", h.getFirstValue("X-Kept"));
            assertEquals(List.of("close, X-Hop", "x-other"), h.getValues(new HeaderName(CONNECTION)).stream().map(HeaderField::getValue).toList());
        }

        /**
         * Membrane reads these itself: the fixed hop-by-hop fields for its own connections, the framing of the body
         * that was already read, and Host for routing.
         */
        @ParameterizedTest
        @ValueSource(strings = {CONNECTION, KEEP_ALIVE, PROXY_CONNECTION, "TE", "Trailer", UPGRADE, CONTENT_LENGTH, TRANSFER_ENCODING, HOST})
        void keepsFieldsMembraneReadsItself(String name) {
            final var h = new Header();
            h.add(CONNECTION, name);
            h.add(name, "value");

            h.removeFieldsNamedInConnection();

            assertNotNull(h.getFirstValue(name));
        }

        /**
         * A front proxy that passes the client's <code>Connection</code> on unchanged must not lose the forwarding
         * fields it added: Membrane and the backend base trust decisions on them.
         */
        @ParameterizedTest
        @ValueSource(strings = {X_FORWARDED_FOR, X_FORWARDED_HOST, X_FORWARDED_PROTO, "Forwarded", "x-forwarded-for"})
        void keepsForwardingFieldsOfAFrontProxy(String name) {
            final var h = new Header();
            h.add(CONNECTION, "keep-alive, " + name);
            h.add(name, "value");

            h.removeFieldsNamedInConnection();

            assertEquals("value", h.getFirstValue(name));
        }

        @Test
        void withoutConnectionNothingIsRemoved() {
            final var h = new Header();
            h.add("X-Kept", "1");

            h.removeFieldsNamedInConnection();

            assertEquals("1", h.getFirstValue("X-Kept"));
        }
    }

    @Nested
    class RemoveHopByHopFieldsExcept {

        @Test
        void removesEveryFixedHopByHopFieldButTheKeptOnes() {
            final var h = hopByHopFieldsAnd("close, X-Foo");

            h.removeHopByHopFieldsExcept(CONNECTION, "upgrade");

            assertEquals("close, X-Foo", h.getFirstValue(CONNECTION));
            assertEquals("websocket", h.getFirstValue(UPGRADE));
            assertAll(Stream.of(KEEP_ALIVE, PROXY_CONNECTION, "TE", "Trailer")
                    .map(name -> () -> assertNull(h.getFirstValue(name), name)));
            assertEquals("1", h.getFirstValue("X-Kept"));
        }

        @Test
        void withoutExceptionsRemovesThemAll() {
            final var h = hopByHopFieldsAnd("close");

            h.removeHopByHopFieldsExcept();

            assertAll(HOP_BY_HOP_HEADERS.stream().map(name -> () -> assertNull(h.getFirstValue(name), name)));
            assertEquals("1", h.getFirstValue("X-Kept"));
        }

        private static Header hopByHopFieldsAnd(String connection) {
            final var h = new Header();
            h.add(CONNECTION, connection);
            h.add(KEEP_ALIVE, "timeout=5");
            h.add(PROXY_CONNECTION, "keep-alive");
            h.add("TE", "trailers");
            h.add("Trailer", "X-Checksum");
            h.add(UPGRADE, "websocket");
            h.add("X-Kept", "1");
            return h;
        }
    }

    @Nested
    class ReplaceConnection {

        @Test
        void replacesEveryLineWithTheGivenOptions() {
            final var h = new Header();
            h.add(CONNECTION, "keep-alive, X-Foo");
            h.add(CONNECTION, "Upgrade");

            h.replaceConnection(UPGRADE);

            assertEquals(List.of(UPGRADE), h.getValues(new HeaderName(CONNECTION)).stream().map(HeaderField::getValue).toList());
        }

        @Test
        void withoutOptionsRemovesConnection() {
            final var h = new Header();
            h.add(CONNECTION, "close, X-Foo");

            h.replaceConnection();

            assertNull(h.getFirstValue(CONNECTION));
        }
    }

    @Nested
    class GetHopByHopHeaders {

        private static final Set<String> FIXED = Set.of("connection", "keep-alive", "proxy-connection", "te", "trailer", "upgrade");

        @Test
        void fixedFieldsWithoutConnection() {
            assertEquals(FIXED, new Header().getHopByHopHeaders());
        }

        @Test
        void fieldsNamedInEveryConnectionLineInLowerCase() {
            final var h = new Header();
            h.add(CONNECTION, "Upgrade, X-Hop");
            h.add(CONNECTION, "x-other");
            final var expected = new HashSet<>(FIXED);
            expected.addAll(List.of("x-hop", "x-other"));
            assertEquals(expected, h.getHopByHopHeaders());
        }
    }

    @Nested
    class ParseKeepAliveHeader {

        @Test
        void timeoutAndMax() {
            assertEquals(5, parseKeepAliveHeader("timeout=5, max=100", TIMEOUT));
            assertEquals(100, parseKeepAliveHeader("timeout=5, max=100", MAX));
        }

        @Test
        void missingParameter() {
            assertEquals(-1, parseKeepAliveHeader("timeout=5", MAX));
        }

        @Test
        void timeoutOverflow() {
            assertEquals(-1, parseKeepAliveHeader("timeout=99999999999999999999", TIMEOUT));
        }

        @Test
        void maxOverflow() {
            assertEquals(-1, parseKeepAliveHeader("max=99999999999999999999", MAX));
        }
    }

    @Nested
    class RemoveCookie {

        @Test
        void keepsOtherCookies() {
            header.add(COOKIE, "a=1; SESSIONID=abc; b=2");
            header.removeCookie("SESSIONID");
            assertEquals("a=1; b=2", header.getFirstValue(COOKIE));
        }

        @Test
        void removesEmptyField() {
            header.add(COOKIE, "SESSIONID=abc");
            header.add(COOKIE, "theme=dark");
            header.removeCookie("SESSIONID");
            assertEquals(1, header.getNumberOf(COOKIE));
            assertEquals("theme=dark", header.getFirstValue(COOKIE));
        }

        @Test
        void removesEveryOccurrence() {
            header.add(COOKIE, "SESSIONID=abc;SESSIONID=def; x=SESSIONID");
            header.removeCookie("SESSIONID");
            assertEquals("x=SESSIONID", header.getFirstValue(COOKIE));
        }

        @Test
        void doesNotMatchPrefix() {
            header.add(COOKIE, "SESSIONID2=abc");
            header.removeCookie("SESSIONID");
            assertEquals("SESSIONID2=abc", header.getFirstValue(COOKIE));
        }

        @Test
        void removesSeveralNames() {
            header.add(COOKIE, "a=1; SESSIONID=abc; b=2; c=3");
            header.add(COOKIE, "a=4");
            header.removeCookies(Set.of("SESSIONID", "a", "missing"));
            assertEquals(1, header.getNumberOf(COOKIE));
            assertEquals("b=2; c=3", header.getFirstValue(COOKIE));
        }

        /**
         * The parser of getFirstCookie also separates cookies by ",", as a front proxy that joins several
         * Cookie lines may send them.
         */
        @Test
        void commaSeparatedCookie() {
            header.add(COOKIE, "theme=dark, SESSIONID=abc");
            header.removeCookie("SESSIONID");
            assertNull(header.getFirstCookie("SESSIONID"));
            assertEquals("theme=dark", header.getFirstValue(COOKIE));
        }

        @Test
        void keepsCommaInQuotedValue() {
            header.add(COOKIE, "a=\"x,y\"; SESSIONID=abc");
            header.removeCookie("SESSIONID");
            assertEquals("a=\"x,y\"", header.getFirstValue(COOKIE));
        }

        /**
         * Recipients disagree on whether a quote hides a ";", so the whole field is removed.
         */
        @ParameterizedTest
        @ValueSource(strings = {"q=\"; SESSIONID=abc", "q=\"; SESSIONID=abc; r=\"", "SESSIONID=abc; q=\"; SESSIONID=def"})
        void removesFieldWithCookieAfterQuote(String cookie) {
            header.add(COOKIE, cookie);
            header.add(COOKIE, "theme=dark");
            header.removeCookie("SESSIONID");
            assertEquals("theme=dark", header.getValuesAsString(COOKIE));
        }

        /**
         * Only the named cookie is cut out, so an unquoted comma in the value of another cookie stays. If "," and ";"
         * surround the cookie, ";" is kept: a backend would read <i>a=1, b=2</i> as one cookie.
         */
        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
                "pref=a,b; SESSIONID=x | pref=a,b",
                "SESSIONID=x; pref=a,b | pref=a,b",
                "pref=a,b;c=1; SESSIONID=x;d=2 | pref=a,b;c=1;d=2",
                "a=1,SESSIONID=x; b=2 | a=1; b=2",
                "a=1; SESSIONID=x, b=2 | a=1; b=2",
                "a=1,SESSIONID=x,b=2 | a=1,b=2"})
        void leavesTheRestOfTheFieldUnchanged(String cookie, String expected) {
            header.add(COOKIE, cookie);
            header.removeCookie("SESSIONID");
            assertEquals(expected, header.getFirstValue(COOKIE));
        }

        @ParameterizedTest
        @ValueSource(strings = {"theme=dark,SESSIONID=abc", "theme=dark; @SESSIONID=abc", "theme=dark;,SESSIONID=abc", "theme=dark; =SESSIONID=abc", "$Version=1; SESSIONID=abc"})
        void noSpellingTheParserAcceptsIsKept(String cookie) {
            header.add(COOKIE, cookie);
            assertEquals("abc", header.getFirstCookie("SESSIONID"));
            header.removeCookie("SESSIONID");
            assertNull(header.getFirstCookie("SESSIONID"));
        }

        @Test
        void nameStartingWithASeparator() {
            header.add(COOKIE, "theme=dark; /SESSIONID=abc");
            header.removeCookie("/SESSIONID");
            assertEquals("theme=dark", header.getFirstValue(COOKIE));
        }

        @ParameterizedTest
        @ValueSource(strings = {"name=M\u00fcller", "n\u00e4me=1", "name=\"M\u00fcller\"", "name=a\u0001b"})
        void keepsCookiesWithOtherCharacters(String other) {
            header.add(COOKIE, "SESSIONID=abc; " + other);
            header.add(COOKIE, other);
            header.removeCookies(Set.of("SESSIONID"));
            assertEquals(List.of(other, other), header.getValues(new HeaderName(COOKIE)).stream().map(HeaderField::getValue).toList());
        }

        /**
         * A field in which the parser does not find the cookie, e.g. after a cookie with an empty value, must not
         * reach the backend with it either: another field may hold the cookie the gateway authenticates with.
         */
        @ParameterizedTest
        @ValueSource(strings = {"a=; SESSIONID=abc", "a; SESSIONID=abc", "a=\"\"; SESSIONID=abc"})
        void removesNamedPairEvenWhereTheParserMissesIt(String cookie) {
            header.add(COOKIE, "SESSIONID=abc");
            header.add(COOKIE, cookie);
            header.removeCookie("SESSIONID");
            assertTrue(header.getValues(new HeaderName(COOKIE)).stream().noneMatch(field -> field.getValue().contains("SESSIONID")),
                    header.toString());
        }
    }
}
