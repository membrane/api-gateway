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

import com.predic8.membrane.core.util.ip.IPv6Util;

import static com.predic8.membrane.core.util.NetworkUtil.parseIpLiteral;

public final class URIValidationUtil {

    private URIValidationUtil() {}

    /**
     * @param host an IP literal keeps its brackets, e.g. "[::1]"
     * @param port -1 if there is none or it is empty
     */
    public record HostPort(String host, int port) {}

    public static void validateDigits(String port) {
        if (port == null)
            return;
        for (int i = 0; i < port.length(); i++) {
            if (!isDigit(port.charAt(i)))
                throw new IllegalArgumentException("Invalid port: " + port);
        }
    }

    public static boolean isPchar(char c) {
        // pchar = unreserved / pct-encoded / sub-delims / ":" / "@"
        return isUnreserved(c) || isSubDelims(c) || c == ':' || c == '@';
    }

    public static boolean isUnreserved(char c) {
        return isAlpha(c) || isDigit(c) || c == '-' || c == '.' || c == '_' || c == '~';
    }

    public static boolean isSubDelims(char c) {
        return c == '!' || c == '$' || c == '&' || c == '\'' || c == '(' || c == ')' ||
               c == '*' || c == '+' || c == ',' || c == ';' || c == '=';
    }

