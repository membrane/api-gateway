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

package com.predic8.membrane.core.interceptor.oauth2.request;

import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.authentication.session.SessionManager;
import com.predic8.membrane.core.interceptor.oauth2.Client;
import com.predic8.membrane.core.interceptor.oauth2.OAuth2AuthorizationServerInterceptor;
import com.predic8.membrane.core.interceptor.oauth2.ParamNames;
import com.predic8.membrane.core.util.URLParamUtil;

import java.util.AbstractMap;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.predic8.membrane.core.util.URLParamUtil.DuplicateKeyOrInvalidFormStrategy.ERROR;

public abstract class ParameterizedRequest {

    protected final Exchange exc;
    protected final OAuth2AuthorizationServerInterceptor authServer;
    protected Map<String,String> params;

    private static final Set<String> AUTHORIZATION_PARAMS = Set.of(ParamNames.CLIENT_ID, ParamNames.REDIRECT_URI,
            ParamNames.RESPONSE_TYPE, ParamNames.SCOPE, ParamNames.SCOPE_INVALID, ParamNames.STATE, ParamNames.CLAIMS);

    protected abstract Response checkForMissingParameters() throws Exception;
    protected abstract Response processWithParameters() throws Exception;
    protected abstract Response getResponse() throws Exception;

    public Response validateRequest() throws Exception {
        Response resp;
        resp = checkForMissingParameters();
        if(resp.getClass() != NoResponse.class)
            return resp;
        resp = processWithParameters();
        if(resp.getClass() != NoResponse.class)
            return resp;
        return getResponse();
    }


    public ParameterizedRequest(OAuth2AuthorizationServerInterceptor authServer, Exchange exc) throws Exception {
        this.authServer = authServer;
        this.exc = exc;
        this.params = getValidParams(exc);
    }

    private Map<String, String> getValidParams(Exchange exc) throws Exception {
        Map<String, String> params = URLParamUtil.getParams(authServer.getRouter().getConfiguration().getUriFactory(), exc, ERROR);
        params.putAll(parseAuthentication(exc));
        removeEmptyParams(params);
        return params;
    }

    private Map<String, String> parseAuthentication(Exchange exc) {
        try {
            String authHeader = exc.getRequest().getHeader().getAuthorization();
            String[] creds = new String(Base64.getDecoder().decode(authHeader.split("Basic ")[1])).split(":");
            return Stream.of(new AbstractMap.SimpleEntry(ParamNames.CLIENT_ID, creds[0]), new AbstractMap.SimpleEntry<>(ParamNames.CLIENT_SECRET, creds[1]))
                    .collect(Collectors.toMap(e -> e.getKey().toString(), e -> e.getValue().toString()));
        }catch (Exception e){
            // ignored, as requests without authorization header are expected
            return new HashMap<>();
        }
    }

    protected void removeEmptyParams(Map<String, String> params) {
        params.entrySet().removeIf(e -> e.getValue().isEmpty());
    }

    protected Response createParameterizedFormUrlencodedRedirect(Exchange exc, String state, String url, String error) {
        url = url + "?error=" + error;
        if (state != null)
            url += "&state=" + state;
        return Response
                .redirect(url,302)
                .header(Header.CONTENT_TYPE, "application/x-www-form-urlencoded")
                .bodyEmpty()
                .dontCache()
                .build();
    }

    protected Response buildWwwAuthenticateErrorResponse(Response.ResponseBuilder builder, String errorValue) {
        return builder.bodyEmpty().header(Header.WWW_AUTHENTICATE, authServer.getTokenGenerator().getTokenType() + " error=\""+errorValue+"\"").build();
    }

    /**
     * Copies only the authorization request parameters the flows read later. Other session attributes, like the
     * user's consent or claims, must not come from the client.
     */
    protected void addParams(SessionManager.Session session, Map<String,String> params){
        Map<String, String> userAttributes = session.getUserAttributes();
        synchronized (userAttributes) {
            for (String name : AUTHORIZATION_PARAMS)
                if (params.containsKey(name))
                    userAttributes.put(name, params.get(name));
        }
    }

    protected Map<String, String> verifyUserThroughParams(){
        if (authServer.getUserDataProvider() == null)
            return null;
        try {
            return authServer.getUserDataProvider().verify(params);
        }catch (Exception ignored){
            return null;
        }
    }

