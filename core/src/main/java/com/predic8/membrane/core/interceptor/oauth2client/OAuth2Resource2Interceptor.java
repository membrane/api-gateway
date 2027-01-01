/* Copyright 2013 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.interceptor.oauth2client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCChildElement;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.annot.Required;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.exchange.snapshots.AbstractExchangeSnapshot;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.AbstractInterceptorWithSession;
import com.predic8.membrane.core.interceptor.Outcome;
import com.predic8.membrane.core.interceptor.oauth2.OAuth2AnswerParameters;
import com.predic8.membrane.core.interceptor.oauth2.OAuth2Statistics;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService;
import com.predic8.membrane.core.interceptor.oauth2.authorizationservice.FlowContext;
import com.predic8.membrane.core.interceptor.oauth2client.rf.*;
import com.predic8.membrane.core.interceptor.oauth2client.rf.token.AccessTokenRefresher;
import com.predic8.membrane.core.interceptor.oauth2client.rf.token.AccessTokenRevalidator;
import com.predic8.membrane.core.interceptor.session.Session;
import com.predic8.membrane.core.util.ConfigurationException;
import com.predic8.membrane.core.util.URI;
import com.predic8.membrane.core.util.URIFactory;
import com.predic8.membrane.core.util.URLParamUtil;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

import static com.predic8.membrane.core.exchange.Exchange.OAUTH2;
import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.oauth2.ParamNames.STATE;
import static com.predic8.membrane.core.interceptor.oauth2.authorizationservice.AuthorizationService.MEMBRANE_OAUTH2_SERVER_COMMUNICATION_ERROR;
import static com.predic8.membrane.core.interceptor.oauth2client.LoginParameter.copyLoginParameters;
import static com.predic8.membrane.core.interceptor.oauth2client.rf.OAuthUtils.isOAuth2RedirectRequest;
import static com.predic8.membrane.core.interceptor.oauth2client.temp.OAuth2Constants.OA2REDIRECT;
import static com.predic8.membrane.core.interceptor.session.SessionManager.SESSION;
import static com.predic8.membrane.core.interceptor.session.SessionManager.SESSION_COOKIE_ORIGINAL;
import static java.net.URLEncoder.encode;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * @description Allows only authorized HTTP requests to pass through. Unauthorized requests get a redirect to the
 * authorization server as response.
 *
 * This interceptor does Session Management and can thereby translate Session IDs to OAuth2/OIDC Access Tokens.
 *
 * Beyond regular OIDC-compliant authorization servers, this interceptor can also be used with Azure B2C.
 * @topic 3. Security and Validation
 */
@MCElement(name = "oauth2Resource2")
public class OAuth2Resource2Interceptor extends AbstractInterceptorWithSession {

    private static final Logger log = LoggerFactory.getLogger(OAuth2Resource2Interceptor.class.getName());
    public static final String ERROR_STATUS = "oauth2-error-status";
    public static final String EXPECTED_AUDIENCE = "oauth2-expected-audience";
    public static final String EXPECTED_TENANT_ID = "oauth2-expected-tenant-id";
    public static final String WANTED_SCOPE = "oauth2-wanted-scope";

    private AuthorizationService auth;
    private OAuth2Statistics statistics;
    private URIFactory uriFactory;
    private OriginalExchangeStore originalExchangeStore;
    private String callbackPath = "oauth2callback";

    private final AccessTokenRevalidator accessTokenRevalidator = new AccessTokenRevalidator();
    private final AccessTokenRefresher accessTokenRefresher = new AccessTokenRefresher();
    private PublicUrlManager publicUrlManager = new PublicUrlManager();
    private final SessionAuthorizer sessionAuthorizer = new SessionAuthorizer();
    private final OAuth2CallbackRequestHandler oAuth2CallbackRequestHandler = new OAuth2CallbackRequestHandler();
    private final TokenAuthenticator tokenAuthenticator = new TokenAuthenticator();
    private String customHeaderUserPropertyPrefix;
    private String logoutUrl;
    private String afterLogoutUrl = "/";
    private String afterErrorUrl = null;
    private List<LoginParameter> loginParameters = new ArrayList<>();
    private boolean appendAccessTokenToRequest;
    private boolean onlyRefreshToken = false;

    public OAuth2Resource2Interceptor() {
        name = "oauth2 resource";
    }