    public static boolean isAlpha(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    public static boolean isDigit(char c) {
        return (c >= '0' && c <= '9');
    }

    public static boolean isHex(char c) {
        return (c >= '0' && c <= '9') ||
               (c >= 'A' && c <= 'F') ||
               (c >= 'a' && c <= 'f');
    }

    /**
     * Security focused validation only: host may be a reg-name or IPv4-ish or contain IPv6 literals.
     * Does not validate correctness of IP addresses. Only enforces allowed characters.
     * <p/>
     * Allowed: unreserved, sub-delims, '.', '%', ':', '[', ']'.
     */
    public static void validateHost(String s) {
        if (s == null || s.isEmpty())
            throw new IllegalArgumentException("Host must not be empty.");

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);

            if (c == '%' || c == ':' || c == '[' || c == ']')
                continue;

            if (isUnreserved(c) || isSubDelims(c))
                continue;

            throw new IllegalArgumentException("Invalid character in host: '" + c + "'");
        }
    }

    /**
     * Checks that every <code>%</code> starts a percent-encoded octet: <code>"%" HEXDIG HEXDIG</code> (RFC 3986,
     * section 2.1).
     *
     * @param value     may be null
     * @param component names the URI component in the exception message, e.g. "path"
     * @throws IllegalArgumentException if a <code>%</code> is not followed by two hex digits
     */
    public static void validatePctEncoding(String value, String component) {
        if (value == null) return;
        for (var i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '%') {
                if (i + 2 >= value.length() || !isHex(value.charAt(i + 1)) || !isHex(value.charAt(i + 2))) {
                    throw new IllegalArgumentException("Invalid percent-encoding in %s at index %d".formatted(component, i));
                }
                i += 2;
            }
        }
    }

    /**
     * Parses <code>host [ ":" port ]</code>, the authority without user-info (RFC 3986, section 3.2).
     *
     * @param validateHostCharacters whether a host name is checked with {@link #validateHost(String)}
     * @throws IllegalArgumentException if the host is empty or the value is not of that form
     */
    public static HostPort parseHostPort(String hostAndPort, boolean validateHostCharacters) {
        if (hostAndPort == null)
            throw new IllegalArgumentException("hostAndPort is null.");
        if (isIP6Literal(hostAndPort))
            return parseIpv6(hostAndPort);
        return parseIPv4OrHostname(hostAndPort, validateHostCharacters);
    }

    /**
     * Checks the value of a <code>Host</code> field: <code>uri-host [ ":" port ]</code> (RFC 9112, section 3.2), where
     * the port may be empty. An empty value is valid. Unlike an authority, it has no user-info. A <code>%</code> has to
     * start a percent-encoded octet, also in the zone ID of an IP literal (RFC 6874). An IP literal has to be an IPv6
     * address or an IPvFuture, see {@link #isValidIpLiteral(String)}.
     */
    public static boolean isValidHostFieldValue(String value) {
        if (value.isEmpty())
            return true;
        // Brackets are only allowed around an IP literal
        if (!isIP6Literal(value) && (value.indexOf('[') >= 0 || value.indexOf(']') >= 0))
            return false;
        try {
            validatePctEncoding(value, "Host");
            final var hostPort = parseHostPort(value, true);
            return !isIP6Literal(value) || isValidIpLiteral(hostPort.host());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Checks the syntax of <code>IP-literal = "[" ( IPv6address / IPv6addrz / IPvFuture ) "]"</code> (RFC 3986, section
     * 3.2.2, and RFC 6874, section 2), with <code>IPv6addrz = IPv6address "%25" ZoneID</code>. Expects every
     * <code>%</code> to start a percent-encoded octet.
     * <p>
     * Only the <code>Host</code> field is checked this way: {@link #parseHostPort(String, boolean)} checks the
     * characters of an IP literal only.
     *
     * @param bracketed the IP literal with its brackets, e.g. <code>[::1]</code>
     */
    private static boolean isValidIpLiteral(String bracketed) {
        final var literal = bracketed.substring(1, bracketed.length() - 1);
        if (literal.startsWith("v") || literal.startsWith("V"))
            return isIpFuture(literal);
        final var percent = literal.indexOf('%');
        if (percent >= 0 && !isZoneId(literal.substring(percent)))
            return false;
        final var address = percent < 0 ? literal : literal.substring(0, percent);
        // With a colon, parseIpLiteral parses an IPv6 address only, without a DNS lookup
        return address.contains(":") && parseIpLiteral(address).isPresent();
    }

    /**
     * <code>"%25" ZoneID</code>, with <code>ZoneID = 1*( unreserved / pct-encoded )</code>
     */
    private static boolean isZoneId(String percentAndZone) {
        return percentAndZone.startsWith("%25") && percentAndZone.length() > 3 &&
               percentAndZone.substring(3).chars().allMatch(c -> isUnreserved((char) c) || c == '%');
    }

    /**
     * <code>IPvFuture = "v" 1*HEXDIG "." 1*( unreserved / sub-delims / ":" )</code>
     */
    private static boolean isIpFuture(String literal) {
        final var dot = literal.indexOf('.');
        return dot > 1 && dot < literal.length() - 1 &&
               literal.substring(1, dot).chars().allMatch(c -> isHex((char) c)) &&
               literal.substring(dot + 1).chars().allMatch(c -> isUnreserved((char) c) || isSubDelims((char) c) || c == ':');
    }

    static HostPort parseIPv4OrHostname(String hostAndPort, boolean validateHostCharacters) {
        String host;
        int port;
        int colon = hostAndPort.indexOf(':');
        if (colon >= 0) {
            host = hostAndPort.substring(0, colon);
            String p = hostAndPort.substring(colon + 1);
            port = validatePortDigits(p);
        } else {
            host = hostAndPort;
            port = -1;
        }
        if (host.isEmpty()) {
            throw new IllegalArgumentException("Host must not be empty.");
        }
        if (validateHostCharacters)
            validateHost( host);
        return new HostPort(host, port);
    }

    static HostPort parseIpv6(String hostAndPort) {
        int end = hostAndPort.indexOf(']');
        if (end < 0) {
            throw new IllegalArgumentException("Invalid IPv6 bracket literal: missing ']'.");
        }
        var ipv6 = hostAndPort.substring(0, end + 1);

        if (ipv6.length() <= 2) {
            throw new IllegalArgumentException("Host must not be empty.");
        }

        IPv6Util.validateIP6Address(ipv6);

        int port = parsePort(hostAndPort.substring(end + 1));
        return new HostPort(ipv6, port);
    }

    static boolean isIP6Literal(String hostAndPort) {
        return hostAndPort.startsWith("[");
    }

    static int parsePort(String restOfAuthority) {
        if (restOfAuthority.isEmpty())
            return -1;
        if (restOfAuthority.charAt(0) == ':') {
            return validatePortDigits(restOfAuthority.substring(1));
        } else {
            throw new IllegalArgumentException("Invalid authority: only ':<port>' may follow the IPv6 literal.");
        }
    }

    private static int validatePortDigits(String p) {
        if (p == null || p.isEmpty())
            return -1;

        validateDigits(p);
        int i = Integer.parseInt(p);
        if (i > 65535)
            throw new IllegalArgumentException("Invalid port: '%s'.".formatted(p));
        return i;
    }
}
