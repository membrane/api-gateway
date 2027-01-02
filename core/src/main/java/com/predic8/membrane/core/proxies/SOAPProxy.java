/* Copyright 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.proxies;

import com.google.common.collect.Lists;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.interceptor.WSDLInterceptor;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor;
import com.predic8.membrane.core.interceptor.rewrite.RewriteInterceptor.Mapping;
import com.predic8.membrane.core.interceptor.server.WSDLPublisherInterceptor;
import com.predic8.membrane.core.interceptor.soap.WebServiceExplorerInterceptor;
import com.predic8.membrane.core.resolver.HTTPSchemaResolver;
import com.predic8.membrane.core.resolver.OriginScopedSchemaResolver;
import com.predic8.membrane.core.resolver.ResolverMap;
import com.predic8.membrane.core.resolver.ResourceRetrievalException;
import com.predic8.membrane.core.resolver.SchemaResolver;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.wsdl.parser.Address;
import com.predic8.membrane.core.util.wsdl.parser.Definitions;
import com.predic8.membrane.core.util.wsdl.parser.Service;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.List;
import java.util.regex.Matcher;

import static com.predic8.membrane.core.interceptor.InterceptorUtil.moveToFirstPosition;
import static com.predic8.membrane.core.util.URIUtil.routingPathPrefixRegex;
import static com.predic8.membrane.core.util.text.TextUtil.escapeControlCharsForLog;

/**
 * @description The <code>soapProxy</code> auto-configures itself from a WSDL:
 * it reads the <code>soap:address</code> to derive the backend host, port, and path, rewrites the WSDL
 * endpoint to point to the gateway, and serves the rewritten WSDL at <code>?wsdl</code>. A built-in
 * service explorer is available at the same address. When a <code>path</code> is configured, request paths
 * are automatically rewritten between the gateway path and the backend path.
 * A <code>target</code> with a <code>url</code> or a <code>host</code> replaces the backend from the WSDL.
 * The path is still taken from the WSDL, unless the <code>url</code> contains one.
 * With an <code>internal://</code> WSDL and no such <code>target</code>, SOAP requests go to the internal API of the
 * WSDL, at the path of the WSDL URL. If that URL has no path or only <code>/</code>, the path of the
 * <code>soap:address</code> is used.
 * See tutorials/soap/20-SOAPProxy.yaml.
 * @explanation If the WSDL is unavailable at startup, the proxy becomes inactive. Reinitialization can be
 * triggered via the admin console or automatically by the router, which periodically retries.
 * @topic 1. Proxies and Flow
 * @yaml <pre><code>
 * # Minimal: auto-configure from WSDL
 * soapProxy:
 *   port: 2000
 *   wsdl: https://www.predic8.de/city-service?wsdl
 *
 * ---
 *
 * # Full: path rewriting, WSDL validation, custom host/port in rewritten WSDL,
 * # explicit service selection, and a dedicated HTTP client for WSDL retrieval
 * soapProxy:
 *   port: 2000
 *   host: api.example.com
 *   wsdl: https://www.predic8.de/city-service?wsdl
 *   serviceName: CityService
 *   portName: CityServiceSoap
 *   path:
 *     uri: /city-service
 *   httpClientConfig:
 *     connection:
 *       timeout: 5000
 *     authentication:
 *       username: alice
 *       password: secret
 *   credentialOrigins:
 *     - https://schemas.example.com
 *   flow:
 *     - wsdlRewriter:
 *         host: api.example.com
 *         protocol: https
 *         port: 443
 *     - validator: {}
 * </code></pre>
 */
@MCElement(name = "soapProxy", topLevel = true, component = false)
public class SOAPProxy extends AbstractServiceProxy {

    private static final Logger log = LoggerFactory.getLogger(SOAPProxy.class);

    // configuration attributes
    protected String wsdl;
    protected String resolvedWsdl;
    protected String portName;
    protected HttpClientConfiguration httpClientConfig;
    protected List<String> credentialOrigins = List.of();
    protected String serviceName;

    // set during initialization
    protected ResolverMap resolverMap;
    private String selectedServiceName;
    private ConfiguredTarget configuredTarget;

    /**
     * The target as configured. init() writes the address from the WSDL into the target, and a later init(), e.g. of a
     * clone after a failed start, must not take that for the configuration. Valid only for the {@code target} it was
     * read from.
     */
    private record ConfiguredTarget(Target target, String url, String host, boolean hasPort, SSLParser ssl) {
        static ConfiguredTarget of(Target target) {
            return new ConfiguredTarget(target, target.getUrl(), target.getHost(), target.hasPort(), target.getSslParser());
        }

