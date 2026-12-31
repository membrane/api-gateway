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

package com.predic8.membrane.servlet.config.spring;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.core.io.ByteArrayResource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads a configuration with the limits of Java 24 and newer. The build lifts them with system
 * properties, so they are set explicitly here. That way older JDKs apply them, too.
 */
class BaseLocationXmlWebApplicationContextTest {

    private static final List<String> ENTITY_SIZE_LIMITS = List.of("jdk.xml.maxGeneralEntitySizeLimit", "jdk.xml.totalEntitySizeLimit");
    private static final String JAVA_25_DEFAULT = "100000";

    private static final String CONFIG = """
            <spring:beans xmlns="http://membrane-soa.org/proxies/1/"
                          xmlns:spring="http://www.springframework.org/schema/beans"
                          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                          xmlns:web="http://membrane-soa.org/war/1/"
                          xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans.xsd
                                              http://membrane-soa.org/proxies/1/ http://membrane-soa.org/schemas/proxies-1.xsd
                                              http://membrane-soa.org/war/1/ http://membrane-soa.org/schemas/war-1.xsd">
              <router>
                <web:servletTransport/>
              </router>
            </spring:beans>
            """;

    private final Map<String, String> previousLimits = new HashMap<>();

    @BeforeEach
    void setLimits() {
        ENTITY_SIZE_LIMITS.forEach(limit -> previousLimits.put(limit, System.setProperty(limit, JAVA_25_DEFAULT)));
    }

    @AfterEach
    void restoreLimits() {
        previousLimits.forEach((limit, previous) -> {
            if (previous == null)
                System.clearProperty(limit);
            else
                System.setProperty(limit, previous);
        });
    }

    @Test
    void configurationLoadsWithEntitySizeLimits() {
        final var beanFactory = new DefaultListableBeanFactory();
        final var reader = new XmlBeanDefinitionReader(beanFactory);
        new BaseLocationXmlWebApplicationContext().initBeanDefinitionReader(reader);

        reader.loadBeanDefinitions(new ByteArrayResource(CONFIG.getBytes(UTF_8)));

        assertTrue(beanFactory.containsBeanDefinition("router"));
    }
}
