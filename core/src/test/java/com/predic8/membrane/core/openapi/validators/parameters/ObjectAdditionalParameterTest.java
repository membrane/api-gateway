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

import com.predic8.membrane.core.openapi.util.*;
import com.predic8.membrane.core.openapi.validators.*;
import io.swagger.v3.oas.models.parameters.*;
import org.jetbrains.annotations.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static com.predic8.membrane.core.openapi.model.Request.get;
import static org.junit.jupiter.api.Assertions.*;

class ObjectAdditionalParameterTest extends AbstractValidatorTest {

    @Override
    protected String getOpenAPIFileName() {
        return "/openapi/specs/oas31/parameters/object-additional.yaml";
    }

    @BeforeEach
    public void setUp() throws Exception {
        super.setUp();
    }

    @Nested
    class ExplodeFalse {

        @Test
        void noAdditionalProperties() throws Exception {
            Parameter parameter = OpenAPIUtil.getParameter( OpenAPIUtil.getPath(validator.getApi(),"/additional-schema-explode-false").getGet(),"foo");
            ParameterParser parameterParser = getParser(parameter);
            parameterParser.setValues(Map.of("foo",List.of("a,baz")));
            var fields = parameterParser.getJson();
            assertEquals(1, fields.size());
            assertEquals("baz", fields.get("a").asText());
        }

        @Test
        void additionalSchemaRightType() throws Exception {
            Parameter parameter = OpenAPIUtil.getParameter( OpenAPIUtil.getPath(validator.getApi(),"/additional-schema-explode-false").getGet(),"foo");
            ParameterParser parameterParser = getParser(parameter);
            parameterParser.setValues(Map.of("foo",List.of("a,baz,b,314")));
            var fields = parameterParser.getJson();
            assertEquals(2, fields.size());
            assertEquals("baz", fields.get("a").asText());
            assertEquals(314, fields.get("b").asInt());
        }

        @Test
        void additionalBooleanTrue() throws Exception {
            Parameter parameter = OpenAPIUtil.getParameter( OpenAPIUtil.getPath(validator.getApi(),"/additional-boolean-true-explode-false").getGet(),"foo");
            ParameterParser parameterParser = getParser(parameter);
            parameterParser.setValues(Map.of("foo",List.of("a,baz,b,314")));
            var fields = parameterParser.getJson();
            assertEquals(2, fields.size());
            assertEquals("baz", fields.get("a").asText());
            assertEquals(314, fields.get("b").asInt());
        }

        /**
         * All fields belong to the parameter, so an additional property is kept for the object validator to report.
         */
        @Test
        void additionalBooleanFalse() throws Exception {
            final var parameter = OpenAPIUtil.getParameter(OpenAPIUtil.getPath(validator.getApi(), "/additional-boolean-false-explode-false").getGet(), "foo");
            final var parameterParser = getParser(parameter);
            parameterParser.setValues(Map.of("foo", List.of("a,baz,b,314")));
            final var fields = parameterParser.getJson();
            assertEquals(2, fields.size());
            assertEquals("baz", fields.get("a").asText());
            assertEquals(314, fields.get("b").asInt());
        }

        @Test
        void additionalBooleanFalseReported() {
            final var err = validator.validate(get().path("/additional-boolean-false-explode-false?foo=a,baz,b,314"));
            assertEquals(1, err.size(), err.toString());
        }

        @Test
        void additionalSchemaWrongTypeReported() {
            final var err = validator.validate(get().path("/additional-schema-explode-false?foo=a,baz,b,abc"));
            assertEquals(1, err.size(), err.toString());
        }

        @Test
        void additionalStringKeepsLeadingZeros() {
            final var err = validator.validate(get().path("/additional-string-explode-false?foo=b,001"));
            assertEquals(0, err.size(), err.toString());
        }

        @Test
        void additionalStringTooLongReported() {
            final var err = validator.validate(get().path("/additional-string-explode-false?foo=b,0001"));
            assertEquals(1, err.size(), err.toString());
            assertTrue(err.getFirst().getMessage().contains("axLength"), err.toString());
        }
    }

    /**
     * Fields of an exploded object are query parameters of their own. One that no parameter and no object
     * collects is reported, never ignored.
     */
    @Nested
    class Explode {

        @Test
        void additionalStringKeepsLeadingZeros() {
            final var err = validator.validate(get().path("/additional-explode?a=x&b=001"));
            assertEquals(0, err.size(), err.toString());
        }

        @Test
        void additionalStringTooLongReported() {
            final var err = validator.validate(get().path("/additional-explode?b=0001"));
            assertEquals(1, err.size(), err.toString());
            assertTrue(err.getFirst().getMessage().contains("axLength"), err.toString());
        }

        @Test
        void declaredParameterIsNoAdditionalProperty() {
            final var err = validator.validate(get().path("/additional-explode?a=x&b=abc&limit=5"));
            assertEquals(0, err.size(), err.toString());
        }

        @Test
        void declaredParameterIsNoAdditionalPropertyOfTrue() {
            final var err = validator.validate(get().path("/additional-true-explode?x=1&limit=5"));
            assertEquals(0, err.size(), err.toString());
        }

        @Test
        void additionalTrueAcceptsAnything() {
            final var err = validator.validate(get().path("/additional-true-explode?x=anything"));
            assertEquals(0, err.size(), err.toString());
        }

        @Test
        void acceptedByOneOfTwoObjects() {
            assertEquals(0, validator.validate(get().path("/two-exploded-additional?x=1234")).size());
            assertEquals(0, validator.validate(get().path("/two-exploded-additional?x=abc")).size());
        }

        /**
         * A value is collected by the same query-parameter rules it is validated with, e.g. a number for a string branch of oneOf.
         */
        @Test
        void oneOfStringBranchAcceptsNumber() {
            final var err = validator.validate(get().path("/additional-one-of-explode?x=12"));
            assertEquals(0, err.size(), err.toString());
        }

        @Test
        void oneOfNoBranchMatchesReported() {
            final var err = validator.validate(get().path("/additional-one-of-explode?x=abcd"));
            assertEquals(1, err.size(), err.toString());
            assertFalse(err.getFirst().getMessage().contains("Unknown query parameter"), err.toString());
        }

        @Test
        void acceptedByNoneOfTwoObjectsIsUnknown() {
            final var err = validator.validate(get().path("/two-exploded-additional?x=abcd"));
            assertEquals(1, err.size(), err.toString());
            assertTrue(err.getFirst().getMessage().contains("Unknown query parameter 'x'"), err.toString());
        }
    }

    private @NotNull ParameterParser getParser(Parameter parameter) {
        return AbstractParameterParser.instance(validator.getApi(), "object", parameter);
    }
}