        boolean hasAddress() {
            return url != null || host != null;
        }

        boolean hasBlankHost() {
            return url == null && host != null && host.isBlank();
        }

        boolean isCalledWithoutTls() {
            return url == null && host != null && ssl == null;
        }
    }

    public SOAPProxy() {
        this.key = new ServiceProxyKey(80);
    }

    @Override
    public void init() {
        resolverMap = createResolverMap();
        configureFromWSDL();
        super.init(); // Must be called last! Otherwise, SSL will not be configured!

        for (var interceptor : interceptors) {
            if (interceptor instanceof WSDLPublisherInterceptor wpi) {
                wpi.setSoapProxy(this);
            } else if (interceptor instanceof WebServiceExplorerInterceptor wse) {
                wse.setSoapProxy(this);
            }
        }
    }

    /**
     * Loads the WSDL and the documents it references with {@code httpClientConfig}, or with the router's
     * configuration if there is none. Basic Authentication credentials and the client certificate are sent only to the
     * origin of the WSDL and to {@code credentialOrigins}, because the documents decide what else is loaded.
     */
    private ResolverMap createResolverMap() {
        final var config = httpClientConfig != null ? httpClientConfig : router.getHttpClientConfig();
        if (config != null && config.hasCredentials())
            return routerResolverMapWith(OriginScopedSchemaResolver.create(resolveWsdlLocation(), credentialOrigins,
                    createHttpResolver(config), createHttpResolver(config.withoutCredentials())));

        if (!credentialOrigins.isEmpty())
            throw new ConfigurationException("credentialOrigins needs authentication or a client certificate in the httpClientConfig of the soapProxy. The global httpClientConfig is used only if the soapProxy has none. Add credentials or remove credentialOrigins.");
        return httpClientConfig != null ? routerResolverMapWith(createHttpResolver(httpClientConfig)) : router.getResolverMap();
    }

    private HTTPSchemaResolver createHttpResolver(HttpClientConfiguration config) {
        return new HTTPSchemaResolver(router.getHttpClientFactory().createClient(config));
    }

    private ResolverMap routerResolverMapWith(SchemaResolver httpResolver) {
        final var map = router.getResolverMap().clone();
        map.addSchemaResolver(httpResolver);
        return map;
    }

    protected void configureFromWSDL() {
        var defs = parseWSDL();
        var service = getService(defs);
        selectedServiceName = service.getName();
        setProxyName(service, defs);
        prepareRouting(getLocation(service));

        // Add interceptors (in reverse order) cause each one calls List.addFirst.
        // This is needed because there might be already a validator interceptor that must go last
        addWebServiceExplorer(); // Will be last to validator
        addWSDLPublisherInterceptor(); // Will be before WebServiceExplorer
        var wsdlInterceptor = addAndGetWSDLInterceptor(); // WSDLInterceptor will be first
        wsdlInterceptor.setPathRewriterOnWSDLInterceptor(key.getPath());
    }

    private Service getService(Definitions defs) {
        if (serviceName != null)
            return defs.getService(serviceName).orElseThrow(
                    () -> new ConfigurationException("No service with name '%s' found in WSDL %s".formatted(serviceName, wsdl))
            );
        if (defs.getServices().isEmpty())
            throw new ConfigurationException("No service element found in WSDL %s".formatted(wsdl));
        return defs.getServices().getFirst();
    }

    private @NotNull Definitions parseWSDL() {
        try {
            resolvedWsdl = resolveWsdlLocation();
            return Definitions.parse(resolverMap, resolvedWsdl);
        } catch (ResourceRetrievalException e) {
            try {
                resolvedWsdl = wsdl;
                return Definitions.parse(resolverMap, resolvedWsdl);
            } catch (Exception fallbackException) {
                throw createWsdlConfigurationException(fallbackException);
            }
        } catch (Exception e) {
            throw createWsdlConfigurationException(e);
        }
    }

    private ConfigurationException createWsdlConfigurationException(Exception e) {
        return new ConfigurationException("""
                Cannot parse WSDL
                
                API: %s
                WSDL location: %s.
                Error. %s
                """.formatted(name, wsdl, e.getMessage()));
    }

    private String resolveWsdlLocation() {
        return ResolverMap.combine(router.getConfiguration().getUriFactory(), getBeanBaseLocation(), wsdl);
    }