    @Override
    public void init() {
        super.init();
        setAppliedFlow(Flow.Set.REQUEST_RESPONSE_ABORT_FLOW);

        if (originalExchangeStore == null) {
            originalExchangeStore = new CookieOriginialExchangeStore();
        }
        try {
            auth.init(router);
        } catch (Exception e) {
            log.error("", e);
            throw new ConfigurationException("Could not init auth in OAuth2Resource2Interceptor",e);
        }
        statistics = new OAuth2Statistics();
        uriFactory = router.getConfiguration().getUriFactory();

        publicUrlManager.init(auth, callbackPath);
        accessTokenRevalidator.init(auth, statistics);
        accessTokenRefresher.init(auth, onlyRefreshToken);
        sessionAuthorizer.init(auth, router, statistics);

        oAuth2CallbackRequestHandler.init(uriFactory, auth, originalExchangeStore, accessTokenRevalidator,
                sessionAuthorizer, publicUrlManager, callbackPath, onlyRefreshToken, router.getConfiguration().isProduction());
        tokenAuthenticator.init(sessionAuthorizer, statistics, accessTokenRevalidator, auth);


    }

    @Override
    protected Outcome handleResponseInternal(Exchange exc) {
        return CONTINUE;
    }

    @Override
    public final Outcome handleRequestInternal(Exchange exc) throws Exception {

        Session session = getSessionManager().getSession(exc);

        if (isLogoutBackRequest(exc)) {
            exc.setResponse(Response.redirect(afterLogoutUrl, 303).build());
            logOutSession(exc);
            return RETURN;
        }

        if (isLogoutRequest(exc)) {
            exc.setResponse(Response.redirect(getLogoutRedirectUri(exc, session), 303).build());
            logOutSession(exc);
            return RETURN;
        }

        if (isFaviconRequest(exc)) {
            exc.setResponse(Response.badRequest().build());
            return RETURN;
        }

        OAuthUtils.simplifyMultipleOAuth2Answers(session);

        if (isOAuth2RedirectRequest(exc)) {
            handleOriginalRequest(exc);
        }

        String wantedScope = exc.getProperty(WANTED_SCOPE, String.class);

        try {
            // Revalidation talks to the authorization server too, so it shares the handler below
            // instead of letting an OAuth2Exception escape uncaught.
            if (tokenAuthenticator.userInfoIsNullAndShouldRedirect(session, exc, wantedScope)) {
                return respondWithRedirect(exc, FlowContext.fromExchange(exc));
            }

            accessTokenRevalidator.revalidateIfNeeded(session, wantedScope);

            if (session.hasOAuth2Answer(wantedScope)) {
                exc.setProperty(OAUTH2, session.getOAuth2AnswerParameters(wantedScope));
            }

            accessTokenRefresher.refreshIfNeeded(session, exc);

            if (wasCallback(exc)) {
                oAuth2CallbackRequestHandler.handleRequest(exc, session);
                if (exc.getResponse().getStatusCode() >= 400) {
                    session.clear();
                }
                return RETURN;
            }
            if (session.isVerified()) {
                applyBackendAuthorization(exc, session);
                statistics.successfulRequest();
                appendAccessTokenToRequest(exc);
                removeCookiesFromRequest(exc);
                return CONTINUE;
            }

            log.debug("session present, but not verified, redirecting.");
            return respondWithRedirect(exc, FlowContext.fromExchange(exc));
        } catch (OAuth2Exception e) {
            // A server we could not reach says nothing about the session, so it is kept and the user
            // stays logged in; the request fails and can simply be repeated. Every other OAuth2 error
            // means the session itself is no longer usable.
            if (!MEMBRANE_OAUTH2_SERVER_COMMUNICATION_ERROR.equals(e.getError()))
                session.clear();
            if (afterErrorUrl != null) {
                FormPostGenerator fpg = new FormPostGenerator(afterErrorUrl).withParameter("error", e.getError());
                if (e.getErrorDescription() != null)
                    fpg.withParameter("error_description", e.getErrorDescription());
                exc.setResponse(fpg.build());
            } else {
                exc.setResponse(e.getResponse());
            }
            return RETURN;
        }
    }

    /**
     * Removes the cookies of this client from a request that goes to the backend: those of the session and those with
     * original requests that wait for a login.
     */
    void removeCookiesFromRequest(Exchange exc) {
        originalExchangeStore.removeCookiesFromRequest(exc);
        getSessionManager().removeCookiesFromRequest(exc);
    }

