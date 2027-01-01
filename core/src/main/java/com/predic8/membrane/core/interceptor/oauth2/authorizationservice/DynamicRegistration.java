/*
 * Copyright 2016 predic8 GmbH, www.predic8.com
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *    http://www.apache.org/licenses/LICENSE-2.0
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.predic8.membrane.core.interceptor.oauth2.authorizationservice;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.config.security.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.interceptor.oauth2.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.transport.http.*;
import com.predic8.membrane.core.transport.http.client.*;
import com.predic8.membrane.core.transport.ssl.*;
import com.predic8.membrane.core.util.*;

import java.io.*;
import java.util.*;

import static com.predic8.membrane.core.exchange.Exchange.SSL_CONTEXT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.util.BeanDefinitionBasePathUtil.resolveBaseLocation;

@MCElement(name = "registration")
public class DynamicRegistration {

    /**
     * Logins wait for the registration, so it must not wait forever for an authorization server that does not answer.
     */
    private static final int DEFAULT_READ_TIMEOUT = 30_000;

    private List<Interceptor> interceptors = new ArrayList<>();
    private SSLParser sslParser;
    private SSLContext sslContext;
    private HttpClient client;
    private HttpClientConfiguration httpClientConfiguration;
    private Router router;

    public void init(Router router) {
        this.router = router;
        if (sslParser != null)
            sslContext = new StaticSSLContext(sslParser, router.getResolverMap(), resolveBaseLocation(this, router));
        for (Interceptor i : interceptors)
            i.init(router);
        client = router.getHttpClientFactory().createClient(getClientConfigurationWithReadTimeout());
    }

    private HttpClientConfiguration getClientConfigurationWithReadTimeout() {
        if (httpClientConfiguration == null)
            return new HttpClientConfiguration().withReadTimeout(DEFAULT_READ_TIMEOUT);
        if (httpClientConfiguration.getConnection().getSoTimeout() != 0)
            return httpClientConfiguration;
        // The configuration can be shared with other elements, so it is not changed
        final var copy = httpClientConfiguration.withReadTimeout(DEFAULT_READ_TIMEOUT);
        // The factory finds the location of the file only for the configured object
        if (copy.getBaseLocation() == null)
            copy.setBaseLocation(resolveBaseLocation(httpClientConfiguration, router));
        return copy;
    }

    public InputStream retrieveOpenIDConfiguration(String uri) throws Exception {
        return doRequest(new Request.Builder().get(uri).buildExchange()).getBodyAsStream();
    }

    public Client registerWithCallbackAt(List<String> callbackUris, String registrationEndpoint) throws Exception {
        Exchange exc = new Request.Builder()
                .post(registrationEndpoint)
                .header(Header.CONTENT_TYPE, MimeType.APPLICATION_JSON_UTF8)
                .body(getRegistrationBody(callbackUris))
                .buildExchange();

        HashMap<String, String> json = Util.parseSimpleJSONResponse(doRequest(exc));

        if (!json.containsKey("client_id") || !json.containsKey("client_secret"))
            throw new RuntimeException("Registration endpoint didn't return clientId/clientSecret");

        return new Client(json.get("client_id"), json.get("client_secret"), "", json.get("grant_types"));
    }

    private Response doRequest(Exchange exc) throws Exception {
        if (sslContext != null)
            exc.setProperty(SSL_CONTEXT, sslContext);

        if (router.getFlowController().invokeRequestHandlers(exc, interceptors) != CONTINUE)
            throw new RuntimeException("Registration interceptorchain (request) had a problem");

        if (sslContext != null)
            AuthorizationService.rejectCallWithoutTls(exc); // After the flow, which can change the destination

        client.call(exc);

        if (router.getFlowController().invokeResponseHandlers(exc, interceptors) != CONTINUE) {
            discardBody(exc.getResponse());
            throw new RuntimeException("Registration interceptorchain (response) had a problem");
        }

        Response response = exc.getResponse();
        if (response.getStatusCode() < 200 || response.getStatusCode() > 201) {
            discardBody(response);
            throw new RuntimeException("Registration endpoint didn't return successful: " + response.getStatusMessage());
        }
        return response;
    }

    /**
     * Reads the body nobody else will read, so that the connection is released back into the pool.
     */
    private static void discardBody(Response response) {
        if (response != null)
            response.discardBody();
    }

    private String getRegistrationBody(List<String> callbackUris) throws IOException {
        try (var bufferedJsonGenerator = new BufferedJsonGenerator()) {
            var jg = bufferedJsonGenerator.getJsonGenerator();
            jg.writeStartObject();
            jg.writeArrayFieldStart("redirect_uris");
            for (String callbackUri : callbackUris)
                jg.writeString(callbackUri);
            jg.writeEndArray();
            jg.writeEndObject();
            return bufferedJsonGenerator.getJson();
        }
    }

    public SSLParser getSslParser() {
        return sslParser;
    }

    @MCChildElement(order = 10, allowForeign = true)
    public void setSslParser(SSLParser sslParser) {
        this.sslParser = sslParser;
    }

    public List<Interceptor> getFlow() {
        return interceptors;
    }

    /**
     * @description Plugins applied to the requests to the OpenID discovery and the registration endpoint. They run
     * around the HTTP call, which always produces the response. A plugin may change or replace the response, but must
     * not remove it.
     */
    @MCChildElement(order = 20)
    public void setFlow(List<Interceptor> flow) {
        this.interceptors = flow;
    }

    public HttpClientConfiguration getHttpClientConfiguration() {
        return httpClientConfiguration;
    }

    /**
     * @description HTTP client settings for the requests to the OpenID discovery and the registration endpoint.
     * Without a <code>soTimeout</code>, the read timeout is 30 seconds.
     */
    @MCChildElement(order = 30)
    public void setHttpClientConfiguration(HttpClientConfiguration httpClientConfiguration) {
        this.httpClientConfiguration = httpClientConfiguration;
    }

}