    private void prepareRouting(String location) {
        try {
            var url = new URL(location);
            setTarget(url); // Use the WSDL location, unless the target names another backend
            if (key.getPath() == null) { // If the config does not contain a path, use the path from the WSDL(address/@location) for the proxy key
                key.setUsePathPattern(true);
                key.setPathRegExp(false);
                key.setPath(url.getPath());
            } else {
                configureRewritingOfPath(getTargetPath(url));
            }

            ((ServiceProxyKey) key).setMethod("*"); // GET and POST are used for SOAP
        } catch (MalformedURLException e) {
            throw new ConfigurationException("WSDL endpoint location '" + location + "' is not an URL.");
        }
    }

    private void configureRewritingOfPath(String targetPath) {
        if (targetPath == null)
            return;

        var ri = new RewriteInterceptor();
        // Same spellings as routing, so duplicate slashes or path parameters do not skip the rewrite
        ri.setMappings(Lists.newArrayList(new Mapping(routingPathPrefixRegex(key.getPath()), Matcher.quoteReplacement(targetPath), "rewrite")));
        interceptors.addFirst(ri);
    }

    private static @NotNull String getTargetPath(URL url) {
        if (url.getQuery() != null) {
            return url.getPath() + "?" + url.getQuery();
        }
        return url.getPath();
    }

    private @NotNull String getLocation(com.predic8.membrane.core.util.wsdl.parser.Service service) {
        return service.getPorts().getFirst().findAddress()
                .map(Address::getLocation)
                .filter(location -> !location.isEmpty())
                .orElseThrow(() -> new ConfigurationException("In the WSDL %s, there is no @location defined on the port.".formatted(wsdl)));
    }

    private void setTarget(URL url) {
        setSslOutboundContext(null); // Could be from an earlier init(), super.init() sets it only if there is ssl
        final var configured = getConfiguredTarget();
        if (configured.hasBlankHost())
            throw new ConfigurationException("""
                    The host of the target of soapProxy '%s' is empty.

                    Set the host of the target, or remove the target to call the address in the WSDL %s.""".formatted(name, wsdl));
        if (configured.hasAddress()) {
            if ("https".equals(url.getProtocol()) && configured.isCalledWithoutTls())
                log.warn("soapProxy '{}' calls {}:{} without TLS, but the address in the WSDL starts with https://. Add ssl to the target to use TLS.",
                        escapeControlCharsForLog(name), target.getHost(), target.getPort());
            return;
        }
        if (configured.hasPort())
            throw new ConfigurationException("""
                    The target of soapProxy '%s' has a port, but no host.

                    Set the host of the target, or remove the port to call the address in the WSDL %s.""".formatted(name, wsdl));

        final var isInternal = wsdl.startsWith("internal:");
        // The soap:address is not called with an internal WSDL, so it does not decide about TLS
        final var useTls = !isInternal && "https".equals(url.getProtocol());
        if (!useTls && !isInternal && configured.ssl() != null)
            throw new ConfigurationException("""
                    The target of soapProxy '%s' has ssl settings, but the address in the WSDL %s does not start with https://:
                    %s

                    Set the url of the target to the https:// address of the service, or remove ssl from the target.""".formatted(
                    name, wsdl, url));

        configuredTarget = configured; // From here on the target is changed. Not before, so a rejected target can be corrected
        // Signal to the later processing that the outgoing connection is using TLS
        target.setSslParser(useTls && configured.ssl() == null ? new SSLParser() : configured.ssl());

        if (isInternal) {
            // The internal API of the WSDL plus the path, without the query, e.g. internal://cities-api/cities
            target.setUrl(wsdl.replaceFirst("[?#].*", ""));
            return;
        }
        target.setHost(url.getHost());
        target.setPort(getPort(url));
    }

    private ConfiguredTarget getConfiguredTarget() {
        if (configuredTarget != null && configuredTarget.target() == target)
            return configuredTarget;
        return ConfiguredTarget.of(target);
    }

    private int getPort(URL url) {
        return url.getPort() != -1 ? url.getPort() : url.getDefaultPort();
    }

    private void setProxyName(Service service, Definitions definitions) {
        if (StringUtils.isEmpty(name))
            name = StringUtils.isEmpty(service.getName()) ? definitions.getName() : service.getName();
    }

    private WSDLInterceptor addAndGetWSDLInterceptor() {
        return moveToFirstPosition(interceptors, WSDLInterceptor.class, WSDLInterceptor::new).orElseThrow();
    }

    private void addWebServiceExplorer() {
        var sui = new WebServiceExplorerInterceptor();
        sui.setWsdl(getResolvedWsdl());
        sui.setPortName(portName);
        interceptors.addFirst(sui);
    }

    private void addWSDLPublisherInterceptor() {
        if (hasWSDLPublisherInterceptor())
            return;

        var wp = new WSDLPublisherInterceptor();
        wp.setWsdl(getResolvedWsdl());
        wp.setSoapProxy(this);
        wp.init(router);
        interceptors.addFirst(wp);
    }

