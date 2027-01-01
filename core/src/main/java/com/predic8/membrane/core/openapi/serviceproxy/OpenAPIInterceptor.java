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

import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.MessageException;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.openapi.OpenAPIParsingException;
import com.predic8.membrane.core.openapi.OpenAPIValidator.ValidationPlan;
import com.predic8.membrane.core.openapi.model.Request;
import com.predic8.membrane.core.openapi.validators.ValidationErrors;
import com.predic8.membrane.core.proxies.RuleKey;
import com.predic8.membrane.core.util.ConfigurationException;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.servers.Server;
import jakarta.mail.internet.ParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.util.*;

import static com.predic8.membrane.core.exceptions.BodyFailureProblems.bodyFailure;
import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.exchange.Exchange.SNI_SERVER_NAME;
import static com.predic8.membrane.core.http.Header.ALLOW;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.RESPONSE;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.REQUEST_RESPONSE_FLOW;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.openapi.serviceproxy.APIProxy.*;
import static com.predic8.membrane.core.openapi.util.UriUtil.getUrlWithoutPath;
import static com.predic8.membrane.core.openapi.util.Utils.getOpenapiValidatorRequest;
import static com.predic8.membrane.core.openapi.util.Utils.getOpenapiValidatorResponse;
import static com.predic8.membrane.core.openapi.validators.ValidationErrors.empty;
import static com.predic8.membrane.core.util.URIUtil.startsWithUriScheme;
import static com.predic8.membrane.core.util.URIUtil.toDecodedDelimiterRoutingPaths;
import static com.predic8.membrane.core.util.URIUtil.toRoutingPath;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.util.Comparator.comparing;
import static java.util.stream.Collectors.*;

/**
 * @description Validates requests and responses against the OpenAPI documents declared on the enclosing
 * <code>api</code> (its <code>openapi</code> elements). Those documents are normally validated automatically before the
 * flow runs; add this element to the flow to run validation at a specific point instead, for example after an
 * authentication plugin so its result is available to security validation. What is checked is controlled per document
 * by the <code>openapi</code> element's <code>validateRequests</code>, <code>validateResponses</code>, and
 * <code>validateSecurity</code> options (or the matching <code>x-membrane-validation</code> extension in the document).
 * A request matching no document is answered with 404, a request that violates its schema with a 4xx Problem Details,
 * and an invalid response with 500. Can only be used inside an api. See the tutorial
 * tutorials/openapi/21-Validation-Advanced.apis.yaml.
 * @topic 5. OpenAPI
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   openapi:
 *     - location: fruitshop-api.yml
 *       validateRequests: true
 *       validateResponses: true
 *   flow:
 *     - openapiValidator: {} # Executes the validation at that point!
 * </code></pre>
 */
