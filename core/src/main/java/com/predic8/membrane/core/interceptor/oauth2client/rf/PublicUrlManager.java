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
package com.predic8.membrane.core.interceptor.oauth2client.rf;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.interceptor.oauth2.*;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.util.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

@MCElement(name = "publicURL", collapsed = true)
public class PublicUrlManager {

    private final List<String> publicURLs = new ArrayList<>();

    /**
     * The registration that is running, or null. Other logins wait for it and share its result.
     */
    private final AtomicReference<CompletableFuture<Void>> runningRegistration = new AtomicReference<>();

    /**
     * Stays set when "retryInit" initializes this again, so that no second client is left at the authorization server.
     */
    private volatile boolean registered;

    private AuthorizationService auth;
    private String callbackPath;

    public void init(AuthorizationService auth, String callbackPath) {
        this.auth = auth;
        this.callbackPath = callbackPath;
        publicURLs.replaceAll(this::normalizePublicURL);

        if (auth.needsDynamicRegistration() && publicURLs.isEmpty())
            throw new ConfigurationException("""
                    oauth2Resource2 needs a publicURL when the client is registered dynamically (registration).
                    Set it to the URL under which users reach the API, e.g. publicURL: https://api.example.com""");
    }

    /**
     * Registers the client at the authorization server before the first login. This can't be done in init(): the
     * registration endpoint may be routed through this router, whose ports are not open at that time. A failed
     * registration is repeated by the next login, but not by those that were waiting for it.
     * Registers only the configured URLs, never one computed from a request.
     */
    public void registerClientIfNeeded() throws Exception {
        if (registered || !auth.needsDynamicRegistration())
            return;
        final var own = new CompletableFuture<Void>();
        final var running = runningRegistration.compareAndExchange(null, own);
        if (running != null) {
            waitFor(running);
            return;
        }
        try {
            // Another login can have finished the registration since the check above
            if (!registered) {
                auth.dynamicRegistration(publicURLs.stream().map(url -> url + callbackPath).toList());
                registered = true;
            }
            own.complete(null);
        } catch (Throwable t) {
            own.completeExceptionally(t);
            throw t;
        } finally {
            runningRegistration.set(null);
        }
    }

    private static void waitFor(CompletableFuture<Void> registration) throws InterruptedException {
        try {
            registration.get();
        } catch (ExecutionException e) {
            throw new RuntimeException("The registration of the client at the authorization server failed.", e.getCause());
        }
    }

    public String getPublicURL() {
        return String.join(" ", publicURLs);
    }

    /**
     * @description The URL under which users reach the API, including its base path, if it has one. The OAuth2
     * callback URL is built from it. Separate several URLs by spaces: A request whose own URL is not among them uses
     * the first one. Required if the client is registered dynamically at the authorization server.
     * @default computed from the request
     * @example https://api.example.com
     */
    @MCAttribute
    public void setPublicURL(String publicURL) {
        publicURLs.clear();
        Stream.of(publicURL.split("\\s+")).filter(url -> !url.isEmpty()).forEach(publicURLs::add);
    }

    public String normalizePublicURL(String url) {
        if (!url.endsWith("/"))
            url += "/";
        return url;
    }

    /**
     * @return the public URL the request was sent to, or the first configured one if it is not among the configured ones
     */
    public String getPublicURL(Exchange exc) {
        final var publicURL = extractPublicURLFromExchange(exc);
        if (publicURLs.isEmpty() || publicURLs.contains(publicURL))
            return publicURL;
        return publicURLs.getFirst();
    }

    private String extractPublicURLFromExchange(Exchange exc) {
        String publicURL = OAuth2Util.getPublicURL(exc);

        RuleKey key = exc.getProxy().getKey();
        if (!key.isPathRegExp() && key.getPath() != null) publicURL += key.getPath();
        publicURL = normalizePublicURL(publicURL);
        return publicURL;
    }

}