    private boolean hasWSDLPublisherInterceptor() {
        return getFirstInterceptorOfType(WSDLPublisherInterceptor.class).isPresent();
    }

    public String getWsdl() {
        return wsdl;
    }

    /**
     * Resolver for the WSDL and its imported documents. Uses the settings of {@link #getWsdlHttpClientConfig()} when
     * configured. Available after {@link #init()}.
     */
    public ResolverMap getResolverMap() {
        return resolverMap;
    }

    public String getResolvedWsdl() {
        return resolvedWsdl != null ? resolvedWsdl : wsdl;
    }

    /**
     * @description URL or file path of the WSDL document. HTTP/HTTPS URLs, <code>file:</code> paths and
     * <code>internal://</code> URLs of an internal API are supported. With <code>internal://</code>, SOAP requests go to
     * the same internal API at the path of the WSDL URL, or at the path of the <code>soap:address</code> if that URL has
     * no path or only <code>/</code>. The host and port of the <code>soap:address</code> in the WSDL are not used.
     * A <code>target</code> with a <code>url</code> or a <code>host</code> takes precedence.
     * @example https://www.predic8.de/city-service?wsdl
     */
    @Required
    @MCAttribute
    public void setWsdl(String wsdl) {
        this.wsdl = wsdl;
        resolvedWsdl = null;
    }

    public String getPortName() {
        return portName;
    }

    /**
     * @description Name of the WSDL port. When omitted, the explorer shows the first port defined in the WSDL.
     */
    @MCAttribute
    public void setPortName(String portName) {
        this.portName = portName;
    }

    public HttpClientConfiguration getWsdlHttpClientConfig() {
        return httpClientConfig;
    }

    /**
     * @description HTTP client settings used when fetching the WSDL and the WSDLs and schemas it references. Use this to
     * configure timeouts, a proxy, TLS settings or HTTP Basic Authentication for the WSDL retrieval connection.
     * Credentials and the client certificate are sent only to the origin (scheme, host and port) of the WSDL and to
     * <code>credentialOrigins</code>. The other settings apply to all origins. A schema configured on a
     * <code>validator</code> in the <code>soapProxy</code> is loaded in the same way.
     * When omitted, the global <code>httpClientConfig</code> is used in the same way.
     * See tutorials/soap/80-Secured-WSDL.yaml.
     */
    @MCChildElement
    public void setWsdlHttpClientConfig(HttpClientConfiguration httpClientConfig) {
        this.httpClientConfig = httpClientConfig;
    }

    public List<String> getCredentialOrigins() {
        return credentialOrigins;
    }

    /**
     * @description Further origins (scheme, host and optional port) that receive the credentials and the client
     * certificate from <code>httpClientConfig</code> when WSDLs and schemas referenced by the WSDL, e.g. imports and
     * includes, or a schema configured on a <code>validator</code> in the <code>soapProxy</code> are loaded from them.
     * The origin of the WSDL always receives them. Documents on all other origins are loaded without credentials.
     * An origin has no path, and <code>https://example.com</code> does not include <code>http://example.com</code>.
     * Needs credentials or a client certificate in the <code>httpClientConfig</code> of the <code>soapProxy</code> or, if it has none,
     * in the global one.
     * @default (only the origin of the WSDL)
     * @example [https://schemas.example.com, https://wsdl.example.com:8443]
     */
    @MCChildElement(allowForeign = true, order = 1)
    public void setCredentialOrigins(List<String> credentialOrigins) {
        final var origins = credentialOrigins != null ? credentialOrigins : List.<String>of();
        for (final var origin : origins) {
            try {
                OriginScopedSchemaResolver.parseOrigin(origin);
            } catch (IllegalArgumentException e) {
                throw new ConfigurationException("Invalid entry in credentialOrigins: " + e.getMessage());
            }
        }
        this.credentialOrigins = List.copyOf(origins);
    }

    public String getServiceName() {
        return serviceName;
    }

    /**
     * Name of the WSDL service this proxy exposes: the configured one, or else the first one in the WSDL. Available
     * after {@link #init()}.
     */
    public String getSelectedServiceName() {
        return selectedServiceName;
    }

    /**
     * @description Name of the WSDL service to use, if the WSDL defines more than one. Optional;
     * if omitted, the first service defined in the WSDL is used.
     */
    @MCAttribute
    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    @Override
    public String getKindLabel() {
        return "SOAP:";
    }

    @Override
    public String getStartupDetails() {
        return "\n    using WSDL @ %s".formatted(getWsdl());
    }
}
