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

import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.AbstractBody;
import com.predic8.membrane.core.http.EmptyBody;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.HeaderField;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Request;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptor;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.transport.http.HttpClient;
import com.predic8.membrane.core.transport.http.client.HttpClientConfiguration;
import com.predic8.membrane.core.util.URIFactory;
import org.apache.http.impl.auth.NTLMEngineException;
import org.apache.http.impl.auth.NTLMEngineTrampoline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.exceptions.ProblemDetails.badGateway;
import static com.predic8.membrane.core.exceptions.ProblemDetails.internal;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;

/**
 * @description Logs in to a backend that asks for NTLM and then repeats the request, so clients can call the backend
 * without supporting NTLM. The client sends the credentials in header fields.
 * <p>
 * To repeat a request with a body, Membrane needs a copy of the body. With <code>retries: 0</code> it does not keep one,
 * so such a request is answered with a <code>502</code> if the backend asks for NTLM, unless another plugin has read the
 * body before.
 * </p>
 * <p>
 * Membrane logs in for each request separately, so each request needs the credentials.
 * </p>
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

        // Preserve the virtual host sent to the backend independently of the connection destination.
        final var config = new HttpClientConfiguration();
        config.setAdjustHostHeader(false);
        // A retry could replace the bound connection before the handshake can close it on failure.
        config.getRetryHandler().setRetries(0);
        httpClient = router.getHttpClientFactory().createClient(config);
    }

    @Override
    public Outcome handleResponse(Exchange exc) {
        // Only a 401 says that the request was not executed (RFC 9110, section 15.5.2), so that it can be repeated.
        if (exc.getResponse().getStatusCode() != 401)
            return CONTINUE;

        if (exc.getResponseDestination() == null || exc.getResponse().getHeader().getWwwAuthenticate() == null)
            return CONTINUE;

        List<HeaderField> wwwAuthenticate = exc.getResponse().getHeader().getValues(new HeaderName(WWW_AUTHENTICATE));
        if(wwwAuthenticate.stream().noneMatch(h -> h.getValue().equalsIgnoreCase("ntlm")))
            return CONTINUE;

        prepareStreamByEmptyingIt(exc);

        String user = getNTLMRetriever().fetchUsername(exc);
        String pass = getNTLMRetriever().fetchPassword(exc);

        if(user == null || pass == null){
            exc.setResponse(Response.unauthorized().header(WWW_AUTHENTICATE,"Realm=ntlm").build());
            return RETURN;
        }

        if (exc.getRequest().getBody().wasStreamed()) {
            badGateway(router.getConfiguration().isProduction(), getDisplayName())
                    .addSubSee("body-streamed")
                    .detail("The backend asked for NTLM authentication and did not execute the request. It cannot be repeated, because its body was streamed without keeping a copy. Set retries to 1 or more.")
                    .stacktrace(false)
                    .buildAndSetResponse(exc);
            return ABORT;
        }

        String domain = getNTLMRetriever().fetchDomain(exc) != null ? getNTLMRetriever().fetchDomain(exc) : null;
        String workstation = getNTLMRetriever().fetchWorkstation(exc) != null ? getNTLMRetriever().fetchWorkstation(exc) : null;

        Exchange authenticationResult;
        try {
            authenticationResult = authenticate(exc, user, pass, domain, workstation);
        } catch (Exception e) {
            internal(router.getConfiguration().isProduction(),getDisplayName())
                    .detail("Could not authenticate!")
                    .internal("domain", domain)
                    .internal("workstation", workstation)
                    .exception(e)
                    .buildAndSetResponse(exc);
            return ABORT;
        }

        exc.setResponse(authenticationResult.getResponse());
        exc.setTargetConnection(authenticationResult.getTargetConnection());
        return CONTINUE;
    }

    /**
     * NTLM authenticates a connection, not a request: the authenticate message is sent on the connection that carried
     * the negotiate message. That need not be the connection the challenge came on, which may be gone already: a
     * response without a body, e.g. to a HEAD request, released it when it arrived. The negotiate message gets a
     * connection from the client, which its <code>Authorization</code> field binds to it, see
     * {@link Request#isBindTargetConnectionToIncoming()}.
     * <p>
     * Only a connection that is bound to the client connection outlives reading the challenge: a client that logs in
     * itself used it before. The negotiate message is sent on that connection, which would otherwise stay open without
     * being used.
     */
    private Exchange authenticate(Exchange exc, String user, String pass, String domain, String workstation) throws Exception {
        var handshake = createT1MessageRequest(exc);
        exc.setTargetConnection(null);
        try {
            httpClient.call(handshake);
            prepareStreamByEmptyingIt(handshake);
            // Reading the challenge can release the connection. A new one cannot answer that challenge.
            if (handshake.getTargetConnection() == null)
                throw new IOException("Backend closed the connection during the NTLM handshake.");
            handshake = createT3MessageRequest(exc, user, pass, domain, workstation, handshake);
            // The login belongs to this request. The next one on the client connection has its own credentials.
            handshake.getTargetConnection().closeAfterResponse();
            httpClient.call(handshake);
            return handshake;
        } catch (Exception e) {
            // Only the current handshake exchange owns the connection until authentication returns.
            handshake.closeTargetConnection();
            throw e;
        }
    }

    private Exchange createT3MessageRequest(Exchange exc, String user, String pass, String domain, String workstation, Exchange resT1) throws URISyntaxException, NTLMEngineException {
        final var header = new Header(exc.getRequest().getHeader());
        header.setValue(AUTHORIZATION, "NTLM " + NTLMEngineTrampoline.getResponseFor(getT2Payload(resT1), user, pass, workstation, domain));
        final var reqT3 = createHandshakeRequest(exc, header, exc.getRequest().getBody());
        reqT3.setTargetConnection(resT1.getTargetConnection());
        resT1.setTargetConnection(null);
        return reqT3;
    }

    private Exchange createT1MessageRequest(Exchange exc) throws URISyntaxException, NTLMEngineException {
        final var header = new Header();
        header.add(AUTHORIZATION, "NTLM " + NTLMEngineTrampoline.getResponseFor(null,null,null,null,null));
        header.setContentLength(0);
        final var host = exc.getRequest().getHeader().getHost();
        if (host != null)
            header.setHost(host);
        final var reqT1 = createHandshakeRequest(exc, header, new EmptyBody());
        reqT1.setTargetConnection(exc.getTargetConnection());
        return reqT1;
    }

    /**
     * A request of the handshake connects with the TLS settings of the original request and has its method. The
     * authenticate message is sent with the original request, which the backend executes then. The negotiate message has
     * no body: the backend asked for NTLM, so it does not execute that request.
     */
    private static Exchange createHandshakeRequest(Exchange exc, Header header, AbstractBody body) throws URISyntaxException {
        final var handshake = new Request.Builder()
                .method(exc.getRequest().getMethod())
                .url(new URIFactory(), exc.getResponseDestination())
                .header(header)
                .buildExchange();
        handshake.getRequest().setBody(body);
        handshake.setProperty(Exchange.SSL_CONTEXT, exc.getProperty(Exchange.SSL_CONTEXT));
        handshake.setProperty(Exchange.SNI_SERVER_NAME, exc.getProperty(Exchange.SNI_SERVER_NAME));
        return handshake;
    }

    private String getT2Payload(Exchange resT1) {
        return resT1.getResponse().getHeader().getWwwAuthenticate().split(Pattern.quote(" "))[1];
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
