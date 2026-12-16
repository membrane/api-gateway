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

import com.fasterxml.jackson.databind.JsonNode;
import com.predic8.membrane.core.openapi.model.Request;
import io.swagger.v3.oas.models.media.Schema;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static com.predic8.membrane.core.openapi.validators.ValidationContext.ValidatedEntityType.*;
import static com.predic8.membrane.core.util.json.JsonUtil.escapeJsonPointerSegment;
import static java.util.stream.Collectors.toUnmodifiableSet;

public class ValidationContext {

    private String method;
    private String path;
    private String uriTemplate;
    private String jsonPointer = "";

    /**
     * Query, path, (matrix) parameter name
     */
    private String parameter;

    private String schemaType;
    private String complexType;
    private ValidatedEntityType validatedEntityType;
    private String validatedEntity;
    private int statusCode;

    /**
     * Methods the matching path supports, reported in the Allow header of a 405. Null unless the method is not allowed.
     */
    private List<String> allowedMethods;

    /**
     * The component schemas whose $ref has already been resolved on the current branch of the
     * validation, each paired with the JSON pointer of the value it was resolved for. Used solely
     * to break reference cycles; unlike {@link #complexType} it is never reported to the caller.
     * Immutable and copied on write, so it is scoped to the branch rather than to the whole
     * validation run.
     * <p>
     * The pointer is part of the key because a recursive schema is not a cycle: {@code Node.next}
     * pointing back at {@code Node} has to be validated again for every nested node. Only a
     * reference that returns to the same schema for the same value cannot make progress.
     */
    private Set<VisitedRef> visitedRefs = Set.of();

    /**
     * A resolved $ref, identified by the referenced schema and the value it was resolved for.
     */
    private record VisitedRef(String name, String jsonPointer) {}

    /**
     * Whether a value is valid against a subschema, remembered for one top-level validation and shared by all
     * contexts derived from it. anyOf/oneOf validate their branches and unevaluatedProperties needs to know which
     * of them match. Without remembering, a recursive schema validates its subtree twice on every level, see #3482.
     * Created by {@link #withValidityCache()}, null before.
     */
    private Map<ValidityKey, Boolean> validityCache;

