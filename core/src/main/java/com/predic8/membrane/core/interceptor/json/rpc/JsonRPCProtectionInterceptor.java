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

package com.predic8.membrane.core.interceptor.json.rpc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.PayloadType;
import com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.RequestValidationResult;
import com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.ResponseValidationContext;
import com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.ValidationError;
import com.predic8.membrane.core.jsonrpc.JSONRPCResponse;
import com.predic8.membrane.core.util.config.allowdeny.Rule;
import com.predic8.membrane.core.util.json.InvalidJsonException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

import static com.predic8.membrane.core.util.json.JsonUtil.getJsonText;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Response.statusCode;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.PayloadType.BATCH;
import static com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.PayloadType.SINGLE;
import static com.predic8.membrane.core.interceptor.json.rpc.JsonRPCValidator.getPayloadType;
import static com.predic8.membrane.core.jsonrpc.JSONRPCResponse.ERR_INVALID_REQUEST;
import static java.util.EnumSet.of;

/**
 * @topic 3. Security and Validation
 * @description
 * <p>Protects JSON-RPC endpoints by validating request structure, controlling batch usage,
 * applying ordered allow/deny rules to method names, and optionally validating
 * request parameters and responses against JSON Schema documents.</p>
 *
 * <p>Method rules are evaluated in the configured order. The first matching rule decides
 * whether a method is allowed or denied.</p>
 *
 * <p>Schema validation is configured under <code>schemaValidation</code>. Per-method
 * <code>params</code> and <code>response</code> schemas can use either
 * <code>location</code> for external JSON Schema files or <code>schema</code> for inline
 * schema definitions.</p>
 *
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/security/json-rpc/10-JSON-RPC-Allow-Deny-and-Batch-Validation.yaml">tutorials/security/json-rpc/10-JSON-RPC-Allow-Deny-and-Batch-Validation.yaml</a>.</p>
 *
 * @yaml
 * <pre><code>
 * - jsonRPCProtection:
 *     batch:
 *       enabled: true
 *       maxSize: 50
 *     methods:
 *       - allow: "^rpc\\.(health|echo)$"
 *       - deny: ".*"
 *     schemaValidation:
 *       error:
 *         location: classpath:/json/rpc/error.schema.json
 *       methods:
 *         "rpc.echo":
 *           params:
 *             location: classpath:/json/rpc/echo-params.schema.json
 *           response:
 *             schema:
 *               type: object
 *               required: [message]
 *               properties:
 *                 message:
 *                   type: string
 * </code></pre>
 */
