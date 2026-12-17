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

package com.predic8.membrane.core.openapi.validators.parameters;

import com.fasterxml.jackson.databind.*;
import com.predic8.membrane.core.openapi.util.*;
import com.predic8.membrane.core.openapi.validators.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static com.predic8.membrane.core.openapi.model.Request.get;
import static com.predic8.membrane.core.openapi.validators.JsonSchemaValidator.*;
import static org.junit.jupiter.api.Assertions.*;

class ObjectParameterParserTest extends AbstractValidatorTest {

    ParameterParser colorParser;
    ParameterParser encodingParser;

    @Override
    protected String getOpenAPIFileName() {
        return "/openapi/specs/oas31/parameters/object.yaml";
    }

    @BeforeEach
    public void setUp() throws Exception {
        super.setUp();
        var color = OpenAPIUtil.getParameter(OpenAPIUtil.getPath(validator.getApi(), "/color").getGet(), "rgb");
        colorParser = AbstractParameterParser.instance(validator.getApi(), OBJECT, color);

        var encoding = OpenAPIUtil.getParameter(OpenAPIUtil.getPath(validator.getApi(), "/encoding").getGet(), "explode-false");
        encodingParser = AbstractParameterParser.instance(validator.getApi(), OBJECT, encoding);
    }

    @Nested
    class ExplodeFalse {


        @Test
        void valid() throws Exception {
            Map<String, List<String>> params = Map.of("rgb", List.of("R,100,G,200,B,150"));
            colorParser.setValues(params);
            var fields = colorParser.getJson();
            assertEquals(3, fields.size());
            assertEquals(100, fields.get("R").asInt());
            assertEquals(200, fields.get("G").asInt());
            assertEquals(150, fields.get("B").asInt());
        }

        @Test
        void one_element_more_additionalProperties_true() throws Exception {
            colorParser.setValues(Map.of("rgb", List.of("R,100,cuckoo,314,G,200,B,150,other,baz")));
            var fields = colorParser.getJson();
            assertEquals(5, fields.size());
            assertEquals(100, fields.get("R").asInt());
            assertEquals(200, fields.get("G").asInt());
            assertEquals(150, fields.get("B").asInt());
            assertEquals("baz", fields.get("other").asText());
            assertEquals(314, fields.get("cuckoo").asInt());
        }

        @Test
        void one_too_much_no_value() throws Exception {
            colorParser.setValues(Map.of("rgb", List.of("R,100,G,200,B,150,NoValue")));
            var fields = colorParser.getJson();
            assertEquals(4, fields.size());
            assertEquals(100, fields.get("R").asInt());
            assertEquals(200, fields.get("G").asInt());
            assertEquals(150, fields.get("B").asInt());
            assertNotNull(fields.get("NoValue"));
        }

        /**
         * A missing value is JSON null, not the string "null", even if the property is a string.
         */
        @Test
        void missingValueOfStringPropertyIsNull() throws Exception {
            for (final var value : List.of("code", "code,")) {
                encodingParser.setValues(Map.of("explode-false", List.of(value)));
                final var fields = encodingParser.getJson();
                assertEquals(1, fields.size(), value);
                assertTrue(fields.get("code").isNull(), value);
            }
        }

        @Test
        void empty() throws Exception {
            colorParser.setValues(Map.of("rgb", List.of("")));
            assertEquals(0, colorParser.getJson().size());
        }

        @Nested
        class Encoding {

            @Test
            void simple() throws Exception {
                encodingParser.setValues(Map.of("explode-false", List.of("code,foo,value,7")));
                JsonNode j = encodingParser.getJson();
                assertEquals(2, j.size());
                assertEquals("foo", j.get("code").asText());
                assertEquals("7", j.get("value").asText());
            }

            @Test
            void encoding() throws Exception {
                encodingParser.setValues(Map.of("explode-false", List.of("code,äöü")));
                JsonNode j = encodingParser.getJson();
                assertEquals(1, j.size());
            }

            @Test
            void valueIsEncoded() throws Exception {
                encodingParser.setValues(Map.of("explode-false", List.of("code,%C3%A4%3D%23")));
                JsonNode j = encodingParser.getJson();
                assertEquals(1, j.size());
            }
        }

        /**
         * A field matched by patternProperties is validated by its pattern schema, never by additionalProperties.
         */
        @Nested
        class PatternProperties {

            @Test
            void patternSchemaAppliesInsteadOfAdditionalProperties() {
                final var err = validator.validate(get().path("/pattern-explode-false?typed=p,001"));
                assertEquals(0, err.size(), err.toString());
            }

            @Test
            void patternFieldKeptDespiteAdditionalPropertiesFalse() throws Exception {
                final var closed = OpenAPIUtil.getParameter(OpenAPIUtil.getPath(validator.getApi(), "/pattern-explode-false").getGet(), "closed");
                final var parser = AbstractParameterParser.instance(validator.getApi(), OBJECT, closed);
                parser.setValues(Map.of("closed", List.of("x-trace,abc,other,1")));
                final var fields = parser.getJson();
                assertEquals(1, fields.size());
                assertEquals("abc", fields.get("x-trace").asText());
            }

            @Test
            void patternFieldStillValidatedByPatternSchema() {
                final var err = validator.validate(get().path("/pattern-explode-false?typed=p,0001"));
                assertEquals(1, err.size(), err.toString());
                assertTrue(err.getFirst().getMessage().contains("axLength"), err.toString());
            }
        }
    }
}