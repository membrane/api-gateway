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

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.MCTextContent;
import com.predic8.membrane.core.config.xml.XmlConfig;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.interceptor.XMLSupport;
import com.predic8.membrane.core.interceptor.lang.Polyglot;
import com.predic8.membrane.core.lang.ExchangeExpression;
import com.predic8.membrane.core.lang.ExchangeExpression.InterceptorAdapter;
import com.predic8.membrane.core.lang.ExchangeExpression.Language;
import com.predic8.membrane.core.openapi.OpenAPIValidator;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.proxies.ServiceProxy;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.URIFactory;
import io.swagger.v3.oas.models.servers.Server;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URISyntaxException;
import java.util.*;

import static com.predic8.membrane.core.lang.ExchangeExpression.Language.SPEL;
import static com.predic8.membrane.core.lang.ExchangeExpression.expression;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPIInterceptor.isValidated;
import static com.predic8.membrane.core.openapi.util.UriUtil.ensureTrailingSlash;
import static com.predic8.membrane.core.openapi.util.UriUtil.getPathFromURL;
import static com.predic8.membrane.core.util.URIUtil.toRoutingPath;
import static com.predic8.membrane.core.util.text.StringUtil.maskNonPrintableCharacters;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;
import static java.util.Locale.ROOT;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toUnmodifiableMap;

/**
 * @description <p>The main API configuration. Extends <code>serviceProxy</code> with REST and OpenAPI
 * support and expression-based routing.</p>
 * <p>Several APIs can share one port and are told apart by host, path, or a <code>test</code>
 * expression. Incoming requests are probed from the first API to the last; the first one that matches
 * handles the request.</p>
 * <p>When <code>openapi</code> children are present, Membrane deploys the described API and
 * publishes its specifications at <code>/api-docs</code>. The path from the OpenAPI
 * <code>servers</code> field determines where the API is reachable. Requests are forwarded to
 * the explicit <code>target</code> when one is configured; otherwise Membrane forwards to the
 * host from the OpenAPI <code>servers</code> field. See
 * <code>tutorials/getting-started/120-OpenAPI.yaml</code> and
 * <code>tutorials/openapi/20-OpenAPI-Validation.apis.yaml</code>.</p>
 *
 * @topic 1. Proxies and Flow
 * @yaml <pre><code>
 *
 * # Basic path routing
 * api:
 *   port: 2000
 *   path:
 *     uri: /products
 *   target:
 *     url: https://api.predic8.de
 *
 * ---
 * # URI template routing
 * api:
 *   port: 2000
 *   path:
 *     uri: /orders/{id}
 *   target:
 *     url: https://api.predic8.de/shop/orders/{pathParam.id}
 *
 * ---
 * # Custom routing with expression
 * api:
 *   port: 2000
 *   test: header.SOAPAction == 'https://predic8.de/city-service/get'
 *   target:
 *     url: https://api.predic8.de/city-service
 *
 * ---
 * # OpenAPI support
 * api:
 *   port: 2000
 *   openapi:
 *     - location: openapi/fruitshop-api.yaml
 *       validateRequests: true
 *       validateResponses: true
 * </code></pre>
 */
@MCElement(name = "api", topLevel = true, component = false)
public class APIProxy extends ServiceProxy implements Polyglot, XMLSupport {

    private static final Logger log = LoggerFactory.getLogger(APIProxy.class.getName());

    /**
     * Indent of the lines about the OpenAPI documents in the startup log.
     */
    private static final int STARTUP_DETAILS_INDENT = 55;

    public static final String X_MEMBRANE_VALIDATION = "x-membrane-validation";
    public static final String X_MEMBRANE_ID = "x-membrane-id";
    public static final String X_API_ID = "x-api-id";
    public static final String REQUESTS = "requests";
    public static final String RESPONSES = "responses";
    public static final String SECURITY = "security";
    public static final String VALIDATION_DETAILS = "details";
    public static final String MASK_VALUES = "mask";
    public static final String MASK_VALUES_LOG = "maskLog";

    private Language language = SPEL;
    private ExchangeExpression exchangeExpression;
    private String test;
    private ApiDescription description;
    private XmlConfig xmlConfig;

