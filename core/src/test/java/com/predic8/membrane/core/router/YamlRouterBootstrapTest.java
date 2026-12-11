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

package com.predic8.membrane.core.router;

import com.predic8.membrane.annot.yaml.ConfigurationParsingException;
import com.predic8.membrane.core.proxies.AbstractServiceProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadSnapshotIntoRouter;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlRouterBootstrapTest {

    @TempDir
    Path tempDir;

    @Test
    void rejectsMoreThanOneTransportComponent() throws Exception {
        Path config = tempDir.resolve("apis.yaml");
        Files.writeString(config, """
                components:
                  first:
                    transport:
                      backlog: 100
                  second:
                    transport:
                      backlog: 200
                ---
                internal:
                  name: dummy
                  target:
                    url: https://example.com
                """);

        var e = assertThrows(ConfigurationParsingException.class, () -> loadIntoRouter(new DefaultRouter(), config.toString()));
        assertTrue(e.getMessage().contains("#/components/first"));
        assertTrue(e.getMessage().contains("#/components/second"));
    }

    @Test
    void propertyPlaceholderLoadsMultipleFilesWithDotSyntax() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "api.name=orders\n");
        Files.writeString(tempDir.resolve("backend.properties"), "backend.url=https://api.example.com\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                    - backend.properties
                ---
                internal:
                  name: "#{props.api.name}"
                  target:
                    url: "#{props.backend.url}"
                """);

        assertEquals("orders", proxy.getName());
        assertEquals("https://api.example.com", proxy.getTarget().getUrl());
    }

    @Test
    void propertyPlaceholderMissingKeyFallsBackToDefault() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "api.name=orders\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.api.missing ?: 'fallback'}"
                  target:
                    url: https://example.com
                """);

        assertEquals("fallback", proxy.getName());
    }

    @Test
    void propertyPlaceholderKeyThatIsAlsoAPrefix() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "db=main\ndb.url=jdbc\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.db}-#{props.db.url}"
                  target:
                    url: https://example.com
                """);

        assertEquals("main-jdbc", proxy.getName());
    }

    @Test
    void propertyPlaceholderValueCanBeCompared() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "mode=prod\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.mode == 'prod' ? 'production' : 'development'}"
                  target:
                    url: https://example.com
                """);

        assertEquals("production", proxy.getName());
    }

    @Test
    void propertyPlaceholderDefaultForKeyThatIsOnlyAPrefix() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "db.url.extra=x\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.db.url ?: 'fallback'}"
                  target:
                    url: https://example.com
                """);

        assertEquals("fallback", proxy.getName());
    }

    @Test
    void propertyPlaceholderBracketAccessForNonIdentifierKeys() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "api-name=orders\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props['api-name']}"
                  target:
                    url: https://example.com
                """);

        assertEquals("orders", proxy.getName());
    }

    @Test
    void propertyPlaceholderValuesDoNotLeakIntoLaterLoads() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "api.name=orders\n");
        loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.api.name}"
                  target:
                    url: https://example.com
                """);

        final var proxy = loadSingleProxy("""
                internal:
                  name: "#{props.api.name ?: 'none'}"
                  target:
                    url: https://example.com
                """);

        assertEquals("none", proxy.getName());
    }

    @Test
    void propertyPlaceholderSnapshotKeepsLoadedValues() throws Exception {
        final var properties = tempDir.resolve("app.properties");
        Files.writeString(properties, "api.name=orders\n");
        final var config = tempDir.resolve("apis.yaml");
        Files.writeString(config, """
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.api.name}"
                  target:
                    url: https://example.com
                """);
        final var source = loadIntoRouter(new DefaultRouter(), config.toString());

        Files.writeString(properties, "api.renamed=changed\n");
        final var router = new DefaultRouter();
        loadSnapshotIntoRouter(router, source);

        assertEquals("orders", router.getRuleManager().getRules().getFirst().getName());
    }

    @Test
    void propertyPlaceholderFilesAreTracked() throws Exception {
        final var properties = tempDir.resolve("app.properties");
        Files.writeString(properties, "api.name=orders\n");
        final var config = tempDir.resolve("apis.yaml");
        Files.writeString(config, """
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.api.name}"
                  target:
                    url: https://example.com
                """);

        final var source = loadIntoRouter(new DefaultRouter(), config.toString());

        assertTrue(source.trackedFiles().contains(properties.toAbsolutePath().normalize()), () -> "Tracked: " + source.trackedFiles());
    }

    @Test
    void propertyPlaceholderFileNameMayContainSpaces() throws Exception {
        Files.writeString(tempDir.resolve("app settings.properties"), "api.name=orders\n");

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app settings.properties
                ---
                internal:
                  name: "#{props.api.name}"
                  target:
                    url: https://example.com
                """);

        assertEquals("orders", proxy.getName());
    }

    @Test
    void propertyPlaceholderFilesAreReadAsUtf8() throws Exception {
        Files.writeString(tempDir.resolve("app.properties"), "größe=groß\n", UTF_8);

        final var proxy = loadSingleProxy("""
                configuration:
                  propertyPlaceholder:
                    - app.properties
                ---
                internal:
                  name: "#{props.größe ?: 'missing'}"
                  target:
                    url: https://example.com
                """);

        assertEquals("groß", proxy.getName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"conf", "conf+prod", "conf%prod"})
    void propertyPlaceholderIsResolvedAgainstIncludingFile(String dir) throws Exception {
        final var conf = Files.createDirectories(tempDir.resolve(dir));
        Files.writeString(conf.resolve("app.properties"), "api.name=orders\n");
        Files.writeString(conf.resolve("global.yaml"), """
                configuration:
                  propertyPlaceholder:
                    - app.properties
                """);

        final var proxy = loadSingleProxy("""
                include:
                  - %s/global.yaml
                ---
                internal:
                  name: "#{props.api.name}"
                  target:
                    url: https://example.com
                """.formatted(dir));

        assertEquals("orders", proxy.getName());
    }

    private AbstractServiceProxy loadSingleProxy(String yaml) throws Exception {
        final var config = tempDir.resolve("apis.yaml");
        Files.writeString(config, yaml);

        final var router = new DefaultRouter();
        loadIntoRouter(router, config.toString());

        final var rules = router.getRuleManager().getRules();
        assertEquals(1, rules.size());
        return (AbstractServiceProxy) rules.getFirst();
    }
}
