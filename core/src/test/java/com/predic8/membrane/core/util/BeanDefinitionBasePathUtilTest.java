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

import com.predic8.membrane.core.router.DefaultRouter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.predic8.membrane.core.router.YamlRouterBootstrap.loadIntoRouter;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static io.restassured.RestAssured.given;
import static java.util.Objects.requireNonNull;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads files next to a YAML configuration from directories whose names contain characters with a meaning in a URI.
 * "conf%41" must not be read as "confA".
 */
class BeanDefinitionBasePathUtilTest {

    @TempDir
    Path tempDir;

    private final DefaultRouter router = new DefaultRouter();

    @AfterEach
    void tearDown() {
        router.stop();
    }

    @ParameterizedTest
    @ValueSource(strings = {"100%", "conf%41", "a b", "a+b"})
    void keystoreNextToConfigurationIsFound(String name) throws Exception {
        final var directory = Files.createDirectory(tempDir.resolve(name));
        try (final var keystore = getClass().getResourceAsStream("/alias-keystore.p12")) {
            Files.copy(requireNonNull(keystore), directory.resolve("client.p12"));
        }

        start(directory, """
                api:
                  port: %d
                  target:
                    url: https://example.com
                    ssl:
                      keystore:
                        location: client.p12
                        password: secret
                        keyPassword: secret
                """.formatted(freePorts(1)[0]));
    }

    @ParameterizedTest
    @ValueSource(strings = {"100%", "conf%41", "a b", "a+b"})
    void webServerServesDocBaseNextToConfiguration(String name) throws Exception {
        final var directory = Files.createDirectory(tempDir.resolve(name));
        Files.writeString(Files.createDirectory(directory.resolve("docs")).resolve("hello.txt"), "Hello");
        Files.writeString(directory.resolve("secret.txt"), "Secret");
        final var port = freePorts(1)[0];

        start(directory, """
                api:
                  port: %d
                  flow:
                    - webServer:
                        docBase: docs
                """.formatted(port));

        // @formatter:off
        given()
            .get("http://localhost:%d/hello.txt".formatted(port))
        .then()
            .statusCode(200)
            .body(equalTo("Hello"));

        // Escaped twice, because the router already resolves "%2e%2e"
        given()
            .urlEncodingEnabled(false)
            .get("http://localhost:%d/%%252e%%252e/secret.txt".formatted(port))
        .then()
            .statusCode(400);
        // @formatter:on
    }

    private void start(Path directory, String yaml) throws Exception {
        final var config = directory.resolve("apis.yaml");
        Files.writeString(config, yaml);
        loadIntoRouter(router, config.toString().replace("%", "%25"));
        router.start();
        final var proxy = router.getRuleManager().getRules().getFirst();
        assertTrue(proxy.isActive(), proxy.getErrorState());
    }
}
