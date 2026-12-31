/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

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

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.exchangestore.ExchangeStore;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.transport.http.AbstractHttpHandler;
import com.predic8.membrane.core.transport.http.IpPort;
import com.predic8.membrane.core.transport.ssl.SSLContext;
import com.predic8.membrane.core.transport.ssl.SSLContextCollection;
import com.predic8.membrane.core.transport.ssl.SSLProvider;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.URLUtil;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;


public class RuleManager {

    private static final Logger log = LoggerFactory.getLogger(RuleManager.class.getName());

    private Router router;

    // Copy-on-write: getMatchingRule() iterates on every request without a lock while proxies can be added or removed at runtime
    protected final List<Proxy> proxies = new CopyOnWriteArrayList<>();

    /**
     * The proxy that {@link #replaceRule(Proxy, Proxy)} replaces while it initializes the new one. Guarded by this.
     */
    private Proxy replacing;

    public enum RuleDefinitionSource {
        /**
         * rule defined in the spring context that created the router
         */
        SPRING,
        /**
         * rule defined by admin web interface or through custom code
         */
        MANUAL,
    }

    public boolean isAnyRuleWithPort(int port) {
        for (Proxy proxy : proxies) {
            if (proxy.getKey().getPort() == port) {
                return true;
            }
        }
        return false;
    }

    /**
     * Do not call directly. Router should call this method. Call Router.add() + Router.start() instead.
     * @param proxy
     * @throws IOException
     */
    public void addProxyAndOpenPortIfNew(SSLableProxy proxy) throws IOException {
        addProxyAndOpenPortIfNew(proxy, RuleDefinitionSource.MANUAL);
    }

    public synchronized void addProxyAndOpenPortIfNew(SSLableProxy proxy, RuleDefinitionSource source) throws IOException {
        checkIdIsUnique(proxy);
        if (skipDuplicate(proxy))
            return;

        router.getTransport().openPort(proxy);

        proxies.add(proxy);
    }

    /**
     * Initializes and adds a proxy while the router is running. The id is checked before init(), which may already
     * start a schedule or consumer, and the lock is held until the proxy is added, so that no other proxy can take
     * the id meanwhile.
     */
    public synchronized void initAndAddProxyAndOpenPortIfNew(SSLableProxy proxy) throws IOException {
        checkIdIsUnique(proxy);
        proxy.init(router);
        addProxyAndOpenPortIfNew(proxy);
    }

    /**
     * Called while the configuration is still being parsed, before {@link Proxy#init(Router)} ran.
     * The key of an API is not complete yet at that point - APIProxy only builds its final key,
     * including the test expression and the OpenAPI base paths, in init(). Duplicates therefore
     * cannot be recognized here, see {@link #warnAboutUnreachableProxies()}.
     */
    public synchronized void addProxy(Proxy proxy, RuleDefinitionSource source) {
        checkIdIsUnique(proxy);
        proxies.add(proxy);
    }

    /**
     * @throws ConfigurationException if another proxy already has the id of the given proxy
     */
    private void checkIdIsUnique(Proxy proxy) {
        checkIdIsUnique(proxy, null);
    }

    private void checkIdIsUnique(Proxy proxy, Proxy replaced) {
        if (proxy.getId() == null)
            return;
        for (Proxy other : proxies) {
            if (other != replaced && proxy.getId().equals(other.getId()))
                throw new ConfigurationException("The proxies %s and %s have the same id '%s'. Give each proxy an id of its own."
                        .formatted(describe(other), describe(proxy), proxy.getId()));
        }
    }

    /**
     * Checks an id that a proxy takes in its init(), like the id an API takes from its OpenAPI document. Configured
     * ids are checked when the proxy is added; this one is only known after the proxy was added. Ignores the proxy
     * itself and, while {@link #replaceRule(Proxy, Proxy)} initializes the new proxy, the one it replaces.
     *
     * @param origin where the id comes from, for the error message
     * @throws ConfigurationException if another proxy has the id
     */
    public synchronized void checkIdIsUnique(Proxy proxy, String id, String origin) {
        for (Proxy other : proxies) {
            if (other != proxy && other != replacing && id.equals(other.getId()))
                throw new ConfigurationException("%s takes the id '%s' from %s, but %s already has this id. Give each proxy an id of its own."
                        .formatted(describe(proxy), id, origin, describe(other)));
        }
    }

    /**
     * Name and port of a proxy, as the name alone does not tell proxies apart: it defaults to the id.
     */
    private static String describe(Proxy proxy) {
        final var port = proxy.getKey().getPort();
        return port == -1 ? "'%s'".formatted(proxy.getName()) : "'%s' (port %d)".formatted(proxy.getName(), port);
    }