    /**
     * Schema and value by identity: their equals() and hashCode() are deep. The names of the references already
     * resolved for the value by content: they can truncate its validation, see {@link #hasVisited(String)}, and a
     * truncated reference cycle drops errors. References resolved for other values cannot affect this one.
     */
    @SuppressWarnings("rawtypes")
    private record ValidityKey(Schema schema, JsonNode value, Set<String> visitedRefNames) {
        @Override
        public boolean equals(Object o) {
            return o instanceof ValidityKey k && schema == k.schema && value == k.value && visitedRefNames.equals(k.visitedRefNames);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * System.identityHashCode(schema) + System.identityHashCode(value)) + visitedRefNames.hashCode();
        }
    }

    public enum Content { JSON, XML }

    private Content content = Content.JSON;

    public static ValidationContext fromRequest(Request<?> request) {
        ValidationContext ctx = new ValidationContext();
        ctx.method = request.getMethod();
        ctx.path = request.getPath();
        ctx.statusCode = 400;
        return ctx;
    }

    public ValidationContext(ValidationContext ctx) {
        this.method = ctx.method;
        this.path = ctx.path;
        this.uriTemplate = ctx.uriTemplate;
        this.jsonPointer = ctx.jsonPointer;
        this.schemaType = ctx.schemaType;
        this.complexType = ctx.complexType;
        this.validatedEntityType = ctx.validatedEntityType;
        this.validatedEntity = ctx.validatedEntity;
        this.statusCode = ctx.statusCode;
        this.allowedMethods = ctx.allowedMethods;
        this.parameter = ctx.parameter;
        this.visitedRefs = ctx.visitedRefs;
        this.validityCache = ctx.validityCache;
        this.content = ctx.content;
    }

    public ValidationContext() {
    }

    public static ValidationContext create() {
        return new ValidationContext();
    }

    public ValidationContext deepCopy() {
        return new ValidationContext(this);
    }

    public String getJSONpointer() {
        return jsonPointer;
    }

    public String getMethod() {
        return method;
    }

    public String getParameter() {
        return parameter;
    }

    public ValidatedEntityType getValidatedEntityType() {
        return validatedEntityType;
    }

    public String getValidatedEntity() {
        return validatedEntity;
    }

    public String getSchemaType() {
        return schemaType;
    }

    public String getComplexType() {
        return complexType;
    }

    public String getLocationForRequest() {
        return getLocation("REQUEST");
    }

    public String getLocationForResponse() {
        return getLocation("RESPONSE");
    }

    private String getLocation(String message) {
        StringBuilder sb = new StringBuilder();
        sb.append(message);
        sb.append("/");

        if(validatedEntityType == null)
            return sb.toString();

        if (validatedEntityType.equals(QUERY_PARAMETER) || validatedEntityType.equals(PATH_PARAMETER)) {
            sb.append(validatedEntityType.name());
            appendValidatedEntity(sb);
        } else if (validatedEntityType.equals(MEDIA_TYPE)) {
            sb.append("HEADER/Content-Type");
        } else {
            sb.append(validatedEntityType.name());
            if (!jsonPointer.isEmpty()) {
                sb.append("#");
                sb.append(getJSONpointer());
            }
        }

        return sb.toString();
    }

    private void appendValidatedEntity(StringBuilder sb) {
        if (validatedEntity != null) {
            sb.append("/");
            sb.append(validatedEntity);
        }
    }

    public ValidationContext path(String path) {
        ValidationContext ctx = this.deepCopy();
        ctx.path = path;
        return ctx;
    }

    public ValidationContext method(String method) {
        ValidationContext ctx = this.deepCopy();
        ctx.method = method;
        return ctx;
    }

    public ValidationContext parameter(String parameter) {
        ValidationContext ctx = this.deepCopy();
        ctx.parameter = parameter;
        return ctx;
    }

    public ValidationContext uriTemplate(String uriTemplate) {
        ValidationContext ctx = this.deepCopy();
        ctx.uriTemplate = uriTemplate;
        return ctx;
    }

    public ValidationContext entityType(ValidatedEntityType type) {
        ValidationContext ctx = this.deepCopy();
        ctx.validatedEntityType = type;
        return ctx;
    }

    public ValidationContext entity(String entity) {
        ValidationContext ctx = this.deepCopy();
        ctx.validatedEntity = entity;
        return ctx;
    }

    /**
     * For content that cannot be parsed. In a request it is the sender's error and the status stays. In a response,
     * whose errors carry a 5xx status, it is an invalid response of the backend, which a gateway answers with 502
     * (RFC 9110, section 15.6.3). Not used for XML: a SOAP or XML backend answers with 500, so XML that cannot be
     * parsed stays a 500 as well.
     */
    public ValidationContext unparsable() {
        return statusCode >= 500 ? statusCode(502) : this;
    }

    public ValidationContext statusCode(int statusCode) {
        ValidationContext ctx = this.deepCopy();
        ctx.statusCode = statusCode;
        return ctx;
    }

    public ValidationContext allowedMethods(Collection<String> methods) {
        ValidationContext ctx = this.deepCopy();
        ctx.allowedMethods = List.copyOf(methods);
        return ctx;
    }

    public ValidationContext schemaType(String type) {
        ValidationContext ctx = this.deepCopy();
        ctx.schemaType = type;
        return ctx;
    }

    public ValidationContext complexType(String type) {
        ValidationContext ctx = this.deepCopy();
        ctx.complexType = type;
        return ctx;
    }

    /**
     * Marks the component schema {@code name} as resolved for the value at the current JSON
     * pointer, see {@link #visitedRefs}.
     */
    public ValidationContext visitRef(String name) {
        ValidationContext ctx = this.deepCopy();
        ctx.visitedRefs = Stream.concat(visitedRefs.stream(), Stream.of(visitedRef(name))).collect(toUnmodifiableSet());
        return ctx;
    }

    /**
     * @return whether {@code name} has already been resolved for the value at the current JSON
     * pointer, which means resolving it again cannot make progress
     */
    public boolean hasVisited(String name) {
        return visitedRefs.contains(visitedRef(name));
    }

    private VisitedRef visitedRef(String name) {
        return new VisitedRef(name, jsonPointer);
    }

    public boolean hasValidityCache() {
        return validityCache != null;
    }

    /**
     * @return a context with an empty validity cache, see {@link #validityCache}
     */
    public ValidationContext withValidityCache() {
        ValidationContext ctx = this.deepCopy();
        ctx.validityCache = new HashMap<>();
        return ctx;
    }

    /**
     * @return whether value is valid against schema, computed by validation unless already known
     */
    @SuppressWarnings("rawtypes")
    public boolean isValid(Schema schema, Object value, BooleanSupplier validation) {
        // Top-level values like a Body are parsed again on every validation, so their identity is no key
        if (validityCache == null || !(value instanceof JsonNode node))
            return validation.getAsBoolean();
        final var key = new ValidityKey(schema, node, visitedRefNames());
        final var cached = validityCache.get(key);
        if (cached != null)
            return cached;
        // Not computeIfAbsent(): the validation adds entries for nested values itself
        final var valid = validation.getAsBoolean();
        validityCache.put(key, valid);
        return valid;
    }

    /**
     * @return the names of the references already resolved for the value at the current JSON pointer
     */
    private Set<String> visitedRefNames() {
        return visitedRefs.stream()
                .filter(ref -> ref.jsonPointer().equals(jsonPointer))
                .map(VisitedRef::name)
                .collect(toUnmodifiableSet());
    }

    public ValidationContext content(Content content) {
        ValidationContext ctx = this.deepCopy();
        ctx.content = content;
        return ctx;
    }

    public String getPath() {
        return path;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public List<String> getAllowedMethods() {
        return allowedMethods;
    }

    public String getUriTemplate() {
        return uriTemplate;
    }

    public boolean isXML() {
        return content == Content.XML;
    }

    /**
     * @param segment raw, unescaped segment, e.g. a property name. It is escaped as defined by RFC 6901.
     */
    public ValidationContext addJSONpointerSegment(String segment) {
        ValidationContext ctx = this.deepCopy();
        ctx.jsonPointer = ctx.jsonPointer + "/" + escapeJsonPointerSegment(segment);
        return ctx;
    }

    public enum ValidatedEntityType {
        PATH("path"),
        METHOD("method"),
        PATH_PARAMETER("path parameter"),
        QUERY_PARAMETER("query parameter"),
        HEADER_PARAMETER("header parameter"),
        BODY("body"),
        MEDIA_TYPE("media type");

        public final String name;
        ValidatedEntityType(String s) {
            this.name = s;
        }
    }

    @Override
    public String toString() {
        return "ValidationContext{" +
                "method='" + method + '\'' +
                ", path='" + path + '\'' +
                ", parameter='" + parameter + '\'' +
                ", uriTemplate='" + uriTemplate + '\'' +
                ", xpointer='" + jsonPointer + '\'' +
                ", schemaType='" + schemaType + '\'' +
                ", complexType='" + complexType + '\'' +
                ", validatedEntityType=" + validatedEntityType +
                ", validatedEntity='" + validatedEntity + '\'' +
                ", statusCode=" + statusCode +
                '}';
    }
}
