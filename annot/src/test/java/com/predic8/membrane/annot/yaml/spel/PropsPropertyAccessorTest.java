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
package com.predic8.membrane.annot.yaml.spel;

import com.predic8.membrane.annot.yaml.parsing.support.SpelEvaluator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.predic8.membrane.annot.yaml.spel.PropsPropertyAccessor.setProperties;
import static org.junit.jupiter.api.Assertions.*;

class PropsPropertyAccessorTest {

    private final SpelEvaluator evaluator = new SpelEvaluator();

    @BeforeEach
    void setUp() {
        setProperties(Map.of(
                "host", "example.com",
                "port", "8080",
                "db.url", "jdbc:h2:mem:test",
                "tls", "true"));
    }

    @AfterEach
    void tearDown() {
        setProperties(Map.of());
    }

    @Test
    void identifierKey() {
        assertEquals("example.com", evaluator.resolve("#{props.host}", String.class));
    }

    @Test
    void bracketKey() {
        assertEquals("jdbc:h2:mem:test", evaluator.resolve("#{props['db.url']}", String.class));
    }

    @Test
    void templateWithSeveralParts() {
        assertEquals("http://example.com:8080/", evaluator.resolve("http://#{props.host}:#{props.port}/", String.class));
    }

    @Test
    void convertsToTargetType() {
        assertEquals(8080, evaluator.resolve("#{props.port}", Integer.class));
        assertEquals(true, evaluator.resolve("#{props.tls}", Boolean.class));
    }

    @Test
    void missingKeyIsNull() {
        assertNull(evaluator.resolve("#{props.missing}", String.class));
        assertNull(evaluator.resolve("#{props['missing.key']}", String.class));
    }

    @Test
    void defaultForMissingKey() {
        assertEquals("fallback", evaluator.resolve("#{props.missing ?: 'fallback'}", String.class));
        assertEquals("example.com", evaluator.resolve("#{props.host ?: 'fallback'}", String.class));
    }

    @Test
    void operatorsSeePlainValues() {
        assertEquals(true, evaluator.resolve("#{props['db.url'] == 'jdbc:h2:mem:test'}", Boolean.class));
        assertEquals(true, evaluator.resolve("#{props.missing == null}", Boolean.class));
        assertEquals("on", evaluator.resolve("#{props.tls == 'true' ? 'on' : 'off'}", String.class));
    }

    @Test
    void propertiesCanBeReplaced() {
        setProperties(Map.of("host", "other.example.com"));
        assertEquals("other.example.com", evaluator.resolve("#{props.host}", String.class));
        assertNull(evaluator.resolve("#{props.port}", String.class));
    }
}
