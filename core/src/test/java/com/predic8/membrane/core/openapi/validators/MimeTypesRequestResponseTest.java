/*
 *  Copyright 2022 predic8 GmbH, www.predic8.com
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.openapi.validators;

import com.predic8.membrane.core.openapi.model.Request;
import com.predic8.membrane.core.openapi.model.Response;
import jakarta.mail.internet.ParseException;
import org.junit.jupiter.api.Test;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_XML;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class MimeTypesRequestResponseTest extends AbstractValidatorTest {

    @Override
protected String getOpenAPIFileName() {
        return "/openapi/specs/mimetypes.yml";
    }

    // XML: invalid XML produces a parse error (not "not implemented" any more)
    @Test
    public void invalidXmlRequestBodyProducesParseError() throws ParseException {
        ValidationErrors errors = validator.validate(
                Request.post().path("/application-xml").mediaType(APPLICATION_XML).body("{ not-xml }"));
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("cannot be parsed as xml"));
    }

    @Test
    public void invalidXmlResponseBodyProducesParseError() throws ParseException {
        ValidationErrors errors = validator.validateResponse(Request.get().path("/mimetypes"),
                Response.statusCode(200).mediaType(APPLICATION_XML).body("{ not-xml }"));
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getMessage().toLowerCase().contains("cannot be parsed as xml"));
    }

    // Media type without schema: any content is acceptable, see #3561
    @Test
    void jsonRequestBodyWithoutSchemaIsAccepted() throws ParseException {
        assertEquals(0, validator.validate(
                Request.post().path("/no-schema").mediaType(APPLICATION_JSON).body("{\"name\":\"Mango\"}")).size());
    }

    @Test
    void xmlRequestBodyWithoutSchemaIsAccepted() throws ParseException {
        assertEquals(0, validator.validate(
                Request.post().path("/no-schema").mediaType(APPLICATION_XML).body("<name>Mango</name>")).size());
    }

    @Test
    void jsonResponseBodyWithoutSchemaIsAccepted() throws ParseException {
        assertEquals(0, validator.validateResponse(Request.post().path("/no-schema"),
                Response.statusCode(200).mediaType(APPLICATION_JSON).body("{\"name\":\"Mango\"}")).size());
    }

    // +json media types (RFC 6839) carry one JSON document, like application/json
    @Test
    void plusJsonRequestBodyIsValidated() throws ParseException {
        assertEquals(1, validator.validate(
                Request.post().path("/plus-json").mediaType("application/merge-patch+json").body("{\"name\":7}")).size());
    }

    @Test
    void validPlusJsonRequestBodyIsAccepted() throws ParseException {
        assertEquals(0, validator.validate(
                Request.post().path("/plus-json").mediaType("application/merge-patch+json").body("{\"name\":\"Mango\"}")).size());
    }

    @Test
    void plusJsonResponseBodyIsValidated() throws ParseException {
        assertEquals(1, validator.validateResponse(Request.post().path("/plus-json"),
                Response.statusCode(200).mediaType("application/problem+json").body("{\"name\":7}")).size());
    }

    /**
     * A response the backend sent is the backend's fault: 500, not 400, and not reported as the request.
     */
    @Test
    void unparsablePlusJsonResponseBodyIsServerError() throws ParseException {
        final var errors = validator.validateResponse(Request.post().path("/plus-json"),
                Response.statusCode(200).mediaType("application/problem+json").body("{ not-json"));
        assertEquals(1, errors.size());
        assertEquals(500, errors.getFirst().getContext().getStatusCode());
        assertTrue(errors.getFirst().getMessage().contains("cannot be parsed as JSON"), errors.getFirst().getMessage());
        assertNotEquals("REQUEST", errors.getFirst().getContext().getValidatedEntity());
        assertFalse(errors.getFirst().getMessage().contains("Request"), errors.getFirst().getMessage());
    }

    @Test
    void unparsablePlusJsonRequestBodyIsClientError() throws ParseException {
        final var errors = validator.validate(
                Request.post().path("/plus-json").mediaType("application/merge-patch+json").body("{ not-json"));
        assertEquals(1, errors.size());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
        assertTrue(errors.getFirst().getMessage().contains("cannot be parsed as JSON"), errors.getFirst().getMessage());
    }

    @Test
    void unparsableXmlResponseBodyIsNotReportedAsRequest() throws ParseException {
        final var errors = validator.validateResponse(Request.get().path("/mimetypes"),
                Response.statusCode(200).mediaType(APPLICATION_XML).body("{ not-xml }"));
        assertEquals(500, errors.getFirst().getContext().getStatusCode());
        assertFalse(errors.getFirst().getMessage().contains("Request"), errors.getFirst().getMessage());
    }

    /**
     * A media range in the spec, e.g. application/*, is validated as JSON, as before +json was added.
     */
    @Test
    void jsonBodyForApplicationRangeIsValidated() throws ParseException {
        assertEquals(1, validator.validate(
                Request.post().path("/application-range").mediaType("application/json").body("{\"name\":7}")).size());
    }

    /**
     * A JSON sequence is not one document: without an itemSchema it is not validated, as before.
     */
    @Test
    void jsonSequenceWithoutItemSchemaIsNotValidatedAsOneDocument() throws ParseException {
        assertEquals(0, validator.validate(
                Request.post().path("/ndjson").mediaType("application/x-ndjson").body("{\"name\":\"a\"}\n{\"name\":\"b\"}\n")).size());
    }

    /**
     * A request body is optional unless the spec says required: true, also for a JSON media type with a schema.
     */
    @Test
    void emptyOptionalPlusJsonRequestBodyIsAccepted() throws ParseException {
        assertEquals(0, validator.validate(
                Request.post().path("/plus-json").mediaType("application/merge-patch+json")).size());
    }

    @Test
    void emptyOptionalJsonRequestBodyIsAccepted() throws ParseException {
        assertEquals(0, validator.validate(
                Request.post().path("/application-range").mediaType(APPLICATION_JSON)).size());
    }

    @Test
    void missingOptionalRequestBodyWithoutContentTypeIsAccepted() {
        assertEquals(0, validator.validate(Request.post().path("/plus-json")).size());
    }

    @Test
    void emptyRequiredPlusJsonRequestBodyIsClientError() throws ParseException {
        assertMissingRequiredBody(validator.validate(
                Request.post().path("/plus-json-required").mediaType("application/merge-patch+json")));
    }

    @Test
    void missingRequiredRequestBodyWithoutContentTypeIsClientError() {
        assertMissingRequiredBody(validator.validate(Request.post().path("/plus-json-required")));
    }

    @Test
    void emptyRequiredRequestBodyFromComponentsIsClientError() throws ParseException {
        assertMissingRequiredBody(validator.validate(
                Request.post().path("/plus-json-required-ref").mediaType("application/merge-patch+json")));
    }

    private static void assertMissingRequiredBody(ValidationErrors errors) {
        assertEquals(1, errors.size());
        assertEquals(400, errors.getFirst().getContext().getStatusCode());
        assertTrue(errors.getFirst().getMessage().contains("requires a body"), errors.getFirst().getMessage());
    }

    /**
     * The spec describes a body, so a response without one is the backend's fault.
     */
    @Test
    void emptyPlusJsonResponseBodyIsServerError() throws ParseException {
        assertMissingResponseBody(validator.validateResponse(Request.get().path("/declared-content"),
                Response.statusCode(200).mediaType("application/problem+json")));
    }

    @Test
    void missingResponseBodyWithoutContentTypeIsServerError() {
        assertMissingResponseBody(validator.validateResponse(Request.get().path("/declared-content"),
                Response.statusCode(200)));
    }

    @Test
    void emptyXmlResponseBodyIsServerError() throws ParseException {
        assertMissingResponseBody(validator.validateResponse(Request.get().path("/mimetypes"),
                Response.statusCode(200).mediaType(APPLICATION_XML)));
    }

    /**
     * Responses to HEAD and 204 and 304 responses never carry content, whatever the spec describes.
     */
    @Test
    void responseToHeadWithoutBodyIsAccepted() {
        assertEquals(0, validator.validateResponse(new Request<>("HEAD", "/declared-content"),
                Response.statusCode(200)).size());
    }

    @Test
    void noContentResponseWithoutBodyIsAccepted() {
        assertEquals(0, validator.validateResponse(Request.get().path("/declared-content"),
                Response.statusCode(204)).size());
    }

    @Test
    void notModifiedResponseWithoutBodyIsAccepted() throws ParseException {
        assertEquals(0, validator.validateResponse(Request.get().path("/declared-content"),
                Response.statusCode(304).mediaType("application/problem+json")).size());
    }

    private static void assertMissingResponseBody(ValidationErrors errors) {
        assertEquals(1, errors.size());
        assertEquals(500, errors.getFirst().getContext().getStatusCode());
        assertTrue(errors.getFirst().getMessage().contains("Response has no body"), errors.getFirst().getMessage());
    }
}
