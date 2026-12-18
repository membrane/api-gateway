/* Copyright 2024 predic8 GmbH, www.predic8.com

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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.util.URI.removeDotSegments;
import static com.predic8.membrane.core.util.URIValidationUtil.isHex;
import static com.predic8.membrane.core.util.URIValidationUtil.isUnreserved;
import static java.net.URLDecoder.decode;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Optional.empty;
import static java.util.stream.Collectors.joining;

public class URIUtil {

    /**
     * A Windows drive letter in the path of a file URI, like {@code C:} or {@code C|} (RFC 8089, Appendix E.2).
     * A letter followed by a slash is a directory, like {@code /a/cache}.
     */
    private static final Pattern driveLetterPattern = Pattern.compile("^([a-zA-Z])[:|].*");
    private static final Pattern URI_SCHEME_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:.*");
    private static final Pattern MULTIPLE_SLASHES = Pattern.compile("/{2,}");

    /**
     * A URI scheme of at least two characters, so that a Windows drive letter does not count as one.
     */
    private static final Pattern URI_SCHEME_NOT_DRIVE_LETTER = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]+:");

    /**
     * One slash of a routing path as it may appear in a request target: further slashes and empty segments with
     * path parameters may follow it, like in "/;x//".
     * <p>
     * The quantifiers are possessive, so the matcher does not recurse once per repetition and long runs within the
     * request line limit can't overflow the stack. Giving back never helps a match: what follows is a segment, which
     * starts with neither "/" nor ";", a query or the end of the regex.
     */
    private static final String ROUTING_PATH_SLASH = "/+(?:;[^/?]*+/+)*+";
    private static final String OPTIONAL_PATH_PARAMETERS = "(?:;[^/?]*)?";
    private static final Pattern ENCODED_DELIMITER = Pattern.compile("%(3[bB]|2[fF]|5[cC])");

    /**
     *
     * @param path Filepath like /foo/boo
     * @return
     * @throws URISyntaxException
     */
    public static java.net.URI convertPath2FileURI(String path) throws URISyntaxException {
        return new URI(addFilePrefix(encodePathCharactersForUri(path)));
    }

    /**
     * Decodes the percent-encoded characters of a URI path. Unlike {@link java.net.URLDecoder}, which decodes
     * form data, it keeps {@code +} as a plus.
     */
    public static String decodePath(String path) {
        return decode(path.replace("+", "%2B"), UTF_8);
    }

    public static String encodePathCharactersForUri(String s) {
        return s.replaceAll(" ", "%20").replace("\\", "/");
    }

    private static @NotNull String addFilePrefix(String path) {
        if (!path.startsWith("file:"))
            path = "file:" + path;
        if (path.charAt(5) != '/')
            path = "file:/" + path.substring(5);
        return path;
    }

    public static String convertPath2FilePathString(String path) {
        return encodePathCharactersForUri(addFilePrefix(path));
    }

    /**
     * Removes file protocol from uri
     *
     * @param uri path that can contain file protocol
     * @return path without the file protocol
     */
    public static String pathFromFileURI(URI uri) {
        return pathFromFileURI(uri.getPath());
    }

    /**
     * Removes file protocol from uri and decodes the path once. A {@code +} stays a plus.
     *
     * @param uri path that can contain file protocol
     * @return path without the file protocol
     */
    public static String pathFromFileURI(String uri) {
        return decodePath(processDecodedPart(stripFilePrefix(uri)));
    }

    /**
     * The local file that a location names, as {@code FileSchemaResolver} opens it: decoded once, with {@code +}
     * kept as a plus. {@link com.predic8.membrane.core.resolver.ResolverMap#combine} returns a local file as a
     * {@code file:} URI, as an absolute path with its escapes kept, or as a Windows path; this works for all of
     * them. Use it instead of {@code new File(combine(...))}, which takes the escapes literally and turns a
     * {@code file:} URI into a relative path.
     *
     * @return {@code null} if the location has another scheme, like {@code classpath:} or {@code http:}. A Windows
     * drive letter is not a scheme.
     * @throws IllegalArgumentException if the location contains a malformed escape or is no valid path
     */
    public static @Nullable Path toLocalPath(String location) {
        if (startsWithUriScheme(location) && !location.startsWith("file:"))
            return null;
        return Path.of(pathFromFileURI(location));
    }

    /**
     * Whether the location starts with a URI scheme, like {@code http:}, {@code classpath:} or
     * {@code catalog:animal}. A Windows drive letter like {@code C:} is not a scheme.
     */
    public static boolean startsWithUriScheme(String location) {
        return URI_SCHEME_NOT_DRIVE_LETTER.matcher(location).find();
    }

    /**
     * The path of a file URI with its escapes kept, except {@code %20}, which becomes a space. Readers like
     * {@code FileSchemaResolver} decode a location with {@link #pathFromFileURI(String)} when they open it,
     * so decoding here as well would decode it twice.
     */
    public static String escapedPathFromFileURI(URI uri) {
        return processDecodedPart(uri.getRawPath()).replace("%20", " ");
    }

    private static String processDecodedPart(String path) {
        if (path.charAt(0) != '/')
            return path;
        String p = removeLocalhost(removeLeadingSlashes(path));
        return getPossibleDriveLetter(p).map(driveLetter -> "%s:\\%s".formatted(driveLetter, slashToBackslash(removeDriveLetterAndSlash(p)))).orElseGet(() -> "/" + p);

    }

    static String removeDriveLetterAndSlash(String path) {
        return path.replaceFirst("\\w[:?|/]/*", "");
    }

    static String slashToBackslash(String path) {
        return path.replace('/', '\\');
    }

    static String removeLocalhost(String s) {
        if (s.startsWith("localhost"))
            return s.substring(10);
        return s;
    }

    static String removeLeadingSlashes(String s) {
        return s.replaceAll("^/*", "");
    }

    static Optional<String> getPossibleDriveLetter(String p) {
        var m = driveLetterPattern.matcher(p);
        if (m.matches()) {
            return Optional.of(m.group(1));
        }
        return empty();
    }

    private static String stripFilePrefix(String uri) {
        if (!uri.startsWith("file:"))
            return uri;
        return uri.substring(5); // Remove "file:"
    }

    /**
     * Normalizes the path of an origin-form request target, so that routing, the flow and the forwarded
     * request all see the same path:
     * <ol>
     *     <li>Percent-encoded unreserved characters are decoded (RFC 3986 6.2.2.2), e.g. "/%61dmin" becomes "/admin"
     *     and "/a/%2e%2e/b" becomes "/a/../b". Reserved characters like %2F stay encoded.</li>
     *     <li>The dot-segments "." and ".." are resolved (RFC 3986 6.2.2.3).</li>
     * </ol>
     * The query is left untouched. Other forms (absolute-form, authority-form, asterisk-form) are returned unchanged.
     *
     * @throws IllegalArgumentException if the path contains a malformed percent-escape like "%6" or "%zz"
     */
    public static String normalizeRequestTarget(String uri) {
        if (!uri.startsWith("/"))
            return uri;

        final var queryStart = uri.indexOf('?');
        final var path = decodeUnreserved(queryStart == -1 ? uri : uri.substring(0, queryStart));
        final var query = queryStart == -1 ? "" : uri.substring(queryStart);
        if (!containsDotSegment(path))
            return path + query;

        return removeDotSegments(path) + query;
    }

    /**
     * Tells whether the path of an origin-form request target has path parameters (";...", RFC 3986 3.3) in one of
     * the suspicious sequences that Jakarta Servlet 6.0 (3.5.2) requires a container to reject with 400:
     * <ul>
     *     <li>a dot-segment with parameters, like "/x/..;/admin", which a servlet container resolves to "/admin"</li>
     *     <li>an empty segment with parameters other than the last segment, like "/;x/admin"</li>
     * </ul>
     * A trailing empty segment with parameters, like "/app/;jsessionid=1" from servlet URL rewriting, is fine.
     * Expects a target normalized by {@link #normalizeRequestTarget(String)}, so encoded dots are already decoded.
     */
    public static boolean containsAmbiguousPathParameters(String uri) {
        if (!uri.startsWith("/"))
            return false;

        final var queryStart = uri.indexOf('?');
        final var path = queryStart == -1 ? uri : uri.substring(0, queryStart);
        if (path.indexOf(';') == -1)
            return false;

        final var segments = path.split("/", -1);
        for (var i = 1; i < segments.length; i++) {
            final var parameterStart = segments[i].indexOf(';');
            if (parameterStart == -1)
                continue;

            final var name = segments[i].substring(0, parameterStart);
            if (name.equals(".") || name.equals(".."))
                return true;
            if (name.isEmpty() && i < segments.length - 1)
                return true;
        }
        return false;
    }

    /**
     * Returns the request target that is used to select an API: path parameters are removed and duplicate slashes
     * are merged, e.g. "//api;jsessionid=1//admin?q" becomes "/api/admin?q". Servlet containers and many web
     * servers do the same when they map a request, so a path that differs only in these details must not dodge a
     * more specific API. The forwarded request keeps the target unchanged.
     */
    public static String toRoutingPath(String uri) {
        return mergeSlashes(removePathParameters(uri));
    }

    /**
     * Returns a regular expression that matches the start of a request target whose routing path, see
     * {@link #toRoutingPath(String)}, starts with the routing path of <code>path</code>. E.g. for "/eu//soap" it
     * matches "/eu/soap", "//eu/soap" and "/eu;x=1/soap". So a rewrite of that prefix covers every request target
     * that routing sends to an API with this path.
     * Path parameters of the last segment are not part of the match, so they stay in a request target whose matched
     * part is replaced: "/eu/soap;jsessionid=1" matches up to "soap".
     * A query in <code>path</code> is matched literally, like routing compares it.
     * For other forms than origin-form, <code>path</code> is matched literally.
     */
    public static String routingPathPrefixRegex(String path) {
        final var routingPath = toRoutingPath(path);
        if (!routingPath.startsWith("/"))
            return "^" + Pattern.quote(routingPath);

        // Routing leaves the query as it is, so only the path is split into segments
        final var queryStart = routingPath.indexOf('?');
        final var hasQuery = queryStart != -1;
        final var routingPathWithoutQuery = hasQuery ? routingPath.substring(0, queryStart) : routingPath;

        // A routing path has no empty segments, only the last one is empty if it ends with a slash
        final var segments = routingPathWithoutQuery.substring(1).split("/", -1);
        final var regex = new StringBuilder("^");
        for (var i = 0; i < segments.length; i++) {
            regex.append(ROUTING_PATH_SLASH);
            if (!segments[i].isEmpty())
                regex.append(Pattern.quote(segments[i]));
            // Before a configured query, path parameters of the last segment are part of the match too
            if (i < segments.length - 1 || hasQuery)
                regex.append(OPTIONAL_PATH_PARAMETERS);
        }
        if (hasQuery)
            regex.append(Pattern.quote(routingPath.substring(queryStart)));
        return regex.toString();
    }

    /**
     * Returns the routing paths as backends see them that decode "%3B", "%2F" or "%5C" before they remove path
     * parameters, resolve dot-segments or treat "\" like "/". E.g. "/api%3bx=1/admin", "/api%2f./admin" and
     * "/api%5c./admin" all become "/api/admin". Membrane keeps these characters encoded, see
     * {@link #normalizeRequestTarget(String)}, so such a backend may reach a path that routing would send to
     * another API.
     * Backends differ in which of them they decode, and a decoded character that a backend keeps as data is like one
     * that stays encoded. So every combination is returned: "/api%2fadmin/..%5cpublic" becomes "/api/public" if "\"
     * is a separator, but stays under "/api/admin" if it is data.
     * The query is left untouched.
     *
     * @return the paths that differ from {@link #toRoutingPath(String)}, empty for other forms than origin-form or
     * without any of these escapes
     */
    public static Set<String> toDecodedDelimiterRoutingPaths(String uri) {
        if (!uri.startsWith("/") || uri.indexOf('%') == -1)
            return Set.of();

        final var queryStart = uri.indexOf('?');
        final var encoded = queryStart == -1 ? uri : uri.substring(0, queryStart);
        final var query = queryStart == -1 ? "" : uri.substring(queryStart);

        final var paths = new LinkedHashSet<String>();
        // Each bit of the mask decodes one of ";", "/" and "\", see delimiterBit()
        for (var mask = 1; mask < 8; mask++) {
            final var decodedDelimiters = mask;
            final var path = mergeSlashes(removePathParameters(ENCODED_DELIMITER.matcher(encoded)
                    .replaceAll(m -> (decodedDelimiters & delimiterBit(m.group(1))) != 0 ? decodeDelimiter(m.group(1)) : m.group())));
            paths.add((containsDotSegment(path) ? removeDotSegments(path) : path) + query);
        }
        paths.remove(toRoutingPath(uri));
        return paths;
    }

    private static int delimiterBit(String hex) {
        return switch (hex.toUpperCase()) {
            case "3B" -> 1;
            case "2F" -> 2;
            default -> 4; // 5C
        };
    }

    /**
     * A backslash becomes "/" right away, like for a backend that treats it as a separator.
     */
    private static String decodeDelimiter(String hex) {
        return hex.equalsIgnoreCase("3B") ? ";" : "/";
    }

    /**
     * Merges duplicate slashes in the path of an origin-form request target, e.g. "//api///admin?x=//y" becomes
     * "/api/admin?x=//y". The query is left untouched. Other forms are returned unchanged.
     */
    static String mergeSlashes(String uri) {
        if (!uri.startsWith("/"))
            return uri;

        final var queryStart = uri.indexOf('?');
        final var path = queryStart == -1 ? uri : uri.substring(0, queryStart);
        if (!path.contains("//"))
            return uri;

        final var query = queryStart == -1 ? "" : uri.substring(queryStart);
        return MULTIPLE_SLASHES.matcher(path).replaceAll("/") + query;
    }

    /**
     * Removes the path parameters (";...", RFC 3986 3.3) from every segment of an origin-form request target,
     * e.g. "/api;jsessionid=1/admin?q" becomes "/api/admin?q". Servlet containers ignore them when mapping a
     * request, so routing has to ignore them too. The forwarded request keeps them.
     * The query is left untouched. Other forms are returned unchanged.
     */
    public static String removePathParameters(String uri) {
        if (!uri.startsWith("/"))
            return uri;

        final var queryStart = uri.indexOf('?');
        final var path = queryStart == -1 ? uri : uri.substring(0, queryStart);
        if (path.indexOf(';') == -1)
            return uri;

        final var query = queryStart == -1 ? "" : uri.substring(queryStart);
        return Arrays.stream(path.split("/", -1))
                       .map(URIUtil::removeParameters)
                       .collect(joining("/")) + query;
    }

    private static String removeParameters(String segment) {
        final var parameterStart = segment.indexOf(';');
        return parameterStart == -1 ? segment : segment.substring(0, parameterStart);
    }

    /**
     * A dot-segment always starts directly after a slash.
     */
    private static boolean containsDotSegment(String path) {
        return path.contains("/.");
    }

    /**
     * Decodes percent-encoded unreserved characters (ALPHA, DIGIT, "-", ".", "_", "~"), which are equivalent to
     * their plain form (RFC 3986 2.3). Everything else, including reserved characters like %2F and %3B,
     * stays encoded as it is, since decoding it would change the meaning of the path.
     *
     * @throws IllegalArgumentException if a "%" is not followed by two hex digits. Keeping it would let the
     *                                  decoded characters behind it form a new escape, e.g. "/%6%31dmin" would
     *                                  become "/%61dmin".
     */
    static String decodeUnreserved(String path) {
        if (path.indexOf('%') == -1)
            return path;

        final var sb = new StringBuilder(path.length());
        for (var i = 0; i < path.length(); i++) {
            final var c = path.charAt(i);
            if (c == '%') {
                if (i + 2 >= path.length() || !isHex(path.charAt(i + 1)) || !isHex(path.charAt(i + 2)))
                    throw new IllegalArgumentException("Invalid percent-encoding in path at index %d".formatted(i));

                final var decoded = (char) Integer.parseInt(path, i + 1, i + 3, 16);
                if (isUnreserved(decoded)) {
                    sb.append(decoded);
                    i += 2;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Normalizes the given path or URI and resolves it to an absolute path.
     * This method handles various formats of paths,
     * including filesystem paths, URIs, and paths with potential Windows drive letters.
     * The normalization involves resolving relative components, such as "." or "..",
     * and ensuring the path conforms to a standardized format.
     *
     * @param location the path or URI string to normalize.
     * @return the normalized absolute path or URI as a string.
     * @throws IllegalArgumentException if the input location is null, empty, or contains malformed URI syntax.
     */
    public static String getNormalizedAbsolutePathOrUri(String location) {
        if (location == null || location.isEmpty())
            throw new IllegalArgumentException("location must not be null or empty");

        // Windows drive letter path (e.g., C:\foo or C:/foo)
        if (location.length() >= 2
            && Character.isLetter(location.charAt(0))
            && location.charAt(1) == ':') {
            return normalizeInternal(location);
        }

        // already absolute URI
        if (URI_SCHEME_PATTERN.matcher(location).matches()) {
            return URI.create(location).normalize().toString();
        }

        // ? (Query String) or # (Fragment) are hints of URLs, not filesystem paths
        if (location.contains("?") || location.contains("#") || location.startsWith("//")) {
            return URI.create(location).normalize().toString();
        }

        // filesystem path
        return normalizeInternal(location);
    }

    private static @NotNull String normalizeInternal(String location) {
        return Path.of(location).toAbsolutePath().normalize().toString();
    }

}