    private @NotNull String getLogoutRedirectUri(Exchange exc, Session session) throws Exception {
        String endSessionEndpoint = auth.getEndSessionEndpoint();
        if (endSessionEndpoint == null || session.getOAuth2Answer(null) == null) {
            return afterLogoutUrl;
        }
        String redirectUri = replaceUrlPath(publicUrlManager.getPublicURL(exc), logoutUrl + "/back");
        String uri = endSessionEndpoint + "?post_logout_redirect_uri=" + encode(redirectUri, UTF_8);

        OAuth2AnswerParameters ap = session.getOAuth2AnswerParameters();
        if (ap != null && ap.getIdToken() != null)
            uri += "&id_token_hint=" + ap.getIdToken();
        return uri;
    }

    private String replaceUrlPath(String url, String newPath) {
        URI uri = router.getConfiguration().getUriFactory().createWithoutException(url);
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() != -1 ? ":" + uri.getPort() : "") + newPath;
    }

    private void handleOriginalRequest(Exchange exc) throws Exception {
        Map<String, String> params = URLParamUtil.getParams(uriFactory, exc, URLParamUtil.DuplicateKeyOrInvalidFormStrategy.ERROR);
        String oa2redirect = params.get(OA2REDIRECT);

        Session session = getSessionManager().getSession(exc);

        AbstractExchange originalExchange = new ObjectMapper().readValue(
                        session.get(OAuthUtils.oa2redictKeyNameInSession(oa2redirect)).toString(),
                        AbstractExchangeSnapshot.class)
                .toAbstractExchange();
        session.remove(OAuthUtils.oa2redictKeyNameInSession(oa2redirect));

        doOriginalRequest(exc, originalExchange, oa2redirect);
    }

    private boolean isLogoutRequest(Exchange exc) {
        return logoutUrl != null && exc.getOriginalRelativeURI().startsWith(logoutUrl);
    }

    private boolean isLogoutBackRequest(Exchange exc) {
        return logoutUrl != null && exc.getOriginalRelativeURI().startsWith(logoutUrl + "/back");
    }

    public void logOutSession(Exchange exc) {
        Session session = getSessionManager().getSession(exc);

        session.clear();
        getSessionManager().removeSession(exc);
        getSessionManager().forgetRemovedCookies(exc);
        exc.getProperties().remove(SESSION);
        exc.getProperties().remove(SESSION_COOKIE_ORIGINAL);
    }

    private boolean isFaviconRequest(Exchange exc) {
        return exc.getOriginalRelativeURI().startsWith("/favicon.ico");
    }

    void applyBackendAuthorization(Exchange exc, Session s) {
        if (customHeaderUserPropertyPrefix == null)
            return;
        Header h = exc.getRequest().getHeader();
        final var headers = s.get().entrySet().stream()
                .filter(e -> e.getKey().startsWith(customHeaderUserPropertyPrefix))
                .toList();
        // Remove all spellings first, so that one header does not remove another that only differs by "_" or "-"
        for (final var e : headers)
            h.removeFieldsAndUnderscoreAliases(e.getKey().substring(customHeaderUserPropertyPrefix.length()));
        for (final var e : headers)
            h.add(e.getKey().substring(customHeaderUserPropertyPrefix.length()), e.getValue().toString());
    }

    public Outcome respondWithRedirect(Exchange exc, FlowContext flowContext) throws Exception {
        Integer errorStatus = exc.getProperty(ERROR_STATUS, Integer.class);
        if (errorStatus != null) {
            exc.setResponse(Response.statusCode(errorStatus).header(CONTENT_LENGTH, "0").build());
            return RETURN;
        }

        publicUrlManager.registerClientIfNeeded();

        PKCEVerifier verifier = new PKCEVerifier();
        StateManager stateManager = new StateManager(verifier, flowContext);
        Response redirectResponse = Response
                .redirect(auth.getLoginURL(publicUrlManager.getPublicURL(exc) + callbackPath)
                        + stateManager.buildStateParameter(exc)
                        + verifier.getUrlParams()
                        + copyLoginParameters(exc, getLoginParametersToPassAlong(exc)), 302)
                .build();

        exc.setResponse(redirectResponse); // The session MUST be created AFTER the response has been overwritten.

        readBodyFromStreamIntoMemory(exc);

        Session session = getSessionManager().getSession(exc);

        originalExchangeStore.store(exc, session, stateManager, exc);

        stateManager.saveToSession(session);
        verifier.saveToSession(session);

        return RETURN;
    }

    private @NotNull List<LoginParameter> getLoginParametersToPassAlong(Exchange exc) {
        Map<String, String> lps = loginParameters.stream()
                .collect(HashMap::new, (m, lp) -> m.put(lp.getName(), lp.getValue()), HashMap::putAll);
        Optional.ofNullable((List<LoginParameter>) exc.getProperty("loginParameters")).orElse(List.of())
                .forEach(lp -> lps.put(lp.getName(), lp.getValue()));

        var combinedLoginParameters = lps.entrySet().stream()
                .filter(e -> {
                    String key = e.getKey();
                    return !"client_id".equals(key) && !"response_type".equals(key) && !"scope".equals(key)
                            && !"redirect_uri".equals(key) && !"response_mode".equals(key) && !STATE.equals(key)
                            && !"claims".equals(key);
                })
                .map(e ->
                        new LoginParameter(e.getKey(), e.getValue())
                ).toList();
        return combinedLoginParameters;
    }


    private void readBodyFromStreamIntoMemory(Exchange exc) {
        exc.getRequest().getBodyAsStringDecoded();
    }

    private boolean wasCallback(Exchange exc) throws Exception {
        String path = uriFactory.create(exc.getDestinations().getFirst()).getPath();
        if (path == null) {
            return false;
        }
        return path.endsWith("/" + callbackPath);
    }

    /**
     * Continues the request the user sent before logging in. The snapshot may have travelled through the
     * browser (see {@link CookieOriginialExchangeStore}), so nothing in it may choose where the request
     * goes: the current request was redirected to the original URI plus the {@code oa2redirect} parameter,
     * and the route has already resolved its destination. Only that parameter is dropped from it.
     * For the same reason the forwarded headers are the ones the gateway set on the current request.
     */
    private void doOriginalRequest(Exchange exc, AbstractExchange originalRequest, String oa2redirect) {
        originalRequest.getRequest().getHeader().add("Cookie", exc.getRequest().getHeader().getFirstValue("Cookie"));
        copyForwardedHeaders(exc.getRequest().getHeader(), originalRequest.getRequest().getHeader());

        final var destination = withoutOA2RedirectParameter(exc.getDestinations().getFirst(), oa2redirect);
        final var originalRequestUri = withoutOA2RedirectParameter(exc.getOriginalRequestUri(), oa2redirect);

        exc.setRequest(originalRequest.getRequest());
        exc.getRequest().setUri(originalRequestUri);

        exc.getDestinations().clear();
        exc.getDestinations().add(destination);

        exc.setOriginalRequestUri(originalRequestUri);
    }

    private static void copyForwardedHeaders(Header from, Header to) {
        for (final var name : List.of(X_FORWARDED_FOR, X_FORWARDED_PROTO, X_FORWARDED_HOST)) {
            to.removeFields(name);
            from.getValues(new HeaderName(name)).forEach(to::add);
        }
    }

    static String withoutOA2RedirectParameter(String uri, String oa2redirect) {
        final var param = OA2REDIRECT + "=" + oa2redirect;
        return uri.replace("&" + param, "")
                .replace("?" + param + "&", "?")
                .replace("?" + param, "");
    }

    private void appendAccessTokenToRequest(Exchange exc) {
        if (!appendAccessTokenToRequest)
            return;
        if (exc.getProperty(OAUTH2) == null)
            return;
        OAuth2AnswerParameters params = exc.getProperty(OAUTH2, OAuth2AnswerParameters.class);
        if (params.getAccessToken() == null)
            return;
        exc.getRequest().getHeader().setValue(AUTHORIZATION, "Bearer " + params.getAccessToken());
    }

    @Override
    public String getShortDescription() {
        return "Client of the oauth2 authentication process.\n" + statistics.toString();
    }

    public OriginalExchangeStore getOriginalExchangeStore() {
        return originalExchangeStore;
    }

    @MCChildElement(order = 20, allowForeign = true)
    public void setOriginalExchangeStore(OriginalExchangeStore originalExchangeStore) {
        this.originalExchangeStore = originalExchangeStore;
    }

    public boolean isSkipUserInfo() {
        return sessionAuthorizer.isSkipUserInfo();
    }

    /**
     * @description Whether the call to the userinfo endpoint is skipped when authorizing the session. When
     * enabled, the access token is assumed to be a JWT and is verified locally instead. Required when
     * <code>onlyRefreshToken</code> is enabled.
     * @default false
     */
    @MCAttribute
    public void setSkipUserInfo(boolean skipUserInfo) {
        sessionAuthorizer.setSkipUserInfo(skipUserInfo);
    }

    @MCChildElement(order = 5)
    public void setPublicUrlManager(PublicUrlManager publicUrlManager) {
        this.publicUrlManager = publicUrlManager;
    }

    public PublicUrlManager getPublicUrlManager() {
        return publicUrlManager;
    }

    public AuthorizationService getAuthService() {
        return auth;
    }

    @Required
    @MCChildElement(order = 10)
    public void setAuthService(AuthorizationService auth) {
        this.auth = auth;
    }

    public int getRevalidateTokenAfter() {
        return accessTokenRevalidator.getRevalidateTokenAfter();
    }

    /**
     * @description time in seconds until a oauth2 access token is revalidatet with authorization server. This is disabled for values &lt; 0
     * @default -1
     */
    @MCAttribute
    public void setRevalidateTokenAfter(int revalidateTokenAfter) {
        accessTokenRevalidator.setRevalidateTokenAfter(revalidateTokenAfter);
    }

    public String getCallbackPath() {
        return callbackPath;
    }

    /**
     * @description the path used for the OAuth2 callback. ensure that it does not collide with any path used by the application
     * @default oauth2callback
     */
    @MCAttribute
    public void setCallbackPath(String callbackPath) {
        this.callbackPath = callbackPath;
    }

    public String getCustomHeaderUserPropertyPrefix() {
        return customHeaderUserPropertyPrefix;
    }

    /**
     * @description A user property prefix (e.g. "header"), which can be used to make the interceptor emit custom per-user headers.
     * For example, if you have a user property "headerX: Y" on a user U, and the user U logs in, all requests belonging to this
     * user will have an additional HTTP header "X: Y". If null, this feature is disabled.
     * @default null
     */
    @MCAttribute
    public void setCustomHeaderUserPropertyPrefix(String customHeaderUserPropertyPrefix) {
        this.customHeaderUserPropertyPrefix = customHeaderUserPropertyPrefix;
    }

    public String getLogoutUrl() {
        return logoutUrl;
    }

    /**
     * @description Path (as seen by the user agent) to call to trigger a log out.
     * If the Authorization Server supports <a href="https://openid.net/specs/openid-connect-rpinitiated-1_0.html">OpenID
     * Connect RP-Initiated Logout 1.0</a>, the user logout ("single log out") will be triggered there as well.
     */
    @MCAttribute
    public void setLogoutUrl(String logoutUrl) {
        this.logoutUrl = logoutUrl;
    }

    public String getAfterLogoutUrl() {
        return afterLogoutUrl;
    }

    /**
     * @description URL the user is redirected to after a logout request.
     * @default /
     */
    @MCAttribute
    public void setAfterLogoutUrl(String afterLogoutUrl) {
        this.afterLogoutUrl = afterLogoutUrl;
    }

    public List<LoginParameter> getLoginParameters() {
        return loginParameters;
    }

    /**
     * @description Parameters appended to the authorization request sent to the identity provider. A
     * <code>loginParameter</code> with a <code>value</code> contributes that constant, one without
     * forwards the incoming request's query parameter of the same name, if it is present.
     */
    @MCChildElement(order = 25)
    public void setLoginParameters(List<LoginParameter> loginParameters) {
        this.loginParameters = loginParameters;
    }

    public boolean isAppendAccessTokenToRequest() {
        return appendAccessTokenToRequest;
    }

    /**
     * @description Whether the access token from the OAuth2 answer is added to the forwarded request as an
     * <code>Authorization: Bearer</code> header.
     * @default false
     */
    @MCAttribute
    public void setAppendAccessTokenToRequest(boolean appendAccessTokenToRequest) {
        this.appendAccessTokenToRequest = appendAccessTokenToRequest;
    }

    public String getAfterErrorUrl() {
        return afterErrorUrl;
    }

    /**
     * @description URL a form POST carrying the <code>error</code> and <code>error_description</code>
     * of a failed OAuth2 flow is sent to. Without it, the error response of the flow itself is
     * returned to the client.
     */
    @MCAttribute
    public void setAfterErrorUrl(String afterErrorUrl) {
        this.afterErrorUrl = afterErrorUrl;
    }

    public boolean isOnlyRefreshToken() {
        return onlyRefreshToken;
    }

    /**
     * @description Whether a token response without an <code>access_token</code> is accepted. When enabled, the
     * id token is verified in place of the access token and a refresh that returns only one of both tokens does
     * not fail. Requires <code>skipUserInfo</code> to also be set.
     * @default false
     */
    @MCAttribute
    public void setOnlyRefreshToken(boolean onlyRefreshToken) {
        this.onlyRefreshToken = onlyRefreshToken;
    }
}
