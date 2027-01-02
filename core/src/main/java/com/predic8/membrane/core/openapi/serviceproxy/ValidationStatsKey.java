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

package com.predic8.membrane.core.openapi.serviceproxy;

import com.google.common.collect.ImmutableMap;
import com.predic8.membrane.core.openapi.validators.*;

import java.util.*;

import static com.predic8.membrane.core.http.Request.*;

/**
 * What a validation error is counted by: values from the OpenAPI document or from a fixed set.
 */
public record ValidationStatsKey(String method, String uriTemplate, String schemaType, String complexType,
                                 String validatedEntityType, String validatedEntity) {

    private static final String OTHER = "other";

    private static final Set<String> KNOWN_METHODS = Set.of(METHOD_GET, METHOD_POST, METHOD_PUT, METHOD_PATCH,
            METHOD_DELETE, METHOD_HEAD, METHOD_OPTIONS, METHOD_CONNECT, METHOD_TRACE);

    /**
     * Counts the errors for which there is no room for an entry of their own.
     */
    static final ValidationStatsKey OVERFLOW = new ValidationStatsKey(OTHER, OTHER, OTHER, OTHER, OTHER, OTHER);

    ValidationStatsKey(ValidationContext vc) {
        this(getMethod(vc),
                valueOrEmptyString(vc.getUriTemplate()),
                valueOrEmptyString(vc.getSchemaType()),
                valueOrEmptyString(vc.getComplexType()),
                vc.getValidatedEntityType() != null ? vc.getValidatedEntityType().name() : "",
                getDeclaredEntity(vc));
    }

    private static String getMethod(ValidationContext vc) {
        return vc.getMethod() != null && KNOWN_METHODS.contains(vc.getMethod()) ? vc.getMethod() : OTHER;
    }

    /**
     * For parameters the entity is the name from the OpenAPI document, for a body it is REQUEST or RESPONSE. For the
     * other types it is taken from the message, e.g. the value of the Content-Type header.
     */
    private static String getDeclaredEntity(ValidationContext vc) {
        return switch (vc.getValidatedEntityType()) {
            case PATH_PARAMETER, QUERY_PARAMETER, HEADER_PARAMETER, BODY -> valueOrEmptyString(vc.getValidatedEntity());
            case PATH, METHOD, MEDIA_TYPE -> "";
            case null -> "";
        };
    }

    private static String valueOrEmptyString(String v) {
        return v == null ? "" : v;
    }

    public Map<String,String> getLabels() {
        return new ImmutableMap.Builder<String, String>()
            .put("method", method)
            .put("uritemplate", uriTemplate)
            .put("schematype", schemaType)
            .put("complextype", complexType)
            .put("entitytype", validatedEntityType)
            .put("entity", validatedEntity)
            .build();
    }
}
