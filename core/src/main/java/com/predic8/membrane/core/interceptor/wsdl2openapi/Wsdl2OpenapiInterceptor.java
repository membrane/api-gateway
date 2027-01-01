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

package com.predic8.membrane.core.interceptor.wsdl2openapi;

import static com.predic8.membrane.core.util.json.JsonReadLimits.limited;
import com.predic8.membrane.core.util.json.JsonReadLimits.Limited;
import com.predic8.membrane.core.interceptor.soap2json.Soap2JsonTransformer;
import com.predic8.membrane.core.interceptor.soap2json.Json2SoapTransformer;
import com.predic8.membrane.core.interceptor.soap2json.SoapFaultException;
import com.predic8.membrane.core.interceptor.soap2json.SoapFaultProblemDetails;
import com.predic8.membrane.core.interceptor.soap2json.SelectedPort;
import com.predic8.membrane.core.interceptor.soap2json.WsdlLoader;
import com.predic8.membrane.core.interceptor.soap2json.WsdlPartsToSchema;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.AbstractBody;
import com.predic8.membrane.core.http.EmptyBody;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.openapi.serviceproxy.*;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.wsdl.parser.Definitions;
import com.predic8.membrane.core.util.wsdl.parser.Operation;
import com.predic8.membrane.core.util.xml.XMLInputSourceUtil;
import com.predic8.membrane.core.util.xml.schema.UnmappableJsonException;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.DOMException;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.*;
import java.util.stream.Collectors;

import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.exchange.Exchange.SSL_CONTEXT;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.interceptor.FlowController.recordAbortionReason;
import static com.predic8.membrane.core.interceptor.InterceptorUtil.getInterceptors;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.wsdl2openapi.OperationRouter.*;
import static com.predic8.membrane.core.interceptor.wsdl2openapi.Wsdl2OpenApiConverter.*;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPIPublisher.PATH;
import static com.predic8.membrane.core.util.HttpUtil.getMessageForStatusCode;
import static com.predic8.membrane.core.util.URLParamUtil.DuplicateKeyOrInvalidFormStrategy.ERROR;
import static com.predic8.membrane.core.util.URLParamUtil.getParams;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static com.predic8.membrane.core.util.wsdl.parser.Operation.Direction.OUTPUT;
import static java.util.Locale.ROOT;
import static org.w3c.dom.DOMException.INVALID_CHARACTER_ERR;

/**
 * @description <p>
 * The <i>wsdl2openapi</i> interceptor exposes SOAP/WSDL services via HTTP/JSON/OpenAPI.
 * It automatically converts JSON requests to SOAP XML and SOAP XML responses back to JSON.
 * </p>
 * <p>
 * Can only be used within an <i>api</i>, and only one <i>wsdl2openapi</i> is allowed per API: it
 * owns the paths and the generated OpenAPI document of the API it is placed in. To expose several
 * WSDLs, declare one API per WSDL.
 * </p>
 * <p>
 * An API exposes a single port of a single service of the WSDL. To expose several services of one
 * WSDL, declare one API per service.
 * </p>
 * <p>
 * The service is called at the address in the WSDL, unless the <i>target</i> of the API names another
 * backend. If the target has a host, only the path is taken from the address in the WSDL.
 * </p>
 * <p>
 * The generated OpenAPI document's title is the enclosing <i>api</i>'s <code>name</code>.
 * </p>
 * <p>
 * Errors are returned as problem details documents (RFC 7807). An error the service reports becomes
 * a 500, and the content of an error the WSDL declares appears under <code>details</code>, keyed by
 * the name of the declared error. Errors the gateway itself detects carry the status that fits them,
 * such as 400 for a request it cannot map or 405 for a method the path does not support. Nothing in
 * the response reveals that a SOAP service is being called.
 * </p>
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/wsdl-to-openapi/10-WSDL-to-OpenAPI.yaml">tutorials/wsdl-to-openapi/10-WSDL-to-OpenAPI.yaml</a>.</p>
 * @yaml <pre><code>
 * api:
 *   name: Purchasing API
 *   port: 2000
 *   path: /purchasing
 *   flow:
 *     - wsdl2openapi:
 *         wsdl: http://backend-service/service.wsdl
 *         description: Look up and create purchase orders.
 *         operations:
 *           getAll:
 *             method: GET
 *             path: articles
 *           createOrder:
 *             method: POST
 *             path: orders
 * </code></pre>
 * @topic 6. Web Services with SOAP and WSDL
 */
