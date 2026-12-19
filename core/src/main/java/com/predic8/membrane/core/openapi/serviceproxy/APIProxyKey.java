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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.lang.ExchangeExpression;
import com.predic8.membrane.core.lang.ExchangeExpressionException;
import com.predic8.membrane.core.openapi.util.UriTemplate;
import com.predic8.membrane.core.proxies.RuleKey;
import com.predic8.membrane.core.proxies.ServiceProxyKey;
import com.predic8.membrane.core.util.ConfigurationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.predic8.membrane.core.interceptor.Interceptor.Flow.REQUEST;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPIPublisher.PATH;
import static com.predic8.membrane.core.openapi.serviceproxy.OpenAPIPublisher.PATH_UI;
import static com.predic8.membrane.core.util.URIUtil.toRoutingPath;
import static java.util.Optional.ofNullable;

public class APIProxyKey extends ServiceProxyKey {

    private static final Logger log = LoggerFactory.getLogger(APIProxyKey.class.getName());

    /**
     * Base paths in routing form, see {@link com.predic8.membrane.core.util.URIUtil#toRoutingPath(String)}, so a base
     * path with duplicate slashes or path parameters is compared like the request path.
     */
    private final ArrayList<String> basePathsInRoutingForm = new ArrayList<>();

    /**
     * Paths of the OpenAPIPublisherInterceptor (e.g. /api-docs). These stay reachable even when a
     * custom path is configured, but - unlike {@link #basePathsInRoutingForm} - they must not override the
     * configured path when discriminating between several APIs sharing the same base path.
     */
    private final ArrayList<String> apiDocsPaths = new ArrayList<>();

    /**
     * For complex matches use SpEL
     */
    private ExchangeExpression exchangeExpression;

    /**
     * {@link #getPath()} compiled as URI template on first use, reset by {@link #setPath(String)}.
     */
    private volatile UriTemplate pathTemplate;

    public APIProxyKey(RuleKey key, ExchangeExpression exchangeExpression, boolean openAPI) {
        super(key);
        init(exchangeExpression, openAPI);
        setUsePathPattern(true);
    }

    public APIProxyKey(int port) {
        this(null, "*", port, null, "*", null, true);
    }

    public APIProxyKey(String ip, String host, int port, String path, String method, ExchangeExpression exchangeExpression, boolean openAPI) {
        super(host, method, path, port, ip);
        init(exchangeExpression, openAPI);
        setUsePathPattern(true);
    }

    protected void init(ExchangeExpression exchangeExpression, boolean openAPI) {
        this.exchangeExpression = exchangeExpression;

        if (!openAPI)
            return;

        // Add paths of OpenAPIPublisherInterceptor to accept them also
        apiDocsPaths.add(PATH);    // new path
        apiDocsPaths.add(PATH_UI); // "
        apiDocsPaths.add("/api-doc");                          // old to stay compatible
        apiDocsPaths.add("/api-doc/ui");                       // "
    }

    @Override
    public boolean complexMatch(Exchange exc) {
        try {
            if (!testCondition(exc))
                return false;
        } catch (Exception e) {
            if (e instanceof ExchangeExpressionException eee && eee.isBodyError()) {
                // A broken body is the client's mistake, not the configuration's, so it must not flood the log
                log.debug("Body of the request does not parse for test expression '{}' of API '{}'. Not matching. Error was: {}", exchangeExpression.getExpression(), this, e.getMessage());
                return false;
            }
            log.warn("Error evaluating test expression '{}' of API '{}'. Ignoring test. Please check configuration. Error was: {}", exchangeExpression.getExpression(), this, e.getMessage());
            return false;
        }

        if (basePathsInRoutingForm.isEmpty() && apiDocsPaths.isEmpty())
            return true;

        var uri = exc.getRequest().getRoutingPath(); // Path parameters and duplicate slashes must not dodge a base path
        if (matchesApiDocsPath(uri))
            return true;

        for (final var basePath : basePathsInRoutingForm) {
            if (!uri.startsWith(basePath))
                continue;

            log.debug("Rule matches {}", uri);
            return true;

        }
        return false;
    }

