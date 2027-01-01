/* Copyright 2009, 2011 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.openapi.util.UriTemplate;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.parameters.PathParameter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.predic8.membrane.core.openapi.model.Request.delete;
import static com.predic8.membrane.core.openapi.model.Request.get;
import static com.predic8.membrane.core.openapi.validators.ValidationContext.fromRequest;
import static org.junit.jupiter.api.Assertions.*;

class PathParametersTest extends AbstractValidatorTest {

    @Override
protected String getOpenAPIFileName() {
        return "/openapi/specs/path-parameters.yml";
    }

    @Test
    public void oneUuid() {
        ValidationErrors errors = validator.validate(get().path("/v1/uuid-parameter/134"));
//        System.out.println("errors = " + errors);
        assertEquals(1,errors.size());
        ValidationContext vc = errors.get(0).getContext();
        assertEquals("/v1/uuid-parameter/134", vc.getPath());
        assertTrue(errors.get(0).getMessage().contains("UUID"));
    }

    @Test
    public void twoPathParams() {
        ValidationErrors errors = validator.validate(get().path("/v1/two-path-params/1/true"));
//        System.out.println("errors = " + errors);
        assertEquals(0,errors.size());
    }

    @Test
    public void twoPathParamsErrors() {
        ValidationErrors errors = validator.validate(get().path("/v1/two-path-params/a/b"));
//        System.out.println("errors = " + errors);
        assertEquals(2,errors.size());

        ValidationContext vc1 = errors.get(0).getContext();
        assertEquals("/v1/two-path-params/a/b", vc1.getPath());
        assertTrue(errors.get(0).getMessage().contains("not an integer"));

        ValidationContext vc2 = errors.get(1).getContext();
        assertEquals("/v1/two-path-params/a/b", vc2.getPath());
        assertTrue(errors.get(1).getMessage().contains("not a boolean"));
    }

    @Test
    public void twoUUIDPathParams() {
        ValidationErrors errors = validator.validate(get().path("/v1/two-path-uuid-params/7555dd94-1799-4678-b0e0-50ac42748710/409268c1-cc60-4255-ab94-8b5e973fd0a2"));
//        System.out.println("errors = " + errors);
        assertEquals(0,errors.size());
    }

    @Test
    public void twoUUIDPathParamsErrors() {
        ValidationErrors errors = validator.validate(get().path("/v1/two-path-uuid-params/a/b"));
//        System.out.println("errors = " + errors);
        assertEquals(2,errors.size());

        ValidationContext vc1 = errors.get(0).getContext();
        assertEquals("/v1/two-path-uuid-params/a/b", vc1.getPath());
        assertTrue(errors.get(0).getMessage().contains("not a valid UUID"));

        ValidationContext vc2 = errors.get(1).getContext();
        assertEquals("/v1/two-path-uuid-params/a/b", vc2.getPath());
        assertTrue(errors.get(1).getMessage().contains("not a valid UUID"));
    }

    @Test
    public void encodedParamNormal() {
        ValidationErrors errors = validator.validate(get().path("/v1/encoded-allow/abc"));
        assertEquals(0,errors.size());
    }

    @Test
    public void encodedParamLength() {
        // maxLength = 5, Is "a%20b%20c" decoded to "a b c" ?
        ValidationErrors errors = validator.validate(get().path("/v1/encoded-allow/a%20b%20c"));
        assertEquals(0,errors.size());
    }

    @Test
    public void blockEncodedParam() {
        ValidationErrors errors = validator.validate(get().path("/v1/encoded-block/%23"));
        assertEquals(1,errors.size());
        assertTrue(errors.get(0).getMessage().contains("'#' does not match"));
    }

    @Test
    public void underscoreParam() {
        ValidationErrors errors = validator.validate(get().path("/v1/encoded-block/%5F"));
        assertEquals(1,errors.size());
        assertTrue(errors.get(0).getMessage().contains("'_' does not match"));
    }

    @Test
    void declaredPathParameterNotInTemplateIsIgnored() {
        final var errors = validator.validate(get().path("/v1/pets/7"));
        assertEquals(0, errors.size());
    }

    @Test
    void declaredPathParameterNotInTemplateOthersStillValidated() {
        final var errors = validator.validate(get().path("/v1/pets/abc"));
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().getMessage().contains("not an integer"));
    }

    @Test
    void minimumBeyondDoubleRange() {
        final var errors = validator.validate(get().path("/v1/limited/-%s/5".formatted("9".repeat(309))));
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().getMessage().contains("minimum"));
    }

    @Test
    void maximumBeyondDoublePrecision() {
        final var errors = validator.validate(get().path("/v1/limited/1/5.0000000000000000001"));
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().getMessage().contains("maximum"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e10000000", "1e2147483647"})
    @Timeout(5)
    void multipleOfWithExtremeExponent(String value) {
        final var errors = validator.validate(get().path("/v1/multiples/" + value));
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().getMessage().contains("maximum"));
    }

    /**
     * A path without template expressions: the declared path parameter is skipped like in a path with other expressions.
     */
    @Test
    void declaredPathParameterWithoutAnyTemplateExpressionIsIgnored() {
        final var request = get().path("/pets");
        assertTrue(request.parsePathParameters(UriTemplate.of("/pets")));
        final var errors = new PathParametersValidator(validator.getApi()).validatePathParameters(fromRequest(request).uriTemplate("/pets"), request,
                List.of(new PathParameter().name("ownerId").schema(new IntegerSchema())));
        assertNotNull(errors);
        assertTrue(errors.isEmpty());
    }

    @Test
    void arrays() {
        final var errors = validator.validate(delete().path("/v1/arrays/1,2"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void arrayWithInvalidItem() {
        final var errors = validator.validate(delete().path("/v1/arrays/1,a"));
        assertEquals(1, errors.size());
        assertEquals("/1", errors.getFirst().getContext().getJSONpointer());
    }

    @Test
    void explodedArray() {
        assertTrue(validator.validate(delete().path("/v1/exploded-arrays/1,2,3")).isEmpty());
    }

    @Test
    void referencedArrayOfStrings() {
        final var errors = validator.validate(delete().path("/v1/referenced-arrays/123,abc"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void referencedArrayOfStringsInvalidItem() {
        final var errors = validator.validate(delete().path("/v1/referenced-arrays/a,abcd"));
        assertEquals(1, errors.size(), errors.toString());
        assertEquals("/1", errors.getFirst().getContext().getJSONpointer());
    }

    @Test
    void referencedArrayOfStringsTooManyItems() {
        final var errors = validator.validate(delete().path("/v1/referenced-arrays/a,b,abcd"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("maxItems"), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/objects/R,100,G,200", "/v1/objects/R,100,name,123", "/v1/exploded-objects/R=100,G=200", "/v1/exploded-objects/R=1,name=a%3Db"})
    void object(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void objectWithInvalidProperty() {
        final var errors = validator.validate(get().path("/v1/objects/R,red"));
        assertEquals(1, errors.size(), errors.toString());
        assertEquals("/R", errors.getFirst().getContext().getJSONpointer());
    }

    @Test
    void objectWithUnknownProperty() {
        final var errors = validator.validate(get().path("/v1/exploded-objects/R=1,B=2"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("B"), errors.toString());
    }

    @Test
    void objectWithoutRequiredProperty() {
        final var errors = validator.validate(get().path("/v1/objects/G,1"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("R"), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/objects/R,1,G", "/v1/exploded-objects/R=1,G"})
    void objectNotOfNameValuePairs(String path) {
        final var errors = validator.validate(get().path(path));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("name"), errors.toString());
    }

    /**
     * A string item is validated as it was sent, not as the number it looks like.
     */
    @Test
    void stringItemKeepsLeadingZeros() {
        assertMaxLengthOf0001Exceeded(validator.validate(delete().path("/v1/referenced-arrays/0001,abc")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/objects/R,1,name,0001", "/v1/exploded-objects/R=1,name=0001"})
    void stringPropertyKeepsLeadingZeros(String path) {
        assertMaxLengthOf0001Exceeded(validator.validate(get().path(path)));
    }

    private static void assertMaxLengthOf0001Exceeded(ValidationErrors errors) {
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("'0001'"), errors.toString());
    }

    @Test
    void stringEnumItemThatLooksLikeANumber() {
        final var errors = validator.validate(get().path("/v1/codes/123,456"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * RFC 6570 §3.2.2: only a literal comma separates items, a comma within an item is percent-encoded.
     * Here two items "a,b" and "c,d", within maxItems: 2 and maxLength: 3.
     */
    @Test
    void encodedCommaIsPartOfAnItem() {
        final var errors = validator.validate(delete().path("/v1/referenced-arrays/a%2Cb,c%2Cd"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * The single item "123,456" is not in the enum.
     */
    @Test
    void itemWithEncodedCommaIsValidatedAsOneValue() {
        final var errors = validator.validate(get().path("/v1/codes/123%2C456"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("123,456"), errors.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/objects/R,1,name,a%2Cb", "/v1/exploded-objects/R=1,name=a%2Cb"})
    void encodedCommaIsPartOfAPropertyValue(String path) {
        final var errors = validator.validate(get().path(path));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    /**
     * The property name is "G=2", which is not allowed by additionalProperties: false.
     */
    @Test
    void encodedEqualsSignIsPartOfAPropertyName() {
        final var errors = validator.validate(get().path("/v1/exploded-objects/R=1,G%3D2=3"));
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("G=2"), errors.toString());
    }

    /**
     * Whitespace in a path is always percent-encoded and therefore part of the value: " 123" and "123 " are not in the enum.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/v1/codes/%20123", "/v1/codes/123%20", "/v1/codes/456,123%20"})
    void whitespaceOfAnItemIsKept(String path) {
        final var errors = validator.validate(get().path(path));
        assertEquals(1, errors.size(), errors.toString());
    }

    /**
     * The property name " G" is not allowed by additionalProperties: false.
     */
    @Test
    void whitespaceOfAPropertyNameIsKept() {
        final var errors = validator.validate(get().path("/v1/objects/R,1,%20G,2"));
        assertEquals(1, errors.size(), errors.toString());
    }

    /**
     * An integer item with whitespace is no integer, like a single integer path parameter.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/v1/arrays/%201", "/v1/arrays/1,2%20"})
    void integerItemWithWhitespaceIsNoInteger(String path) {
        assertNotAnInteger(validator.validate(delete().path(path)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/objects/R,%201", "/v1/exploded-objects/R=1%20"})
    void integerPropertyWithWhitespaceIsNoInteger(String path) {
        assertNotAnInteger(validator.validate(get().path(path)));
    }

    private static void assertNotAnInteger(ValidationErrors errors) {
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().getMessage().contains("not an integer"), errors.toString());
    }
}
