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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;

import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.util.URIUtil.*;
import static java.util.Optional.empty;
import static java.util.Optional.of;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

/**
 * Unfortunately the file: protocol is
 * See
 * - <a href="https://stackoverflow.com/questions/7857416/file-uri-scheme-and-relative-files">File Uri Scheme and Relative Files</a>
 * - <a href="https://en.wikipedia.org/wiki/File_URI_scheme">File URI scheme</a>
 */
@SuppressWarnings("CommentedOutCode")
public class URIUtilTest {

    /**
     * Used to keep the tests and to try different URI or URIUtils implementations
     */
    static Function<String, String> converter;

    @BeforeAll
    static void setup() {
        converter = s -> {
            try {
                //  Keep comment to test other implementations
                //  return new URI(Paths.get(s).normalize().getFileName().toString()).getPath();
                //  return new URIFactory().create(s).getPath();
                return pathFromFileURI(s);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
    }

    @Test
    void uriSchemeButNotDriveLetter() {
        assertTrue(startsWithUriScheme("catalog:animal"));
        assertTrue(startsWithUriScheme("classpath:/schemas/a.json"));
        assertTrue(startsWithUriScheme("http://example.com/a.json"));
        assertFalse(startsWithUriScheme("C:\\schemas\\a.json"));
        assertFalse(startsWithUriScheme("C:/schemas/a.json"));
        assertFalse(startsWithUriScheme("schemas/a.json"));
        assertFalse(startsWithUriScheme("/schemas/a.json"));
    }

    @Test
    void plain() {
        assertEquals("foo", converter.apply("foo"));
    }

    @Test
    void onlyProtocol() {
        assertEquals("foo", converter.apply("file:foo"));
    }

    @Test
    void oneSlash() {
        assertEquals("/foo", converter.apply("file:/foo"));
    }

    /**
     * Two slashes are officially not allowed but used often
     */
    @Test
    void twoSlash() {
        assertEquals("/foo", converter.apply("file://foo"));
    }

    @Test
    void threeSlash() {
        assertEquals("/foo", converter.apply("file:///foo"));
    }

    @Test
    void localhost() {
        assertEquals("/foo", converter.apply("file://localhost/foo"));
    }

    @Test
    void winColon() {
        assertEquals("C:\\foo", converter.apply("file://C:/foo"));
    }

    /**
     * #3941: a letter followed by a slash is a directory, not a drive.
     */
    @Test
    void winSlash() {
        assertEquals("/C/foo", converter.apply("file://C/foo"));
    }

    @Test
    void winSlashThree() {
        assertEquals("/C/foo", pathFromFileURI("file:///C/foo"));
    }

    @Test
    void winPipe() {
        assertEquals("C:\\foo", pathFromFileURI("file:///C|/foo"));
    }

    // file://localhost/c:/WINDOWS/clock.avi

    /**
     * <a href="https://en.wikipedia.org/wiki/File_URI_scheme">File URI scheme</a>
     */
    @Test
    void casesFromWikipedia() {
        assertEquals("/etc/fstab", pathFromFileURI("file://localhost/etc/fstab"));
        assertEquals("/etc/fstab", pathFromFileURI("file:///etc/fstab"));
        assertEquals("/etc/fstab", pathFromFileURI("file:/etc/fstab"));

        assertEquals("c:\\WINDOWS\\clock.avi", pathFromFileURI("file://localhost/c:/WINDOWS/clock.avi"));
        assertEquals("c:\\WINDOWS\\clock.avi", pathFromFileURI("file:///c:/WINDOWS/clock.avi"));

        assertEquals("/path/to/the file.txt", pathFromFileURI("file://localhost/path/to/the%20file.txt"));

        assertEquals("c:\\path\\to\\the file.txt", pathFromFileURI("file:///c:/path/to/the%20file.txt"));

    }

    @Test
    void plusInFileLocationIsAPlus() {
        assertEquals("/opt/conf/a+b.xsd", pathFromFileURI("file:///opt/conf/a+b.xsd"));
        assertEquals("/opt/conf/a+b.xsd", pathFromFileURI("/opt/conf/a+b.xsd"));
    }

    /**
     * {@link com.predic8.membrane.core.resolver.ResolverMap#combine} returns an absolute path with escapes kept,
     * or a {@code file:} URI. Both name the file that the file resolver opens.
     */
    @Test
    void localPathOfCombinedLocations() {
        assertEquals(Path.of("/opt/conf/cache-v1"), toLocalPath("/opt/conf/cache%2Dv1"));
        assertEquals(Path.of("/opt/conf/cache-v1"), toLocalPath("file:/opt/conf/cache%2Dv1"));
        assertEquals(Path.of("/opt/conf/cache v1"), toLocalPath("file:/opt/conf/cache%20v1"));
        assertEquals(Path.of("/opt/conf/cache v1"), toLocalPath("/opt/conf/cache v1"));
        assertEquals(Path.of("/opt/conf/cache+v1"), toLocalPath("/opt/conf/cache+v1"));
        assertEquals(Path.of("/opt/conf/cache+v1"), toLocalPath("file:///opt/conf/cache+v1"));
    }

    /**
     * #3941: a one-letter top-level directory is no Windows drive.
     */
    @Test
    void oneLetterTopLevelDirectoryIsNoDrive() {
        assertEquals("/a/cache", pathFromFileURI("/a/cache"));
        assertEquals("/a/cache", pathFromFileURI("file:/a/cache"));
        assertEquals("/a/cache", pathFromFileURI("file:///a/cache"));
        assertEquals("/a/x.xsd", escapedPathFromFileURI(URI.create("file:/a/x.xsd")));
        assertEquals(Path.of("/a/cache"), toLocalPath("/a/cache"));
        assertEquals("/1/cache", pathFromFileURI("/1/cache"));
        assertEquals("/_/cache", pathFromFileURI("/_/cache"));
        assertEquals("/1:/cache", pathFromFileURI("/1:/cache"));
        assertEquals("/_:/cache", pathFromFileURI("file:///_:/cache"));
    }

    @Test
    void localPathOfOtherSchemeIsNull() {
        assertNull(toLocalPath("classpath:/conf/cache"));
        assertNull(toLocalPath("http://example.com/cache"));
        assertNull(toLocalPath("internal:/cache"));
    }

    @Test
    @EnabledOnOs(WINDOWS)
    void localPathOfWindowsLocations() {
        assertEquals(Path.of("C:\\conf\\cache-v1"), toLocalPath("C:\\conf\\cache%2Dv1"));
        assertEquals(Path.of("C:\\conf\\cache+v1"), toLocalPath("file:///C:/conf/cache+v1"));
    }

    @Test
    void leadingSlashes() {
        assertEquals("foo", removeLeadingSlashes("foo"));
        assertEquals("foo", removeLeadingSlashes("/foo"));
        assertEquals("foo", removeLeadingSlashes("//foo"));
        assertEquals("foo", removeLeadingSlashes("///foo"));
        assertEquals("a/b", removeLeadingSlashes("/a/b"));
    }

    @Test
    void getDriveLetters() {
        assertEquals(empty(), getPossibleDriveLetter("foo"));
        assertEquals(empty(), getPossibleDriveLetter("c/foo"));
        assertEquals(of("c"), getPossibleDriveLetter("c:foo"));
        assertEquals(of("c"), getPossibleDriveLetter("c|foo"));
        assertEquals(of("c"), getPossibleDriveLetter("c|"));
        assertEquals(empty(), getPossibleDriveLetter(""));
    }

    @Test
    void removeLocalhost() {
        assertEquals("foo", URIUtil.removeLocalhost("foo"));
        assertEquals("foo", URIUtil.removeLocalhost("localhost/foo"));
    }

    @Test
    void backslashesWindows() {
        assertEquals("a", URIUtil.slashToBackslash("a"));
        assertEquals("\\", URIUtil.slashToBackslash("/"));
        assertEquals("\\\\", URIUtil.slashToBackslash("//"));
        assertEquals("a\\b\\c", URIUtil.slashToBackslash("a/b/c"));
    }

    @Test
    void driveLetterAndSlash() {
        assertEquals("b", removeDriveLetterAndSlash("a/b"));
        assertEquals("foo", removeDriveLetterAndSlash("C/foo"));
        assertEquals("b", removeDriveLetterAndSlash("a:/b"));
        assertEquals("b", removeDriveLetterAndSlash("a|b"));
        assertEquals("b", removeDriveLetterAndSlash("a|/b"));
    }

    @Test
    void decodeUnreservedTest() {
        assertEquals("/a/../b", decodeUnreserved("/a/%2e%2e/b"));
        assertEquals("/a/../b", decodeUnreserved("/a/%2E%2e/b"));
        assertEquals("/a/../b", decodeUnreserved("/a/.%2e/b"));
        assertEquals("/a/./b", decodeUnreserved("/a/%2e/b"));
        assertEquals("/a/...", decodeUnreserved("/a/%2e%2e%2e"));
        assertEquals("/a/file.txt", decodeUnreserved("/a/file%2etxt"));
        assertEquals("/admin", decodeUnreserved("/%61dmin"));
        assertEquals("/Admin", decodeUnreserved("/%41dmin"));
        assertEquals("/~-_09", decodeUnreserved("/%7E%2d%5f%30%39"));

        // Reserved and other characters stay encoded as they are
        assertEquals("/a%2f..%2Fb", decodeUnreserved("/a%2f%2e%2e%2Fb"));
        assertEquals("/a%3bb%25c%20d%3F", decodeUnreserved("/a%3bb%25c%20d%3F"));
        assertEquals("/%C3%A4", decodeUnreserved("/%C3%A4"));

        // %25 is not decoded, so a double-encoded character stays double-encoded
        assertEquals("/%2561", decodeUnreserved("/%2561"));

        assertEquals("/", decodeUnreserved("/"));
    }

    @Test
    void decodeUnreservedRejectsMalformedEscapes() {
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/a%zz"));
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/a%6"));
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/a%"));
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/a%g1"));
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/a%1g"));

        // Decoding the characters behind a malformed escape would create a new escape like %61 or %2E
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/%6%31dmin"));
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/%%361dmin"));
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/x/%2%45%2%45/admin"));

        // Only ASCII hex digits are accepted, Character.digit() would also accept e.g. fullwidth digits
        assertThrows(IllegalArgumentException.class, () -> decodeUnreserved("/%６１dmin"));
    }

    @Test
    void containsAmbiguousPathParametersTest() {
        // Dot-segments with parameters
        assertTrue(containsAmbiguousPathParameters("/x/..;/admin"));
        assertTrue(containsAmbiguousPathParameters("/x/..;a=b;c=d/admin"));
        assertTrue(containsAmbiguousPathParameters("/x/.;/admin"));
        assertTrue(containsAmbiguousPathParameters("/x/..;"));
        assertTrue(containsAmbiguousPathParameters("/..;/admin"));

        // Empty segments with parameters before another segment
        assertTrue(containsAmbiguousPathParameters("/;x/admin"));
        assertTrue(containsAmbiguousPathParameters("/;/admin"));
        assertTrue(containsAmbiguousPathParameters("/api/;x/admin"));

        assertFalse(containsAmbiguousPathParameters("/admin"));
        assertFalse(containsAmbiguousPathParameters("/admin;jsessionid=1"));
        assertFalse(containsAmbiguousPathParameters("/app/;jsessionid=1"));
        assertFalse(containsAmbiguousPathParameters("/;jsessionid=1"));
        assertFalse(containsAmbiguousPathParameters("/x/a;b=c/y"));
        assertFalse(containsAmbiguousPathParameters("/x/...;/y"));
        assertFalse(containsAmbiguousPathParameters("/x/..a;/y"));
        assertFalse(containsAmbiguousPathParameters("/x/..%3b/y")); // An encoded ';' does not start parameters
        assertFalse(containsAmbiguousPathParameters("/x?p=/..;/admin"));
        assertFalse(containsAmbiguousPathParameters("http://h/..;/admin"));
    }

    @Test
    void removePathParametersTest() {
        assertEquals("/api/admin", removePathParameters("/api;x/admin"));
        assertEquals("/api/admin", removePathParameters("/api;a=b;c=d/admin;e"));
        assertEquals("/app/", removePathParameters("/app/;jsessionid=1"));
        assertEquals("/api/admin?q=a;b", removePathParameters("/api;x/admin?q=a;b"));
        assertEquals("/a%3bb", removePathParameters("/a%3bb"));
        assertEquals("/api/admin", removePathParameters("/api/admin"));
        assertEquals("*", removePathParameters("*"));
        assertEquals("http://h/a;b", removePathParameters("http://h/a;b"));
    }

    @Test
    void mergeSlashesTest() {
        assertEquals("/admin", mergeSlashes("//admin"));
        assertEquals("/api/admin/", mergeSlashes("//api///admin//"));
        assertEquals("/admin?x=//y", mergeSlashes("//admin?x=//y"));
        assertEquals("/api/admin", mergeSlashes("/api/admin"));
        assertEquals("*", mergeSlashes("*"));
        assertEquals("http://h//a", mergeSlashes("http://h//a"));
    }

    @Test
    void toRoutingPathTest() {
        assertEquals("/api/admin?q=a;b", toRoutingPath("//api;jsessionid=1//admin?q=a;b"));
        assertEquals("/admin", toRoutingPath("/;x/admin"));
        assertEquals("/app/", toRoutingPath("/app/;jsessionid=1"));
        assertEquals("/api/admin", toRoutingPath("/api/admin"));
    }

    @Test
    void routingPathPrefixRegexMatchesWhatRoutingMatches() {
        for (var configured : List.of("/eu/soap", "/eu//soap", "/eu;v=1/soap", "//eu/soap/", "/eu/soap?q=/", "/eu/soap/?q")) {
            var regex = Pattern.compile(routingPathPrefixRegex(configured));
            for (var target : List.of("/eu/soap", "/eu//soap", "//eu/soap", "/eu;x=1/soap", "/eu/;x/soap",
                    "/eu/soap/", "/eu/soap//orders", "/eu/soap;j=1/", "/eu/soap?q", "/eu/soa", "/eu/so;x/ap",
                    "/eux/soap", "/x/eu/soap", "/eu/soap%2f", "/EU/soap", "/eu/soap?q=//orders", "/eu/soap?q=;a/",
                    "/eu/soap;j=1?q=/x", "/eu/soap?q", "/eu/soap//?q", "/eu/soap/;x?q")) {
                assertEquals(toRoutingPath(target).startsWith(toRoutingPath(configured)), regex.matcher(target).find(),
                        "configured %s, request %s".formatted(configured, target));
            }
        }
    }

    @Test
    void routingPathPrefixRegexReplacesOnlyTheRoutingPrefix() {
        var regex = Pattern.compile(routingPathPrefixRegex("/eu/soap"));
        assertEquals("/b", regex.matcher("/eu//soap").replaceFirst("/b"));
        assertEquals("/b", regex.matcher("/eu;x=1/soap").replaceFirst("/b"));
        assertEquals("/b;jsessionid=1?q", regex.matcher("/eu/soap;jsessionid=1?q").replaceFirst("/b"));
        assertEquals("/b//orders", regex.matcher("/eu/soap//orders").replaceFirst("/b"));
        assertEquals("/b/orders", Pattern.compile(routingPathPrefixRegex("/eu/soap?q=/")).matcher("/eu/soap?q=//orders").replaceFirst("/b"));
        assertEquals("/b/;x", Pattern.compile(routingPathPrefixRegex("/eu/soap/")).matcher("/eu//soap//;x").replaceFirst("/b/"));
    }

    @Test
    void routingPathPrefixRegexQuotesSpecialCharacters() {
        var regex = Pattern.compile(routingPathPrefixRegex("/a.b/(c)"));
        assertTrue(regex.matcher("/a.b//(c)").find());
        assertFalse(regex.matcher("/axb/(c)").find());
    }

    @Test
    void routingPathPrefixRegexMatchesLongRunsWithoutRecursion() {
        final var regex = Pattern.compile(routingPathPrefixRegex("/eu/soap"));
        assertEquals("/b", regex.matcher("/eu" + "/".repeat(100_000) + "soap").replaceFirst("/b"));
        assertEquals("/b", regex.matcher("/eu" + "/;".repeat(100_000) + "/soap").replaceFirst("/b"));
        assertEquals("/b", regex.matcher("/eu" + "/;x".repeat(100_000) + "/soap").replaceFirst("/b"));
    }

    @Test
    void toDecodedDelimiterRoutingPathTest() {
        assertEquals(Set.of("/api/admin"), toDecodedDelimiterRoutingPaths("/api%3bx=1/admin"));
        assertEquals(Set.of("/api/admin"), toDecodedDelimiterRoutingPaths("/api%3Bx=1/admin"));
        assertEquals(Set.of("/api/admin"), toDecodedDelimiterRoutingPaths("/api%2f./admin"));
        assertEquals(Set.of("/api/admin"), toDecodedDelimiterRoutingPaths("/api%5C./admin"));
        assertEquals(Set.of("/admin"), toDecodedDelimiterRoutingPaths("/asd%2f..%2fadmin"));
        assertEquals(Set.of("/a/b?q=%2F%3B%5C"), toDecodedDelimiterRoutingPaths("/a%2Fb?q=%2F%3B%5C")); // The query is not decoded

        // Every combination of decoded and kept delimiters
        assertEquals(Set.of("/api/admin/..%5cpublic", "/public", "/api/public"), toDecodedDelimiterRoutingPaths("/api%2fadmin/..%5cpublic"));
        assertEquals(Set.of("/api/admin/..%3bx/public", "/public", "/api/public"), toDecodedDelimiterRoutingPaths("/api%2fadmin/..%3bx/public"));

        // Nothing differs from the routing path
        assertEquals(Set.of(), toDecodedDelimiterRoutingPaths("/a%20b")); // Other escapes stay encoded
        assertEquals(Set.of(), toDecodedDelimiterRoutingPaths("//api;x//admin"));
        assertEquals(Set.of(), toDecodedDelimiterRoutingPaths("*"));
    }

    @Test
    void normalizeRequestTargetTest() {
        assertEquals("/", normalizeRequestTarget("/"));
        assertEquals("/", normalizeRequestTarget("/./"));
        assertEquals("/a/b/c/", normalizeRequestTarget("/a/./b/./c/./"));
        assertEquals("/b", normalizeRequestTarget("/a/../b"));
        assertEquals("/b", normalizeRequestTarget("/../../b"));
        assertEquals("/a/", normalizeRequestTarget("/a/b/.."));
        assertEquals("/b", normalizeRequestTarget("/a/%2e%2E/b"));
        assertEquals("/b", normalizeRequestTarget("/a/.%2e/b"));
        assertEquals("/a/b", normalizeRequestTarget("/a/%2e/b"));
        assertEquals("/a/.b/..c", normalizeRequestTarget("/a/.b/..c"));
        assertEquals("/a/file.txt", normalizeRequestTarget("/a/file%2etxt"));
        assertEquals("/admin", normalizeRequestTarget("/%61dmin"));
        assertEquals("/admin", normalizeRequestTarget("/x/%2e%2e/%61dmin"));
        assertEquals("/a%2f..%2fb", normalizeRequestTarget("/a%2f..%2fb"));

        // query is left alone
        assertEquals("/b?c/./d/../e", normalizeRequestTarget("/a/../b?c/./d/../e"));
        assertEquals("/a?c/../d", normalizeRequestTarget("/a?c/../d"));

        // a malformed escape in the path is rejected, the query is not decoded and so not checked
        assertThrows(IllegalArgumentException.class, () -> normalizeRequestTarget("/%6%31dmin?q=1"));
        assertEquals("/admin?q=%6", normalizeRequestTarget("/%61dmin?q=%6"));

        // not origin-form
        assertEquals("*", normalizeRequestTarget("*"));
        assertEquals("example.com:443", normalizeRequestTarget("example.com:443"));
        assertEquals("internal://a/../b", normalizeRequestTarget("internal://a/../b"));
        assertEquals("http://h/../b", normalizeRequestTarget("http://h/../b")); // .. must not remove the host
    }

    @Test
    void toFileURIStringTest() throws URISyntaxException {
        assertEquals(wl("file:/" + currentDrive() + "/swig/jig", "file:/swig/jig"), FileUtil.toFileURIString(new File("/swig/jig")));
        assertEquals(wl("file:/" + currentDrive() + "/jag%20sag/runt", "file:/jag%20sag/runt"), FileUtil.toFileURIString(new File("/jag sag/runt")));
    }

    String wl(String windows, String linux) {
        if (OSUtil.isWindows())
            return windows;
        return linux;
    }

    /**
     * A leading "/" in a File resolves against the JVM's current drive, which isn't
     * necessarily C: (e.g. CI runners may check out onto D:). Only meaningful on Windows;
     * {@code wl()} evaluates both arguments eagerly, so this must not throw on other OSes.
     */
    String currentDrive() {
        if (!OSUtil.isWindows())
            return "";
        return new File("/").getAbsolutePath().substring(0, 2);
    }

    @Test
    void toFileURIStringSpaceTest() throws URISyntaxException {
        assertEquals(wl(
                "file:/" + currentDrive() + "/chip%20clip",
                "file:/chip%20clip"
        ), FileUtil.toFileURIString(new File("/chip clip")));
    }

    @Test
    void convertPath2FileURITest() throws URISyntaxException {
        assertEquals(new URI("file:///foo"), convertPath2FileURI("/foo"));
        assertEquals(new URI("file:/foo/boo"), convertPath2FileURI("\\foo\\boo"));
        assertEquals(new URI("file:/foo"), convertPath2FileURI("file:/foo"));
        assertEquals(new URI("file://foo"), convertPath2FileURI("file://foo"));
        assertEquals(new URI("file:///foo"), convertPath2FileURI("file:///foo"));
        assertEquals(new URI("file:/c:/foo/boo"), convertPath2FileURI("c:\\foo\\boo"));
    }

    @Nested
    class normalize {
        @Test
        void throwsOnNull() {
            assertThrows(IllegalArgumentException.class, () -> getNormalizedAbsolutePathOrUri(null));
        }


        @Test
        void throwsOnEmpty() {
            assertThrows(IllegalArgumentException.class, () -> getNormalizedAbsolutePathOrUri(""));
        }

        @Test
        void normalizesRelativeFilesystemPath() {
            var input = "foo/../bar/test.txt";
            var expected = Path.of(input).toAbsolutePath().normalize().toString();
            assertEquals(expected, getNormalizedAbsolutePathOrUri(input));
        }

        @Test
        void normalizesAbsoluteFilesystemPath() {
            var input = Path.of("foo", "..", "bar").toAbsolutePath().toString();
            var expected = Path.of(input).toAbsolutePath().normalize().toString();
            assertEquals(expected, getNormalizedAbsolutePathOrUri(input));
        }

        @Test
        void normalizesFileUri() {
            assertEquals("file:/test.xml", getNormalizedAbsolutePathOrUri("file:///tmp/../test.xml"));
        }

        @Test
        void normalizesHttpUri() {
            assertEquals("http://example.com/b/wsdl.xsd", getNormalizedAbsolutePathOrUri("http://example.com/a/../b/wsdl.xsd"));
        }

        @Test
        void normalizesHttpUriWithQuery() {
            assertEquals("http://example.com/b/wsdl.xsd?a=a/../b", getNormalizedAbsolutePathOrUri("http://example.com/a/../b/wsdl.xsd?a=a/../b"));
        }


        @Test
        void classpathUri() {
            // The '..' within the path portion normalizes correctly.
            assertEquals("classpath://authority/xsd/test.xsd", getNormalizedAbsolutePathOrUri("classpath://authority/schema/../xsd/test.xsd"));
        }

        @Test
        void keepsClasspathUri() {
            // The '..' at the start of the path (after authority) cannot traverse above the authority, so it's preserved.
            assertEquals("classpath://authority/../xsd/test.xsd", getNormalizedAbsolutePathOrUri("classpath://authority/../xsd/test.xsd"));
        }

        @Test
        void normalizesUnixLikePath() {
            var input = "/tmp/../var/data.xsd";
            var expected = Path.of(input).toAbsolutePath().normalize().toString();
            assertEquals(expected, getNormalizedAbsolutePathOrUri(input));
        }

        @Test
        @EnabledOnOs(WINDOWS)
        void handlesWindowsDriveLetterPath() {
            var input = "C:\\temp\\..\\data\\test.xsd";
            var expected = Path.of(input).toAbsolutePath().normalize().toString();
            assertEquals(expected, getNormalizedAbsolutePathOrUri(input));
        }

        @Test
        @EnabledOnOs(WINDOWS)
        void handlesWindowsDriveRelativePath() {
            var input = "C:temp\\..\\data\\test.xsd";
            var expected = Path.of(input).toAbsolutePath().normalize().toString();
            assertEquals(expected, getNormalizedAbsolutePathOrUri(input));
        }

        @Test
        void keepsRelativeUriWithQuery() {
            assertEquals("schema.xsd?version=1", getNormalizedAbsolutePathOrUri("schema.xsd?version=1")
            );
        }

        @Test
        void keepsRelativeUriWithFragment() {
            assertEquals("../types.xsd#frag", getNormalizedAbsolutePathOrUri("../types.xsd#frag")
            );
        }

        @Test
        void keepsRelativeUriWithQueryAndFragment() {
            assertEquals("../types.xsd?version=1#frag", getNormalizedAbsolutePathOrUri("../types.xsd?version=1#frag")
            );
        }

        @Test
        void keepsSchemeRelativeReference() {
            assertEquals("//example.com/schema.xsd?version=1", getNormalizedAbsolutePathOrUri("//example.com/schema.xsd?version=1"));
        }
    }

    @Test
    void decodePathKeepsPlus() {
        assertEquals("a+b c%41", decodePath("a+b%20c%2541"));
        assertEquals("a+b", decodePath("a%2Bb"));
    }
}