    private boolean matchesApiDocsPath(String path) {
        for (String apiDocsPath : apiDocsPaths) {
            if (path.startsWith(apiDocsPath))
                return true;
        }
        return false;
    }

    private boolean testCondition(Exchange exc) {
        if (exchangeExpression == null)
            return true;
        return exchangeExpression.evaluate(exc, REQUEST, Boolean.class);
    }

    public void addBasePaths(ArrayList<String> paths) {
        paths.forEach(path -> basePathsInRoutingForm.add(toRoutingPath(path)));
    }

    /**
     * Registers additional paths under which an OpenAPI document is published. Use this instead of
     * {@link #addBasePaths(ArrayList)} for documentation paths: they stay reachable even when a
     * custom path is configured.
     */
    public void addApiDocsPaths(ArrayList<String> paths) {
        apiDocsPaths.addAll(paths);
    }

    public String getKeyId() {
        return (
                getMethod() + "-"
                + ofNullable(getIp()).orElse("0.0.0.0") + "-"
                + getHost()
                + getPort()
                + getPath()
                + (exchangeExpression == null ? "" : "-" + exchangeExpression.getExpression())
        );
    }

    @Override
    public String toString() {
        return super.toString() + (exchangeExpression != null ? " " + exchangeExpression.getExpression() : "");
    }

    @Override
    public boolean equals(Object obj) {
        if (!super.equals(obj))
            return false;
        if (obj instanceof APIProxyKey other) {
            // Base paths that match the same requests make the keys indistinguishable, see AbstractRuleKey#equals
            if (!basePathsInRoutingForm.equals(other.basePathsInRoutingForm))
                return false;
            if (!apiDocsPaths.equals(other.apiDocsPaths))
                return false;
            return Objects.equals(exchangeExpression, other.exchangeExpression);
        }
        return false;
    }

    @Override
    public boolean matchesPath(String requestRoutingPath) {
        // OpenAPI docs stay reachable even when a custom path is configured, see issue #3173.
        if (matchesApiDocsPath(requestRoutingPath))
            return true;
        if (getPath() == null || getPathTemplate().matches(requestRoutingPath))
            return true;
        log.debug("Path {} doesn't match {}", requestRoutingPath,getPath());
        // A regular expression is not compared as text, see issue #3621.
        return !isPathRegExp() && requestRoutingPath.startsWith(getPathInRoutingForm());
    }

    /**
     * @return path parameters of the path matched against the path template of this key, or empty if it does not match.
     *         Without a path every path matches without parameters.
     */
    public Optional<Map<String, String>> matchPathTemplate(String path) {
        if (getPath() == null)
            return Optional.of(Map.of());
        return getPathTemplate().match(path);
    }

    /**
     * Compiles the path template now, so that a broken path is reported at startup instead of on every request.
     *
     * @throws ConfigurationException if the path is no valid URI template
     */
    public void initPathTemplate() {
        if (getPath() == null)
            return;
        try {
            getPathTemplate();
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("Cannot use path %s as URI template: %s".formatted(getPath(), e.getMessage()), e);
        }
    }

    private UriTemplate getPathTemplate() {
        var template = pathTemplate;
        if (template == null) {
            template = UriTemplate.of(isPathRegExp() ? getPath() : getPathInRoutingForm(), isPathRegExp());
            pathTemplate = template;
        }
        return template;
    }

    @Override
    public void setPath(String path) {
        super.setPath(path);
        pathTemplate = null;
    }

    @Override
    public void setPathRegExp(boolean pathRegExp) {
        super.setPathRegExp(pathRegExp);
        pathTemplate = null;
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), basePathsInRoutingForm, apiDocsPaths, exchangeExpression);
    }
}