@MCElement(name = "wsdl2openapi")
public class Wsdl2OpenapiInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(Wsdl2OpenapiInterceptor.class);

    private static final Limited<ObjectMapper> MAPPER = limited(ObjectMapper::new);

    private String wsdl;
    private String description;
    private String version;
    private String service;
    private String port;
    /** The api this plugin lives in. Set by init(), which rejects anything that is not an APIProxy. */
    private APIProxy apiProxy;
    private Definitions definitions;
    private WsdlPartsToSchema xsdToSchema;
    private String basePath;
    private OperationsConfig operations;
    private Map<String, OperationSettings> operationsByName = Map.of();
    /** Replaced wholesale by init(), so a re-init cannot leave routes of the previous WSDL behind. */
    private OperationRouter operationRouter = new OperationRouter("/", List.of());
    /** Set from the generated document in init(), so the document stays the single source of truth. */
    private Map<String, Set<String>> queryParamNames = Map.of();
    /** Per operation, the body property a URL parameter fills where its published name differs. */
    private Map<String, Map<String, String>> urlParamProperties = Map.of();
    /**
     * Everything the runtime needs to serve one operation. Built once per operation in init(): the
     * WSDL does not change, and every request and response needs it. Requests must never read the
     * WSDL model itself — it is a Xerces DOM, which concurrent reads corrupt.
     *
     * @param contentType       the Content-Type of the SOAP request. For SOAP 1.2, it carries the
     *                          operation's action as a parameter.
     * @param soapAction        the SOAPAction header of a SOAP 1.1 request, quoted; {@code null}
     *                          for SOAP 1.2, which sends no such header.
     * @param faultDetailSchema types the content of a SOAP fault detail, one property per fault the
     *                          operation declares; empty for an operation that declares none, in
     *                          which case the detail is still converted, just with every scalar as
     *                          a string.
     * @param hasOutput         false for a one-way operation, which is answered without a body.
     *                          Taken from the WSDL rather than from {@code responseSchema}, which is
     *                          an empty object for a one-way operation and for one whose output has
     *                          no parts alike.
     */
    record OperationRuntime(Json2SoapTransformer requestTransformer,
                            String contentType,
                            String soapAction,
                            Schema<?> responseSchema,
                            Schema<?> faultDetailSchema,
                            boolean hasOutput) {}

    /** Replaced wholesale by init(), keyed by operation name — one entry per route. */
    private Map<String, OperationRuntime> operationRuntimes = Map.of();
    /** The WSDL's own soap:address, used when the api has a target with neither url nor host. Set by init(). */
    private String wsdlServiceAddress;
    /**
     * Path and query of the WSDL's soap:address, for a target with a host. {@code null} if the target has none, or the
     * WSDL has no address. Set by init().
     */
    private String wsdlServicePath;
    private OpenAPIPublisherInterceptor publisher;

    private final String instanceId = UUID.randomUUID().toString();
    private final String operationPropertyKey = "wsdl2openapi.operation." + instanceId;

    public Wsdl2OpenapiInterceptor() {
        name = "wsdl2openapi";
    }

    @Override
    public void init() {
        super.init();

        apiProxy = validateAndGetApiProxy();
        basePath = getBasePath();

        definitions = WsdlLoader.parseWsdl(router, getBeanBaseLocation(), wsdl);
        var selectedPort = WsdlLoader.selectPort(definitions, wsdl, service, port);
        operationsByName = operations != null ? operations.getMap() : Map.of();
        initOperationFlows();

        // One converter for the document and the runtime alike: the schemas used to convert a
        // response refer to the named types by the very names the document publishes them under.
        var wsdl2OpenApi = new Wsdl2OpenApiConverter(definitions, selectedPort, basePath, operationsByName,
                new ApiInfo(apiProxy.getName(), description, version));
        xsdToSchema = wsdl2OpenApi.getSchemaConverter();

        // init() can run more than once on the same instance: AbstractProxy.clone() and
        // RuleManager.replaceRule both init, and the clone shares this interceptor. Both the router
        // and the runtimes are replaced wholesale, so nothing of the previous WSDL can survive.
        operationRouter = new OperationRouter(basePath, buildRoutes(selectedPort, operationsByName));
        operationRuntimes = buildOperationRuntimes(selectedPort, operationRouter.getRoutes());
        wsdlServiceAddress = selectedPort.address();
        checkTargetHostIsNotBlank();
        checkTargetPortHasHost();
        wsdlServicePath = getWsdlServicePath();
        checkSslMatchesWsdlServiceAddress();
        warnIfTargetIsCalledWithoutTls();

        var openApiModel = wsdl2OpenApi.generate();
        queryParamNames = collectQueryParamNames(openApiModel);
        urlParamProperties = wsdl2OpenApi.getUrlParamProperties();
        publisher = createPublisher(openApiModel);

        registerApiDocsPaths();

        log.info("Loaded WSDL from {}, exposing port {}{}", wsdl, selectedPort.name(),
                selectedPort.service() != null ? " of service " + selectedPort.service().getName() : "");
    }

    private APIProxy validateAndGetApiProxy() {
        if (!(proxy instanceof APIProxy api)) {
            throw new ConfigurationException("""
                    The wsdl2openapi plugin can only be used within an api, but '%s' is not one.
                    It publishes an OpenAPI document at %s, which only an api can route to.""".formatted(proxy.getName(), PATH));
        }

        // APIProxy.init() has already run and placed an OpenAPIPublisherInterceptor into the flow
        // if the api declares openapi documents or an openapiPublisher — both publish at PATH,
        // and this plugin's own publisher runs first, which would hide those documents.
        if (!getInterceptors(proxy.getFlow(), OpenAPIPublisherInterceptor.class).isEmpty()) {
            throw new ConfigurationException("""
                    The wsdl2openapi plugin cannot be combined with openapi documents in the same api ('%s').
                    Both publish at %s, and wsdl2openapi generates its document from the WSDL.
                    Put the openapi documents into a separate api.""".formatted(proxy.getName(), PATH));
        }

        if (getInterceptors(proxy.getFlow(), Wsdl2OpenapiInterceptor.class).size() > 1) {
            throw new ConfigurationException("""
                    Only one wsdl2openapi plugin is allowed per API, but API '%s' declares more than one.
                    Each wsdl2openapi owns the paths and the OpenAPI document of its API.
                    Put each WSDL into its own api.""".formatted(proxy.getName()));
        }

        return api;
    }

    private void initOperationFlows() {
        for (OperationSettings settings : operationsByName.values()) {
            for (Interceptor i : settings.getFlow()) {
                i.init(router, proxy);
            }
        }
    }

    /** One route per exposed operation of the port: all of them, or only those named in {@code operationsByName}. */
    static List<RouteEntry> buildRoutes(SelectedPort port, Map<String, OperationSettings> operationsByName) {
        return port.operations().stream()
                .map(op -> op.getName())
                .filter(name -> operationsByName.isEmpty() || operationsByName.containsKey(name))
                .map(name -> toRoute(name, operationsByName.get(name)))
                .toList();
    }

    private static RouteEntry toRoute(String operationName, OperationSettings settings) {
        final String segment = (settings != null && settings.getPath() != null) ? settings.getPath() : camelToKebab(operationName);
        final String method = (settings != null) ? settings.getMethod().toUpperCase() : "POST";
        return new RouteEntry(buildPathPattern(segment), extractParamNames(segment), method, operationName);
    }

    private Map<String, OperationRuntime> buildOperationRuntimes(SelectedPort port, List<RouteEntry> routes) {
        var runtimes = new LinkedHashMap<String, OperationRuntime>();
        for (RouteEntry route : routes) {
            runtimes.put(route.operationName(), buildOperationRuntime(port, route.operationName()));
        }
        return Map.copyOf(runtimes);
    }

    private OperationRuntime buildOperationRuntime(SelectedPort port, String operationName) {
        WsdlLoader.validateSoapAction(port, wsdl, operationName);
        Optional<Operation> wsdlOp = port.findOperation(operationName);
        return new OperationRuntime(
                new Json2SoapTransformer(port, operationName, xsdToSchema.getSchemasByNamespace()),
                port.requestContentType(operationName),
                port.soapActionHeader(operationName),
                xsdToSchema.convertMessageParts(wsdlOp.map(op -> op.getMessagesByDirection(OUTPUT)).orElse(List.of())),
                xsdToSchema.convertFaultDetail(wsdlOp.map(Operation::getFaults).orElse(List.of())),
                // An operation the WSDL does not resolve keeps the two-way path: it is the one that
                // reports what went wrong instead of answering an unreadable response with a 204.
                wsdlOp.map(Wsdl2OpenApiConverter::hasOutput).orElse(true));
    }

    /** The routes built by the last {@code init()}. */
    OperationRouter getOperationRouter() {
        return operationRouter;
    }

    private OpenAPIPublisherInterceptor createPublisher(OpenAPI openApiModel) {
        var publisherInterceptor = new OpenAPIPublisherInterceptor(new LinkedHashMap<>());
        publisherInterceptor.init(router);
        publisherInterceptor.addRecord(new OpenAPIRecord(openApiModel, new OpenAPISpec()));
        return publisherInterceptor;
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        var outcome = publisher.handleRequest(exc);
        if (outcome != CONTINUE) {
            return outcome;
        }

        String uri = exc.getRequest().getUri();
        var match = operationRouter.match(uri, exc.getRequest().getMethod());
        if (match.isPresent()) {
            return handleOperation(exc, match.get().operationName(), match.get().pathParams());
        }

        // The path is mapped, but not for this method: answer 405 instead of forwarding an
        // untransformed JSON body to the SOAP backend.
        var allowedMethods = operationRouter.allowedMethods(uri);
        if (!allowedMethods.isEmpty()) {
            return methodNotAllowed(exc, allowedMethods);
        }

        return CONTINUE;
    }

    private Outcome methodNotAllowed(Exchange exc, List<String> allowedMethods) {
        String allow = String.join(", ", allowedMethods);
        Response response = user(router.getConfiguration().isProduction(), getDisplayName())
                .status(405)
                .title("Method not allowed")
                .detail("The requested path does not support %s. Allowed: %s.".formatted(exc.getRequest().getMethod(), allow))
                .build();
        response.getHeader().add("Allow", allow);
        exc.setResponse(response);
        return ABORT;
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        String operationName = exc.getProperty(operationPropertyKey, String.class);
        if (operationName == null) {
            return CONTINUE;
        }

        var opSettings = operationsByName.getOrDefault(operationName, DEFAULT_SETTINGS);
        var runtime = operationRuntimes.get(operationName);
        int status = successStatus(opSettings, runtime.hasOutput());

        try {
            if (runtime.hasOutput()) {
                exc.getResponse().setBodyContent(getJsonResponse(exc, operationName));
                exc.getResponse().getHeader().setContentType(APPLICATION_JSON);
            } else {
                inspectOneWayResponse(exc, operationName, runtime);
            }

            exc.getResponse().setStatusCode(status);
            exc.getResponse().setStatusMessage(getMessageForStatusCode(status));
            // After the status: stripBodyFraming asks the response whether that status may carry a body.
            if (!runtime.hasOutput()) {
                stripBodyFraming(exc.getResponse());
            }
            if (!opSettings.getFlow().isEmpty()) {
                return router.getFlowController().invokeResponseHandlers(exc, opSettings.getFlow());
            }

        } catch (SoapFaultException fault) {
            log.debug("SOAP fault received for operation {}: [{}] {}", operationName, fault.getFaultCode(), fault.getFaultMessage());
            exc.setResponse(SoapFaultProblemDetails.of(fault, runtime.faultDetailSchema(), router.getConfiguration().isProduction(), getDisplayName()));
            return abortOperation(exc, operationName, fault);
        } catch (BackendErrorException e) {
            log.error("Operation {} failed: {}", operationName, e.getMessage());
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("The service did not carry out the operation")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return abortOperation(exc, operationName, e);
        } catch (Exception e) {
            log.error("Failed to transform SOAP to JSON for operation {}", operationName, e);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .detail("Could not transform SOAP response to JSON")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return abortOperation(exc, operationName, e);
        }

        return CONTINUE;
    }

    /**
     * The operation is only set if its flow ran in the request flow.
     */
    @Override
    public void handleAbort(Exchange exc) {
        final var operationName = exc.getProperty(operationPropertyKey, String.class);
        if (operationName != null)
            invokeOperationAbortHandlers(exc, operationName);
    }

    /**
     * Aborts because of a failure after the flow of the operation ran. The FlowController does not call
     * {@link #handleAbort(Exchange)} on the interceptor that aborts, so the flow is unwound here.
     */
    private Outcome abortOperation(Exchange exc, String operationName, Exception cause) {
        recordAbortionReason(exc, cause);
        invokeOperationAbortHandlers(exc, operationName);
        return ABORT;
    }

    private void invokeOperationAbortHandlers(Exchange exc, String operationName) {
        router.getFlowController().invokeAbortHandlers(exc, operationsByName.getOrDefault(operationName, DEFAULT_SETTINGS).getFlow());
    }

    private byte[] getJsonResponse(Exchange exc, String operationName) throws Exception {
        // The property is set by the request path of this very instance after a route matched,
        // so the operation always has a runtime.
        OperationRuntime runtime = operationRuntimes.get(operationName);
        try (var soapResponse = exc.getResponse().getBodyAsStreamDecoded()) {
            return new Soap2JsonTransformer(xsdToSchema.getComponents())
              .transform(soapSource(exc.getResponse(), soapResponse),
                            runtime.responseSchema(),
                            runtime.faultDetailSchema());     
        }
    }

    /**
     * Looks at what a one-way operation's service answered, without keeping any of it. The body is
     * still read: such an operation can fault, and dropping it unread would turn a fault into a
     * silent success. An empty body is the expected answer — but only from a service reporting
     * success, so that an error with an empty body does not become a 2xx.
     */
    private void inspectOneWayResponse(Exchange exc, String operationName, OperationRuntime runtime) throws Exception {
        byte[] body;
        try (var soapResponse = exc.getResponse().getBodyAsStreamDecoded()) {
            body = soapResponse.readAllBytes();
        }
        if (isBlank(body)) {
            if (!exc.getResponse().isOk()) {
                throw new BackendErrorException(exc.getResponse().getStatusCode());
            }
            return;
        }
        // Throws SoapFaultException for a fault, which the caller turns into a problem details document.
        new Soap2JsonTransformer(xsdToSchema.getComponents())
                .transform(soapSource(exc.getResponse(), new ByteArrayInputStream(body)),
                        runtime.responseSchema(), runtime.faultDetailSchema());
        log.info("The service answered the one-way operation '{}' with a body. The WSDL declares no output "
                 + "message for it, so the response is published without content and the body is dropped.",
                operationName);
    }

    /** Whitespace alone counts as no body: a service may end a one-way answer with a bare newline. */
    private static boolean isBlank(byte[] body) {
        for (byte b : body) {
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') return false;
        }
        return true;
    }

    /**
     * Drops the body and the headers that frame it. Deliberately not {@link Message#emptyBody()}:
     * that returns early when the body is already empty — the very case here — leaving the service's
     * Content-Length, Content-Type and Transfer-Encoding on a response that must carry none, and a
     * stale chunked encoding would make the writer emit a terminating chunk after a 204.
     * <p>
     * {@link Message#setBodyContent(AbstractBody)} rather than {@link Message#setBody(AbstractBody)}
     * for the same reason: only the former drops Content-Encoding and Transfer-Encoding, and the
     * writer picks the transfer framing from the header, not from the body.
     * <p>
     * A 204 or 205 carries no Content-Length at all; any other bodiless status needs
     * <code>Content-Length: 0</code>, or an HTTP/1.1 client cannot tell where the response ends.
     */
    private static void stripBodyFraming(Response response) {
        response.setBodyContent(new EmptyBody());
        response.getHeader().removeFields(CONTENT_TYPE);
        if (response.shouldNotContainBody()) {
            response.getHeader().removeFields(CONTENT_LENGTH);
        }
    }

    /**
     * A service that answered a one-way operation with an error and no body to explain it. Kept
     * apart from a conversion failure: there was nothing to convert, and saying so is what tells an
     * operator to look at the service rather than at the WSDL.
     */
    private static class BackendErrorException extends Exception {
        BackendErrorException(int statusCode) {
            super("The service answered with status " + statusCode + " and no body.");
        }
    }

    /**
     * The SOAP response as a parser input. See {@link XMLInputSourceUtil#getInputSource(InputStream, String)}
     * for how the Content-Type charset and a byte order mark are reconciled.
     */
    private static InputSource soapSource(Response response, InputStream body) {
        return XMLInputSourceUtil.getInputSource(body, response.getHeader().getCharset());
    }

    /**
     * Makes the OpenAPI document reachable next to the API's own path. Only base paths are added:
     * the key's path itself is never rewritten, so this stays safe when init() runs again on the
     * same proxy (APIProxy rebuilds its key on each init, so the list cannot accumulate either).
     * PATH goes into the key's api docs paths so that it stays reachable even when the API has a
     * custom path configured.
     */
    private void registerApiDocsPaths() {
        if (proxy.getKey() instanceof APIProxyKey apiKey) {
            apiKey.addApiDocsPaths(new ArrayList<>(List.of(PATH)));
            apiKey.addBasePaths(new ArrayList<>(List.of(basePath)));
        }
    }

    private String getBasePath() {
        var path = apiProxy.getPath();
        if (path != null && path.getUri() != null) {
            return path.getUri();
        }
        return "/";
    }

    /**
     * Adds the values taken from the URL to the JSON body. Query parameters carry the input fields a
     * bodyless method has nowhere else to put; the path parameters are applied last, because the URL
     * path selected the resource and neither the query string nor a body that carries the same field
     * — it is not part of the published request schema, but nothing stops a client from sending it —
     * must silently address another one.
     */
    static String mergeUrlParamsIntoJson(String existingBody, Map<String, String> queryParams,
                                         Map<String, String> pathParams) throws Exception {
        if (queryParams.isEmpty() && pathParams.isEmpty()) {
            // No body, as for a GET of an operation without parameters, is a request with no fields.
            return existingBody == null || existingBody.isBlank() ? "{}" : existingBody;
        }
        var merged = new LinkedHashMap<String, Object>();
        if (existingBody != null && !existingBody.isBlank()) {
            merged.putAll(MAPPER.get().readValue(existingBody, new TypeReference<Map<String, Object>>() {}));
        }
        merged.putAll(queryParams);
        merged.putAll(pathParams);
        return MAPPER.get().writeValueAsString(merged);
    }

    /**
     * Renames the values taken from the URL to the body properties they fill. The two differ for an
     * XSD attribute: the document publishes it under its plain name, because an {@code @} in a
     * parameter name would have to be percent-encoded by every client, while the JSON the SOAP
     * transformation reads expects the {@code "@"}-prefixed property.
     */
    private Map<String, String> toBodyProperties(Map<String, String> urlParams, String operationName) {
        Map<String, String> properties = urlParamProperties.getOrDefault(operationName, Map.of());
        if (properties.isEmpty() || urlParams.isEmpty()) return urlParams;
        var renamed = new LinkedHashMap<String, String>();
        urlParams.forEach((name, value) -> renamed.put(properties.getOrDefault(name, name), value));
        return renamed;
    }

    /**
     * The query parameters of the request that the operation actually declares. Anything else a
     * client appends stays out of the SOAP request instead of being sent to the service unchecked.
     */
    private Map<String, String> declaredQueryParams(Exchange exc, String operationName) throws Exception {
        Set<String> declared = queryParamNames.getOrDefault(operationName, Set.of());
        if (declared.isEmpty()) return Map.of();
        var params = new LinkedHashMap<>(parseQueryParams(exc));
        params.keySet().retainAll(declared);
        return params;
    }

    /**
     * Parses the query string, rejecting duplicate keys and malformed pairs. Those are client
     * mistakes, so the {@link RuntimeException} {@code getParams} raises for them is translated
     * into a distinct exception instead of ending up as a transformation failure.
     */
    private Map<String, String> parseQueryParams(Exchange exc) throws Exception {
        try {
            return getParams(router.getConfiguration().getUriFactory(), exc, ERROR);
        } catch (RuntimeException e) {
            throw new InvalidQueryStringException(e);
        }
    }

    /** A query string with duplicate keys or malformed key/value pairs. */
    private static class InvalidQueryStringException extends Exception {
        private InvalidQueryStringException(Throwable cause) {
            super(cause);
        }
    }

    /** The query parameters the generated document declares, per operation. */
    static Map<String, Set<String>> collectQueryParamNames(OpenAPI api) {
        var result = new LinkedHashMap<String, Set<String>>();
        if (api.getPaths() == null) return result;
        api.getPaths().values().stream()
                .flatMap(pathItem -> pathItem.readOperations().stream())
                .forEach(op -> {
                    if (op.getParameters() == null) return;
                    Set<String> names = op.getParameters().stream()
                            .filter(p -> "query".equals(p.getIn()))
                            .map(io.swagger.v3.oas.models.parameters.Parameter::getName)
                            .collect(Collectors.toCollection(LinkedHashSet::new));
                    if (!names.isEmpty()) result.put(op.getOperationId(), names);
                });
        return result;
    }

    private Outcome handleOperation(Exchange exc, String operationName, Map<String, String> pathParams) {
        OperationSettings opSettings = operationsByName.get(operationName);

        try {
            if (opSettings != null && !opSettings.getFlow().isEmpty()) {
                Outcome outcome = router.getFlowController().invokeRequestHandlers(exc, opSettings.getFlow());
                if (outcome != CONTINUE) return outcome;
            }

            String jsonBody = mergeUrlParamsIntoJson(exc.getRequest().getBodyAsStringDecoded(),
                    toBodyProperties(declaredQueryParams(exc, operationName), operationName),
                    toBodyProperties(pathParams, operationName));
            var runtime = operationRuntimes.get(operationName);
            byte[] soapRequest = runtime.requestTransformer().transform(jsonBody);

            exc.getRequest().setBodyContent(soapRequest);
            exc.getRequest().setMethod("POST");
            exc.getRequest().getHeader().setContentType(runtime.contentType());
            if (runtime.soapAction() != null) {
                exc.getRequest().getHeader().setSOAPAction(runtime.soapAction());
            } else {
                // SOAP 1.2 sends no SOAPAction header: one the client sent must not reach the service.
                exc.getRequest().getHeader().removeFields(SOAP_ACTION);
            }

            exc.setProperty(operationPropertyKey, operationName);

            String serviceAddress = getServiceAddress(exc);
            if (serviceAddress != null) {
                exc.setDestinations(List.of(serviceAddress));
            }

        } catch (InvalidQueryStringException e) {
            log.debug("Cannot parse the query string of the request for operation {}", operationName, e);
            user(router.getConfiguration().isProduction(), getDisplayName())
                    .status(400)
                    .title("Invalid query string")
                    .detail("The query string could not be parsed. Check for duplicate or malformed parameters.")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return abortOperation(exc, operationName, e);
        } catch (JsonProcessingException e) {
            log.debug("The request body of operation {} is not valid JSON", operationName, e);
            return invalidJson(exc, operationName, "The request body is not valid JSON.", e);
        } catch (UnmappableJsonException e) {
            log.debug("The request body of operation {} cannot be mapped to XML", operationName, e);
            // Its message is fixed text, written for the client.
            return invalidJson(exc, operationName, e.getMessage(), e);
        } catch (DOMException e) {
            // A field name the JSON body carries is not a legal XML name — a client mistake, so a
            // 400 rather than the 500 any other transformation failure gets. Every other DOM error
            // is the gateway's own problem and takes that generic path.
            if (e.code != INVALID_CHARACTER_ERR) return transformationFailed(exc, operationName, e);
            log.debug("Cannot map a field name of the request body to XML for operation {}", operationName, e);
            user(router.getConfiguration().isProduction(), getDisplayName())
                    .status(400)
                    .title("Invalid field name")
                    .detail("A field name in the request body cannot be mapped to XML.")
                    .exception(e)
                    .buildAndSetResponse(exc);
            return abortOperation(exc, operationName, e);
        } catch (Exception e) {
            return transformationFailed(exc, operationName, e);
        }

        return CONTINUE;
    }

    /** A request body that is no JSON object or value is the client's mistake: a 400. */
    private Outcome invalidJson(Exchange exc, String operationName, String detail, Exception e) {
        user(router.getConfiguration().isProduction(), getDisplayName())
                .status(400)
                .title("Invalid JSON")
                .detail(detail, true)
                .exception(e)
                .buildAndSetResponse(exc);
        return abortOperation(exc, operationName, e);
    }

    private Outcome transformationFailed(Exchange exc, String operationName, Exception e) {
        log.error("Failed to transform JSON to SOAP for operation {}", operationName, e);
        internal(router.getConfiguration().isProduction(), getDisplayName())
                .detail("Could not transform JSON request to SOAP")
                .exception(e)
                .buildAndSetResponse(exc);
        return abortOperation(exc, operationName, e);
    }

    private String getServiceAddress(Exchange exc) throws MalformedURLException {
        if (hasTargetUrl()) {
            return apiProxy.getTargetURL();
        }
        if (wsdlServicePath == null) {
            return wsdlServiceAddress;
        }
        // Not the scheme and default port of the target: an api called by another api can use the ssl of its caller
        final var useTls = exc.getProperty(SSL_CONTEXT) != null;
        final var defaultPort = useTls ? 443 : 80;
        return new URL(useTls ? "https" : "http", apiProxy.getTargetHost(),
                apiProxy.getTarget().hasPort() ? apiProxy.getTargetPort() : defaultPort, wsdlServicePath).toString();
    }

    private boolean hasTargetUrl() {
        return apiProxy.getTargetURL() != null && !apiProxy.getTargetURL().isEmpty();
    }

    private void checkTargetHostIsNotBlank() {
        if (hasTargetUrl() || apiProxy.getTargetHost() == null || !apiProxy.getTargetHost().isBlank())
            return;
        throw new ConfigurationException("""
                The host of the target of api '%s' is empty.

                Set the host of the target, or remove the target to call the address in the WSDL %s.""".formatted(
                apiProxy.getName(), wsdl));
    }

    private void checkTargetPortHasHost() {
        if (!apiProxy.getTarget().hasPort() || hasTargetUrl() || apiProxy.getTargetHost() != null)
            return;
        throw new ConfigurationException("""
                The target of api '%s' has a port, but no host.

                Set the host of the target, or remove the port to call the address in the WSDL %s.""".formatted(
                apiProxy.getName(), wsdl));
    }

    /**
     * The ssl of the target and the http:// address in the WSDL contradict each other. Reject that instead of guessing
     * whether to use TLS.
     */
    private void checkSslMatchesWsdlServiceAddress() {
        if (apiProxy.getTargetSSL() == null || hasTargetUrl() || apiProxy.getTargetHost() != null)
            return;
        if (wsdlServiceAddress == null || !wsdlServiceAddress.toLowerCase(ROOT).startsWith("http://"))
            return;
        throw new ConfigurationException("""
                The target of api '%s' has ssl settings, but the address in the WSDL %s starts with http://:
                %s

                Set the url of the target to the https:// address of the service, or remove ssl from the target.""".formatted(
                apiProxy.getName(), wsdl, wsdlServiceAddress));
    }

    private void warnIfTargetIsCalledWithoutTls() {
        if (apiProxy.getTargetSSL() != null || hasTargetUrl() || apiProxy.getTargetHost() == null)
            return;
        if (wsdlServiceAddress == null || !wsdlServiceAddress.toLowerCase(ROOT).startsWith("https://"))
            return;
        log.warn("wsdl2openapi in api '{}' calls {}:{} without TLS, but the address in the WSDL starts with https://. Add ssl to the target to use TLS.",
                escapeControlCharsForLog(apiProxy.getName()), apiProxy.getTargetHost(), apiProxy.getTargetPort());
    }

    /**
     * The path the client calls is the one of the generated API, so a target with a host needs the path from the WSDL.
     */
    private String getWsdlServicePath() {
        if (hasTargetUrl() || apiProxy.getTargetHost() == null || wsdlServiceAddress == null)
            return null;
        try {
            return new URL(wsdlServiceAddress).getFile();
        } catch (MalformedURLException e) {
            throw new ConfigurationException("""
                    The target of api '%s' has a host, so the path of the service is taken from the WSDL %s.
                    But its address '%s' is not a URL. Set the url of the target instead of host and port.""".formatted(
                    apiProxy.getName(), wsdl, wsdlServiceAddress), e);
        }
    }

    public String getWsdl() {
        return wsdl;
    }

    /**
     * @description The WSDL (URL or file).
     * @example http://backend-service/service.wsdl
     */
    @Required
    @MCAttribute
    public void setWsdl(String wsdl) {
        this.wsdl = wsdl;
    }

    public String getDescription() {
        return description;
    }

    /**
     * @description API-level description, shown above the auto-generated note about how this
     * OpenAPI document was produced.
     * @example Look up partner records by ID.
     */
    @MCAttribute
    public void setDescription(String description) {
        this.description = description;
    }

    public String getVersion() {
        return version;
    }

    /**
     * @description Version of the generated OpenAPI document.
     * @default 1.0.0
     * @example 2.1.0
     */
    @MCAttribute
    public void setVersion(String version) {
        this.version = version;
    }

    public String getService() {
        return service;
    }

    /**
     * @description The WSDL service to expose. Required when the WSDL declares more than one
     * service; with a single service, that one is used.
     * @example OrderService
     */
    @MCAttribute
    public void setService(String service) {
        this.service = service;
    }

    public String getPort() {
        return port;
    }

    /**
     * @description The port of the service to expose; it decides the operations, the SOAP version
     * and the address that is called. Required when the SOAP ports of the service implement
     * different port types. Otherwise the SOAP 1.1 port is used, or the SOAP 1.2 port when there is
     * none. A port that is not bound to SOAP over HTTP cannot be selected.
     * @example OrderServiceSoap12
     */
    @MCAttribute
    public void setPort(String port) {
        this.port = port;
    }

    public OperationsConfig getOperations() {
        return operations;
    }

    /**
     * @description Named map of WSDL operations to expose via OpenAPI
     */
    @MCChildElement
    public void setOperations(OperationsConfig operations) {
        this.operations = operations;
    }

    @Override
    public String getShortDescription() {
        return "Exposes WSDL service at %s as HTTP/JSON/OpenAPI".formatted(wsdl);
    }
}