@MCElement(name = "openapiValidator")
public class OpenAPIInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(OpenAPIInterceptor.class.getName());
    public static final String OPENAPI_RECORD = "OPENAPI_RECORD";
    public static final String OPENAPI_VALIDATOR_CTX_PROPERTY = "membrane.openapi.validator.ctx";

    protected APIProxy apiProxy;

    public OpenAPIInterceptor() {}

    public OpenAPIInterceptor(APIProxy apiProxy) {
        this.apiProxy = apiProxy;
    }

    @Override
    public void init() {
        super.init();
        if (apiProxy == null) {
            throw new ConfigurationException("<openapiValidator> can only be used within an <api>");
        }
    }

    public APIProxy getApiProxy() {
        return apiProxy;
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        String basePath = getMatchingBasePath(exc);
        // No matching API found
        if (basePath == null) {
            // Do not log: 404 is too common
            user(router.getConfiguration().isProduction(), getDisplayName())
                    .title("No matching API found!")
                    .status(404)
                    .addSubSee("not-found")
                    .detail("There is no API on the path %s deployed. Please check the path.".formatted(exc.getOriginalRequestUri()))
                    .topLevel("path", exc.getOriginalRequestUri())
                    .buildAndSetResponse(exc);
            return RETURN;
        }

        if (decodedDelimitersSelectAnotherBasePath(exc, basePath))
            return rejectEncodedDelimiter(exc, "another OpenAPI");

        OpenAPIRecord rec = apiProxy.getBasePaths().get(basePath);

        if (isValidated(rec.getApi()) && decodedDelimitersSelectAnotherPath(exc, rec))
            return rejectEncodedDelimiter(exc, "another path of the OpenAPI");

        // If OpenAPIProxy has a <target> Element use this for routing otherwise
        // take the urls from the info.servers field in the OpenAPI document.
        if (!hasProxyATargetElement())
            setDestinationsFromOpenAPI(rec, exc);

        try {
            ValidationErrors errors = validateRequest(rec, exc);

            if (!errors.isEmpty()) {
                log.info("OpenAPI request validation failed for {} against '{}': {}",
                        exc.getRequest().getMethod(), rec.api.getInfo().getTitle(), escapeControlCharsForLog(errors.toString(maskValues(rec.api, MASK_VALUES_LOG))));
                log.debug("OpenAPI request validation failed for URI {}", exc.getRequest().getUri());
                apiProxy.statisticCollector.collect(errors);
                createErrorResponse(exc, errors, ValidationErrors.Direction.REQUEST, validationDetails(rec.api), maskValues(rec.api, MASK_VALUES));
                return RETURN;
            }
        } catch (OpenAPIParsingException e) {
            String detail = "Could not parse OpenAPI with title %s. Check syntax and references.".formatted(rec.api.getInfo().getTitle());
            log.warn("{} {}", detail, e.getMessage());
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("openapi-parsing")
                    .flow(REQUEST)
                    .detail(detail)
                    .exception(e)
                    .buildAndSetResponse(exc);
            return RETURN;
        } catch (MessageException e) {
            // Reported centrally: a body that arrived undecodable is not the connection problem this
            // used to name, and the sender has to be told apart from the backend either way.
            bodyFailure(router.getConfiguration().isProduction(), getDisplayName(), exc, e)
                    .buildAndSetResponse(exc);

            return RETURN;
        } catch (Throwable t /* On purpose! Catch absolutely all */) {
            final String LOG_MESSAGE = "Message could not be validated against OpenAPI cause of an error during validation. Please check the OpenAPI with title %s.";
            log.error(LOG_MESSAGE.formatted(rec.api.getInfo().getTitle()), t);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("generic")
                    .flow(REQUEST)
                    .detail(LOG_MESSAGE.formatted(rec.api.getInfo().getTitle()))
                    .exception(t)
                    .buildAndSetResponse(exc);

            return RETURN;
        }

        exc.setProperty(OPENAPI_RECORD, rec);

        return CONTINUE;
    }

    private boolean hasProxyATargetElement() {
        return apiProxy.getTarget() != null && (apiProxy.getTarget().getHost() != null || apiProxy.getTarget().getUrl() != null);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {

        OpenAPIRecord rec = exc.getProperty(OPENAPI_RECORD, OpenAPIRecord.class);

        try {
            ValidationErrors errors = validateResponse(rec, exc);

            if (errors != null && errors.hasErrors()) {
                log.info("OpenAPI response validation failed for {} against '{}': {}",
                        exc.getRequest().getMethod(), rec.api.getInfo().getTitle(), escapeControlCharsForLog(errors.toString(maskValues(rec.api, MASK_VALUES_LOG))));
                log.debug("OpenAPI response validation failed for URI {}", exc.getRequest().getUri());
                exc.getResponse().setStatusCode(500); // A validation error in the response is a server error!
                apiProxy.statisticCollector.collect(errors);
                createErrorResponse(exc, errors, ValidationErrors.Direction.RESPONSE, validationDetails(rec.api), maskValues(rec.api, MASK_VALUES));
                return RETURN;
            }
        } catch (OpenAPIParsingException e) {
            String detail = "Could not parse OpenAPI with title %s. Check syntax and references.".formatted(rec.api.getInfo().getTitle());
            log.warn(detail, e);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("openapi-parsing")
                    .flow(RESPONSE)
                    .detail(detail)
                    .exception(e)
                    .buildAndSetResponse(exc);
            return RETURN;
        } catch (MessageException e) {
            throw e;
        } catch (Throwable t /* On Purpose! Catch absolutely all */) {
            log.error("", t);
            internal(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("generic")
                    .flow(RESPONSE)
                    .detail("Message could not be validated against OpenAPI cause of an error during validation. Please check the OpenAPI with title %s.".formatted(rec.api.getInfo().getTitle()))
                    .exception(t)
                    .buildAndSetResponse(exc);
            return RETURN;
        }

        return CONTINUE;
    }

    /**
     * Uses the same path as routing, see {@link com.predic8.membrane.core.http.Request#getRoutingPath()}. Of nested
     * base paths like /api/ and /api/admin/ the longest one wins, regardless of the order of the OpenAPI documents.
     */
    protected String getMatchingBasePath(Exchange exc) {
        final var matching = getMatchingBasePath(exc.getRequest().getRoutingPath());
        if (matching == null)
            log.debug("Could not find matching base path for OpenAPI request {}. Returning empty basePath.", exc.getRequest().getUri());
        return matching;
    }

    /**
     * A backend that decodes "%3B", "%2F" and "%5C" first may serve a path of another OpenAPI, e.g. "/api/admin%3bx=1/users"
     * matches the base path /api/, but such a backend serves /api/admin/users. See
     * {@link com.predic8.membrane.core.util.URIUtil#toDecodedDelimiterRoutingPaths(String)}.
     */
    private boolean decodedDelimitersSelectAnotherBasePath(Exchange exc, String basePath) {
        final var uri = exc.getRequest().getUri();
        if (uri.indexOf('%') == -1) // Nothing encoded, so the common case costs a single scan
            return false;

        for (final var decoded : toDecodedDelimiterRoutingPaths(uri)) {
            final var other = getMatchingBasePath(decoded);
            if (other != null && !other.equals(basePath))
                return true;
        }
        return false;
    }

    /**
     * Within one OpenAPI the same applies to its paths, e.g. "/api/public/x%2f..%2f..%2fadmin" matches /public/{file},
     * but such a backend serves /api/admin. A path that selects no path of the OpenAPI when decoded, like
     * "/api/public/a%2Fb", is fine.
     */
    private boolean decodedDelimitersSelectAnotherPath(Exchange exc, OpenAPIRecord rec) {
        final var request = exc.getRequest();
        final var uri = request.getUri();
        if (uri.indexOf('%') == -1) // Nothing encoded, so the common case costs a single scan
            return false;

        final var validator = apiProxy.getValidator(rec);
        final var path = validator.getMatchingPath(request.getMethod(), request.getRoutingPath());
        for (final var decoded : toDecodedDelimiterRoutingPaths(uri)) {
            final var other = validator.getMatchingPath(request.getMethod(), decoded);
            if (other != null && !other.equals(path))
                return true;
        }
        return false;
    }

    private Outcome rejectEncodedDelimiter(Exchange exc, String selected) {
        log.info("Rejected request with an encoded ;, / or \\ that selects {} when decoded.", selected);
        log.debug("Rejected path: {}", exc.getRequest().getUri());
        user(router.getConfiguration().isProduction(), getDisplayName())
                .title("Invalid path")
                .status(400)
                .addSubSee("invalid-path")
                .detail("The request path contains an encoded ';', '/' or '\\' that selects %s when it is decoded.".formatted(selected))
                .buildAndSetResponse(exc);
        return RETURN;
    }

    /**
     * Compares the base paths in routing form, like the path, so a base path with duplicate slashes or path
     * parameters matches as well.
     *
     * @param path a routing path, see {@link com.predic8.membrane.core.http.Request#getRoutingPath()}
     * @return the configured base path, as it is the key of the OpenAPI record, or null
     */
    private String getMatchingBasePath(String path) {
        String matching = null;
        var matchingLength = -1;
        for (final var basePath : apiProxy.getBasePaths().keySet()) {
            final var basePathInRoutingForm = toRoutingPath(basePath);
            if (path.startsWith(basePathInRoutingForm) && basePathInRoutingForm.length() > matchingLength) {
                matching = basePath;
                matchingLength = basePathInRoutingForm.length();
            }
        }
        return matching;
    }


    private ValidationErrors validateRequest(OpenAPIRecord rec, Exchange exc) throws ParseException {
        if (!isValidated(rec.getApi())) return empty();

        var validateRequests = shouldValidate(rec.getApi(), REQUESTS);

        Request<?> request = validateRequests ? getOpenapiValidatorRequest(exc) : getOperationRequestOnlyForResponseValidation(exc);
        var validationPlan = getOrCreateValidationPlan(rec, exc, request);

        if (!validateRequests)
            return validationPlan.getErrors();

        return validationPlan.validateRequest(request);
    }

    private ValidationErrors validateResponse(OpenAPIRecord rec, Exchange exc) throws ParseException {
        if (!shouldValidate(rec.getApi(), RESPONSES))
            return empty();

        ValidationPlan validationPlan = exc.getProperty(OPENAPI_VALIDATOR_CTX_PROPERTY, ValidationPlan.class);
        if (validationPlan == null)
            validationPlan = getOrCreateValidationPlan(rec, exc, getOpenapiValidatorRequest(exc));

        return validationPlan.validateResponse(getOpenapiValidatorResponse(exc));
    }

    private ValidationPlan getOrCreateValidationPlan(OpenAPIRecord rec, Exchange exc, Request<?> request) {
        var validationPlan = exc.getProperty(OPENAPI_VALIDATOR_CTX_PROPERTY, ValidationPlan.class);
        if (validationPlan != null)
            return validationPlan;

        validationPlan = apiProxy.getValidator(rec).prepareValidation(request);

        // Store the plan in request flow for response validation in the response flow
        exc.setProperty(OPENAPI_VALIDATOR_CTX_PROPERTY, validationPlan);
        return validationPlan;
    }

    /**
     * Lightweight creation of a Request object for response validation only. In case only the response should be validated,
     * we need some context.
     */
    private Request<?> getOperationRequestOnlyForResponseValidation(Exchange exc) {
        return new Request<>(exc.getRequest().getMethod(), exc.getRequest().getRoutingPath());
    }

    public boolean validationDetails(OpenAPI api) {
        if (api.getExtensions() == null)
            return true;

        @SuppressWarnings("unchecked")
        Map<String, Object> xValidation = (Map<String, Object>) api.getExtensions().get(X_MEMBRANE_VALIDATION);

        if (xValidation == null)
            return true;

        Boolean validationDetails = (Boolean) xValidation.get("details");

        if (xValidation.get("details") == null)
            return true;

        return validationDetails;
    }

    private static boolean maskValues(OpenAPI api, String key) {
        if (api.getExtensions() == null)
            return false;
        @SuppressWarnings("unchecked")
        Map<String, Object> xValidation = (Map<String, Object>) api.getExtensions().get(X_MEMBRANE_VALIDATION);
        return xValidation != null && Boolean.TRUE.equals(xValidation.get(key));
    }

    /**
     * @return true if requests or responses are validated against the OpenAPI. Only then does the API have a validator for it.
     */
    public static boolean isValidated(OpenAPI api) {
        return shouldValidate(api, REQUESTS) || shouldValidate(api, RESPONSES);
    }

    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public static boolean shouldValidate(OpenAPI api, String direction) {
        Map<String, Object> extensions = api.getExtensions();
        if (extensions == null)
            return false;
        Map<String, Boolean> xValidation = getxValidation(extensions);
        return xValidation != null && xValidation.get(direction);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Boolean> getxValidation(Map<String, Object> extensions) {
        return (Map<String, Boolean>) extensions.get(X_MEMBRANE_VALIDATION);
    }

    /**
     * A relative server URL, like the default "/" of an OpenAPI without servers, names no backend. If there are only
     * such servers, the destination stays as it is, so that the flow can answer the request or choose the backend.
     */
    protected void setDestinationsFromOpenAPI(OpenAPIRecord rec, Exchange exc) {
        final var absoluteServers = rec.api.getServers().stream().filter(server -> startsWithUriScheme(server.getUrl())).toList();
        if (absoluteServers.isEmpty())
            return;

        exc.getDestinations().clear();
        final var httpsHosts = new HashSet<String>();
        absoluteServers.forEach(server -> {
            URL url = getServerUrlFromOpenAPI( server);
            if ("https".equals(url.getProtocol()))
                httpsHosts.add(url.getHost().toLowerCase(Locale.ROOT));
            exc.getDestinations().add(getUrlWithoutPath(url) + exc.getRequest().getUri());
        });
        setServerNameForSNI(exc, httpsHosts);
    }

    /**
     * With https servers on different hosts, each connection has to send its own host, which is the default without the
     * property. A single host is kept as SNI even if the flow chooses another destination: a backend that is called by
     * its IP address or internal name may have a certificate for the host in the OpenAPI only. The host of a http server
     * says nothing about a certificate.
     */
    private static void setServerNameForSNI(Exchange exc, Set<String> httpsHosts) {
        if (httpsHosts.size() != 1 || exc.getProperty(SNI_SERVER_NAME) != null) // already set: serverName of the target
            return;
        exc.setProperty(SNI_SERVER_NAME, httpsHosts.iterator().next());
    }

    private static URL getServerUrlFromOpenAPI( Server server) {
        try {
            // It is always OpenAPI 3 or newer cause the parser transforms v2 to v3
            return new URL(server.getUrl());
        } catch (Exception e) {
            throw new RuntimeException("Cannot parse server address from OpenAPI " + server.getUrl());
        }
    }

    @Override
    public String getDisplayName() {
        return "openapi";
    }

    @Override
    public String getShortDescription() {
        return "Autoconfiguration from OpenAPI";
    }

    @Override
    public String getLongDescription() {
        StringBuilder sb = new StringBuilder();

        sb.append("<table>");
        sb.append("<thead><th>API</th><th>Base Paths</th><th>Properties</th></thead>");
        for (Map.Entry<OpenAPIRecord, List<String>> entry : apiProxy.getBasePaths().entrySet().stream()
                .collect(groupingBy(Map.Entry::getValue, mapping(Map.Entry::getKey, toList()))).entrySet()) {
            OpenAPIRecord value = entry.getKey();
            List<String> keys = entry.getValue();
            sb.append("<tr>");
            sb.append("<td>");
            sb.append(value.api.getInfo().getTitle());
            sb.append("</td>");
            sb.append("<td>");
            keys.stream().sorted().forEach(keyList -> sb.append(keyList).append("<br />"));
            sb.append("</td>");
            sb.append("<td>");
            sb.append("<b>SwaggerUI: </b>");
            sb.append("<a href='").append(buildSwaggerUrl(value.api)).append("'>").append(buildSwaggerUrl(value.api)).append("</a>");
            sb.append("<br /> <br />");
            sb.append("<b> Validation Configuration: </b>");
            sb.append("<br />");
            if (value.api.getExtensions() != null && value.api.getExtensions().get(X_MEMBRANE_VALIDATION) != null) {
                //noinspection unchecked
                sb.append(buildValidationPropertiesDescription((Map<String, Object>) value.api.getExtensions().get(X_MEMBRANE_VALIDATION)));
            }
            sb.append("<br />");
            sb.append("<b>Server: </b>");
            value.getApi().getServers().stream()
                    .sorted(comparing(Server::getUrl))
                    .forEach(s -> sb.append("<br /> - <a href='").append(s.getUrl()).append("'>").append(s.getUrl()).append("</a>"));
            sb.append("</td>");
            sb.append("</tr>");
        }
        sb.append("</table>");

        return sb.toString();
    }

    public String buildSwaggerUrl(OpenAPI api) {
        return "%s%s:%d%s%s".formatted(getSwaggerProtocol(getSwaggerHost()), getSwaggerHost(), getKey().getPort(), getSwaggerPath(), getSwaggerPath(api));
    }

    private String getSwaggerHost() {
        return !Objects.equals(getKey().getHost(), "*") ? getKey().getHost() : "localhost";
    }

    private String getSwaggerProtocol(String host) {
        if (!(host.contains("http://") || host.contains("https://"))) {
            return apiProxy.getProtocol() + "://";
        }
        return "";
    }

    private String getSwaggerPath() {
        return getKey().getPath() != null ? getKey().getPath() : "";
    }

    private String getSwaggerPath(OpenAPI api) {
        //noinspection OptionalGetWithoutIsPresent
        return "/api-docs/ui/" + apiProxy.apiRecords.entrySet().stream()
                .filter(d -> d.getValue().api == api)
                .findFirst()
                .get()
                .getKey();
    }

    private RuleKey getKey() {
        return apiProxy.getKey();
    }

    private String buildValidationPropertiesDescription(Map<String, Object> props) {
        return """
                - Security: %s<br />
                - Requests: %s<br />
                - Responses: %s<br />
                - Details: %s<br />
                For in-depth explanation of these properties visit <a href="https://www.membrane-api.io/openapi/configuration-and-validation/index.html#validation"> here </a><br />
                """.formatted(props.get("security"), props.get("requests"), props.get("responses"), props.get("details"));
    }

    private void createErrorResponse(Exchange exc, ValidationErrors errors, ValidationErrors.Direction direction, boolean validationDetails, boolean maskValues) {
        user(router.getConfiguration().isProduction(), getDisplayName())
                .title("OpenAPI message validation failed")
                .addSubType("validation")
                .status(errors.get(0).getContext().getStatusCode())
                .flow(getFlowFromDirection(direction))
                .topLevel("validation", getErrorMap(errors, direction, validationDetails, maskValues))
                .buildAndSetResponse(exc);

        // RFC 9110: a 405 must list the methods the target resource supports
        final var allowedMethods = errors.getFirst().getContext().getAllowedMethods();
        if (allowedMethods != null)
            exc.getResponse().getHeader().setValue(ALLOW, String.join(", ", allowedMethods));
    }

    private Flow getFlowFromDirection(ValidationErrors.Direction direction) {
        return switch (direction) {
            case ValidationErrors.Direction.REQUEST -> REQUEST;
            case ValidationErrors.Direction.RESPONSE -> RESPONSE;
        };
    }

    private static Map<String, Object> getErrorMap(ValidationErrors errors, ValidationErrors.Direction direction, boolean validationDetails, boolean maskValues) {
        if (validationDetails) {
            return errors.getErrorMessage(direction, maskValues);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", "Message validation failed!");
        return m;
    }

    @Override
    public EnumSet<Flow> getAppliedFlow() {
        return REQUEST_RESPONSE_FLOW;
    }

    public void setApiProxy(APIProxy apiProxy) {
        this.apiProxy = apiProxy;
    }
}