    protected Map<String, OpenAPIRecord> apiRecords = new LinkedHashMap<>();

    protected Map<String, OpenAPIRecord> basePaths;

    /**
     * Validators of the OpenAPIs that validate requests or responses, created in init so that broken paths are
     * reported at startup.
     */
    private Map<OpenAPIRecord, OpenAPIValidator> validators = Map.of();

    protected final ValidationStatisticsCollector statisticCollector = new ValidationStatisticsCollector();

    protected List<OpenAPISpec> specs = new ArrayList<>();

    public List<OpenAPISpec> getOpenapi() {
        return specs;
    }

    /**
     * @description Deploys the API described by an OpenAPI document: the document is published under
     * <code>/api-docs</code> and, when configured, requests and responses are validated against it.
     */
    @MCChildElement(order = 25)
    public void setOpenapi(List<OpenAPISpec> specs) {
        this.specs = specs;
    }

    @Override
    public void init() {
        super.init();
        xmlConfig = XmlConfig.localOrGlobal(xmlConfig, router);
        if (test != null && !test.isEmpty()) {
            exchangeExpression = expression(new InterceptorAdapter(router, xmlConfig), language, test);
        }
        final var apiKey = new APIProxyKey(key, exchangeExpression, !specs.isEmpty());
        apiKey.initPathTemplate();
        key = apiKey;
        initOpenAPI();

        for(Interceptor interceptor: interceptors) {
            if(interceptor instanceof OpenAPIInterceptor oai) {
                oai.setApiProxy(this);
            } else if(interceptor instanceof OpenAPIPublisherInterceptor opi) {
                opi.setApiProxy(this);
            }
        }
    }

    private void initOpenAPI() {
        if (specs.isEmpty())
            return;

        apiRecords = new OpenAPIRecordFactory(router, getBeanBaseLocation()).create(specs);
        validators = createValidators();

        checkForDuplicatePaths();

        basePaths = getOpenAPIMap();
        configureBasePaths();

        // The openapiPublisher and the openapiValidator can be engaged manually in the interceptor chain of a proxy. If
        // not they are placed here at the very top of the chain.
        if (getFirstInterceptorOfType(OpenAPIInterceptor.class).isEmpty()) {
            interceptors.addFirst(new OpenAPIInterceptor(this));
        }
        if (getFirstInterceptorOfType(OpenAPIPublisherInterceptor.class).isEmpty()) {
            interceptors.addFirst(new OpenAPIPublisherInterceptor(apiRecords));
        }

        if(name.isEmpty() && !apiRecords.isEmpty())
            name = assignOpenAPIName();

        if (getId() == null)
            takeIdFromOpenAPI();

        warnAboutServersCalledWithoutTls();
    }

    /**
     * @return false if the requests are sent to the servers of the OpenAPI document. The target can still have e.g. ssl.
     */
    boolean hasTargetAddress() {
        return getTarget() != null && (getTarget().getHost() != null || getTarget().getUrl() != null);
    }

    /**
     * Only a warning: the flow can choose another backend, and another server of the document can use https.
     */
    private void warnAboutServersCalledWithoutTls() {
        if (getTarget() == null || getTarget().getSslParser() == null || hasTargetAddress())
            return;
        apiRecords.values().stream()
                .flatMap(rec -> rec.getApi().getServers().stream())
                .map(Server::getUrl)
                .filter(url -> url.toLowerCase(ROOT).startsWith("http://"))
                .distinct()
                .forEach(url -> log.warn("The target of API {} has ssl settings, but the server {} of its OpenAPI document starts with http:// and is called without TLS. Use https:// for the server, or set a url in the target.",
                        getName(), escapeControlCharsForLog(url)));
    }

