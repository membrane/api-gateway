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

import java.net.IDN;
import java.net.InetAddress;
import java.net.UnknownHostException;

import static com.predic8.membrane.core.openapi.util.Utils.ipv4Pattern;
import static java.net.IDN.USE_STD3_ASCII_RULES;
import static java.util.Locale.ROOT;

/**
 * Checks the string formats {@code email} and {@code idn-email}.
 * <p>
 * {@code email} is a {@code Mailbox} of RFC 5321, section 4.1.2: a dot-string or quoted-string local part,
 * {@code @}, and a domain or an address literal. {@code idn-email} is the same with the RFC 6531 extension:
 * non-ASCII characters are allowed in the local part and in domain labels. A domain label with non-ASCII
 * characters must be a U-label: {@link IDN} converts it to an A-label of at most {@link #MAX_LABEL_LENGTH}
 * characters and back to the same label, ignoring case, and the domain made of A-labels must not exceed
 * {@link #MAX_DOMAIN_LENGTH} characters. {@link IDN} implements IDNA2003 (RFC 3490), not IDNA2008 (RFC 5890),
 * so it rejects code points unassigned in Unicode 3.2 and accepts some symbols IDNA2008 disallows. IDNA2003 maps
 * the letters {@code ß} and {@code ς}, which IDNA2008 allows: a label with them is checked as mapped, and its
 * A-label is the IDNA2008 one, the Punycode of the label itself. The joiners U+200C and U+200D, which IDNA2008
 * allows in some contexts, are rejected.
 * Inputs longer than {@link #MAX_LENGTH} are rejected.
 */
final class EmailAddressFormat {

    /**
     * Longest address: the 256 octets of an RFC 5321 path minus its angle brackets.
     */
    static final int MAX_LENGTH = 254;

    /**
     * Longest local part in octets, RFC 5321 section 4.5.3.1.1.
     */
    static final int MAX_LOCAL_PART_LENGTH = 64;

    /**
     * Longest domain label, RFC 1035 section 2.3.4.
     */
    static final int MAX_LABEL_LENGTH = 63;

    /**
     * Longest domain in its ASCII form: the 255 octets of a DNS name, RFC 1035 section 2.3.4, minus the length
     * octet of the first label and the terminating root label.
     */
    static final int MAX_DOMAIN_LENGTH = 253;

    /**
     * Groups of an IPv6 address that may be written beside {@code ::}: it stands for at least two of the eight,
     * RFC 5321 section 4.1.3.
     */
    private static final int MAX_IPV6_GROUPS_WITH_COMPRESSION = 6;

    private static final int NO_MATCH = -1;

    /**
     * Most hexadecimal digits of an IPv6 group, {@code IPv6-hex} of RFC 5321 section 4.1.3.
     */
    private static final int MAX_IPV6_GROUP_DIGITS = 4;

    private static final String ACE_PREFIX = "xn--";

    // Punycode parameters, RFC 3492 section 5
    private static final int PUNYCODE_BASE = 36;
    private static final int PUNYCODE_TMIN = 1;
    private static final int PUNYCODE_TMAX = 26;
    private static final int PUNYCODE_SKEW = 38;
    private static final int PUNYCODE_DAMP = 700;
    private static final int PUNYCODE_INITIAL_BIAS = 72;
    private static final int PUNYCODE_INITIAL_N = 0x80;

    private EmailAddressFormat() {
    }

    /**
     * @param international true for {@code idn-email}, false for {@code email}
     */
    static boolean isValid(String address, boolean international) {
        if (address.length() > MAX_LENGTH || utf8Length(address, 0, address.length()) > MAX_LENGTH)
            return false;

        final var localPartEnd = localPartEnd(address, international);
        if (localPartEnd == NO_MATCH || localPartEnd >= address.length() || address.charAt(localPartEnd) != '@')
            return false;
        if (utf8Length(address, 0, localPartEnd) > MAX_LOCAL_PART_LENGTH)
            return false;

        final var domainStart = localPartEnd + 1;
        if (domainStart < address.length() && address.charAt(domainStart) == '[')
            return isAddressLiteral(address, domainStart);
        return isDomain(address, domainStart, international);
    }

