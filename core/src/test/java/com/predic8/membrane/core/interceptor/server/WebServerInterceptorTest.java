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
package com.predic8.membrane.core.interceptor.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.resolver.SchemaResolver;
import com.predic8.membrane.core.router.DefaultRouter;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.TestRouter;
import com.predic8.membrane.core.util.URIFactory;
import com.predic8.membrane.core.util.functionalInterfaces.ExceptionThrowingConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

import static org.junit.jupiter.api.Assertions.*;

class WebServerInterceptorTest {

    private static final ObjectMapper om = new ObjectMapper();

    WebServerInterceptor ws;
    Exchange exc;
    Router r;

    @BeforeEach
    void init() {
        r = new DummyTestRouter();

        ws = new WebServerInterceptor(r) {{
            setDocBase(Objects.requireNonNull(this.getClass().getResource("/html/")).toString());
        }};

        exc = new Exchange(null) {{
            setOriginalRequestUri("/");
            setDestinations(new ArrayList<>() {{
                add("/");
            }});
        }};
    }

    @Test
    void noIndex() {
        ws.setGenerateIndex(false);
        ws.handleRequest(exc);
        // No index file is set, and no index page is generated, so throw not found.
        // System.out.println("exc.getResponse().getBodyAsStringDecoded() = " + exc.getResponse().getBodyAsStringDecoded());
        assertEquals(404, exc.getResponse().getStatusCode());
    }

    @Test
    void indexFileServedForDirectory() {
        ws.setIndex("missing.html,index.html");
        ws.handleRequest(exc);
        assertEquals(200, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("<html"));
    }

