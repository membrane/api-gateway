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

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.lang.Integer.parseInt;
import static java.lang.Long.parseLong;
import static java.net.InetAddress.getByAddress;

public class NetworkUtil {

    private static final Pattern BRACKETED_HOST_PORT_SUFFIX = Pattern.compile(":\\d*");
    // InetAddress ignores any number of leading zeros in each part, e.g. "0127.0.0.0001".
    private static final Pattern IPV4_LITERAL = Pattern.compile("0*\\d{1,3}(\\.0*\\d{1,3}){3}");
    // InetAddress also parses "a.b.c" (16-bit last part), "a.b" (24-bit last part) and "a" (32-bit) as IPv4.
    private static final Pattern IPV4_SHORT_LITERAL = Pattern.compile("0*\\d{1,3}(\\.0*\\d{1,3})?\\.0*\\d{1,8}|0*\\d{1,10}");

    public static Pair<byte[], Integer> readUpTo1KbOfDataFrom(Socket sourceSocket, byte[] buffer) throws IOException {
        int available = sourceSocket.getInputStream().available();
        int offset = 0;
        while (available > 0) {
            if (available > buffer.length - offset) {
                available = buffer.length - offset;

                //noinspection ResultOfMethodCallIgnored
                sourceSocket.getInputStream().read(buffer, offset, available);
                offset += available;
                break;
            } else {
                sourceSocket.getInputStream().read(buffer, offset, available);
                offset += available;
                available = sourceSocket.getInputStream().available();
            }
        }
        return new Pair<>(buffer, offset);
    }

    /**
     * Removes surrounding square brackets from an address literal, if present.
     * Useful for inputs like "[2001:db8::1]" where the brackets are part of the textual form.
     */
    public static String removeBracketsIfPresent(String s) {
        if (s.length() >= 2 && s.charAt(0) == '[' && s.charAt(s.length() - 1) == ']') {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    /**
     * Wraps a bare IPv6 literal in square brackets, so it can be used as a URI authority.
     * IPv4 literals, hostnames, and already-bracketed addresses are left unchanged.
     */
    public static String addBracketsIfIPv6(String host) {
        return (host.contains(":") && !host.startsWith("[")) ? "[" + host + "]" : host;
    }

    /**
     * Removes the port from a host header value like "example.com:8080" or "[::1]:8080".
     * A bracketed IPv6 literal keeps its brackets. Returns null if anything other than
     * a colon followed by optional digits comes after the closing bracket.
     */
    public static @Nullable String hostWithoutPort(String hostHeader) {
        final var closingBracket = hostHeader.startsWith("[") ? hostHeader.indexOf(']') : -1;
        if (closingBracket == -1)
            return hostHeader.split(":")[0];
        final var suffix = hostHeader.substring(closingBracket + 1);
        if (!suffix.isEmpty() && !BRACKETED_HOST_PORT_SUFFIX.matcher(suffix).matches())
            return null;
        return hostHeader.substring(0, closingBracket + 1);
    }

    /**
     * Tells a dotted-quad IPv4 literal from a host name by its shape only, so octets above 255 still count.
     */
    public static boolean isIpv4Literal(String host) {
        return IPV4_LITERAL.matcher(host).matches();
    }

    /**
     * Tells an IP literal from a host name without a DNS lookup. Any value containing a colon counts as an IPv6
     * literal, since host names cannot contain one. IPv4 includes the one-, two- and three-part forms Java accepts, like "10" or "10.1".
     */
    public static boolean isIpLiteral(String host) {
        return host.contains(":") || isIpv4Literal(host) || IPV4_SHORT_LITERAL.matcher(host).matches();
    }

    /**
     * Parses an IP literal as {@link #isIpLiteral} recognizes it. Unlike <code>InetAddress.getByName</code>,
     * it never falls back to a DNS lookup, so a host name or an invalid literal gives an empty result.
     */
    public static Optional<InetAddress> parseIpLiteral(String host) {
        final var unbracketed = removeBracketsIfPresent(host);
        // In brackets, Java parses an IPv6 literal only.
        if (unbracketed.contains(":"))
            return getByLiteral("[" + unbracketed + "]");
        // Java resolves an IPv4-shaped value with a part out of range, like "999.0.0.1", via DNS.
        if (isIpLiteral(host) && ipv4PartsInRange(host))
            return getByLiteral(host);
        return Optional.empty();
    }

    private static boolean ipv4PartsInRange(String host) {
        final var parts = host.split("\\.");
        for (var i = 0; i < parts.length; i++) {
            final var max = i < parts.length - 1 ? 0xFF : (1L << 8 * (5 - parts.length)) - 1;
            if (parseLong(parts[i]) > max)
                return false;
        }
        return true;
    }

    private static Optional<InetAddress> getByLiteral(String literal) {
        try {
            return Optional.of(InetAddress.getByName(literal));
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }


    /**
     * Parses a validated dotted-quad IPv4 literal into a 32-bit int (big endian).
     */
    public static int parseDottedQuadToInt(String s) {
        String[] p = s.split("\\.", 4);
        return (parseInt(p[0]) << 24)
                | (parseInt(p[1]) << 16)
                | (parseInt(p[2]) << 8)
                | parseInt(p[3]);
    }

    /**
     * Converts a 32-bit IPv4 int (big endian) to Inet4Address. (>>> avoids sign extension)
     */
    public static Inet4Address toInet4Address(int ip) {
        byte[] bytes = new byte[]{
                (byte) (ip >>> 24),
                (byte) (ip >>> 16),
                (byte) (ip >>> 8),
                (byte) ip
        };
        try {
            return (Inet4Address) getByAddress(bytes);
        } catch (UnknownHostException e) {
            // length=4 => should never happen
            throw new IllegalStateException(e);
        }
    }

    /**
     * Compares two addresses by the first {@code prefixBits} bits.
     * Works for IPv4 (4 bytes) and IPv6 (16 bytes) as long as both arrays have the same length.
     */
    public static boolean matchesPrefix(byte[] a, byte[] b, int prefixBits) {
        if (a.length != b.length)
            throw new IllegalArgumentException("Address length mismatch: " + a.length + " vs " + b.length);

        if (prefixBits <= 0) return true;
        if (prefixBits >= a.length * 8) {
            for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
            return true;
        }
        int remainingBits = prefixBits % 8;

        for (int i = 0; i < prefixBits / 8; i++) {
            if (a[i] != b[i]) return false;
        }

        if (remainingBits == 0) return true;

        int partialMask = 0xFF << (8 - remainingBits);
        return (a[prefixBits / 8] & partialMask) == (b[prefixBits / 8] & partialMask);
    }
}
