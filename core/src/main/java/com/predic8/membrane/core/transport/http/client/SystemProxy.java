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

package com.predic8.membrane.core.transport.http.client;

import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.transport.http.HostColonPort;
import com.predic8.membrane.core.util.ConfigurationException;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.predic8.membrane.core.util.NetworkUtil.removeBracketsIfPresent;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Locale.ROOT;

/**
 * The outbound proxy set in the environment variables <code>http_proxy</code>, <code>https_proxy</code> and
 * <code>no_proxy</code>, as curl reads them.
 */
public final class SystemProxy {

    private final @Nullable ProxyConfiguration httpProxy;
    private final @Nullable ProxyConfiguration httpsProxy;
    private final @Nullable NoProxyList noProxy;

    private SystemProxy(@Nullable ProxyConfiguration httpProxy, @Nullable ProxyConfiguration httpsProxy, @Nullable NoProxyList noProxy) {
        this.httpProxy = httpProxy;
        this.httpsProxy = httpsProxy;
        this.noProxy = noProxy;
    }

    /**
     * @return the proxy set in the environment, or null if none is set
     * @throws ConfigurationException if a variable cannot be parsed
     */
    public static @Nullable SystemProxy fromEnvironment() {
        return fromEnvironment(System.getenv());
    }

    public static @Nullable SystemProxy fromEnvironment(Map<String, String> env) {
        final var httpProxy = proxyFromUrl(env, "http_proxy");
        final var httpsProxy = proxyFromUrl(env, "https_proxy");
        if (httpProxy == null && httpsProxy == null)
            return null;
        return new SystemProxy(httpProxy, httpsProxy, noProxy(env));
    }

    /**
     * Checks for a proxy variable without parsing it, so an invalid value does not fail a gateway that does not use it.
     */
    public static boolean isSetInEnvironment() {
        return getenv(System.getenv(), "http_proxy") != null || getenv(System.getenv(), "https_proxy") != null;
    }

    /**
     * @return the proxy for the target, or null if the target is reached directly
     */
    public @Nullable ProxyConfiguration select(HostColonPort target) {
        if (noProxy != null && noProxy.matches(target.host()))
            return null;
        return target.useSSL() ? httpsProxy : httpProxy;
    }

    public List<ProxyConfiguration> getProxies() {
        final var proxies = new ArrayList<ProxyConfiguration>();
        if (httpProxy != null)
            proxies.add(httpProxy);
        if (httpsProxy != null)
            proxies.add(httpsProxy);
        return List.copyOf(proxies);
    }

    private static @Nullable NoProxyList noProxy(Map<String, String> env) {
        final var value = getenv(env, "no_proxy");
        if (value == null)
            return null;
        try {
            return NoProxyList.parse(List.of(value.split(",")));
        } catch (ConfigurationException e) {
            throw new ConfigurationException("The environment variable no_proxy is invalid. " + e.getMessage(), e);
        }
    }

    /**
     * Error messages name the variable but never its value, which may contain the proxy password.
     */
    private static @Nullable ProxyConfiguration proxyFromUrl(Map<String, String> env, String name) {
        final var value = getenv(env, name);
        if (value == null)
            return null;

        final URI uri;
        try {
            uri = new URI(value.contains("://") ? value : "http://" + value);
        } catch (URISyntaxException e) {
            throw new ConfigurationException("The environment variable %s is not a valid proxy URL.".formatted(name));
        }

        final var scheme = uri.getScheme().toLowerCase(ROOT);
        if (!scheme.equals("http") && !scheme.equals("https"))
            throw new ConfigurationException("The environment variable %s uses the scheme %s, but only http:// and https:// proxies are supported."
                    .formatted(name, scheme));
        if (uri.getHost() == null)
            throw new ConfigurationException("The environment variable %s does not contain a proxy host.".formatted(name));

        final var proxy = new ProxyConfiguration();
        proxy.setHost(removeBracketsIfPresent(uri.getHost()));
        proxy.setPort(uri.getPort() != -1 ? uri.getPort() : scheme.equals("https") ? 443 : 80);
        if (scheme.equals("https"))
            proxy.setSslParser(new SSLParser());
        setCredentials(proxy, uri.getRawUserInfo());
        return proxy;
    }

    private static void setCredentials(ProxyConfiguration proxy, @Nullable String rawUserInfo) {
        if (rawUserInfo == null)
            return;
        final var colon = rawUserInfo.indexOf(':');
        proxy.setAuthentication(true);
        proxy.setUsername(decode(colon == -1 ? rawUserInfo : rawUserInfo.substring(0, colon)));
        proxy.setPassword(colon == -1 ? "" : decode(rawUserInfo.substring(colon + 1)));
    }

    // URLDecoder decodes form data, where '+' is a space. In a URL's user info it is a literal '+'.
    private static String decode(String s) {
        return URLDecoder.decode(s.replace("+", "%2B"), UTF_8);
    }

    /**
     * The lowercase name wins, as with curl.
     */
    private static @Nullable String getenv(Map<String, String> env, String lowercaseName) {
        final var lower = env.get(lowercaseName);
        if (!isBlank(lower))
            return lower.trim();
        final var upper = env.get(lowercaseName.toUpperCase(ROOT));
        return isBlank(upper) ? null : upper.trim();
    }

    private static boolean isBlank(@Nullable String s) {
        return s == null || s.isBlank();
    }

    @Override
    public String toString() {
        return "http=%s, https=%s".formatted(describe(httpProxy), describe(httpsProxy));
    }

    private static String describe(@Nullable ProxyConfiguration proxy) {
        return proxy == null ? "direct" : proxy.getHost() + ":" + proxy.getPort();
    }
}