    /**
     * @return the index after the local part, or {@link #NO_MATCH}
     */
    private static int localPartEnd(String s, boolean international) {
        if (s.startsWith("\""))
            return quotedStringEnd(s, international);
        return dotStringEnd(s, international);
    }

    /**
     * {@code Dot-string = Atom *("." Atom)}, {@code Atom = 1*atext}
     */
    private static int dotStringEnd(String s, boolean international) {
        var i = 0;
        while (true) {
            final var atomStart = i;
            while (i < s.length()) {
                final var c = s.codePointAt(i);
                if (!isAtext(c, international))
                    break;
                i += Character.charCount(c);
            }
            if (i == atomStart)
                return NO_MATCH;
            if (i < s.length() && s.charAt(i) == '.') {
                i++;
                continue;
            }
            return i;
        }
    }

    /**
     * {@code Quoted-string = DQUOTE *QcontentSMTP DQUOTE}, {@code QcontentSMTP = qtextSMTP / quoted-pairSMTP}
     */
    private static int quotedStringEnd(String s, boolean international) {
        var i = 1;
        while (i < s.length()) {
            final var c = s.codePointAt(i);
            if (c == '"')
                return i + 1;
            if (c == '\\') {
                // quoted-pairSMTP = %d92 %d32-126
                if (i + 1 >= s.length() || !isPrintableAscii(s.charAt(i + 1)))
                    return NO_MATCH;
                i += 2;
                continue;
            }
            if (!isQtext(c, international))
                return NO_MATCH;
            i += Character.charCount(c);
        }
        return NO_MATCH;
    }

    /**
     * {@code Domain = sub-domain *("." sub-domain)}, {@code sub-domain = Let-dig [Ldh-str]}
     */
    private static boolean isDomain(String s, int from, boolean international) {
        var i = from;
        // Length of the domain with every U-label replaced by its A-label, including the dots
        var asciiLength = 0;
        while (true) {
            final var labelStart = i;
            var ascii = true;
            while (i < s.length()) {
                final var c = s.codePointAt(i);
                if (!isLetDig(c, international) && c != '-')
                    break;
                ascii &= c < 128;
                i += Character.charCount(c);
            }
            if (i == labelStart)
                return false;
            if (s.charAt(labelStart) == '-' || s.charAt(i - 1) == '-')
                return false;
            final var labelLength = ascii ? i - labelStart : aLabelLength(s.substring(labelStart, i));
            if (labelLength == NO_MATCH || labelLength > MAX_LABEL_LENGTH)
                return false;
            asciiLength += labelLength;
            if (asciiLength > MAX_DOMAIN_LENGTH)
                return false;
            if (i == s.length())
                return true;
            if (s.charAt(i) != '.')
                return false;
            asciiLength++;
            i++;
        }
    }

    /**
     * {@code address-literal = "[" ( IPv4-address-literal / IPv6-address-literal / General-address-literal ) "]"}
     */
    private static boolean isAddressLiteral(String s, int from) {
        if (s.length() - from < 3 || s.charAt(s.length() - 1) != ']')
            return false;
        final var literal = s.substring(from + 1, s.length() - 1);
        if (ipv4Pattern.matcher(literal).matches())
            return true;

        final var colon = literal.indexOf(':');
        if (colon < 1)
            return false;
        final var tag = literal.substring(0, colon);
        final var content = literal.substring(colon + 1);
        // The tag is checked to be ASCII first: equalsIgnoreCase folds non-ASCII letters like U+0130 to "i"
        if (!isStandardizedTag(tag))
            return false;
        if (tag.equalsIgnoreCase("IPv6"))
            return isIpv6Address(content);
        return isGeneralLiteralContent(content);
    }