    public synchronized void openPorts() throws IOException {
        HashMap<IpPort, SSLProvider> sslProviders = getSslProviders();

        for (Proxy proxy : proxies) {

            if (proxy instanceof NotPortOpeningProxy)
                continue;

            router.getTransport().openPort(proxy.getKey().getIp(), proxy.getKey().getPort(), sslProviders.get(getIpPort(proxy))
            );
        }
    }

    private static @NotNull IpPort getIpPort(Proxy proxy) throws UnknownHostException {
        return new IpPort(proxy.getKey().getIp(), proxy.getKey().getPort());
    }

    private @NotNull HashMap<IpPort, SSLProvider> getSslProviders() throws UnknownHostException {
        HashMap<IpPort, SSLProvider> p = new HashMap<>();
        for (Map.Entry<IpPort, SSLContextCollection.Builder> e : getSSLContexts().entrySet())
            p.put(e.getKey(), e.getValue().build());
        return p;
    }

    private @NotNull HashMap<IpPort, SSLContextCollection.Builder> getSSLContexts() throws UnknownHostException {
        HashMap<IpPort, SSLContextCollection.Builder> sslContextBuilders = new HashMap<>();
        for (Proxy proxy : proxies) {
            switch (proxy) {
                case SSLProxy sslp:
                    getOrCreateBuilder(sslp, sslContextBuilders)
                            .useCollection()
                            .add(sslp.getSslInboundContext());
                    break;
                case SSLableProxy sslap:
                    SSLContext sslContext = sslap.getSslInboundContext();
                    if (sslContext == null)
                        continue;
                    getOrCreateBuilder(sslap, sslContextBuilders).add(sslContext);
                    break;
                default: break;
            }
        }
        return sslContextBuilders;
    }

    private static SSLContextCollection.@NotNull Builder getOrCreateBuilder(Proxy proxy, HashMap<IpPort, SSLContextCollection.Builder> sslContexts) throws UnknownHostException {
        IpPort ipPort = getIpPort(proxy);
        SSLContextCollection.Builder builder = sslContexts.get(ipPort);
        if (builder == null) {
            builder = new SSLContextCollection.Builder();
            sslContexts.put(ipPort, builder);
        }
        return builder;
    }


    /**
     * An API added at runtime whose key is indistinguishable from one that is already registered
     * can never be reached, so it is dropped. Warn about it: silently ignoring it looks like a
     * lost API. Only safe for proxies that are already initialized, see {@link #addProxy(Proxy, RuleDefinitionSource)}.
     */
    private boolean skipDuplicate(Proxy proxy) {
        final var registered = getRule(proxy.getKey());
        if (registered == null)
            return false;
        // The key of the registered API, since equal keys can be written differently, e.g. "/a//b" and "/a/b"
        log.warn("Ignoring API '{}': API '{}' is already configured for {}. Give them different ports, hosts or paths.",
                proxy.getName(), registered.getName(), registered.getKey());
        return true;
    }

    /**
     * Warns about every API that cannot be reached because an earlier one has an indistinguishable
     * key. Call this after all proxies were initialized: only then are their keys complete. The
     * APIs are kept - dispatching picks the first match anyway, and dropping one silently changes
     * a working configuration.
     */
    public synchronized void warnAboutUnreachableProxies() {
        for (int i = 1; i < proxies.size(); i++) {
            Proxy proxy = proxies.get(i);
            for (Proxy earlier : proxies.subList(0, i)) {
                if (earlier.getKey().equals(proxy.getKey())) {
                    // The key of the earlier API, since equal keys can be written differently, e.g. "/a//b" and "/a/b"
                    log.warn("API '{}' can never be reached: API '{}' is already configured for {}. Give them different ports, hosts, paths ...",
                            proxy.getName(), earlier.getName(), earlier.getKey());
                    break;
                }
            }
        }
    }

    public boolean exists(RuleKey key) {
        return getRule(key) != null;
    }

    private Proxy getRule(RuleKey key) {
        for (Proxy r : proxies) {
            if (r.getKey().equals(key))
                return r;
        }
        return null;
    }

    public List<Proxy> getRules() {
        return proxies;
    }

    public void ruleChanged(Proxy proxy) {
        getExchangeStore().refreshExchangeStoreListeners();
    }