    /**
     * Takes the id from the <code>x-api-id</code> in <code>info</code> of the OpenAPI document. With several
     * documents, none of them identifies the API.
     */
    private void takeIdFromOpenAPI() {
        if (apiRecords.size() != 1)
            return;
        final var extensions = apiRecords.values().iterator().next().getApi().getInfo().getExtensions();
        if (extensions == null || extensions.get(X_API_ID) == null)
            return;
        if (!(extensions.get(X_API_ID) instanceof String id)) {
            log.warn("API {} gets no id from the {} '{}' of its OpenAPI document: the value is not a string. Quote it in the document.",
                    getName(), X_API_ID, escapeControlCharsForLog(String.valueOf(extensions.get(X_API_ID))));
            return;
        }
        if (!Proxy.isValidId(id)) {
            log.warn("API {} gets no id from the {} '{}' of its OpenAPI document: an id may only contain letters, digits and '-', '.', '_', '~'.",
                    getName(), X_API_ID, escapeControlCharsForLog(id));
            return;
        }
        router.getRuleManager().checkIdIsUnique(this, id, "the %s of its OpenAPI document".formatted(X_API_ID));
        setId(id);
    }

    private Map<OpenAPIRecord, OpenAPIValidator> createValidators() {
        final var uriFactory = router.getConfiguration().getUriFactory();
        return apiRecords.values().stream()
                .filter(rec -> isValidated(rec.getApi()))
                .collect(toUnmodifiableMap(identity(), rec -> new OpenAPIValidator(uriFactory, rec)));
    }

    String assignOpenAPIName() {
        var info = apiRecords.values().iterator().next().getApi().getInfo();

        String title = info.getTitle();
        String apiName = "Unnamed OpenAPI";

        if (title != null && !title.isBlank()) {
            apiName = maskNonPrintableCharacters(title);
            if (apiName.length() > 32)
                apiName = apiName.substring(0, 32);
        }
        if (apiRecords.size() > 1) {
            return "%s +%s more".formatted( apiName, apiRecords.size() - 1);
        }
        return apiName;
    }

    /**
     * One API should not have multiple OpenAPI specs sharing the same path. The interceptor needs the path to check against
     * the right OpenAPI. Therefore the path must be unique.
     * The check does not consider variables. Maybe this is needed in the future?
     */
    void checkForDuplicatePaths() {

        Map<String, List<OpenAPIRecord>> paths = new HashMap<>();

        apiRecords.values().forEach(rec -> {
            for (Server server : rec.api.getServers()) {
                String path = getRoutingPathPrefix(rec, server);
                if (paths.containsKey(path)) {
                    List<OpenAPIRecord> l = paths.get(path);
                    // Check if the path is not from the same API. One OpenAPI can have several server.urls with the same path.
                    if (!l.contains(rec)) {
                        throw new ConfigurationException("""
                                ================================================================================================
                                
                                Configuration Error: Several OpenAPI Documents share the same path!
                                
                                An API routes and validates requests according to the path of the OpenAPI's servers.url fields.
                                Within one API the same path should be used only by one OpenAPI. Change the paths or place
                                openapi-elements into separate APIs.
                                
                                Shared path: %s
                                %n""".formatted(path));
                    }
                }

                paths.computeIfAbsent(path, s -> {
                    List<OpenAPIRecord> apis = new ArrayList<>();
                    apis.add(rec);
                    return apis;
                });
            }
        });
    }

