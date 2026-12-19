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

package com.predic8.membrane.core.interceptor.mcp;

import static com.predic8.membrane.core.util.json.JsonUtil.getJsonText;
import static com.predic8.membrane.core.interceptor.mcp.MCPProtectionValidator.parseError;
import com.predic8.membrane.core.util.json.InvalidJsonException;
import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.http.Response.ResponseBuilder;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.mcp.MCPProtectionValidator.ValidationError;
import com.predic8.membrane.core.util.config.allowdeny.Rule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Request.METHOD_POST;
import static com.predic8.membrane.core.http.Response.statusCode;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.jsonrpc.JSONRPCRequest.parse;
import static com.predic8.membrane.core.jsonrpc.JSONRPCResponse.ERR_INTERNAL_ERROR;
import static com.predic8.membrane.core.jsonrpc.JSONRPCResponse.ERR_INVALID_REQUEST;
import static com.predic8.membrane.core.jsonrpc.JSONRPCResponse.error;
import static com.predic8.membrane.core.mcp.MCPToolsList.METHOD;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.util.EnumSet.of;

/**
 * @description
 * <p>Protects an MCP endpoint by validating incoming JSON-RPC requests and
 * restricting the MCP methods and tools that clients may use.</p>
 *
 * <p>Only HTTP <code>POST</code> requests with an
 * <code>application/json</code> content type are accepted. JSON-RPC batch
 * requests are rejected.</p>
 *
 * <p><code>initialize</code> and <code>ping</code> are always allowed.
 * <code>tools/list</code>, <code>tools/call</code>, and notifications are
 * enabled by default and can be disabled under <code>methods</code>. Every
 * other method is rejected.</p>
 *
 * <p>Tool rules are evaluated in declaration order and the first matching
 * rule wins. If no rule matches, the tool is allowed. Consequently, all tools
 * are allowed when <code>tools</code> is omitted. Add a final
 * <code>deny: ".*"</code> rule to change this into an allowlist.</p>
 *
 * <p>Denied tools are also removed from <code>tools/list</code> responses so
 * clients do not discover tools they are not allowed to call. A JSON
 * <code>tools/list</code> response that cannot be parsed, e.g. because it
 * exceeds the JSON limits, is answered with <code>502</code> and a JSON-RPC
 * error.</p>
 *
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/mcp/20-MCP-Protection.yaml">tutorials/mcp/20-MCP-Protection.yaml</a>.</p>
 *
 * @topic 10. AI
 * @yaml
 * <pre><code>
 * - mcpProtection:
 *     methods:
 *       toolsList: true
 *       toolsCall: true
 *       notifications: true
 *     tools:
 *       - allow: "listProxies"
 *       - allow: "getStatistics"
 *       - allow: "getExchanges"
 *       - deny: ".*"           # tool names also support regular expressions
 * </code></pre>
 */
