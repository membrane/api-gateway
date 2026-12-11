/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.router;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.interceptor.administration.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.*;

import java.util.List;

/**
 * Global Membrane configuration.
 */
@MCElement(name = "configuration", topLevel = true, component = false)
public class Configuration {

    /**
     * Set production to true to run Membrane in production mode.
     * In production mode the security level is increased e.g. there is less information
     * in error messages sent to clients.
     */
    private boolean production;

    private boolean hotDeploy = true;

    private int retryInitInterval = 5 * 60 * 1000; // 5 minutes

    private boolean retryInit = false;

    private String jmxRouterName = "default";

    private URIFactory uriFactory = new URIFactory(false);

    private String baseLocation;

    private HttpClientConfiguration httpClientConfig = new HttpClientConfiguration();

    private List<String> propertyPlaceholder = List.of();

    /**
     * @param hotDeploy If true the hot deploy feature will be activated during init of the Router.
     * @description <p>Whether changes to the router's configuration file should automatically trigger a restart.
     * </p>
     * <p>
     * Monitoring the router's configuration file <i>proxies.xml</i> is only possible, if the router
     * is created by a Spring Application Context which supports monitoring.
     * </p>
     * <p>Calling this method does not start or stop the hot deploy feature. It is just for configuration before init is called.</p>
     * @default true
     */
    @MCAttribute
    public void setHotDeploy(boolean hotDeploy) {
        this.hotDeploy = hotDeploy;
    }

    public boolean isHotDeploy() {
        return hotDeploy;
    }

    /**
     * @description number of milliseconds after which reinitialization of &lt;soapProxy&gt;s should be attempted periodically
     * @default 5 minutes
     */
    @MCAttribute
    public void setRetryInitInterval(int retryInitInterval) {
        this.retryInitInterval = retryInitInterval;
    }

    public int getRetryInitInterval() {
        return retryInitInterval;
    }

    /**
     * @description <p>Whether the router should continue startup, if initialization of a rule (proxy, serviceProxy or soapProxy) failed
     * (for example, when a WSDL a component depends on could not be downloaded).</p>
     * <p>If false, the router will exit with code -1 just after startup, when the initialization of a rule failed.</p>
     * <p>If true, the router will continue startup, and all rules which could not be initialized will be <i>inactive</i> (=not
     * {@link Proxy#isActive()}).</p>
     * <h3>Inactive rules</h3>
     * <p>Inactive rules will simply be ignored for routing decisions for incoming requests.
     * This means that requests for inactive rules might be routed using different routes or result in a "400 Bad Request"
     * when no active route could be matched to the request.</p>
     * <p>Once rules become active due to reinitialization, they are considered in future routing decision.</p>
     * <h3>Reinitialization</h3>
     * <p>Inactive rules may be <i>reinitialized</i> and, if reinitialization succeeds, become active.</p>
     * <p>By default, reinitialization is attempted at regular intervals using a timer (see {@link #setRetryInitInterval(int)}).</p>
     * <p>Additionally, using the {@link AdminConsoleInterceptor}, an admin may trigger reinitialization of inactive rules at any time.</p>
     * @default false
     */
    @MCAttribute
    public void setRetryInit(boolean retryInit) {
        this.retryInit = retryInit;
    }

    public boolean isRetryInit() {
        return retryInit;
    }

    /**
     * @description Sets the JMX name for this router. Also declare a global &lt;jmxExporter&gt; instance.
     */
    @MCAttribute
    public void setJmxRouterName(String jmxRouterName) {
        this.jmxRouterName = jmxRouterName;
    }

    public String getJmx() {
        return jmxRouterName;
    }

    /**
     * @description <p>By default the error messages Membrane sends back to an HTTP client provide information to help the caller
     * find the problem. The caller might even get sensitive information. In production the error messages should not reveal
     * to much details. With this option you can put Membrane in production mode and reduce the amount of information in
     * error messages.</p>
     * @default false
     */
    @MCAttribute
    public void setProduction(boolean production) {
        this.production = production;
    }

    public boolean isProduction() {
        return production;
    }

    /**
     * @description Sets the URI factory used by the router. Use this only, if you need to allow
     * special (off-spec) characters in URLs which are not supported by java.net.URI .
     */
    @MCChildElement(order = -1, allowForeign = true)
    public void setUriFactory(URIFactory uriFactory) {
        this.uriFactory = uriFactory;
    }

    public URIFactory getUriFactory() {
        return uriFactory;
    }

    /**
     * @description A global &lt;httpClientConfig&gt;. This instance is used everywhere
     * a HTTP Client is used. In every specific place, you should still be able to configure a local
     * &lt;httpClientConfig&gt; (with higher precedence compared to this global instance).
     */
    @MCChildElement
    public void setHttpClientConfig(HttpClientConfiguration httpClientConfig) {
        this.httpClientConfig = httpClientConfig;
    }

    public HttpClientConfiguration getHttpClientConfig() {
        return httpClientConfig;
    }

    /**
     * @description Base location for the router's configuration file.
     * @param baseLocation The base directory path used to resolve relative file paths in configuration
     */
    public void setBaseLocation(String baseLocation) {
        this.baseLocation = baseLocation;
    }

    public String getBaseLocation() {
        return baseLocation;
    }

    /**
     * @description Properties files whose entries can be used in the configuration as
     * <code>#{props.name}</code>, e.g. <code>#{props.db.url}</code>. Keys that are not valid
     * identifiers can be read with brackets: <code>#{props['db-url']}</code>. Relative paths are resolved
     * against the file that declares <code>configuration</code>, which may be an included file. Files are read as UTF-8. Values inside <code>configuration</code> itself
     * cannot use these properties. With <code>hotDeploy</code>, changing one of these files reloads the configuration.
     * @example [conf/app.properties, conf/secrets.properties]
     */
    @MCChildElement(allowForeign = true, order = -2)
    public void setPropertyPlaceholder(List<String> propertyPlaceholder) {
        this.propertyPlaceholder = List.copyOf(propertyPlaceholder);
    }

    public List<String> getPropertyPlaceholder() {
        return propertyPlaceholder;
    }
}
