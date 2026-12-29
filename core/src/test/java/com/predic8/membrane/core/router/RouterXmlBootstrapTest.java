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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.predic8.membrane.core.router.RouterXmlBootstrap.initByXML;
import static com.predic8.membrane.core.router.RouterXmlBootstrap.initFromXMLString;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Loads XML configurations with the limits of Java 24 and newer. The build lifts them with system
 * properties, so they are set explicitly here. That way older JDKs apply them, too.
 */
class RouterXmlBootstrapTest {

    private static final List<String> ENTITY_SIZE_LIMITS = List.of("jdk.xml.maxGeneralEntitySizeLimit", "jdk.xml.totalEntitySizeLimit");
    private static final String JAVA_25_DEFAULT = "100000";

    private static final String CONFIG = """
            <spring:beans xmlns="http://membrane-soa.org/proxies/1/"
                          xmlns:spring="http://www.springframework.org/schema/beans"
                          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                          xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans.xsd
                                              http://membrane-soa.org/proxies/1/ http://membrane-soa.org/schemas/proxies-1.xsd">
              <router/>
            </spring:beans>
            """;

    private final Map<String, String> previousLimits = new HashMap<>();

    private Router router;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setLimits() {
        ENTITY_SIZE_LIMITS.forEach(limit -> previousLimits.put(limit, System.setProperty(limit, JAVA_25_DEFAULT)));
    }

    @AfterEach
    void tearDown() {
        previousLimits.forEach((limit, previous) -> {
            if (previous == null)
                System.clearProperty(limit);
            else
                System.setProperty(limit, previous);
        });
        if (router != null)
            router.stop();
    }

    @Test
    void fileLoadsWithEntitySizeLimits() throws IOException {
        final var config = tempDir.resolve("proxies.xml");
        Files.writeString(config, CONFIG);

        router = initByXML(config.toString());
        assertNotNull(router);
    }

    @Test
    void stringLoadsWithEntitySizeLimits() {
        router = initFromXMLString(CONFIG);
        assertNotNull(router);
    }
}
