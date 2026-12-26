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

package com.predic8.membrane.core.resolver;

import com.predic8.membrane.core.util.ConfigurationException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static com.predic8.membrane.core.resolver.HTTPSchemaResolverTest.clientAnswering;
import static com.predic8.membrane.core.util.ThreadTestUtil.assertNoTimerThreadStartedSince;
import static com.predic8.membrane.core.util.ThreadTestUtil.liveTimerThreads;
import static com.predic8.membrane.core.util.URIUtil.pathFromFileURI;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.condition.OS.WINDOWS;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ResolverMapTest {

    @Test
    void urlWithoutPathAndRelativePath() {
        var s = ResolverMap.combine("http://localhost:2000", "/foo?a=foo");
        assertEquals("http://localhost:2000/foo?a=foo", s);
    }

    @Test
    void schemeInsideQueryIsNotTreatedAsChildScheme() {
        var s = ResolverMap.combine("http://localhost:2000", "/foo?a=http://dummy");
        assertEquals("http://localhost:2000/foo?a=http://dummy", s);
    }

    @Test
    void childWithOwnSchemeReplacesParent() {
        var s = ResolverMap.combine("http://localhost:2000/foo", "http://other:3000/bar");
        assertEquals("http://other:3000/bar", s);
    }

    @Test
    void relativeChildResolvesAgainstParentDirectory() {
        var s = ResolverMap.combine("http://localhost:2000/a/b.xml", "c.xml");
        assertEquals("http://localhost:2000/a/c.xml", s);
    }

    @Test
    void absoluteChildReplacesParentPath() {
        var s = ResolverMap.combine("http://localhost:2000/a/b.xml", "/c.xml");
        assertEquals("http://localhost:2000/c.xml", s);
    }

    @Test
    void emptyParentReturnsChild() {
        var s = ResolverMap.combine("", "/foo");
        assertEquals("/foo", s);
    }

    @Test
    void classpathParentWithRelativeChild() {
        var s = ResolverMap.combine("classpath:/a/b.xml", "c.xml");
        assertEquals("classpath:/a/c.xml", s);
    }

    @Test
    void internalParentWithRelativeChild() {
        var s = ResolverMap.combine("internal:/a/b.xml", "c.xml");
        assertEquals("internal:/a/c.xml", s);
    }

    @Test
    void moreThanTwoLocationsAreFoldedLeftToRight() {
        var s = ResolverMap.combine("http://localhost:2000", "/a/", "b.xml");
        assertEquals("http://localhost:2000/a/b.xml", s);
    }

    /**
     * A {@code +} in a file location is a plus, for every form {@link ResolverMap#combine} returns.
     */
    @Test
    void fileWithPlusInNameIsResolved(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a+b.txt"), "plus");
        final var config = dir.resolve("apis.yaml");

        for (final var base : List.of(config.toString(), config.toUri().toString())) {
            try (final var in = new ResolverMap().resolve(ResolverMap.combine(base, "a+b.txt"))) {
                assertEquals("plus", new String(in.readAllBytes(), UTF_8), base);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"client#1.p12", "client[1].p12", "a b+c.p12"})
    void combineFileTakesNamesLiterally(String name, @TempDir Path dir) throws Exception {
        final var conf = Files.createDirectory(dir.resolve("conf#1"));
        Files.writeString(conf.resolve(name), "expected");
        final var config = conf.resolve("apis.yaml").toString();

        for (final var location : List.of(name, "../conf#1/" + name, conf.resolve(name).toString())) {
            try (final var in = new ResolverMap().resolve(ResolverMap.combineFile(config, location))) {
                assertEquals("expected", new String(in.readAllBytes(), UTF_8), location);
            }
        }
    }

    /**
     * The OS follows the link before it goes up, so "link/.." is the parent of the link's target.
     */
    @Test
    @DisabledOnOs(value = WINDOWS, disabledReason = "Creating symbolic links needs a privilege")
    void combineFileFollowsSymbolicLinkInAbsoluteLocation(@TempDir Path dir) throws Exception {
        final var target = Files.createDirectories(dir.resolve("real/sub"));
        Files.createSymbolicLink(dir.resolve("link"), target);
        Files.writeString(dir.resolve("real/client.p12"), "expected");
        Files.writeString(dir.resolve("client.p12"), "other");

        try (final var in = new ResolverMap().resolve(ResolverMap.combineFile(dir.resolve("apis.yaml").toString(), dir + "/link/../client.p12"))) {
            assertEquals("expected", new String(in.readAllBytes(), UTF_8));
        }
    }

    @Test
    void combineFileDecodesEscapesOnce(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a#b.p12"), "expected");

        try (final var in = new ResolverMap().resolve(ResolverMap.combineFile(dir.resolve("apis.yaml").toString(), "a%23b.p12"))) {
            assertEquals("expected", new String(in.readAllBytes(), UTF_8));
        }
    }

    @Test
    void combineFileNamesPathWithMalformedEscape() {
        final var e = assertThrows(ConfigurationException.class, () -> ResolverMap.combineFile("/conf/apis.yaml", "%zz.p12"));
        assertTrue(e.getMessage().contains("/conf/apis.yaml"));
        assertTrue(e.getMessage().contains("%zz.p12"));
        assertTrue(e.getMessage().contains("%25"));
    }

    @Test
    void combineFileKeepsLocationWithScheme() {
        assertEquals("classpath:/a.p12", ResolverMap.combineFile("/conf/apis.yaml", "classpath:/a.p12"));
        assertEquals("kubernetes:secret:default/tls/key", ResolverMap.combineFile("/conf/apis.yaml", "kubernetes:secret:default/tls/key"));
    }

    @Test
    @DisabledOnOs(value = WINDOWS, disabledReason = "A path without drive is not absolute")
    void combineFileKeepsAbsoluteLocationForRelativeBase() {
        assertEquals("/etc/client#1.p12", ResolverMap.combineFile("conf/proxies.xml", "/etc/client#1.p12"));
        assertEquals("/etc/client.p12", ResolverMap.combineFile("proxies.xml", "/etc/client.p12"));
    }

    @Test
    void combineFileWithoutAbsoluteBaseIsLikeCombine() {
        assertEquals("client#1.p12", ResolverMap.combineFile(null, "client#1.p12"));
        assertEquals("classpath:/a/c.p12", ResolverMap.combineFile("classpath:/a/b.xml", "c.p12"));
    }

    /**
     * #3941: a one-letter top-level directory is no Windows drive.
     */
    @Test
    void absoluteChildInOneLetterDirectory() {
        assertEquals("/a/cache", ResolverMap.combine("/opt/conf/apis.yaml", "/a/cache"));
    }

    @Test
    void spaceInChildIsEncoded() {
        var s = ResolverMap.combine("http://localhost:2000", "/foo bar");
        assertEquals("http://localhost:2000/foo%20bar", s);
    }

    /**
     * #3483: the no-arg ResolverMap must not create its HTTP client, and with it a timer thread, unless an HTTP URL is
     * resolved.
     */
    @Test
    void noArgResolverMapStartsNoTimerThread() throws Exception {
        final var before = liveTimerThreads();

        try (final var ignored = new ResolverMap().resolve("classpath:/customer.xml")) {
            final var started = liveTimerThreads();
            started.removeAll(before);
            assertEquals(Set.of(), started);
        }
    }

    /**
     * #3483: the no-arg ResolverMap uses a client per HTTP resolve and closes it before resolve() returns, so no timer
     * thread outlives the call.
     */
    @Test
    void httpResolveLeavesNoTimerThread() throws Exception {
        final var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            final var body = "<schema/>".getBytes(UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (final var out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            final var before = liveTimerThreads();

            try (final var in = new ResolverMap().resolve("http://localhost:%d/a.xsd".formatted(server.getAddress().getPort()))) {
                assertEquals("<schema/>", new String(in.readAllBytes(), UTF_8));
            }

            assertNoTimerThreadStartedSince(before);
        } finally {
            server.stop(0);
        }
    }

    /**
     * In {@code file://C:/schemas/2.xsd} the drive is formally the host of the URI. An import relative to it must
     * stay on the drive.
     */
    @Test
    void schemaImportRelativeToWindowsDriveUri() {
        assertEquals("C:\\schemas\\1.xsd", pathOfImport("file://C:/schemas/2.xsd", "1.xsd"));
        assertEquals("C:\\common\\1.xsd", pathOfImport("file://C:/schemas/2.xsd", "../common/1.xsd"));
        assertEquals("C:\\schemas\\1.xsd", pathOfImport("file:///C:/schemas/2.xsd", "1.xsd"));
    }

    private static String pathOfImport(String baseUri, String schemaLocation) {
        final var resolverMap = new ResolverMap();
        resolverMap.addSchemaResolver(new FileSchemaResolver() {
            @Override
            public InputStream resolve(String fileUrl) {
                return InputStream.nullInputStream();
            }
        });
        return pathFromFileURI(resolverMap.toLSResourceResolver()
                .resolveResource(null, null, null, schemaLocation, baseUri).getSystemId());
    }

    @Test
    void resolveLeavesCallerOwnedClientOpen() throws Exception {
        final var client = clientAnswering("<schema/>");
        new ResolverMap(client, null).resolve("http://localhost/a.xsd").close();

        verify(client, never()).close();
        verify(client, never()).closeImmediately();
    }
}
