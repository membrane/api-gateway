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

package com.predic8.membrane.core.interceptor.oauth2.tokenvalidation;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.transport.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.*;

import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.interceptor.Interceptor.Flow.Set.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;

/**
 * @description Validates the <code>Authorization</code> header of each request by sending it on a
 * GET to an external validation endpoint; the request continues only if that endpoint responds with
 * HTTP 200, otherwise it is rejected with 400 Bad Request.
 * <p>See <a href="https://github.com/membrane/api-gateway/blob/master/distribution/tutorials/oauth2/10-OAuth2-Basics.yaml">tutorials/oauth2/10-OAuth2-Basics.yaml</a>.</p>
 * @topic 3. Security and Validation
 * @yaml
 * <pre><code>
 * api:
 *   port: 2000
 *   flow:
 *     - tokenValidator:
 *         endpoint: http://localhost:7007/oauth2/userinfo
 * </code></pre>
 */
@MCElement(name="tokenValidator")
public class OAuth2TokenValidatorInterceptor extends AbstractInterceptor {

    private static final Logger log = LoggerFactory.getLogger(OAuth2TokenValidatorInterceptor.class);

    private String endpoint;

    private HttpClient client;

    @Override
    public void init() {
        super.init();
        setAppliedFlow(REQUEST_FLOW);
        name = "oauth2 token validator";
        client = router.getHttpClientFactory().createClient(null);
    }

    @Override
    public String getShortDescription() {
        return "The token validator grants access to resources with valid access tokens. <br/>" +
                "Endpoint: " + endpoint;
    }

    @Override
    public Outcome handleRequest(Exchange exc) {
        synchronized (client){
            try {
                if(callExchangeAndCheckFor200(buildAccessTokenValidationExchange(exc)))
                    return CONTINUE;
            } catch (Exception e) {
                internal(router.getConfiguration().isProduction(),getDisplayName())
                        .exception(e)
                        .buildAndSetResponse(exc);
                return ABORT;
            }
        }
        setResponseToBadRequest(exc);
        return RETURN;
    }

    private boolean callExchangeAndCheckFor200(Exchange e) throws Exception {
        client.call(e);
        return e.getResponse().getStatusCode() == 200;
    }

    private void setResponseToBadRequest(Exchange exc) {
        log.info("Access token not accepted: validation endpoint {} did not return 200.", endpoint);
        exc.setResponse(Response.badRequest().build());
    }

    private Exchange buildAccessTokenValidationExchange(Exchange exc) throws URISyntaxException {
        return new Request.Builder().get(endpoint).header(Header.AUTHORIZATION, getAuthorizationHeaderValue(exc)).buildExchange();
    }

    private String getAuthorizationHeaderValue(Exchange exc) {
        return exc.getRequest().getHeader().getFirstValue(Header.AUTHORIZATION);
    }

    public String getEndpoint() {
        return endpoint;
    }

    /**
     *
     * @description the endpoint that validates the access token
     */
    @Required
    @MCAttribute
    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }
}