    /**
     * @return the path the server is routed by, the rewrite base path if one is set, see {@link #getOpenAPIMap()}. It
     * is in routing form, see {@link com.predic8.membrane.core.util.URIUtil#toRoutingPath(String)}, as paths that
     * differ only by duplicate slashes or path parameters match the same requests
     */
    private static String getRoutingPathPrefix(OpenAPIRecord rec, Server server) {
        final var url = rec.spec.getRewrite() != null && rec.spec.getRewrite().basePath != null
                ? rec.spec.getRewrite().basePath
                : server.getUrl();
        try {
            return ensureTrailingSlash(toRoutingPath(new URIFactory(true).create(url).getPath()));
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    private void configureBasePaths() {
        ((APIProxyKey) key).addBasePaths(new ArrayList<>(basePaths.keySet()));
    }

    private Map<String, OpenAPIRecord> getOpenAPIMap() {
        Map<String, OpenAPIRecord> paths = new LinkedHashMap<>();
        apiRecords.forEach((id, rec) -> rec.api.getServers().forEach(server -> {
            String url = server.getUrl();
            if (rec.spec.getRewrite() != null && rec.spec.getRewrite().basePath != null) {
                url = rec.spec.getRewrite().basePath;
            }
            try {
                paths.put(ensureTrailingSlash(getPathFromURL(router.getConfiguration().getUriFactory(), url)), rec);
            } catch (URISyntaxException e) {
                log.error("Cannot parse URL {} Error: {}", url,e.getMessage());
                throw new RuntimeException("Cannot parse URL %s Error: %s".formatted(url,e.getMessage()),e);
            }
        }));
        return paths;
    }

    public ValidationStatisticsCollector getValidationStatisticCollector() {
        return statisticCollector;
    }

    public Map<String, OpenAPIRecord> getApiRecords() {
        return apiRecords;
    }

    /**
     * @return validator for an OpenAPI of this API that validates requests or responses
     * @throws IllegalStateException if the OpenAPI is not validated, see {@link OpenAPIInterceptor#isValidated}
     */
    public OpenAPIValidator getValidator(OpenAPIRecord rec) {
        final var validator = validators.get(rec);
        if (validator == null) {
            final var title = rec.getApi().getInfo() != null ? rec.getApi().getInfo().getTitle() : null;
            throw new IllegalStateException("OpenAPI '%s' of API %s is not validated, so it has no validator.".formatted(title, getName()));
        }
        return validator;
    }

    public Map<String, OpenAPIRecord> getBasePaths() {
        return basePaths;
    }

    public String getTest() {
        return test;
    }

    /**
     * @description Expression evaluated against each request; the API matches only when it returns
     * true. Used to discriminate APIs on the same port beyond host and path, e.g. by header or method.
     * <p>XPath and JSONPath query the body. An empty body, or one of another media type, is evaluated as an
     * empty document. A body that should be XML or JSON but does not parse does not match.</p>
     * <p>In XPath, a comparison with a missing element is false for both <code>=</code> and <code>!=</code>. To
     * match anything but a given value, write <code>not(/a = 'admin')</code> rather than <code>/a != 'admin'</code>.</p>
     * @example header.SOAPAction == 'https://predic8.de/city-service/get'
     */
    @MCAttribute
    public void setTest(String test) {
        this.test = test;
    }

    public ApiDescription getDescription() {
        return description;
    }

    /**
     * @description Human-readable description of the API.
     */
    @MCChildElement
    public void setDescription(ApiDescription description) {
        this.description = description;
    }

    /**
     * @description Expression language used to evaluate the <code>test</code> attribute.
     * @default SpEL
     */
    @MCAttribute
    @Override
    public void setLanguage(Language language) {
        this.language = language;
    }

    @MCElement(name = "description", component = false, mixed = true, collapsed = true)
    public static class ApiDescription {
        private String content;

        @MCTextContent
        public void setContent(String content) {
            this.content = content;
        }

        public String getContent() {
            return content;
        }
    }

    /**
     * @description XML configuration for the API, such as namespace declarations used by XPath
     * expressions.
     */
    @MCChildElement(allowForeign = true,order = 10)
    public void setXmlConfig(XmlConfig xmlConfig) {
        this.xmlConfig = xmlConfig;
    }

    public XmlConfig getXmlConfig() {
        return xmlConfig;
    }

    @Override
    public String getKindLabel() {
        return "";
    }

    /**
     * @return The base paths of the OpenAPI documents, or the configured path when there are none
     */
    @Override
    protected List<String> startupPaths() {
        final var paths = getBasePaths();
        if (paths != null && !paths.isEmpty())
            return List.copyOf(paths.keySet());
        return super.startupPaths();
    }

    /**
     * @return One line per OpenAPI document with its location
     */
    @Override
    public String getStartupDetails() {
        final var records = getApiRecords();
        if (records.isEmpty())
            return "";
        return "\n" + records.entrySet().stream()
                .map(e -> " ".repeat(STARTUP_DETAILS_INDENT) + "- \"%s\" @ %s".formatted(
                        e.getKey(),
                        e.getValue().getSpec().getLocation()
                ))
                .collect(joining("\n"));
    }

}
