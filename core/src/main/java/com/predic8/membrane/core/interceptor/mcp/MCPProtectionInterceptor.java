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
import com.predic8.membrane.core.util.MessageUtil;
import com.predic8.membrane.core.util.config.allowdeny.Rule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import jakarta.activation.MimeType;
import jakarta.activation.MimeTypeParseException;

import java.util.ArrayList;
import java.util.List;

import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.TEXT_EVENT_STREAM;
import static com.predic8.membrane.core.http.MimeType.isOfMediaType;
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
import static com.predic8.membrane.core.util.json.JsonUtil.readSingleValue;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static com.predic8.membrane.core.util.text.TextUtil.withoutByteOrderMark;
import static java.nio.charset.StandardCharsets.UTF_8;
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
 * clients do not discover tools they are not allowed to call, in
 * <code>application/json</code> as well as in <code>text/event-stream</code>
 * responses. A <code>tools/list</code> response that cannot be parsed, e.g.
 * because it exceeds the JSON limits or uses a content encoding Membrane does
 * not decode, is answered with <code>502</code> and a JSON-RPC error.</p>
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

        final var response = exc.getResponse();
        final var json = response.isJSON();
        if (!json && !isEventStream(response)) {
            return CONTINUE;
        }
        // The body would stay encoded, so denied tools could not be found in it
        if (!response.getHeader().getContentCodings().isEmpty() && !response.isContentEncodingDecoded()) {
            log.info("Rejected MCP tools/list response with a Content-Encoding that cannot be decoded: {}",
                    escapeControlCharsForLog(String.join(", ", response.getHeader().getContentCodings())));
            return rejectUnfilterable(exc, toolsList);
        }
        try {
            if (json) {
                filterJson(response);
            } else {
                filterEventStream(response, toolsList);
            }
        } catch (JsonProcessingException e) {
            log.info("Rejected MCP tools/list response that cannot be filtered: {}", escapeControlCharsForLog(e.getOriginalMessage()));
            return rejectUnfilterable(exc, toolsList);
        }
        return CONTINUE;
    }

    /**
     * Forwarding the catalog unfiltered would disclose denied tools.
     */
    private Outcome rejectUnfilterable(Exchange exc, ToolsListRequest toolsList) {
        exc.setResponse(createErrorResponse(new ValidationError(
                toolsList.id(),
                false,
                502,
                ERR_INTERNAL_ERROR,
                "The tools/list response of the MCP server could not be filtered."
        ), false));
        return ABORT;
    }

    private void filterJson(Response response) throws JsonProcessingException {
        final var message = readSingleValue(getJsonText(response));
        if (removeDeniedTools(message)) {
            response.setBodyContent(OM.get().writeValueAsBytes(message));
            removeJsonCharset(response);
        }
    }

    // Jackson writes UTF-8 regardless of the upstream charset.
    private static void removeJsonCharset(Response response) {
        final var header = response.getHeader();
        try {
            final var type = new MimeType(header.getContentType());
            if (type.getParameter("charset") != null) {
                type.removeParameter("charset");
                header.setContentType(type.toString());
            }
        } catch (MimeTypeParseException ignored) {
            // isJSON() accepts malformed parameters only when no charset is declared.
        }
    }

    /**
     * With the Streamable HTTP transport, the server may answer a request with an event stream that
     * carries the JSON-RPC response next to notifications and requests of its own. The stream is read
     * to its end: the server closes it once the response has been sent. Only the data of the event
     * holding the tools/list response is rewritten; every other line is forwarded as it is.
     * <p>
     * An event whose data is not JSON could be the tools/list response, so it fails the filtering.
     */
    private void filterEventStream(Response response, ToolsListRequest toolsList) throws JsonProcessingException {
        // Event streams are always UTF-8
        // Clients ignore one leading byte order mark, so it must not hide the first field
        final var stream = new String(MessageUtil.getContent(response), UTF_8);
        final var withoutBom = withoutByteOrderMark(stream);
        final var lines = EventStreamLine.split(withoutBom);
        // Kept, so that clients read a second one as part of the first field, as they do in the original
        final var filtered = new StringBuilder(stream.substring(0, stream.length() - withoutBom.length()));
        var changed = false;
        var eventStart = 0;
        for (var i = 0; i < lines.size(); i++) {
            // The last event may lack its closing blank line
            if (lines.get(i).text().isEmpty() || i == lines.size() - 1) {
                changed |= filterEvent(lines.subList(eventStart, i + 1), toolsList, filtered);
                eventStart = i + 1;
            }
        }
        if (changed) {
            response.setBodyContent(filtered.toString().getBytes(UTF_8));
        }
    }

    /**
     * Appends the event to filtered, with denied tools removed if it is the tools/list response.
     *
     * @return whether tools were removed
     */
    private boolean filterEvent(List<EventStreamLine> event, ToolsListRequest toolsList, StringBuilder filtered) throws JsonProcessingException {
        final var dataLines = event.stream().filter(EventStreamLine::isData).toList();
        if (!dataLines.isEmpty()) {
            final var message = readSingleValue(String.join("\n", dataLines.stream().map(EventStreamLine::value).toList()));
            if (toolsList.isAnsweredBy(message) && removeDeniedTools(message)) {
                final var data = "data: " + OM.get().writeValueAsString(message) + dataLines.getFirst().endNotJoiningNext();
                for (final var line : event) {
                    if (line == dataLines.getFirst()) {
                        filtered.append(data);
                    } else if (!line.isData()) {
                        filtered.append(line.text()).append(line.endNotJoiningNext());
                    }
                }
                return true;
            }
        }
        event.forEach(line -> filtered.append(line.text()).append(line.end()));
        return false;
    }

    /**
     * @return whether tools were removed from the result of message
     */
    private boolean removeDeniedTools(JsonNode message) {
        JsonNode resultNode = message == null ? null : message.get("result");
        if (!(resultNode instanceof ObjectNode result)) {
            return false;
        }

        JsonNode listedTools = result.get("tools");
        if (listedTools == null || !listedTools.isArray()) {
            return false;
        }

        var filteredTools = OM.get().createArrayNode();
        listedTools.forEach(tool -> {
            JsonNode name = tool.get("name");
            if (name == null || !name.isTextual() || getValidator().isToolPermitted(name.textValue())) {
                filteredTools.add(tool);
            }
        });
        if (filteredTools.size() == listedTools.size()) {
            return false;
        }
        result.set("tools", filteredTools);
        return true;
    }

    private static boolean isEventStream(Response response) {
        final var contentType = response.getHeader().getContentType();
        return contentType != null && isOfMediaType(TEXT_EVENT_STREAM, contentType);
    }

    /**
     * A line of an event stream and the line end that terminated it, empty for the last line if the
     * stream does not end with a line end.
     */
    private record EventStreamLine(String text, String end) {

        static List<EventStreamLine> split(String stream) {
            final var lines = new ArrayList<EventStreamLine>();
            var start = 0;
            while (start < stream.length()) {
                var end = start;
                while (end < stream.length() && stream.charAt(end) != '\r' && stream.charAt(end) != '\n') {
                    end++;
                }
                var next = end;
                if (next < stream.length() && stream.charAt(next) == '\r') next++;
                if (next < stream.length() && stream.charAt(next) == '\n' && (next == end || stream.charAt(end) == '\r')) next++;
                lines.add(new EventStreamLine(stream.substring(start, end), stream.substring(end, next)));
                start = next;
            }
            return lines;
        }

        /**
         * With data lines removed, a line that ends with CR may come before the blank line ending the event.
         * If that blank line ends with LF, clients would read CR LF as one line end and lose the blank line.
         *
         * @return the line end, with CR LF in place of a CR alone
         */
        String endNotJoiningNext() {
            return end.equals("\r") ? "\r\n" : end;
        }

        boolean isData() {
            return text.equals("data") || text.startsWith("data:");
        }

        /**
         * @return the value of the field, without the one space that may follow the colon
         */
        String value() {
            final var colon = text.indexOf(':');
            if (colon < 0) {
                return "";
            }
            final var value = text.substring(colon + 1);
            return value.startsWith(" ") ? value.substring(1) : value;
        }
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

        /**
         * @return whether message is a response to this request: it carries the same id
         */
        boolean isAnsweredBy(JsonNode message) {
            if (message == null || !message.has("id") || !(message.has("result") || message.has("error"))) {
                return false;
            }
            final var responseId = message.get("id");
            return switch (id) {
                case null -> responseId.isNull();
                case String text -> responseId.isTextual() && text.equals(responseId.textValue());
                // Compared as doubles, as servers and clients in JavaScript compare them: 1.0 and 1e0 match the request
                // id 1, and beyond 2^53 a server may answer with the rounded id. Matching too much only filters more
                case Number number -> responseId.isNumber() && responseId.doubleValue() == number.doubleValue();
                default -> false;
            };
        }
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
