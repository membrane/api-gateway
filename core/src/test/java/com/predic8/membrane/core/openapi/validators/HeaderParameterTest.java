/* Copyright 2023 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.openapi.validators;

import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.util.stream.*;

import static com.predic8.membrane.core.openapi.util.Utils.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.*;

class HeaderParameterTest extends AbstractValidatorTest {

    final Exchange exc = new Exchange(null);
    Request request;

    @Override
    protected String getOpenAPIFileName() {
        return "/openapi/specs/header-params.yml";
    }

    @BeforeEach
    public void setUp() throws Exception {
        request = Request.get("/cities").build();
        exc.setOriginalRequestUri("/cities");
        super.setUp();
    }

    static Stream<Arguments> headerDataProvider() {
        return Stream.of(
                arguments(new Header() {{
                    setValue("X-Padding", "V0hQCMkJV4mKigp");
                    setValue("X-Token", "122"); // Must be Integer
                }}, 0),
                arguments(new Header() {{
                    setValue("X-Padding", "V0hQCMkJV4mKigp");
                    setValue("X-Token", "foo"); // Shoud be Integer
                }}, 1),
                arguments(new Header() {{
                    setValue("X-Padding", "V0hQCMkJV4mKigp");
                }}, 1),
                arguments(new Header() {{
                    setValue("X-Token", "1222");
                    setValue("X-Test", "V0hQCMkJV4mKigp"); // Should be ignored by validation
                }}, 0),
                // Casing
                arguments(new Header() {{
                    setValue("x-token", "1222");
                    setValue("x-test", "V0hQCMkJV4mKigp"); // Should be ignored by validation
                }}, 0)
        );
    }

    @ParameterizedTest
    @MethodSource("headerDataProvider")
    void headerParamTest(Header header, int expected) throws Exception {
        request.setHeader(header);
        exc.setRequest(request);

        ValidationErrors errors = validator.validate(getOpenapiValidatorRequest(exc));

        System.out.println("errors = " + errors);
        assertEquals(expected, errors.size());


        if (errors.isEmpty())
            return;

        ValidationError ve = errors.get(0);
        assertEquals(400, ve.getContext().getStatusCode());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/header-arrays|X-Ids|1,2,3",
            "/header-arrays|X-Ids|1, 2",
            "/header-arrays|X-Names|123,abc",
            "/header-objects|X-Color|R,100,G,200",
            "/header-objects|X-Exploded-Color|R=100,G=200"
    })
    void structuredHeader(String path, String name, String value) throws Exception {
        final var errors = validateHeader(path, name, value);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void repeatedHeaderFieldIsValidatedAsAWhole() throws Exception {
        final var header = new Header();
        header.add("X-Token", "foo"); // Should be Integer
        header.add("X-Token", "1");
        request.setHeader(header);
        exc.setRequest(request);

        final var errors = validator.validate(getOpenapiValidatorRequest(exc));

        assertEquals(1, errors.size());
        assertEquals("X-Token", errors.getFirst().getContext().getValidatedEntity());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "X-Ids|1,a",
            "X-Ids|1,2,3,4",
            "X-Names|abcd"
    })
    void invalidArrayHeader(String name, String value) throws Exception {
        final var errors = validateHeader("/header-arrays", name, value);
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "X-Color|R,red",
            "X-Color|G,1",
            "X-Color|R,1,G",
            "X-Exploded-Color|R=1,B=2",
            "X-Exploded-Color|R=1,G"
    })
    void invalidObjectHeader(String name, String value) throws Exception {
        final var errors = validateHeader("/header-objects", name, value);
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
    }

    @Test
    void repeatedArrayHeaderFieldsAreOneList() throws Exception {
        assertTrue(validateHeaderLines("/header-arrays", "X-Ids", "1", "2").isEmpty()); // minItems: 2
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "a|1",     // item type
            "1,2|3,4"  // maxItems
    })
    void invalidRepeatedArrayHeaderFields(String first, String second) throws Exception {
        final var errors = validateHeaderLines("/header-arrays", "X-Ids", first, second);
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
    }

    /**
     * A property in two field lines is rejected rather than validating only the value of the last line.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "X-Color|R,x|R,1",
            "X-Exploded-Color|R=x|R=1"
    })
    void duplicatePropertyInRepeatedObjectHeaderFields(String name, String first, String second) throws Exception {
        final var errors = validateHeaderLines("/header-objects", name, first, second);
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
    }

    private ValidationErrors validateHeaderLines(String path, String name, String... values) throws Exception {
        final var builder = Request.get(path);
        for (final var value : values)
            builder.header(name, value);
        exc.setOriginalRequestUri(path);
        exc.setRequest(builder.build());
        return validator.validate(getOpenapiValidatorRequest(exc));
    }

    private ValidationErrors validateHeader(String path, String name, String value) throws Exception {
        final var req = Request.get(path).header(name, value).build();
        exc.setOriginalRequestUri(path);
        exc.setRequest(req);
        return validator.validate(getOpenapiValidatorRequest(exc));
    }
}
