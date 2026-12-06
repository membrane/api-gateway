/* Copyright 2019 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.ntlm;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.*;
import com.predic8.membrane.core.transport.http.*;
import org.apache.http.impl.auth.*;
import org.slf4j.*;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;

import static com.predic8.membrane.core.exceptions.ProblemDetails.*;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;

/**
 * @description Performs NTLM authentication when the upstream responds with WWW-Authenticate: NTLM by replaying the request with NTLM headers.
 * @topic 3. Security and Validation
 * @yaml
 * <pre><code>
 *  ntlm:
 *    user: X-NTLM-User
 *    pass: X-NTLM-Pass
 *    domain: X-NTLM-Domain
 *    workstation: X-NTLM-Workstation
 * </code></pre>
 */
@MCElement(name = "ntlm")
public class NtlmInterceptor extends AbstractInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(NtlmInterceptor.class);

    NTLMRetriever NTLMRetriever;
    String userHeaderName;
    String passwordHeaderName;
    String domainHeaderName;
    String workstationHeaderName;
    private HttpClient httpClient;

    //temporary not configurable


    public NtlmInterceptor() {
        name = "ntlm authentication";
    }

    @Override
    public String getShortDescription() {
        return "Secures APIs through NTLM.";
    }

    @Override
    public void init() {
        super.init();
        if(NTLMRetriever == null)
            NTLMRetriever = new HeaderNTLMRetriever(userHeaderName,passwordHeaderName, domainHeaderName,workstationHeaderName);

        httpClient = router.getHttpClientFactory().createClient(null);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        if(exc.getResponse().getHeader().getWwwAuthenticate() == null)
            return CONTINUE;

        List<HeaderField> wwwAuthenticate = exc.getResponse().getHeader().getValues(new HeaderName(WWW_AUTHENTICATE));
        if(wwwAuthenticate.stream().noneMatch(h -> h.getValue().equalsIgnoreCase("ntlm")))
            return CONTINUE;

        // A response without a body, e.g. to a HEAD request, released its backend connection when it arrived
        final var stableConnection = exc.getTargetConnection();
        if (stableConnection == null) {
            LOG.debug("No backend connection left for the NTLM handshake, passing the challenge on.");
            return CONTINUE;
        }
        final var originalRequestUrl = buildRequestUrl(exc);

        prepareStreamByEmptyingIt(exc);

        String user = getNTLMRetriever().fetchUsername(exc);
        String pass = getNTLMRetriever().fetchPassword(exc);

        if(user == null || pass == null){
            exc.setResponse(Response.unauthorized().header(WWW_AUTHENTICATE,"Realm=ntlm").build());
            return RETURN;
        }

        String domain = getNTLMRetriever().fetchDomain(exc) != null ? getNTLMRetriever().fetchDomain(exc) : null;
        String workstation = getNTLMRetriever().fetchWorkstation(exc) != null ? getNTLMRetriever().fetchWorkstation(exc) : null;

        Exchange authenticationResult;
        try {
            authenticationResult = authenticate(stableConnection, originalRequestUrl, user, pass, domain, workstation);
        } catch (Exception e) {
            internal(router.getConfiguration().isProduction(),getDisplayName())
                    .detail("Could not authenticate!")
                    .internal("domain", domain)
                    .internal("workstation", workstation)
                    .internal("originalRequestUrl", originalRequestUrl)
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }

        exc.setResponse(authenticationResult.getResponse());
        exc.setTargetConnection(stableConnection);
        return CONTINUE;
    }

    private Exchange authenticate(Connection stableConnection, String originalRequestUrl, String user, String pass, String domain, String workstation) throws Exception {
        var resT1 = createT1MessageRequest(stableConnection, originalRequestUrl);
        httpClient.call(resT1);
        prepareStreamByEmptyingIt(resT1);

        var t3MessageRequest = createT3MessageRequest(stableConnection, originalRequestUrl, user, pass, domain, workstation, resT1);
        httpClient.call(t3MessageRequest);
        return t3MessageRequest;
    }

    private Exchange createT3MessageRequest(Connection stableConnection, String originalRequestUrl, String user, String pass, String domain, String workstation, Exchange resT1) throws URISyntaxException, NTLMEngineException {
        Exchange reqT3 = new Request.Builder().get(originalRequestUrl).header("Authorization", "NTLM " + NTLMEngineTrampoline.getResponseFor(getT2Payload(resT1), user, pass, workstation, domain)).buildExchange();
        reqT3.getRequest().getHeader().add("Connection","keep-alive");
        reqT3.setTargetConnection(stableConnection);

        return reqT3;
    }

    private Exchange createT1MessageRequest(Connection stableConnection, String originalRequestUrl) throws URISyntaxException, NTLMEngineException {
        Exchange reqT1 = new Request.Builder().get(originalRequestUrl).header("Authorization", "NTLM " + NTLMEngineTrampoline.getResponseFor(null,null,null,null,null)).buildExchange();
        reqT1.getRequest().getHeader().add("Connection","keep-alive");
        reqT1.setTargetConnection(stableConnection);
        return reqT1;
    }

    private String getT2Payload(Exchange resT1) {
        return resT1.getResponse().getHeader().getWwwAuthenticate().split(Pattern.quote(" "))[1];
    }

    private String buildRequestUrl(Exchange exc) {
        return (exc.getTargetConnection().getSslProvider() != null ? "https" : "http") + "://" + exc.getRequest().getHeader().getHost() + exc.getOriginalRelativeURI();
    }

    private void prepareStreamByEmptyingIt(Exchange exc) {
        exc.getResponse().getBody().getContent();
    }

    @MCChildElement(order = 1)
    public void setNTLMRetriever(NTLMRetriever NTLMRetriever) {
        this.NTLMRetriever = NTLMRetriever;
    }

    public NTLMRetriever getNTLMRetriever() {
        return NTLMRetriever;
    }

    @SuppressWarnings("unused")
    public String getUserHeaderName() {
        return userHeaderName;
    }

    @MCAttribute(attributeName = "user")
    public void setUserHeaderName(String userHeaderName) {
        this.userHeaderName = userHeaderName;
    }

    @SuppressWarnings("unused")
    public String getPasswordHeaderName() {
        return passwordHeaderName;
    }

    @MCAttribute(attributeName = "pass")
    public void setPasswordHeaderName(String passwordHeaderName) {
        this.passwordHeaderName = passwordHeaderName;
    }

    @SuppressWarnings("unused")
    public String getDomainHeaderName() {
        return domainHeaderName;
    }

    @MCAttribute(attributeName = "domain")
    public void setDomainHeaderName(String domainHeaderName) {
        this.domainHeaderName = domainHeaderName;
    }

    @SuppressWarnings("unused")
    public String getWorkstationHeaderName() {
        return workstationHeaderName;
    }

    @MCAttribute(attributeName = "workstation")
    public void setWorkstationHeaderName(String workstationHeaderName) {
        this.workstationHeaderName = workstationHeaderName;
    }
}