    public Proxy getMatchingRule(Exchange exc) {
        Request request = exc.getRequest();

        String hostHeader = request.getHeader().getHost();
        String method = request.getMethod();
        String uri = request.getUri(); // Already normalized (absolute-form, percent-encoding, dot-segments) by the RuleMatchingInterceptor
        String path = request.getRoutingPath();
        String version = request.getVersion();

        AbstractHttpHandler handler = exc.getHandler();
        int port = getPort(handler);
        String localIP = getLocalIP(handler);

        for (Proxy proxy : proxies) {
            RuleKey key = proxy.getKey();

            log.debug("Host from rule: {} Host from parameter rule key: {}", key.getHost(), hostHeader);

            if (!proxy.isActive())
                continue;
            if (!key.matchesVersion(version))
                continue;
            if (key.getIp() != null && !key.getIp().equals(localIP))
                continue;
            if (!key.matchesHostHeader(hostHeader))
                continue;
            // If there is a port, internal proxies must not match
            if (proxy instanceof NotPortOpeningProxy) {
                // Prevent matches before DispatchingInterceptor was called
                if (exc.getDestinations().isEmpty())
                    continue;
                String serviceName = URLUtil.getAuthority(exc.getDestinations().getFirst());
                if (!proxy.getName().equals(serviceName))
                    continue;
            }
            if (!(proxy instanceof InternalProxy) && key.getPort() != -1 && port != -1 && key.getPort() != port)
                continue;
            if (!key.getMethod().equals(method) && !key.isMethodWildcard())
                continue;
            // Match without path parameters (";...") and with merged slashes, since servlet containers and many web
            // servers map a request that way: "/api;x/admin" or "/api//admin" must not dodge an API for "/api/admin".
            // The URI stays unchanged for the backend.
            if (key.isUsePathPattern() && !key.matchesPath(path))
                continue;
            if (!key.complexMatch(exc))
                continue;

            if (log.isDebugEnabled())
                log.debug("Matching Rule {} found for RuleKey {} {} {} {} {}", proxy, hostHeader, method, uri, port, localIP);
            return proxy;
        }
        return findProxyRule(exc);
    }

    private static String getLocalIP(AbstractHttpHandler handler) {
        if (handler == null)
            return null;
        return handler.getLocalAddress().getHostAddress();
    }

    private static int getPort(AbstractHttpHandler handler) {
        if (handler == null)
            return -1;
        return handler.isMatchLocalPort() ? handler.getLocalPort() : -1;
    }

    private Proxy findProxyRule(Exchange exc) {
        final var handler = exc.getHandler();
        if (handler == null) {
            log.debug("No rule found for incoming request");
            return new NullProxy();
        }
        for (Proxy proxy : getRules()) {
            if (!(proxy instanceof ProxyRule) || !proxy.isActive())
                continue;

            if (proxy.getKey().getIp() != null && !proxy.getKey().getIp().equals(getLocalIP(handler)))
                continue;

            if (proxy.getKey().getPort() == -1 || handler.getLocalPort() == -1 || proxy.getKey().getPort() == handler.getLocalPort()) {
                log.debug("proxy rule found: {}", proxy);
                return proxy;
            }
        }
        log.debug("No rule found for incoming request");
        return new NullProxy();
    }

    public synchronized void removeRule(Proxy proxy) {
        getExchangeStore().removeAllExchanges(proxy);
        proxies.remove(proxy);
    }

    /**
     * Initializes the new proxy and puts it in the place of the given one. Does nothing if the given proxy is not
     * registered anymore, e.g. because it was removed or replaced while the caller prepared the new one.
     *
     * @return false if the given proxy is not registered
     */
    public synchronized boolean replaceRule(Proxy proxy, Proxy newProxy) {
        final int i = proxies.indexOf(proxy);
        if (i == -1)
            return false;

        checkIdIsUnique(newProxy, proxy);
        getExchangeStore().removeAllExchanges(proxy);

        replacing = proxy;
        try {
            newProxy.init(router);
        } finally {
            replacing = null;
        }
        proxies.set(i, newProxy);
        return true;
    }

    public synchronized void removeAllRules() {
        while (!proxies.isEmpty())
            removeRule(proxies.getFirst());
    }

    public void setRouter(Router router) {
        this.router = router;
    }

    private ExchangeStore getExchangeStore() {
        return router.getExchangeStore();
    }

    /**
     * Finds the proxy with the given id or, if there is none, the first proxy with the given name.
     * An id wins over a name, because ids are unique and names are not.
     */
    public <T extends Proxy> T getRuleByIdOrName(String idOrName, Class<T> type) {
        for (Proxy r : proxies) {
            if (idOrName.equals(r.getId())) return type.cast(r);
        }
        for (Proxy r : proxies) {
            if (idOrName.equals(r.getName())) return type.cast(r);
        }
        return null;
    }
}