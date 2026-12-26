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
import com.predic8.membrane.core.proxies.Proxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.core.util.ExceptionUtil.concatMessageAndCauseMessages;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

class YamlRouterBootstrapTest {

    private static final String KEYSTORE_IN_WORKING_DIRECTORY = "src/test/resources/alias-keystore.p12";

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
    void globalHttpClientConfigResolvesKeystoreRelativeToConfiguration() throws Exception {
        copyKeystore(tempDir);

        assertStarts("""
                configuration:
                  httpClientConfig:
                    ssl:
                      keystore:
                        location: client.p12
                        password: secret
                        keyPassword: secret
                """, 0);
    }

    @Test
    void httpClientConfigOfPluginResolvesKeystoreRelativeToConfiguration() throws Exception {
        copyKeystore(tempDir);

        assertStarts(internalWithClientKeystore(), 1);
    }

    @Test
    void httpClientConfigInIncludedFileResolvesKeystoreRelativeToThatFile() throws Exception {
        final var included = Files.createDirectory(tempDir.resolve("included"));
        copyKeystore(included);
        Files.writeString(included.resolve("backend.yaml"), internalWithClientKeystore());

        assertStarts("""
                include:
                  - included/backend.yaml
                """, 1);
    }

    @Test
    void proxyResolvesKeystoreRelativeToConfiguration() throws Exception {
        copyKeystore(tempDir);

        assertStarts(proxyWithKeystore("client.p12"), 0);
    }

    @Test
    void proxyInIncludedFileResolvesKeystoreRelativeToThatFile() throws Exception {
        final var included = Files.createDirectory(tempDir.resolve("included"));
        copyKeystore(included);
        Files.writeString(included.resolve("config.yaml"), proxyWithKeystore("client.p12"));

        assertStarts("""
                include:
                  - included/config.yaml
                """, 0);
    }

    @Test
    void proxyFallsBackToKeystoreRelativeToWorkingDirectory() throws Exception {
        assertStarts(proxyWithKeystore(KEYSTORE_IN_WORKING_DIRECTORY), 0);
    }

    @Test
    void proxyDoesNotFallBackIfKeystoreNextToConfigurationIsInvalid() throws Exception {
        final var invalid = tempDir.resolve(KEYSTORE_IN_WORKING_DIRECTORY);
        Files.createDirectories(invalid.getParent());
        Files.writeString(invalid, "not a keystore");

        assertThrows(RuntimeException.class, () -> assertStarts(proxyWithKeystore(KEYSTORE_IN_WORKING_DIRECTORY), 0));
    }

    /**
     * A directory cannot be opened as a file, like a file without read permission. Unlike the permission,
     * it works on every OS and as root.
     */
    @Test
    void proxyDoesNotFallBackIfKeystoreNextToConfigurationCannotBeOpened() throws Exception {
        Files.createDirectories(tempDir.resolve(KEYSTORE_IN_WORKING_DIRECTORY));

        assertThrows(RuntimeException.class, () -> assertStarts(proxyWithKeystore(KEYSTORE_IN_WORKING_DIRECTORY), 0));
    }

    /**
     * As a URI reference, "client#production.p12" and "client?production.p12" are just "client". The file with the
     * shorter name must not be loaded instead.
     */
    @ParameterizedTest
    @ValueSource(strings = {"client#production.p12", "client?production.p12", "client[1].p12", "client:1.p12", "client+a b.p12"})
    @DisabledOnOs(value = WINDOWS, disabledReason = "? and : are not allowed in file names")
    void proxyKeystoreNameIsTakenLiterally(String name) throws Exception {
        copyKeystore(tempDir, name);
        Files.writeString(tempDir.resolve("client"), "not a keystore");

        assertStarts(proxyWithKeystore("'%s'".formatted(name)), 0);
    }

    @Test
    void missingProxyKeystoreIsReportedRelativeToConfiguration() {
        final var e = assertThrows(RuntimeException.class, () -> assertStarts(proxyWithKeystore("missing.p12"), 0));
        assertTrue(concatMessageAndCauseMessages(e).contains(tempDir.getFileName() + File.separator + "missing.p12"));
    }

    private static String proxyWithKeystore(String location) {
        return """
                configuration:
                  httpClientConfig:
                    proxy:
                      host: proxy.example.com
                      port: 3128
                      ssl:
                        keystore:
                          location: %s
                          password: secret
                          keyPassword: secret
                """.formatted(location);
    }

    private static String internalWithClientKeystore() {
        return """
                internal:
                  name: dummy
                  flow:
                    - call:
                        url: https://example.com
                        httpClientConfig:
                          ssl:
                            keystore:
                              location: client.p12
                              password: secret
                              keyPassword: secret
                  target:
                    url: https://example.com
                """;
    }

    private static void copyKeystore(Path directory) throws IOException {
        copyKeystore(directory, "client.p12");
    }

    private static void copyKeystore(Path directory, String name) throws IOException {
        try (final var keystore = YamlRouterBootstrapTest.class.getResourceAsStream("/alias-keystore.p12")) {
            Files.copy(requireNonNull(keystore), directory.resolve(name));
        }
    }

    private void assertStarts(String yaml, int expectedProxies) throws Exception {
        final var config = tempDir.resolve("apis.yaml");
        Files.writeString(config, yaml);

        final var router = new DefaultRouter();
        try {
            loadIntoRouter(router, config.toString());
            router.init();
            final var proxies = router.getRuleManager().getRules();
            assertEquals(expectedProxies, proxies.size());
            assertTrue(proxies.stream().allMatch(Proxy::isActive));
        } finally {
            router.stop();
        }
    }
}
