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

package com.predic8.membrane.core.openapi.util;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.time.*;
import java.util.stream.*;

import static com.predic8.membrane.core.openapi.util.EmailAddressFormat.*;
import static org.junit.jupiter.api.Assertions.*;

class EmailAddressFormatTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "nobody@example.com",
            "foo@bar",
            "a@b",
            "first.last@example.com",
            "user+tag@example.com",
            "!#$%&'*+-/=?^_`{|}~@example.com",
            "UPPER@EXAMPLE.COM",
            "user@sub-domain.example.com",
            "user@123.example",
            "\"a b\"@example.com",
            "\"\"@example.com",
            "\"a@b\"@example.com",
            "\"quote\\\"d\"@example.com",
            "\"back\\\\slash\"@example.com",
            "user@[192.0.2.1]",
            "user@[IPv6:2001:db8::1]",
            "user@[ipv6:2001:db8::1]",
            "user@[IPv6:1:2:3:4:5:6:7:8]",
            "user@[IPv6:::1]",
            "user@[IPv6:::ffff:192.0.2.1]",
            "user@[IPv6:2001:db8::192.0.2.1]",
            "user@[IPv6:1:2:3:4:5:6::]",
            "user@[IPv6:::3:4:5:6:7:8]",
            "user@[IPv6:1:2:3::4:192.0.2.1]",
            "user@[x-tag:some!content]",
    })
    void valid(String address) {
        assertTrue(isValid(address, false), address);
        assertTrue(isValid(address, true), address);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "foo",
            "foo.bar",
            "@example.com",
            "user@",
            "foo@bar@baz",
            "Joe <joe@example.com>",
            "<joe@example.com>",
            "joe@example.com (Joe)",
            " joe@example.com",
            "joe@example.com ",
            "a@b, c@d;",
            ".user@example.com",
            "user.@example.com",
            "us..er@example.com",
            "user@example.com.",
            "user@.example.com",
            "user@exa..mple.com",
            "user@-example.com",
            "user@example-.com",
            "user@exa_mple.com",
            "us er@example.com",
            "us(er@example.com",
            "us\\er@example.com",
            "\"unclosed@example.com",
            "\"a\"b@example.com",
            "\"a\"@@example.com",
            "\"a\rb\"@example.com",
            "\"a\\\u0001\"@example.com",
            "\"trailing\\",
            "user@[192.0.2.1",
            "user@[]",
            "user@[300.0.0.1]",
            "user@[IPv6:not-an-address]",
            "user@[IPv6:]",
            "user@[IPv6:1:2:3]",
            "user@[IPv6:12345::1]",
            "user@[IPv6:00001::1]",            // a group has at most four digits, whatever its value
            "user@[IPv6:1::00000]",
            "user@[IPv6:::ffff:0192.0.2.1]",   // Snum has at most three digits
            "user@[IPv6:1::2::3]",
            "user@[IPv6:1:2:3:4:5:6:7:8:9]",
            "user@[IPv6:fe80::1%1]",
            "user@[IPv6:1:2:3:4:5:6::8]",      // "::" must stand for at least two groups
            "user@[IPv6:1:2:3:4:5:6:7::]",
            "user@[IPv6:::2:3:4:5:6:7:8]",
            "user@[IPv6:1:2:3:4::5:192.0.2.1]",
            "user@[IPv6:::ffff:300.0.2.1]",
            "user@[IPv6:2001:db8::1 ]",
            "user@[\u0130Pv6:::1]",       // dotted capital I, folds to "i" in equalsIgnoreCase
            "user@[:content]",
            "user@[tag-:content]",
            "user@[tag:]",
            "user@[tag:a]b]",
            "user\u0000@example.com",
            "user@example.com\n",
    })
    void invalid(String address) {
        assertFalse(isValid(address, false), address);
        assertFalse(isValid(address, true), address);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "jürgen@example.com",
            "user@müller.example",
            "用户@例子.广告",
            "\"jü rgen\"@example.com",
            "\uD83D\uDE00@example.com",
            "user@stra\u00DFe.de",             // sharp s, mapped to "ss" by IDNA2003 but valid in IDNA2008
            "user@\u03B5\u03BB\u03BB\u03B7\u03BD\u03B9\u03BA\u03CC\u03C2.example", // final sigma, likewise
    })
    void nonAsciiOnlyInIdnEmail(String address) {
        assertFalse(isValid(address, false), address);
        assertTrue(isValid(address, true), address);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "us\u0085er@example.com",       // C1 control
            "us\uD800er@example.com",       // unpaired high surrogate
            "us\uDC00er@example.com",       // unpaired low surrogate
            "user@ex\uD800ample.com",
            "user@ex\u00A0ample.com",       // no-break space
            "user@\uD83D\uDE00.example",     // emoji
            "user@ex\u00ADample.com",       // soft hyphen, mapped away by IDNA
            "user@\uFF45xample.com",        // full-width letter, mapped by IDNA
    })
    void invalidNonAsciiInIdnEmail(String address) {
        assertFalse(isValid(address, true), address);
    }

    @Test
    void internationalLabelLengthCountsALabel() {
        // "xn--" + 59 * "a" + "-kva" = 67 characters, but only 60 characters as a U-label
        assertFalse(isValid("user@" + "a".repeat(59) + "\u00FC.example", true));
        assertTrue(isValid("user@" + "a".repeat(54) + "\u00FC.example", true));
    }

    @Test
    void labelWithDeviationCharacterCountsIdna2008ALabel() {
        // "xn--" + 56 * "a" + "-lqe" = 64 characters as IDNA2008 A-label, but 58 characters mapped to "ss"
        assertFalse(isValid("user@" + "a".repeat(56) + "\u00DF.example", true));
        assertTrue(isValid("user@" + "a".repeat(55) + "\u00DF.example", true));
    }

    @ParameterizedTest
    @CsvSource({
            "stra\u00DFe, strae-oqa",
            "b\u00FCcher, bcher-kva",
            "\u03B5\u03BB\u03BB\u03B7\u03BD\u03B9\u03BA\u03CC\u03C2, qxaegecap6byf",
            "\u4F8B\u5B50, fsqu00a",
            "example, example-",
    })
    void punycodeEncoding(String label, String expected) {
        assertEquals(expected, punycode(label));
    }

    @Test
    void domainLengthCountsALabels() {
        // "\u00FC" is the A-label "xn--tda": 98 octets of UTF-8, but 258 characters of ASCII
        assertFalse(isValid("u@" + "\u00FC.".repeat(32) + "de", true));
        assertTrue(isValid("u@" + "\u00FC.".repeat(31) + "de", true));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "user@M\u00FCller.example",
            "user@M\u00DCLLER.example",
            "user@\u00C9COLE.example",
            "user@GR\u00DC\u00DFE.example",                // together with sharp s
            "user@\u039F\u0394\u039F\u03A3.example",      // Java lower-cases the last sigma to a final sigma
            "user@\u13E3\u13B3\u13A9.example",            // Cherokee, IDNA2003 does not know the lower-case letters
    })
    void upperCaseInInternationalLabel(String address) {
        assertTrue(isValid(address, true), address);
    }

    @Test
    void localPartLength() {
        assertTrue(isValid("a".repeat(MAX_LOCAL_PART_LENGTH) + "@example.com", false));
        assertFalse(isValid("a".repeat(MAX_LOCAL_PART_LENGTH + 1) + "@example.com", false));
    }

    @Test
    void localPartLengthCountsUtf8Octets() {
        assertTrue(isValid("ü".repeat(MAX_LOCAL_PART_LENGTH / 2) + "@example.com", true));
        assertFalse(isValid("ü".repeat(MAX_LOCAL_PART_LENGTH / 2 + 1) + "@example.com", true));
    }

    @Test
    void labelLength() {
        assertTrue(isValid("user@" + "a".repeat(MAX_LABEL_LENGTH) + ".example", false));
        assertFalse(isValid("user@" + "a".repeat(MAX_LABEL_LENGTH + 1) + ".example", false));
    }

    @Test
    void totalLength() {
        final var domain = ("a".repeat(MAX_LABEL_LENGTH) + ".").repeat(3);
        final var longest = "u@" + domain + "d".repeat(MAX_LENGTH - 2 - domain.length());
        assertEquals(MAX_LENGTH, longest.length());
        assertTrue(isValid(longest, false));
        assertFalse(isValid(longest + "d", false));
    }

    @Test
    void totalLengthCountsUtf8Octets() {
        final var address = "u@" + ("ü".repeat(31) + ".").repeat(5) + "example";
        assertTrue(address.length() <= MAX_LENGTH);
        assertFalse(isValid(address, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"", "\"\t", "\" \t", "a.", "a@", "\"\\ "})
    void invalidLongInput(String prefix) {
        assertRejectedInTime((prefix + " \t".repeat(MAX_LENGTH)).substring(0, MAX_LENGTH));
    }

    /**
     * Inputs of the maximum length that are invalid only at their end, so they are read completely.
     */
    @ParameterizedTest
    @MethodSource
    void invalidAtTheEnd(String address) {
        assertEquals(MAX_LENGTH, address.length());
        assertRejectedInTime(address);
    }

    static Stream<String> invalidAtTheEnd() {
        return Stream.of(
                "\"" + " ".repeat(MAX_LENGTH - 1),
                "a.".repeat(MAX_LENGTH / 2),
                "u@" + "a.".repeat(MAX_LENGTH / 2 - 1));
    }

    private static void assertRejectedInTime(String address) {
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            for (var i = 0; i < 10_000; i++) {
                assertFalse(isValid(address, false));
                assertFalse(isValid(address, true));
            }
        });
    }

    @Test
    void longInputIsRejectedBeforeParsing() {
        assertTimeoutPreemptively(Duration.ofSeconds(1),
                () -> assertFalse(isValid("a".repeat(10_000_000) + "@example.com", false)));
    }
}
