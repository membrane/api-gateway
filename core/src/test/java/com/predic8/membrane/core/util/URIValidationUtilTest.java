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

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.predic8.membrane.core.util.URIValidationUtil.*;
import static org.junit.jupiter.api.Assertions.*;

class URIValidationUtilTest {

    @Nested
    class HostPortParsing {

        @Test
        void parsePortWorks() {
            assertEquals(8080, parsePort(":8080"));
            assertEquals(0, parsePort(":0"));
            assertEquals(65535, parsePort(":65535"));
            assertThrows(IllegalArgumentException.class, () -> parsePort(":-1"));
            assertThrows(IllegalArgumentException.class, () -> parsePort(":100000"));
            assertThrows(IllegalArgumentException.class, () -> parsePort(":foo"));
            assertThrows(IllegalArgumentException.class, () -> parsePort("xyz"));
        }

        @Test
        void isIPv6() {
            assertTrue(isIP6Literal("[::1]"));
            assertTrue(isIP6Literal("[::1"));
            assertFalse(isIP6Literal("::1"));
        }

        @Test
        void parseIpv6WithoutPort() {
            final var hp = parseIpv6("[::1]");
            assertEquals("[::1]", hp.host());
            assertEquals(-1, hp.port());
        }

        @Test
        void parseIpv6WithZoneId() {
            final var hp = parseIpv6("[fe80::1%25eth0]:1234");
            assertEquals("[fe80::1%25eth0]", hp.host());
            assertEquals(1234, hp.port());
        }

        @Test
        void parseIpv6InvalidAndEdgeCases() {
            assertThrows(IllegalArgumentException.class, () -> parseIpv6("::1"));
            assertThrows(IllegalArgumentException.class, () -> parseIpv6("[::1"));
            final var hostPort = parseIpv6("[::1]:");
            assertEquals("[::1]", hostPort.host());
            assertEquals(-1, hostPort.port());
            assertThrows(IllegalArgumentException.class, () -> parseIpv6("[::1]:badport"));
        }

        @Test
        void parseHostPortIpv4WithoutPort() {
            final var hp = parseIPv4OrHostname("example.com", false);
            assertEquals("example.com", hp.host());
            assertEquals(-1, hp.port());
        }

        @Test
        void parseHostPortIpv4InvalidAndEdgeCases() {
            assertThrows(IllegalArgumentException.class, () -> parseIPv4OrHostname(":8080", false));
            final var hostPort = parseIPv4OrHostname("example.com:", false);
            assertEquals("example.com", hostPort.host());
            assertEquals(-1, hostPort.port());
            assertThrows(IllegalArgumentException.class, () -> parseIPv4OrHostname("example.com:abc", false));
            assertThrows(IllegalArgumentException.class, () -> parseIPv4OrHostname("host:1:2", false));
        }

        @Test
        void hostCharactersAreOnlyValidatedOnRequest() {
            assertThrows(IllegalArgumentException.class, () -> parseHostPort("exa mple.com:80", true));
            assertEquals("exa mple.com", parseHostPort("exa mple.com:80", false).host());
        }
    }

    @Nested
    class HostFieldValue {

        @ParameterizedTest
        @ValueSource(strings = {"localhost", "localhost:2000", "api.example.com", "192.0.2.1:8080", "[::1]", "[::1]:443",
                "under_score.example", "localhost:", "", "a%41.example", "[fe80::1%25eth0]:80"})
        void valid(String host) {
            assertTrue(isValidHostFieldValue(host));
        }

        @ParameterizedTest
        @ValueSource(strings = {"exa mple.com", "example.com/path", "user@example.com", "example.com:80a", "a:b:c",
                "[::1", "[::1]x", "example.com:-1", "example.com?x", "example.com:65536", "a]b.example", "[]:80"})
        void invalid(String host) {
            assertFalse(isValidHostFieldValue(host));
        }

        /**
         * RFC 3986, section 2.1: <code>%</code> starts a percent-encoded octet, two hex digits.
         */
        @ParameterizedTest
        @ValueSource(strings = {"a%GG.example", "a%", "a%4", "a%4.example", "%:80", "[fe80::1%eth0]"})
        void malformedPercentEncodingIsInvalid(String host) {
            assertFalse(isValidHostFieldValue(host));
        }

        /**
         * RFC 3986, section 3.2.2: in brackets, an IPv6 address, also with a zone ID after <code>%25</code> (RFC 6874), or
         * an IPvFuture.
         */
        @ParameterizedTest
        @ValueSource(strings = {"[2001:db8::1]", "[::ffff:192.0.2.1]:80", "[fe80::1%25en1]", "[fe80::1%25a%2Fb]",
                "[v1.fe80::a+en1]", "[V1F.x]"})
        void ipLiteral(String host) {
            assertTrue(isValidHostFieldValue(host));
        }

        @ParameterizedTest
        @ValueSource(strings = {"[localhost]", "[192.0.2.1]", "[g::1]", "[::1::2]", "[12345::]", "[:::]", "[[::1]",
                "[::1%25]", "[fe80::1%25a!b]", "[fe80::1%41]", "[v.x]", "[v1.]", "[v1x]"})
        void malformedIpLiteralIsInvalid(String host) {
            assertFalse(isValidHostFieldValue(host));
        }
    }
}