    /**
     * Creates the session behind the tokens of a user whose credentials the client sent to the token endpoint. No
     * cookie is set, as the user didn't log in with a browser. Besides the attributes from the user data provider, only
     * the parameters read later are stored, so the request's other parameters cannot pose as user attributes.
     */
    protected SessionManager.Session createSessionForAuthorizedUser(Map<String, String> userAttributes) {
        final var session = authServer.getSessionManager().createSessionWithoutCookie();
        final var attributes = new HashMap<String, String>();
        attributes.put(ParamNames.CLIENT_ID, getClientId());
        if (getScope() != null)
            attributes.put(ParamNames.SCOPE, getScope());
        if (getClaims() != null)
            attributes.put(ParamNames.CLAIMS, getClaims());
        attributes.putAll(userAttributes);
        synchronized(session) {
            session.preAuthorize(getUsername(), attributes);
            session.authorize();
        }
        return session;
    }

    protected SessionManager.Session getSessionForAuthorizedUserWithParams(){
        return authServer.getSessionManager().getSession(exc);
    }

    /**
     * Creates the session behind the tokens of a client that acts on its own behalf. No cookie is set: with one, the
     * client could use the session at the authorization endpoint as if a user had logged in. Only the client and the
     * scope are stored, so the request's other parameters cannot pose as user attributes.
     */
    protected SessionManager.Session createSessionForAuthorizedClient() {
        SessionManager.Session session = authServer.getSessionManager().createSessionWithoutCookie();
        Map<String, String> attributes = new HashMap<>();
        attributes.put(ParamNames.CLIENT_ID, getClientId());
        if (getScope() != null)
            attributes.put(ParamNames.SCOPE, getScope());
        synchronized(session) {
            session.preAuthorize(getClientId(), attributes);
            session.authorize();
        }
        return session;
    }

    protected boolean verifyClientThroughParams(){
        try {
            Client client = authServer.getClientList().getClient(getClientId());
            return client.verify(getClientId(),getClientSecret());
        }catch(Exception e){
            return false;
        }
    }

    protected String createTokenForVerifiedUserAndClient(Map<String, String> userParams){
        return authServer.getTokenGenerator().getToken(getUsername(), getClientId(), getClientSecret(), claimsMap(userParams));
    }

    protected Map<String, Object> claimsMap(Map<String, String> userParams) {
        Map<String, Object> claims = new HashMap<>();
        if (userParams.containsKey("aud"))
            claims.put("aud", userParams.get("aud").split(" "));
        if (userParams.containsKey("scopes"))
            claims.put("scope", userParams.get("scopes"));
        return claims;
    }

    protected Map<String, Object> claimsMapForRefresh(Map<String, String> userParams) {
        Map<String, Object> claims = new HashMap<>();
        if (userParams.containsKey("aud"))
            claims.put("i-aud", userParams.get("aud").split(" "));
        if (userParams.containsKey("scopes"))
            claims.put("i-scope", userParams.get("scopes"));
        return claims;
    }

    protected Map<String, Object> claimsMapFromRefresh(Map<String, Object> refreshClaims) {
        Map<String, Object> claims = new HashMap<>();
        if (refreshClaims.containsKey("i-aud"))
            claims.put("aud", refreshClaims.get("i-aud"));
        if (refreshClaims.containsKey("i-scope"))
            claims.put("scope", refreshClaims.get("i-scope"));
        return claims;
    }

    protected String createTokenForVerifiedClient(Map<String, Object> additionalClaims){
        return authServer.getTokenGenerator().getToken(getClientId(), getClientId(), getClientSecret(), additionalClaims);
    }

    public String getPrompt() {
        return params.get(ParamNames.PROMPT);
    }

    public String getClientId() {
        return params.get(ParamNames.CLIENT_ID);
    }

    public String getRedirectUri() {
        return params.get(ParamNames.REDIRECT_URI);
    }

    public String getResponseType() {
        return params.get(ParamNames.RESPONSE_TYPE);
    }

    public String getScope() {
        return params.get(ParamNames.SCOPE);
    }

    public String getState() {
        return params.get(ParamNames.STATE);
    }

    public void setScope(String scope){
        params.put(ParamNames.SCOPE,scope);
    }

    public void setScopeInvalid(String invalidScopes){
        params.put(ParamNames.SCOPE_INVALID,invalidScopes);
    }

    public String getCode(){return params.get(ParamNames.CODE);}

    public String getClientSecret(){return params.get(ParamNames.CLIENT_SECRET);}

    public String getClaims(){return params.get(ParamNames.CLAIMS);}

    public String getGrantType(){return params.get(ParamNames.GRANT_TYPE);}

    public String getUsername(){return params.get(ParamNames.USERNAME);}

    public String getPassword(){return params.get(ParamNames.PASSWORD);}

    public String getRefreshToken(){return params.get(ParamNames.REFRESH_TOKEN);}

    public String getResource(){return params.get(ParamNames.RESOURCE);}

}
