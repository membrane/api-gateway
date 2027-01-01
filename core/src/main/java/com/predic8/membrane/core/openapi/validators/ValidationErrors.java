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

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static com.predic8.membrane.core.openapi.util.Utils.setFieldIfNotNull;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.Direction.REQUEST;

/**
 * Keeps the first {@link #MAX_ERRORS} errors. Further errors are dropped, see {@link #isTruncated()}.
 */
public class ValidationErrors {

    /**
     * Limits the work and the size of the report for a message with many violations.
     */
    static final int MAX_ERRORS = 10;

    private final List<ValidationError> errors = new ArrayList<>();

    private boolean truncated;

    public enum Direction { REQUEST, RESPONSE }

    public static ValidationErrors error(ValidationContext ctx, String message) {
        ValidationErrors ve = new ValidationErrors();
        ve.add(ctx, message);
        return ve;
    }

    public static ValidationErrors error(ValidationContext ctx, MaskableMessage message) {
        ValidationErrors ve = new ValidationErrors();
        ve.add(ctx, message);
        return ve;
    }

    public List<ValidationError> getErrors() {
        return errors;
    }

    public ValidationErrors add(ValidationError error) {
        if (error == null)
            return this;
        if (errors.size() < MAX_ERRORS)
            errors.add(error);
        else
            truncated = true;
        return this;
    }

    public void add(List<ValidationError> errors) {
        errors.forEach(this::add);
    }

    public ValidationErrors add(ValidationErrors ve) {
        if (ve == null)
            return this;
        add(ve.errors);
        truncated |= ve.truncated;
        return this;
    }

    public ValidationErrors add(ValidationContext ctx, String message) {
        return add(new ValidationError(ctx, message));
    }

    public ValidationErrors add(ValidationContext ctx, MaskableMessage message) {
        return add(new ValidationError(ctx, message));
    }

    /**
     * @return whether there were more errors than are kept. Validators can stop then, because further errors would be
     * dropped.
     */
    public boolean isTruncated() {
        return truncated;
    }

    /**
     * @return the errors that match the predicate, truncated if these errors are
     */
    ValidationErrors filter(Predicate<ValidationError> predicate) {
        final var result = new ValidationErrors();
        result.add(errors.stream().filter(predicate).toList());
        result.truncated = truncated;
        return result;
    }

    public int size() {
        return errors.size();
    }

    public static ValidationErrors empty() {
        return new ValidationErrors();
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    public ValidationError get(int i) {
        return errors.get(i);
    }

    public ValidationError getFirst() {
        return errors.getFirst();
    }

    public Stream<ValidationError> stream() {
        return errors.stream();
    }

    public Map<String,Object> getErrorMessage(Direction direction) {
        return getErrorMessage(direction, false);
    }

    public Map<String,Object> getErrorMessage(Direction direction, boolean maskValues) {

        var root = new LinkedHashMap<String, Object>();

        if (errors.isEmpty()) {
            root.put("message", "No validation errors!");
            return root;
        }

        Map<String, List<Map<String, Object>>> m = getValidationErrorsGroupedByLocation(direction, maskValues);
        ValidationContext ctx = errors.getFirst().getContext();
        setFieldIfNotNull(root, "method", ctx.getMethod());
        setFieldIfNotNull(root, "uriTemplate", ctx.getUriTemplate());
        setFieldIfNotNull(root, "path", ctx.getPath());
        setFieldIfNotNull(root, "parameter", ctx.getParameter());
        setFieldIfNotNull(root, "schemaType", ctx.getSchemaType());
        root.put("errors", m);
        if (truncated)
            root.put("errorsTruncated", true);
        return root;
    }

    private Map<String, List<Map<String, Object>>> getValidationErrorsGroupedByLocation(Direction direction, boolean maskValues) {
        Map<String, List<Map<String, Object>>> m = new HashMap<>();
        errors.forEach(ve -> {
            List<Map<String, Object>> ves = new ArrayList<>();
            ves.add(ve.getContentMap(maskValues));
            m.merge(getLocationFor(direction, ve), ves, (vesOld, vesNew) -> {
                vesOld.addAll(vesNew);
                return vesOld;
            });
        });
        return m;
    }

    private String getLocationFor(Direction direction, ValidationError ve) {
        if (direction.equals(REQUEST)) {
            return ve.getContext().getLocationForRequest();
        }
        return ve.getContext().getLocationForResponse();
    }

    public boolean hasErrors() {
        return size() > 0;
    }

    @Override
    public String toString() {
        return toString(false);
    }

    public String toString(boolean maskValues) {
        StringJoiner joiner = new StringJoiner(", ", "[", "]");
        errors.forEach(ve -> joiner.add(ve.toString(maskValues)));
        return "ValidationErrors{errors=" + joiner + (truncated ? ", truncated" : "") + '}';
    }
}