    /**
     * {@code IPv6-addr} of RFC 5321 section 4.1.3: hexadecimal groups, optionally compressed with {@code ::} and
     * optionally ending in an IPv4 address. The character check excludes zone IDs, which Java would accept.
     * Java also accepts {@code ::} for a single group, groups of more than four digits and IPv4 parts with more
     * than three digits, which RFC 5321 does not.
     */
    private static boolean isIpv6Address(String content) {
        for (var i = 0; i < content.length(); i++) {
            final var c = content.charAt(i);
            if (!isHexDigit(c) && c != ':' && c != '.')
                return false;
        }
        if (content.indexOf(':') < 0 || !isParsableIpv6Address(content))
            return false;
        final var groups = ipv6GroupCount(content);
        if (groups == NO_MATCH)
            return false;
        return !content.contains("::") || groups <= MAX_IPV6_GROUPS_WITH_COMPRESSION;
    }

    /**
     * In brackets, Java parses an IPv6 literal only. There is no DNS lookup.
     */
    private static boolean isParsableIpv6Address(String content) {
        try {
            InetAddress.getByName("[" + content + "]");
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /**
     * @return the number of 16-bit groups written in an IPv6 address Java has parsed, a trailing IPv4 address
     * counting as two, or {@link #NO_MATCH} if a group or the IPv4 address is written with too many digits
     */
    private static int ipv6GroupCount(String content) {
        var groups = 0;
        for (final var part : content.split(":")) {
            if (part.isEmpty())
                continue;
            if (part.indexOf('.') >= 0) {
                if (!ipv4Pattern.matcher(part).matches())
                    return NO_MATCH;
                groups += 2;
                continue;
            }
            if (part.length() > MAX_IPV6_GROUP_DIGITS)
                return NO_MATCH;
            groups++;
        }
        return groups;
    }

    /**
     * A label with non-ASCII characters is a U-label if IDNA converts it to an A-label and back to itself,
     * ignoring case. The round trip rejects labels IDNA would first have to map in another way, like full-width
     * letters or a soft hyphen. Only the comparison ignores case: {@link IDN} gets the label as it is, because it
     * rejects lower-case letters added after Unicode 3.2, like the Cherokee ones, but accepts their upper-case form.
     * A label with {@code ß} or {@code ς} is checked with them mapped by {@link #mapDeviations}, and keeps them in
     * its A-label, as in IDNA2008.
     *
     * @return the length of the A-label, or {@link #NO_MATCH} if the label is no U-label
     */
    private static int aLabelLength(String label) {
        final var mapped = mapDeviations(label);
        try {
            final var aLabel = IDN.toASCII(mapped, USE_STD3_ASCII_RULES);
            // Mapped after lower-casing, which turns a capital sigma at the end of a word into a final sigma
            if (!IDN.toUnicode(aLabel, USE_STD3_ASCII_RULES).toLowerCase(ROOT).equals(mapDeviations(label.toLowerCase(ROOT))))
                return NO_MATCH;
            if (mapped.equals(label))
                return aLabel.length();
            return ACE_PREFIX.length() + punycode(label.toLowerCase(ROOT)).length();
        } catch (IllegalArgumentException e) {
            return NO_MATCH;
        }
    }

    /**
     * Maps {@code ß} to {@code ss} and {@code ς} to {@code σ}, as IDNA2003 does.
     */
    private static String mapDeviations(String label) {
        return label.replace("\u00DF", "ss").replace('\u03C2', '\u03C3');
    }

    /**
     * Punycode encoding, RFC 3492 section 6.3. The input is at most {@link #MAX_LENGTH} characters long, so the
     * arithmetic cannot overflow.
     */
    static String punycode(String input) {
        final var codePoints = input.codePoints().toArray();
        final var out = new StringBuilder();
        for (final var c : codePoints)
            if (c < PUNYCODE_INITIAL_N)
                out.append((char) c);
        final var basicCount = out.length();
        if (basicCount > 0)
            out.append('-');

        var n = PUNYCODE_INITIAL_N;
        var delta = 0;
        var bias = PUNYCODE_INITIAL_BIAS;
        var handled = basicCount;
        while (handled < codePoints.length) {
            var next = Integer.MAX_VALUE;
            for (final var c : codePoints)
                if (c >= n && c < next)
                    next = c;
            delta += (next - n) * (handled + 1);
            n = next;
            for (final var c : codePoints) {
                if (c < n)
                    delta++;
                if (c != n)
                    continue;
                var q = delta;
                for (var k = PUNYCODE_BASE; ; k += PUNYCODE_BASE) {
                    final var t = k <= bias ? PUNYCODE_TMIN : Math.min(k - bias, PUNYCODE_TMAX);
                    if (q < t)
                        break;
                    out.append(punycodeDigit(t + (q - t) % (PUNYCODE_BASE - t)));
                    q = (q - t) / (PUNYCODE_BASE - t);
                }
                out.append(punycodeDigit(q));
                bias = punycodeBias(delta, handled + 1, handled == basicCount);
                delta = 0;
                handled++;
            }
            delta++;
            n++;
        }
        return out.toString();
    }

    /**
     * Bias adaptation, RFC 3492 section 6.1
     */
    private static int punycodeBias(int delta, int numPoints, boolean firstTime) {
        var d = firstTime ? delta / PUNYCODE_DAMP : delta / 2;
        d += d / numPoints;
        var k = 0;
        while (d > ((PUNYCODE_BASE - PUNYCODE_TMIN) * PUNYCODE_TMAX) / 2) {
            d /= PUNYCODE_BASE - PUNYCODE_TMIN;
            k += PUNYCODE_BASE;
        }
        return k + (PUNYCODE_BASE - PUNYCODE_TMIN + 1) * d / (d + PUNYCODE_SKEW);
    }

    private static char punycodeDigit(int digit) {
        return (char) (digit < 26 ? 'a' + digit : '0' + digit - 26);
    }

    /**
     * {@code Standardized-tag = Ldh-str}
     */
    private static boolean isStandardizedTag(String tag) {
        for (var i = 0; i < tag.length(); i++) {
            final var c = tag.charAt(i);
            if (!isLetDig(c, false) && c != '-')
                return false;
        }
        return tag.charAt(tag.length() - 1) != '-';
    }

    /**
     * {@code 1*dcontent}, {@code dcontent = %d33-90 / %d94-126}
     */
    private static boolean isGeneralLiteralContent(String content) {
        if (content.isEmpty())
            return false;
        for (var i = 0; i < content.length(); i++) {
            final var c = content.charAt(i);
            if (c < 33 || c > 126 || (c >= 91 && c <= 93))
                return false;
        }
        return true;
    }

    /**
     * {@code atext} of RFC 5322, plus {@code UTF8-non-ascii} for {@code idn-email}
     */
    private static boolean isAtext(int c, boolean international) {
        if (isAsciiLetterOrDigit(c))
            return true;
        if (c < 128)
            return "!#$%&'*+-/=?^_`{|}~".indexOf(c) >= 0;
        return international && isNonAscii(c);
    }

    /**
     * {@code qtextSMTP = %d32-33 / %d35-91 / %d93-126}, plus {@code UTF8-non-ascii} for {@code idn-email}
     */
    private static boolean isQtext(int c, boolean international) {
        if (c < 128)
            return isPrintableAscii(c) && c != '"' && c != '\\';
        return international && isNonAscii(c);
    }

    /**
     * {@code Let-dig}; for {@code idn-email} also the characters of a U-label
     */
    private static boolean isLetDig(int c, boolean international) {
        if (isAsciiLetterOrDigit(c))
            return true;
        return international && isNonAscii(c);
    }

    private static boolean isAsciiLetterOrDigit(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isHexDigit(int c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isPrintableAscii(int c) {
        return c >= 32 && c <= 126;
    }

    /**
     * A non-ASCII character that can be encoded in UTF-8: no C1 control and no unpaired surrogate.
     */
    private static boolean isNonAscii(int c) {
        return c >= 0xA0 && !(c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE);
    }

    private static int utf8Length(String s, int from, int to) {
        var length = 0;
        for (var i = from; i < to; i++) {
            final var c = s.charAt(i);
            if (c < 0x80)
                length += 1;
            else if (c < 0x800)
                length += 2;
            else if (Character.isHighSurrogate(c) && i + 1 < to && Character.isLowSurrogate(s.charAt(i + 1))) {
                length += 4;
                i++;
            } else
                length += 3;
        }
        return length;
    }
}