@MCElement(name = "jsonRPCProtection")
public class JsonRPCProtectionInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(JsonRPCProtectionInterceptor.class);
    private static final ObjectMapper OM = new ObjectMapper();
    private static final String JSON_RPC_ELIGIBLE = JsonRPCProtectionInterceptor.class.getName() + ".jsonRpcEligible";
    private static final String RESPONSE_VALIDATION_CONTEXT = JsonRPCProtectionInterceptor.class.getName() + ".responseValidationContext";

    private BatchRule batchRule = new BatchRule();
    private List<Rule> methods = List.of();
    private JsonRPCSchemaValidation schemaValidation = new JsonRPCSchemaValidation();
    private JsonRPCValidator validator;

    public JsonRPCProtectionInterceptor() {
        name = "JSON-RPC protection";
        setAppliedFlow(of(REQUEST, RESPONSE));
    }

    @Override
    public void init() {
        super.init();
        validator = createValidator();
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        if (!exc.getRequest().isPOSTRequest()) {
            return CONTINUE;
        }

        if (!exc.getRequest().isJSON()) {
            return rejectRequest(exc, new ValidationError(
                    getPayloadType(exc.getRequest().getBodyAsStringDecoded()),
                    null,
                    415,
                    ERR_INVALID_REQUEST,
                    "Content-Type %s is not supported. Expected application/json.".formatted(exc.getRequest().getHeader().getContentType())
            ));
        }

        exc.setProperty(JSON_RPC_ELIGIBLE, Boolean.TRUE);

        RequestValidationResult validation;
        try {
            validation = validator.validateRequest(getJsonText(exc.getRequest()));
        } catch (InvalidJsonException e) {
            log.debug("Invalid JSON-RPC request payload.", e);
            validation = validator.invalidRequestEncoding();
        }
        if (validation.responseValidationContext() != null) {
            exc.setProperty(RESPONSE_VALIDATION_CONTEXT, validation.responseValidationContext());
        }
        return rejectRequest(exc, validation.error());
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        if (exc.getResponse() == null || !schemaValidation.hasResponseValidation()) {
            return CONTINUE;
        }

        if (!Boolean.TRUE.equals(exc.getProperty(JSON_RPC_ELIGIBLE, Boolean.class))) {
            return CONTINUE;
        }

        final String body;
        try {
            body = getJsonText(exc.getResponse());
        } catch (InvalidJsonException e) {
            log.debug("Invalid JSON-RPC response payload.", e);
            return rejectResponse(exc, validator.invalidResponseEncoding(getResponseValidationContext(exc, SINGLE)));
        }
        return rejectResponse(exc, validator.validateResponse(body, getResponseValidationContext(exc, getPayloadType(body))));
    }

    /**
     * @param payloadType of the response, used when the request left no context
     */
    private ResponseValidationContext getResponseValidationContext(Exchange exc, PayloadType payloadType) {
        final var context = exc.getProperty(RESPONSE_VALIDATION_CONTEXT, ResponseValidationContext.class);
        if (context == null && schemaValidation.hasErrorValidation()) {
            return new ResponseValidationContext(payloadType, java.util.Map.of());
        }
        return context;
    }

    private Outcome rejectRequest(Exchange exc, ValidationError error) {
        if (error == null) {
            return CONTINUE;
        }
        log.info("Rejected JSON-RPC request: {}", error.message());
        exc.setResponse(createErrorResponse(error));
        return ABORT;
    }

    private Outcome rejectResponse(Exchange exc, ValidationError error) {
        if (error == null) {
            return CONTINUE;
        }
        log.info("Rejected JSON-RPC response: {}", error.message());
        exc.setResponse(createErrorResponse(error));
        return ABORT;
    }

    /**
     * @description Configures whether JSON-RPC batch requests are allowed and how many request objects one batch may contain.
     */
    @MCChildElement(order = 0)
    public void setBatch(BatchRule batchRule) {
        this.batchRule = batchRule;
    }

    /**
     * @description
     * <p>Configures ordered allow/deny rules for JSON-RPC method names.</p>
     *
     * <p>The first matching rule decides whether the method is allowed or denied. Methods that do not match any configured rule are allowed. To switch to default-deny behavior, add a final deny rule such as <code>deny: .*</code>.</p>
     */
    @MCChildElement(order = 1)
    public void setMethods(List<Rule> methods) {
        this.methods = methods;
    }

    /**
     * @description Configures JSON Schema validation for params, responses, and error objects.
     */
    @MCChildElement(order = 2)
    public void setSchemaValidation(JsonRPCSchemaValidation schemaValidation) {
        this.schemaValidation = schemaValidation == null ? new JsonRPCSchemaValidation() : schemaValidation;
    }

    public JsonRPCSchemaValidation getSchemaValidation() {
        return schemaValidation;
    }

    public BatchRule getBatch() {
        return batchRule;
    }

    public List<Rule> getMethods() {
        return methods;
    }

    private JsonRPCValidator createValidator() {
        schemaValidation.init(router.getResolverMap(), router.getConfiguration().getUriFactory(), getBeanBaseLocation());
        return new JsonRPCValidator(batchRule, methods, schemaValidation);
    }

    private Response createErrorResponse(ValidationError error) {
        try {
            if (error.payloadType() == BATCH) {
                return statusCode(error.httpStatus())
                        .contentType(APPLICATION_JSON)
                        .body(OM.writeValueAsString(List.of(JSONRPCResponse.error(error.responseId(), error.code(), error.message()))))
                        .build();
            }

            return statusCode(error.httpStatus())
                    .contentType(APPLICATION_JSON)
                    .body(JSONRPCResponse.error(error.responseId(), error.code(), error.message()).toJson())
                    .build();
        } catch (IOException e) {
            throw new RuntimeException("Could not create JSON-RPC error response", e);
        }
    }

}
