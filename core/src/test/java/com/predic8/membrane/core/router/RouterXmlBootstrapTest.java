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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.predic8.membrane.core.router.RouterXmlBootstrap.initByXML;
import static com.predic8.membrane.core.util.NetworkTestUtil.freePorts;
import static io.restassured.RestAssured.given;
import static java.util.Objects.requireNonNull;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads files next to an XML configuration from directories whose names contain characters with a meaning in a URI.
 * "conf%41" must not be read as "confA".
 */
class RouterXmlBootstrapTest {

    @TempDir
    Path tempDir;

    private Router router;

    @AfterEach
    void tearDown() {
        if (router != null)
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
                <api port="%d">
                    <target url="https://example.com">
                        <ssl>
                            <keystore location="client.p12" password="secret" keyPassword="secret"/>
                        </ssl>
                    </target>
                </api>
                """.formatted(freePorts(1)[0]));
    }

    @ParameterizedTest
    @ValueSource(strings = {"100%", "conf%41", "a b", "a+b"})
    void webServerServesDocBaseNextToConfiguration(String name) throws Exception {
        final var directory = Files.createDirectory(tempDir.resolve(name));
        Files.writeString(Files.createDirectory(directory.resolve("docs")).resolve("hello.txt"), "Hello");
        final var port = freePorts(1)[0];

        start(directory, """
                <api port="%d">
                    <webServer docBase="docs"/>
                </api>
                """.formatted(port));

        // @formatter:off
        given()
            .get("http://localhost:%d/hello.txt".formatted(port))
        .then()
            .statusCode(200)
            .body(equalTo("Hello"));
        // @formatter:on
    }

    private void start(Path directory, String api) throws Exception {
        final var config = directory.resolve("proxies.xml");
        Files.writeString(config, """
                <spring:beans xmlns="http://membrane-soa.org/proxies/1/"
                              xmlns:spring="http://www.springframework.org/schema/beans"
                              xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                              xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans.xsd
                                                  http://membrane-soa.org/proxies/1/ http://membrane-soa.org/schemas/proxies-1.xsd">
                    <router>
                        %s
                    </router>
                </spring:beans>
                """.formatted(api));
        router = initByXML(config.toString().replace("%", "%25"));
        final var proxy = router.getRuleManager().getRules().getFirst();
        assertTrue(proxy.isActive(), proxy.getErrorState());
    }
}