    @Test
    void generateIndex() {
        ws.setGenerateIndex(true);
        ws.handleRequest(exc);
        // No index file is set, but index page is being generated. Body lists the page.html resource.
        assertEquals(200, exc.getResponse().getStatusCode());
        assertTrue(exc.getResponse().getHeader().getFirstValue("Content-Type").contains("text/html"));

        String body = exc.getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("<a href=\"./index.html\">index.html</a>"));
        assertTrue(body.contains("<a href=\"./page.html\">page.html</a>"));
    }

    @Test
    void generatedIndexLinksIgnoreQuery(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectories(dir.resolve("www").resolve("dir"));
        Files.writeString(www.resolve("child.txt"), "child");
        ws.setDocBase(dir.resolve("www").toUri().toString());
        ws.setGenerateIndex(true);

        final var response = request("/dir?/javascript:alert(1);x=1").getResponse();

        assertEquals(200, response.getStatusCode());
        final var body = response.getBodyAsStringDecoded();
        assertTrue(body.contains("<a href=\"./dir/child.txt\">child.txt</a>"), body);
        assertFalse(body.contains("javascript"), body);
    }

    /**
     * A file name is encoded as a relative path in the link and escaped as HTML in both the link and its text.
     * Windows does not allow {@code :}, {@code "}, {@code <} or {@code >} in a file name.
     */
    @Test
    void generatedIndexEscapesFileNames(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectory(dir.resolve("www"));
        final var links = new HashMap<>(Map.of(
                "a&b.txt", "<a href=\"./a&amp;b.txt\">a&amp;b.txt</a>",
                "a b'c.txt", "<a href=\"./a%20b'c.txt\">a b'c.txt</a>"));
        if (!WINDOWS.isCurrentOs()) {
            links.put("javascript:alert(1)", "<a href=\"./javascript:alert(1)\">javascript:alert(1)</a>");
            links.put("<b>\".txt", "<a href=\"./%3Cb%3E%22.txt\">&lt;b&gt;&quot;.txt</a>");
        }
        for (final var name : links.keySet())
            Files.writeString(www.resolve(name), name);
        ws.setDocBase(www.toUri().toString());
        ws.setGenerateIndex(true);

        final var body = request("/").getResponse().getBodyAsStringDecoded();

        assertAll(links.values().stream().map(link -> () -> assertTrue(body.contains(link), body)));
    }

    @Test
    void generatedIndexLinksForDirectoryWithTrailingSlash(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectories(dir.resolve("www").resolve("dir"));
        Files.writeString(www.resolve("child.txt"), "child");
        ws.setDocBase(dir.resolve("www").toUri().toString());
        ws.setGenerateIndex(true);

        final var body = request("/dir/").getResponse().getBodyAsStringDecoded();

        assertTrue(body.contains("<a href=\"./child.txt\">child.txt</a>"), body);
    }

    /**
     * The browser resolves the links against the path it requested, not against a rewritten destination.
     */
    @Test
    void generatedIndexLinksUseRequestedPathAfterRewrite(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectories(dir.resolve("www").resolve("internal").resolve("dir"));
        Files.writeString(www.resolve("child.txt"), "child");
        ws.setDocBase(dir.resolve("www").toUri().toString());
        ws.setGenerateIndex(true);

        final var body = request("/public", "/internal/dir").getResponse().getBodyAsStringDecoded();

        assertTrue(body.contains("<a href=\"./public/child.txt\">child.txt</a>"), body);
    }

    @Test
    void generatedIndexLinksKeepEncodedSlash(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectories(dir.resolve("www").resolve("a").resolve("b"));
        Files.writeString(www.resolve("child.txt"), "child");
        ws.setDocBase(dir.resolve("www").toUri().toString());
        ws.setGenerateIndex(true);

        final var body = request("/a%2Fb").getResponse().getBodyAsStringDecoded();

        assertTrue(body.contains("<a href=\"./a%2Fb/child.txt\">child.txt</a>"), body);
    }

    @Test
    void schemeLikePathOutsideDocBaseRejected() {
        final var resolved = new CopyOnWriteArrayList<String>();
        r.getResolverMap().addSchemaResolver(new RecordingResolver("kubernetes", resolved));

        final var response = request("/kubernetes:secret:default/credentials/password");

        assertTrue(resolved.isEmpty(), "resolved outside the document base: " + resolved);
        assertEquals(400, response.getResponse().getStatusCode());
        assertInvalidPathProblemWithoutPath(response, "kubernetes");
    }

    /**
     * {@code /classpath:} itself stays inside the document base, but the directory fallback appends
     * {@code /} and the index file, which turns it into the absolute location {@code classpath:/index.html}.
     * On Windows, {@code classpath:} cannot be a file name, so the path is rejected before any lookup.
     */
    @Test
    void indexCandidateOutsideDocBaseNotResolved() {
        final var resolved = new CopyOnWriteArrayList<String>();
        r.getResolverMap().addSchemaResolver(new RecordingResolver("classpath", resolved));
        ws.setIndex("index.html");

        final var response = request("/classpath:");

        assertTrue(resolved.isEmpty(), "resolved outside the document base: " + resolved);
        assertEquals(WINDOWS.isCurrentOs() ? 400 : 404, response.getResponse().getStatusCode());
    }

    @Test
    void dotSegmentPathRejected() {
        final var response = request("/../secret.txt");

        assertEquals(400, response.getResponse().getStatusCode());
        assertInvalidPathProblemWithoutPath(response, "secret.txt");
    }

    /**
     * A path that still starts with {@code /} or {@code \} after the leading slash is removed, from an encoded
     * slash or an empty first segment, would be taken as absolute and replace the document base.
     */
    @Test
    void leadingSlashPathStaysInFileDocBase(@TempDir Path dir) throws Exception {
        final var docBase = Files.createDirectory(dir.resolve("www"));
        Files.writeString(docBase.resolve("page.html"), "<html></html>");
        final var secret = Files.writeString(dir.resolve("secret.txt"), "secret");

        for (final var base : List.of(docBase.toUri().toString(), docBase.toAbsolutePath() + File.separator)) {
            ws = new WebServerInterceptor(r);
            ws.setDocBase(base);
            final var page = request("/page.html").getResponse();
            assertEquals(200, page.getStatusCode(), base);
            // Reading the body to its end closes the file, which Windows would otherwise keep from being deleted.
            assertEquals("<html></html>", page.getBodyAsStringDecoded(), base);
            assertLeadingSlashPathsRejected(secret.toUri().getRawPath(), base);
        }
    }

    /**
     * On Windows, an encoded backslash separates segments like a slash, so {@code %5C..} climbs out of the
     * document base. Elsewhere it is part of a file name.
     */
    @Test
    void encodedBackslashDotSegmentsStayInFileDocBase(@TempDir Path dir) throws Exception {
        final var docBase = Files.createDirectory(dir.resolve("www"));
        Files.writeString(dir.resolve("secret.txt"), "secret");

        for (final var base : List.of(docBase.toUri().toString(), docBase.toAbsolutePath() + File.separator)) {
            ws = new WebServerInterceptor(r);
            ws.setDocBase(base);
            for (final var path : List.of("/a%5C../%5C../secret.txt", "/%5C..%5Csecret.txt", "/a/..%5C..%5Csecret.txt")) {
                final var response = request(path).getResponse();
                if (WINDOWS.isCurrentOs())
                    assertEquals(400, response.getStatusCode(), "%s in %s".formatted(path, base));
                else
                    assertNotEquals(200, response.getStatusCode(), "%s in %s".formatted(path, base));
                assertFalse(response.getBodyAsStringDecoded().contains("secret"), "%s in %s".formatted(path, base));
            }
        }
    }

    @Test
    void leadingSlashPathStaysInClasspathDocBase() {
        ws.setDocBase("classpath:/html/");

        assertEquals(200, request("//x//html/page.html").getResponse().getStatusCode());
        assertLeadingSlashPathsRejected("/log4j2.xml", "classpath:/html/");
    }

    /**
     * @param absolutePath a raw absolute path outside the document base, starting with {@code /}
     */
    private void assertLeadingSlashPathsRejected(String absolutePath, String docBase) {
        final var relative = absolutePath.substring(1);
        for (final var path : List.of("/%2F" + relative, "/%2F%2F" + relative, "/%5C" + relative, "//x/" + absolutePath)) {
            final var response = request(path);
            assertEquals(400, response.getResponse().getStatusCode(), "%s in %s".formatted(path, docBase));
            assertInvalidPathProblemWithoutPath(response, relative);
        }
    }

    @Test
    void malformedEscapeRejected() {
        assertMalformedEscapesRejected();
    }

    @Test
    void malformedEscapeRejectedWithLenientUriFactory() {
        r.getConfiguration().setUriFactory(new URIFactory(true));
        assertMalformedEscapesRejected();
    }

    /**
     * {@code /a%25zz.txt} is decoded once to {@code /a%zz.txt}, which cannot be decoded a second time.
     */
    private void assertMalformedEscapesRejected() {
        for (final var path : List.of("/a%zz.txt", "/a%", "/a%25zz.txt")) {
            final var response = request(path);
            assertEquals(400, response.getResponse().getStatusCode(), path);
            assertInvalidPathProblemWithoutPath(response, "zz");
        }
    }

    private static void assertInvalidPathProblemWithoutPath(Exchange exchange, String pathPart) {
        final var body = exchange.getResponse().getBodyAsStringDecoded();
        assertTrue(body.contains("Invalid path"), body);
        assertFalse(body.contains(pathPart), body);
    }

    @Test
    void fileServedFromFileDocBase() {
        final var response = request("/page.html");

        assertEquals(200, response.getResponse().getStatusCode());
        assertTrue(response.getResponse().getBodyAsStringDecoded().contains("<html"));
    }

    @Test
    void fileServedFromClasspathDocBase() {
        ws.setDocBase("classpath:/html/");

        final var response = request("/page.html");

        assertEquals(200, response.getResponse().getStatusCode());
        assertTrue(response.getResponse().getBodyAsStringDecoded().contains("<html"));
    }

    /**
     * With a plain path as base location, as for a local YAML configuration, the locations come back as
     * plain paths, on Windows with backslashes. {@link TestRouter} has a bean registry, which the base
     * location lookup needs.
     */
    @Test
    void fileServedFromRelativeDocBase() throws Exception {
        final var html = Path.of(Objects.requireNonNull(getClass().getResource("/html/")).toURI());
        final var router = new TestRouter();
        router.getConfiguration().setBaseLocation(html.getParent().toString() + File.separator);
        ws = new WebServerInterceptor(router);
        ws.setDocBase("html");

        final var response = request("/page.html");

        assertEquals(200, response.getResponse().getStatusCode());
        assertTrue(response.getResponse().getBodyAsStringDecoded().contains("<html"));
    }

    /**
     * The file resolver decodes the location once more when it opens it, so an encoded dot segment must
     * not reach a file next to the document base, however often it is encoded.
     */
    @Test
    void encodedDotSegmentsStayInRelativeDocBase(@TempDir Path dir) throws Exception {
        Files.createDirectory(dir.resolve("www"));
        Files.writeString(dir.resolve("www").resolve("page.html"), "<html></html>");
        Files.writeString(dir.resolve("secret.txt"), "secret");
        final var router = new TestRouter();
        router.getConfiguration().setBaseLocation(dir.toString() + File.separator);
        ws = new WebServerInterceptor(router);
        ws.setDocBase("www");

        var dot = ".";
        for (var i = 0; i < 6; i++) {
            dot = i == 0 ? "%2e" : dot.replace("%", "%25");
            final var response = request("/%s%s/secret.txt".formatted(dot, dot));
            assertNotEquals(200, response.getResponse().getStatusCode(), dot);
            assertFalse(response.getResponse().getBodyAsStringDecoded().contains("secret"), dot);
        }
    }

    /**
     * The classpath resolver decodes a location when it opens it, too.
     */
    @Test
    void encodedDotSegmentsStayInClasspathDocBase() {
        ws.setDocBase("classpath:/html/");

        var dot = ".";
        for (var i = 0; i < 6; i++) {
            dot = i == 0 ? "%2e" : dot.replace("%", "%25");
            final var response = request("/%s%s/log4j2.xml".formatted(dot, dot));
            assertNotEquals(200, response.getResponse().getStatusCode(), dot);
            assertFalse(response.getResponse().getBodyAsStringDecoded().contains("<Configuration"), dot);
        }
    }

    /**
     * Like {@link #encodedDotSegmentsStayInRelativeDocBase}, but over HTTP with a configuration loaded from a
     * file, so the request line goes through the same parsing as in production.
     */
    @Test
    void encodedDotSegmentsStayInRelativeDocBaseOverHttp(@TempDir Path dir) throws Exception {
        Files.createDirectory(dir.resolve("www"));
        Files.writeString(dir.resolve("www").resolve("page.html"), "<html></html>");
        Files.writeString(dir.resolve("outside.txt"), "outside-of-docbase");
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                api:
                  port: 2000
                  flow:
                    - webServer:
                        docBase: www
                """);

        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config.toString());
            router.start();

            assertTrue(get("/page.html").startsWith("HTTP/1.1 200 "));

            var dot = ".";
            for (var i = 0; i < 6; i++) {
                dot = i == 0 ? "%2e" : dot.replace("%", "%25");
                final var response = get("/%s%s/outside.txt".formatted(dot, dot));
                assertFalse(response.startsWith("HTTP/1.1 200 "), dot + ": " + response);
                assertFalse(response.contains("outside-of-docbase"), dot + ": " + response);
            }
        } finally {
            router.stop();
        }
    }

    /**
     * Request paths mapped to the content of the file each one must serve. A {@code +} in a path is a plus, and an
     * escaped {@code %} names a file with a {@code %} in its name.
     */
    private static final Map<String, String> ENCODED_NAMES = Map.of(
            "/a%2Bb.txt", "plus",
            "/a+b.txt", "plus",
            "/a%20b.txt", "space",
            "/a%2541.txt", "percent-41",
            "/a%41.txt", "letter-a",
            "/caf%C3%A9.txt", "non-ascii");

    private static void writeEncodedNameFiles(Path dir) throws Exception {
        Files.createDirectory(dir);
        Files.writeString(dir.resolve("a+b.txt"), "plus");
        Files.writeString(dir.resolve("a b.txt"), "space");
        Files.writeString(dir.resolve("a%41.txt"), "percent-41");
        Files.writeString(dir.resolve("aA.txt"), "letter-a");
        Files.writeString(dir.resolve("caf\u00e9.txt"), "non-ascii");
    }

    /**
     * The file resolver decodes a location when it opens it, so a request path is decoded only once in all.
     */
    @Test
    void encodedFileNamesDecodedOnceInRelativeDocBase(@TempDir Path dir) throws Exception {
        writeEncodedNameFiles(dir.resolve("www"));
        final var router = new TestRouter();
        router.getConfiguration().setBaseLocation(dir.toString() + File.separator);
        ws = new WebServerInterceptor(router);
        ws.setDocBase("www");

        assertServesEncodedNames(ENCODED_NAMES);
    }

    @Test
    void encodedFileNamesDecodedOnceInFileDocBase(@TempDir Path dir) throws Exception {
        writeEncodedNameFiles(dir.resolve("www"));
        ws.setDocBase(dir.resolve("www").toUri().toString());

        assertServesEncodedNames(ENCODED_NAMES);
    }

    /**
     * The classpath resolver decodes a location like the file resolver does.
     */
    @Test
    void encodedFileNamesDecodedOnceInClasspathDocBase() {
        ws.setDocBase("classpath:/webserver-encoded-names/");

        assertServesEncodedNames(ENCODED_NAMES);
    }

    /**
     * The HTTP resolver sends the path of a location as it is, so the backend decodes the request path once.
     */
    @Test
    void encodedFileNamesStayEncodedForHttpDocBase() {
        final var resolved = new CopyOnWriteArrayList<String>();
        r.getResolverMap().addSchemaResolver(new RecordingResolver("http", resolved));
        ws.setDocBase("http://backend.example.com/www/");

        assertAll(Map.of(
                "/a%2541.txt", "a%2541.txt",
                "/a%41.txt", "aA.txt",
                "/a+b.txt", "a%2Bb.txt",
                "/a%20b.txt", "a%20b.txt",
                "/a%3Fb.txt", "a%3Fb.txt",
                "/a%23b.txt", "a%23b.txt",
                "/a%5B1%5D.txt", "a%5B1%5D.txt",
                "/a%7Cb%5E.txt", "a%7Cb%5E.txt",
                "/caf%C3%A9.txt", "caf%C3%A9.txt",
                "/a%F0%9F%98%80.txt", "a%F0%9F%98%80.txt").entrySet().stream().map(entry -> () -> {
            resolved.clear();
            request(entry.getKey());
            assertEquals(List.of("http://backend.example.com/www/" + entry.getValue()), resolved, entry.getKey());
        }));
    }

    /**
     * A decoded {@code ?} or {@code #} is part of the file name, not the start of a query or fragment.
     * Windows does not allow {@code ?} in a file name.
     */
    @Test
    void queryAndFragmentCharactersInFileNames(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectory(dir.resolve("www"));
        Files.writeString(www.resolve("a"), "wrong");
        Files.writeString(www.resolve("a#b.txt"), "hash");
        Files.writeString(www.resolve("a#b#c.txt"), "two hashes");
        final var names = new HashMap<>(Map.of("/a%23b.txt", "hash", "/a%23b%23c.txt", "two hashes"));
        if (!WINDOWS.isCurrentOs()) {
            Files.writeString(www.resolve("a?b.txt"), "question");
            names.put("/a%3Fb.txt", "question");
        }

        ws.setDocBase(www.toUri().toString());
        assertServesEncodedNames(names);

        final var router = new TestRouter();
        router.getConfiguration().setBaseLocation(dir.toString() + File.separator);
        ws = new WebServerInterceptor(router);
        ws.setDocBase("www");
        assertServesEncodedNames(names);
    }

    /**
     * A decoded character that a URI may not contain is part of the file name. Windows does not allow
     * {@code "}, {@code <}, {@code >} or {@code |} in a file name.
     */
    @Test
    void fileNamesWithCharactersNotAllowedInUris(@TempDir Path dir) throws Exception {
        final var www = Files.createDirectory(dir.resolve("www"));
        final var names = new HashMap<>(Map.of(
                "/a%5B1%5D.txt", "a[1].txt",
                "/a%7Bb%7D.txt", "a{b}.txt",
                "/a%5Eb.txt", "a^b.txt",
                "/a%60b.txt", "a`b.txt"));
        if (!WINDOWS.isCurrentOs()) {
            names.put("/a%7Cb.txt", "a|b.txt");
            names.put("/a%22b%3C%3E.txt", "a\"b<>.txt");
        }
        for (final var name : names.values())
            Files.writeString(www.resolve(name), name);

        ws.setDocBase(www.toUri().toString());
        assertServesEncodedNames(names);

        final var router = new TestRouter();
        router.getConfiguration().setBaseLocation(dir.toString() + File.separator);
        ws = new WebServerInterceptor(router);
        ws.setDocBase("www");
        assertServesEncodedNames(names);
    }

    /**
     * The decoded request path is checked for dot segments without parsing it as a URI, so a NUL is rejected by
     * the resolver, not with a server error.
     */
    @Test
    void nulInFileNameRejected() {
        final var status = request("/a%00b.txt").getResponse().getStatusCode();
        assertTrue(status >= 400 && status < 500, "status " + status);
    }

    private void assertServesEncodedNames(Map<String, String> names) {
        assertAll(names.entrySet().stream().map(entry -> () -> {
            final var response = request(entry.getKey()).getResponse();
            assertEquals(200, response.getStatusCode(), entry.getKey());
            assertEquals(entry.getValue(), response.getBodyAsStringDecoded(), entry.getKey());
        }));
    }

    @Test
    void encodedFileNamesDecodedOnceOverHttp(@TempDir Path dir) throws Exception {
        writeEncodedNameFiles(dir.resolve("www"));
        final var config = dir.resolve("apis.yaml");
        Files.writeString(config, """
                api:
                  port: 2000
                  flow:
                    - webServer:
                        docBase: www
                """);

        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config.toString());
            router.start();

            // The body is chunked, so its content stands on a line of its own
            assertAll(ENCODED_NAMES.entrySet().stream().map(entry -> () -> {
                final var response = get(entry.getKey());
                assertTrue(response.startsWith("HTTP/1.1 200 "), entry.getKey() + ": " + response);
                assertTrue(response.contains("\r\n" + entry.getValue() + "\r\n"), entry.getKey() + ": " + response);
            }));
        } finally {
            router.stop();
        }
    }

    /**
     * Sends the request line as it is, so no client normalizes the path.
     */
    private static String get(String path) throws Exception {
        try (var socket = new Socket("localhost", 2000)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write("GET %s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".formatted(path).getBytes(ISO_8859_1));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), ISO_8859_1);
        }
    }

    @Test
    void localPathWithinRoot() {
        final var root = Path.of("conf", "www").toAbsolutePath().toString();
        assertTrue(WebServerInterceptor.isWithin(root, root + File.separator + "page.html"));
        assertTrue(WebServerInterceptor.isWithin(root, root));
        assertFalse(WebServerInterceptor.isWithin(root, root + "2" + File.separator + "page.html"));
    }

    @Test
    @EnabledOnOs(WINDOWS)
    void windowsPathWithinRoot() {
        assertTrue(WebServerInterceptor.isWithin("C:\\conf\\www", "C:\\conf\\www\\page.html"));
        assertFalse(WebServerInterceptor.isWithin("C:\\conf\\www", "D:\\conf\\www\\page.html"));
        assertFalse(WebServerInterceptor.isWithin("C:\\conf\\www", "C:\\conf\\www2\\page.html"));
    }

    @Test
    void locationWithSchemeNotWithinLocalRoot() {
        final var root = Path.of("conf", "www").toAbsolutePath().toString();
        assertFalse(WebServerInterceptor.isWithin(root, "classpath:/index.html"));
    }

    @Test
    void indexFileServedForClasspathDocBase() {
        ws.setDocBase("classpath:/html/");
        ws.setIndex("index.html");

        final var response = request("/");

        assertEquals(200, response.getResponse().getStatusCode());
    }

    private Exchange request(String path) {
        return request(path, path);
    }

    private Exchange request(String originalRequestUri, String destination) {
        final var exchange = new Exchange(null);
        exchange.setOriginalRequestUri(originalRequestUri);
        exchange.setDestinations(new ArrayList<>(List.of(destination)));
        ws.handleRequest(exchange);
        return exchange;
    }

    /**
     * Records every location it is asked to resolve.
     */
    private record RecordingResolver(String schema, List<String> resolved) implements SchemaResolver {

        @Override
        public List<String> getSchemas() {
            return List.of(schema);
        }

        @Override
        public InputStream resolve(String url) {
            resolved.add(url);
            return new ByteArrayInputStream("resolved".getBytes(UTF_8));
        }

        @Override
        public void observeChange(String url, ExceptionThrowingConsumer<InputStream> consumer) {
            resolved.add(url);
        }

        @Override
        public List<String> getChildren(String url) {
            resolved.add(url);
            return null;
        }

        @Override
        public long getTimestamp(String url) {
            return 0;
        }
    }

    @Test
    void createResponseHidesPathInProduction() throws Exception {
        Router prod = DummyTestRouter.productionRouter();
        WebServerInterceptor prodWs = new WebServerInterceptor(prod);

        JsonNode body = om.readTree(prodWs.createResponse(prod.getResolverMap(), "file:/installation/product/client/nonexisting")
                .getBodyAsStringDecoded());

        // The absolute installation path must not leak to the client in production mode.
        assertFalse(body.has("path"));
        assertFalse(body.toString().contains("installation/product/client"));
    }

    @Test
    void createResponseExposesPathInDevelopment() throws Exception {
        JsonNode body = om.readTree(ws.createResponse(r.getResolverMap(), "file:/installation/product/client/nonexisting")
                .getBodyAsStringDecoded());

        // In development mode the path stays available to aid debugging.
        assertEquals("file:/installation/product/client/nonexisting", body.get("path").asText());
    }
}