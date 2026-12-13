/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.shadowing;

import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.proxies.Target;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.URIFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static java.util.concurrent.Executors.newCachedThreadPool;

/**
 * @description Clones incoming requests and sends them asynchronously to one or more shadow targets (main exchange continues unchanged).
 * @topic 1. Proxies and Flow
 * @yaml
 * <pre><code>
 *  shadowing:
 *    targets:
 *      - host: shadow.example.com
 *        port: 8080
 * </code></pre>
 */
@MCElement(name="shadowing")
public class ShadowingInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(ShadowingInterceptor.class);

    private List<Target> targets = new ArrayList<>();

    private final ExecutorService executor = newCachedThreadPool();

    /**
     * Optional per-element config; the router's global config applies if null.
     */
    private HttpClientConfiguration httpClientConfig;

    /**
     * Created from the router's httpClientConfig; written in init(), read-only afterwards.
     */
    private HttpClient client;

    @Override
    public void init() {
        super.init();
        client = router.getHttpClientFactory().createClient(httpClientConfig != null ? httpClientConfig : router.getHttpClientConfig());
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        // Copy the request headers to ensure we maintain original request details for use in the cloned requests.
        Header copiedHeader = new Header(exc.getRequest().getHeader());
        exc.getRequest().getBody().addObserver(new MessageObserver() {
            @Override
            public void bodyRequested(AbstractBody body) {}
            @Override
            public void bodyChunk(Chunk chunk) {}
            @Override
            public void bodyChunk(byte[] buffer, int offset, int length) {}

            @Override
            public void bodyComplete(AbstractBody completeBody) {
                cloneRequestAndSend(completeBody, exc, copiedHeader);
            }

            @Override
            public void bodyFailed(ReadingBodyException e) {
                // the body is incomplete: shadowing it would send a truncated request to the targets
                log.debug("Not shadowing the request: reading its body failed.", e);
            }
        });
        return CONTINUE;
    }

    @Override
    public String getShortDescription() {
        return "Sends requests to shadow hosts (processed in the background).";
    }

    public void cloneRequestAndSend(AbstractBody completeBody, Exchange mainExchange, Header copiedHeader) {
         for (Target shadowTarget : targets) {
                Exchange newExchange;
                try {
                    newExchange = buildExchange(completeBody, mainExchange, shadowTarget, copiedHeader);
                } catch (Exception e) {
                    log.error("Error creating request for target {}", shadowTarget, e);
                    continue;
                }

                executor.submit(() -> {
                    try {
                        Exchange res = performCall(newExchange);
                        if (res.getResponse().getStatusCode() >= 500)
                            log.info("{} returned StatusCode {}", res.getDestinations().getFirst(), res.getResponse().getStatusCode());
                    } catch (Exception e) {
                        log.error("Error performing call for target {}", shadowTarget, e);
                    }
                });
            }
    }

    static Exchange buildExchange(AbstractBody completeBody, Exchange mainExchange, Target shadowTarget, Header copiedHeader) throws URISyntaxException, IOException {
        // Build the new Exchange object with the same body, method, and header but targeted at the shadow host.
        return new Request.Builder()
                .body(completeBody.getContent())
                .header(copiedHeader)
                .method(mainExchange.getRequest().getMethod())
                .url(
                    new URIFactory(),
                    getDestFromTarget(
                        shadowTarget,
                        mainExchange.getOriginalRequestUri()
                    )
                )
                .buildExchange();
    }


    static String getDestFromTarget(Target t, String path) {
        return (t.getUrl() != null) ? t.getUrl() : buildTargetUrl(t, path);
    }

    @SuppressWarnings("HttpUrlsUsage")
    private static String buildTargetUrl(Target t, String path) {
        return ((t.getSslParser() != null) ? "https://" : "http://") +
                t.getHost() +
                ":" +
                t.getPort() +
                (path != null ? path : "");
    }

    Exchange performCall(Exchange exchange) {
        try {
            client.call(exchange);
            return exchange;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * @description Shadow hosts each incoming request is additionally cloned and sent to in the background,
     * once its body has been read completely. A request whose body could not be read is not shadowed.
     * Responses from the shadow hosts are not returned to the client. A 5xx response is only logged.
     */
    @MCChildElement(order = 1)
    public void setTargets(List<Target> targets) {
        this.targets = targets;
    }

    public List<Target> getTargets() {
        return targets;
    }

    public HttpClientConfiguration getHttpClientConfig() {
        return httpClientConfig;
    }

    /**
     * @description Connection pooling, timeout, retry, and proxy settings for outgoing HTTP connections made by
     * this element. When omitted, the router's global <code>httpClientConfig</code> applies.
     */
    @MCChildElement(order = 2)
    public void setHttpClientConfig(HttpClientConfiguration httpClientConfig) {
        this.httpClientConfig = httpClientConfig;
    }
}