@MCElement(name = "mcpProtection")
public class MCPProtectionInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(MCPProtectionInterceptor.class);

    private static final Limited<ObjectMapper> OM = limited(ObjectMapper::new);
    private MCPProtectionMethods methods = new MCPProtectionMethods();
    private static final String TOOLS_LIST_REQUEST = MCPProtectionInterceptor.class.getName() + ".toolsListRequest";
    private List<Rule> tools = List.of();
    private MCPProtectionValidator validator;

    public MCPProtectionInterceptor() {
        name = "MCP protection";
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
            return reject(exc, new ValidationError(
                    null,
                    false,
                    405,
                    ERR_INVALID_REQUEST,
                    "HTTP method %s is not supported. Expected POST.".formatted(exc.getRequest().getMethod())
            ), true);
        }

        if (!exc.getRequest().isJSON()) {
            return reject(exc, new ValidationError(
                    null,
                    false,
                    415,
                    ERR_INVALID_REQUEST,
                    "Content-Type %s is not supported. Expected application/json.".formatted(
                            exc.getRequest().getHeader().getContentType()
                    )
            ), false);
        }

        final String body;
        try {
            body = getJsonText(exc.getRequest());
        } catch (InvalidJsonException e) {
            log.debug("Invalid MCP JSON payload.", e);
            return reject(exc, parseError(), false);
        }
        ValidationError error = getValidator().validate(body);
        if (error == null) {
            final var toolsList = toolsListRequest(body);
            if (toolsList != null)
                exc.setProperty(TOOLS_LIST_REQUEST, toolsList);
        }
        return reject(exc, error, false);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        if (exc.getResponse() == null || !(exc.getProperty(TOOLS_LIST_REQUEST) instanceof ToolsListRequest toolsList)) {
            return CONTINUE;
        }

        // Filtering event streams is #3881
        if (!exc.getResponse().isJSON()) {
            return CONTINUE;
        }

        try {
            JsonNode response = OM.get().readTree(getJsonText(exc.getResponse()));
            JsonNode resultNode = response == null ? null : response.get("result");
            if (!(resultNode instanceof ObjectNode result)) {
                return CONTINUE;
            }

            JsonNode listedTools = result.get("tools");
            if (listedTools == null || !listedTools.isArray()) {
                return CONTINUE;
            }

            var filteredTools = OM.get().createArrayNode();
            listedTools.forEach(tool -> {
                JsonNode name = tool.get("name");
                if (name == null || !name.isTextual() || getValidator().isToolPermitted(name.textValue())) {
                    filteredTools.add(tool);
                }
            });
            if (filteredTools.size() != listedTools.size()) {
                result.set("tools", filteredTools);
                exc.getResponse().setBodyContent(OM.get().writeValueAsBytes(response));
            }
        } catch (JsonProcessingException e) {
            // Forwarding the catalog unfiltered would disclose denied tools
            log.info("Rejected MCP tools/list response that cannot be filtered: {}", escapeControlCharsForLog(e.getOriginalMessage()));
            exc.setResponse(createErrorResponse(new ValidationError(
                    toolsList.id(),
                    false,
                    502,
                    ERR_INTERNAL_ERROR,
                    "The tools/list response of the MCP server could not be filtered."
            ), false));
            return ABORT;
        }
        return CONTINUE;
    }

    /**
     * @return the tools/list request in body, or <code>null</code> if body is another request
     */
    private ToolsListRequest toolsListRequest(String body) {
        try {
            final var request = parse(body);
            return METHOD.equals(request.getMethod()) ? new ToolsListRequest(request.getId()) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private record ToolsListRequest(Object id) {
    }

    /**
     * @description
     * <p>Configures the optional MCP method groups. <code>initialize</code>
     * and <code>ping</code> cannot be disabled by this interceptor.</p>
     */
    @MCChildElement(order = 1)
    public void setMethods(MCPProtectionMethods methods) {
        this.methods = methods == null ? new MCPProtectionMethods() : methods;
    }

    /**
     * @description
     * <p>Configures ordered allow and deny rules for tool names used by
     * <code>tools/call</code> and advertised by <code>tools/list</code>.
     * Rules support regular expressions. The first matching rule wins; tools
     * unmatched by any rule are allowed.</p>
     *
     * <p>When no rules are configured, all tools are allowed. To allow only
     * explicitly listed tools, place their <code>allow</code> rules first and
     * finish the list with <code>deny: ".*"</code>.</p>
     */
    @MCChildElement(order = 2)
    public void setTools(List<Rule> tools) {
        this.tools = tools == null ? List.of() : tools;
    }

    public MCPProtectionMethods getMethods() {
        return methods;
    }

    public List<Rule> getTools() {
        return tools;
    }

    private MCPProtectionValidator getValidator() {
        if (validator == null) {
            validator = createValidator();
        }
        return validator;
    }

    private MCPProtectionValidator createValidator() {
        return new MCPProtectionValidator(methods, tools);
    }

    private Outcome reject(Exchange exc, ValidationError error, boolean addAllowHeader) {
        if (error == null) {
            return CONTINUE;
        }

        log.info("Rejected MCP request: {}", escapeControlCharsForLog(error.message()));
        if (error.notification()) {
            exc.setResponse(statusCode(error.httpStatus()).bodyEmpty().build());
            return ABORT;
        }
        exc.setResponse(createErrorResponse(error, addAllowHeader));
        return ABORT;
    }

    private Response createErrorResponse(ValidationError error, boolean addAllowHeader) {
        try {
            ResponseBuilder builder = statusCode(error.httpStatus())
                    .contentType(APPLICATION_JSON)
                    .body(error(error.responseId(), error.code(), error.message()).toJson());
            if (addAllowHeader) {
                builder.header("Allow", METHOD_POST);
            }
            return builder.build();
        } catch (IOException e) {
            throw new RuntimeException("Could not create MCP error response", e);
        }
    }
}
