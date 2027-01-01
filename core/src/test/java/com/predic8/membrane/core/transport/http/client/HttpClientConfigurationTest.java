/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.transport.http.client;

import org.junit.jupiter.api.*;

import java.lang.reflect.*;
import java.util.*;

import static java.lang.reflect.Modifier.isStatic;
import static org.junit.jupiter.api.Assertions.*;

class HttpClientConfigurationTest {

    HttpClientConfiguration configuration;

    @BeforeEach
    void setUp() {
        configuration = new HttpClientConfiguration();
    }

    @Test
    void maxRetries() {
        assertEquals(2,  configuration.getRetryHandler().getRetries());
        assertEquals(2, configuration.getMaxRetries());

        RetryHandler rh = new RetryHandler();
        configuration.setRetryHandler(rh);
        assertEquals(2, configuration.getMaxRetries());
        assertEquals(2, configuration.getRetryHandler().getRetries());

        rh.setRetries(10);
        assertEquals(10, configuration.getRetryHandler().getRetries());
        assertEquals(10, configuration.getMaxRetries());

    }

    @Test
    void withReadTimeoutKeepsAllOtherSettings() throws Exception {
        final var config = new HttpClientConfiguration();
        fillFields(config);

        final var copy = config.withReadTimeout(1234);

        assertEquals(1234, copy.getConnection().getSoTimeout());
        assertFieldsEqualExcept(config, copy, Set.of("connection"));
        assertFieldsEqualExcept(config.getConnection(), copy.getConnection(), Set.of("soTimeout"));
    }

    /**
     * Gives every field a value other than its default, so that a field added later is covered, too.
     */
    private static void fillFields(Object bean) throws Exception {
        for (final var field : instanceFields(bean)) {
            if (field.getType() == boolean.class)
                field.setBoolean(bean, !field.getBoolean(bean));
            else if (field.getType() == String.class)
                field.set(bean, "value of " + field.getName());
            else
                field.set(bean, field.getType().getDeclaredConstructor().newInstance());
        }
    }

    private static void assertFieldsEqualExcept(Object expected, Object actual, Set<String> except) throws Exception {
        for (final var field : instanceFields(expected)) {
            if (!except.contains(field.getName()))
                assertEquals(field.get(expected), field.get(actual), field.getName());
        }
    }

    private static List<Field> instanceFields(Object bean) {
        return Arrays.stream(bean.getClass().getDeclaredFields())
                .filter(field -> !isStatic(field.getModifiers()))
                .peek(field -> field.setAccessible(true))
                .toList();
    }
}
