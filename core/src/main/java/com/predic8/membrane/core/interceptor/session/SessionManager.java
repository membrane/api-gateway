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
package com.predic8.membrane.core.interceptor.session;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.HeaderField;
import com.predic8.membrane.core.http.HeaderName;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.oauth2.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.predic8.membrane.core.http.Header.COOKIE;
import static java.util.stream.Collectors.toMap;

@SuppressWarnings("unused")
public abstract class SessionManager {

    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);

    public static final String SESSION_VALUE_SEPARATOR = ",";
    public static final String VALUE_TO_EXPIRE_SESSION_IN_BROWSER = "Expires=Thu, 01 Jan 1970 00:00:00 GMT";

    /**
     * Session key of the OAuth2 client's CSRF tokens. Lives here, not in StateManager, because merging
     * concurrent writes has to know that the value is a list - see {@link #isAdditiveKey(String)}.
     */
    public static final String SESSION_PARAMETER_STATE = "state";

    /**
     * Session key of the OAuth2 client's PKCE verifiers.
     *
     * @see #SESSION_PARAMETER_STATE
     */
    public static final String SESSION_PARAMETER_VERIFIER = "verifier";

    private static final Set<String> ADDITIVE_KEYS = Set.of(SESSION_PARAMETER_STATE, SESSION_PARAMETER_VERIFIER);

    public static final String SESSION = "SESSION";
    public static final String SESSION_COOKIE_ORIGINAL = "SESSION_COOKIE_ORIGINAL";

    /**
     * Exchange property with the cookies {@link #removeCookiesFromRequest} took out of the request, a list of strings.
     */
    private static final String REMOVED_SESSION_COOKIES = "REMOVED_SESSION_COOKIES";

    protected final String usernameKeyName = "username";
    protected long expiresAfterSeconds = 15 * 60;
    protected String domain;
    protected boolean httpOnly = false;
    protected String sameSite = null;

    protected String issuer;
    protected boolean ttlExpiryRefreshOnAccess = true;
    protected boolean secure = false;
    protected boolean sessionCookie = false;

    protected final Cache<String,String> cookieExpireCache = CacheBuilder.newBuilder()
            .maximumSize(10000)
            .expireAfterWrite(Duration.ofSeconds(10))
            .build();

    private void initIssuer(Exchange exc) {
        issuer = OAuth2Util.getPublicURL(exc);

        RuleKey key = exc.getProxy().getKey();
        if (!key.isPathRegExp() && key.getPath() != null)
            issuer += key.getPath();
        normalizePublicURL();
    }

    private void normalizePublicURL() {
        if(!issuer.endsWith("/"))
            issuer += "/";
    }

    public abstract void init(Router router) throws Exception;

    /**
     * Transforms a cookie value into its attributes. The cookie should be assumed valid as @isValidCookieForThisSessionManager was called beforehand
     */
    protected abstract Map<String, Object> cookieValueToAttributes(String cookie);

    /**
     * Get the String identifier of the sessions to be used as cookie value.
     */
    protected abstract Map<Session, String> getCookieValues(Session... session);

    /**
     * Get all cookies String representations from the request that are not valid anymore, e.g. because the cookie is a self contained value and has changed or expired (e.g. jwt).
     * Should return cookie values in the form of key=value.
     *
     * @param validCookie is the cookie value representation of the currently active session. Is key=value
     */
    public abstract List<String> getInvalidCookies(Exchange exc, String validCookie);

    public static List<HeaderField> getCookieHeaderFields(Exchange exc) {
        return exc.getRequest().getHeader().getValues(new HeaderName(COOKIE));
    }

    /**
     * Gets called for every cookie value. Returns if the cookie value is valid and managed by this manager instance, e.g. jwt session manager checks if the cookie is a jwt, if it has the correct issuer, if it is not expired and if the signature is valid.
     * Cookie is in format key=value
     */
    protected abstract boolean isValidCookieForThisSessionManager(String cookie);


    /**
     * Gets called when session was not modified. Should check, if session needs to be renewed (e.g. jwt expiration).
     * @param originalCookie the original cookie from which the session was created (can be different from current session)
     * @return
     */
    protected abstract boolean cookieRenewalNeeded(String originalCookie);


    public void postProcess(Exchange exc) {
        synchronized (this) {
            if (issuer == null)
                initIssuer(exc);
        }

        getSessionFromExchange(exc).ifPresent(session -> {
            try {
                createDefaultResponseIfNeeded(exc);
                handleSetCookieHeaderForResponse(exc, session);
            } catch (Exception e) {
                throw new RuntimeException("The newly created session could not be persisted in the Set-Cookie header", e);
            }
        });
    }

    private void createDefaultResponseIfNeeded(Exchange exc) {
        if (exc.getResponse() == null)
            exc.setResponse(Response.ok().build());
    }

    private void handleSetCookieHeaderForResponse(Exchange exc, Session session) throws Exception {
        Optional<Object> originalCookieValueAtBeginning = Optional.ofNullable(exc.getProperty(SESSION_COOKIE_ORIGINAL));

        if (originalCookieValueAtBeginning.isEmpty() && !session.isDirty)
            return;

        if(ttlExpiryRefreshOnAccess || session.isDirty() || originalCookieValueAtBeginning.isEmpty() || cookieRenewalNeeded(originalCookieValueAtBeginning.get().toString())){
            String currentCookieValueOfSession = getCookieValue(session);
            if (!ttlExpiryRefreshOnAccess && originalCookieValueAtBeginning.isPresent() &&
                    originalCookieValueAtBeginning.get().toString().trim().equals(currentCookieValueOfSession))
                return;

            // expires old cookies and sets new cookie for the current session
            setCookieForCurrentSession(exc, currentCookieValueOfSession);
            setCookieForExpiredSessions(exc, currentCookieValueOfSession);

            // if old and new session are the same then drop redundant set cookie headers
            dropRedundantCookieHeaders(exc);

            cacheSetCookie(exc, currentCookieValueOfSession);
        }
    }

    private void cacheSetCookie(Exchange exc, String currentSessionCookieValue) {
        Optional<HeaderField> setCookie = getAllRelevantSetCookieHeaders(exc).filter(e -> e.getValue().contains(currentSessionCookieValue)).findFirst();
        if(setCookie.isPresent())
            synchronized (cookieExpireCache) {
                cookieExpireCache.put(currentSessionCookieValue, setCookie.get().getValue());
            }
    }

    private void dropRedundantCookieHeaders(Exchange exc) {
        Map<String, List<String>> setCookieHeaders = getAllRelevantSetCookieHeaders(exc)
                .map(HeaderField::getValue)
                .map(v -> new AbstractMap.SimpleEntry(getKeyOfCookie(v), List.of(v)))
                .collect(Collectors.toMap(e -> (String)e.getKey(), e -> (List)e.getValue(), (a,b) -> Stream.concat(a.stream(),b.stream()).collect(Collectors.toList())));

        removeRedundantExpireCookieIfRefreshed(exc, setCookieHeaders);

        // TODO - does not work as expected as sometimes a newly issued cookie is removed
//        removeRefreshIfNoChangeInExpireTime(exc,setCookieHeaders);
    }

    private Stream<HeaderField> getAllRelevantSetCookieHeaders(Exchange exc) {
        return Arrays.stream(exc.getResponse().getHeader().getAllHeaderFields())
                .filter(hf -> hf.getHeaderName().toString().contains(Header.SET_COOKIE))
                .filter(hf -> hf.getValue().contains("=true"))
                .filter(hf -> isValidCookieForThisSessionManager(Arrays.stream(hf.getValue().split(";")).filter(s -> s.contains("=true")).findFirst().get()));
    }

    private void removeRefreshIfNoChangeInExpireTime(Exchange exc, Map<String, List<String>> setCookieHeaders) {
        synchronized (cookieExpireCache) {
            setCookieHeaders.entrySet().stream().toList().stream() // copy so that map is modifiable
                    .filter(e -> cookieExpireCache.getIfPresent(e.getKey() + "=true") != null)
                    .forEach(e -> e.getValue().forEach(cookieEntry -> {
                        String cookie = cookieExpireCache.getIfPresent(e.getKey() + "=true");
                        if (cookieEntry.equals(cookie)) {
                            setCookieHeaders.get(e.getKey()).remove(e.getValue());
                            exc.getResponse().getHeader().remove(getAllRelevantSetCookieHeaders(exc)
                                    .filter(hf -> hf.getValue().contains(cookieEntry))
                                    .findFirst().get());
                        }
                    }));
        }
    }

    private void removeRedundantExpireCookieIfRefreshed(Exchange exc, Map<String, List<String>> setCookieHeaders) {
        setCookieHeaders.entrySet().stream().toList().stream() // copy so that map is modifiable
                .filter(e -> e.getValue().size() > 1)
                .filter(e -> e.getValue().stream().filter(s -> s.contains(VALUE_TO_EXPIRE_SESSION_IN_BROWSER)).count() == 1)
                .forEach(e -> {
                    setCookieHeaders.get(e.getKey()).remove(e.getValue());  // TODO does this actually do anything?
                    exc.getResponse().getHeader().remove(getAllRelevantSetCookieHeaders(exc)
                            .filter(hf -> hf.getValue().contains(VALUE_TO_EXPIRE_SESSION_IN_BROWSER))
                            .findFirst().get());
                });
    }

    private boolean cookieIsAlreadySet(Exchange exc, String currentSessionCookieValue) {
        return Optional
                .ofNullable(getCookieHeader(exc))
                .orElseGet(String::new)
                .contains(currentSessionCookieValue);
    }

    private void setCookieForCurrentSession(Exchange exc, String currentSessionCookieValue) {
        if (currentSessionCookieValue.length() > 4093) {
            log.warn("Cookie is larger than 4093 bytes, this will not work some browsers. Consider using a SessionManager that does not rely on cookies, e.g. inMemorySessionManager2");
            Map.Entry<String, Object> largest = cookieValueToAttributes(currentSessionCookieValue).entrySet().stream()
                    .max(Comparator.comparingInt(entry -> entry.getValue().toString().length()))
                    .orElseThrow();
            log.info("Largest value in session is \"{}\" at {} bytes", largest.getKey(), largest.getValue().toString().length());
        }
        List<String> cookieAttributes = createCookieAttributes(exc);
        String setCookieValue = currentSessionCookieValue
                + ";" + String.join(";", cookieAttributes);
        exc.getResponse().getHeader().add(Header.SET_COOKIE, setCookieValue);
    }

    private void setCookieForExpiredSessions(Exchange exc, String currentSessionCookieValue) {
        cookiesToExpire(exc, currentSessionCookieValue)
                .forEach(cookie -> exc.getResponse().getHeader().add(Header.SET_COOKIE, cookie));
    }

    private List<String> cookiesToExpire(Exchange exc, String currentSessionCookieValue) {
        if (getCookieHeader(exc) != null)
            return expireCookies(exc, getInvalidCookies(exc, ttlExpiryRefreshOnAccess ? UUID.randomUUID().toString() : currentSessionCookieValue));

        return new ArrayList<>();
    }

    private String getCookieValue(Session s) throws Exception {
        return getCookieValues(s)
                .values()
                .stream()
                .findFirst()
                .orElseThrow(Exception::new) + "=true";
    }

    private List<String> expireCookies(Exchange exc, List<String> invalidCookies) {
        return invalidCookies
                .stream()
                .map(cookie -> cookie + "=true;" + String.join(";", createInvalidationAttributes(exc)))
                .collect(Collectors.toList());
    }

    protected Session getSessionInternal(Exchange exc) {
        exc.setProperty(SESSION_COOKIE_ORIGINAL,null);
        if (getCookieHeader(exc) == null) {
            return snapshotted(new Session(usernameKeyName, new HashMap<>()));
        }

        Map<String, Map<String, Object>> validCookiesAsListOfMaps = convertValidCookiesToAttributes(exc);
        Session session = snapshotted(new Session(usernameKeyName, mergeCookies(new ArrayList<>(validCookiesAsListOfMaps.values()))));

        if(validCookiesAsListOfMaps.size() == 1)
            exc.setProperty(SESSION_COOKIE_ORIGINAL,validCookiesAsListOfMaps.keySet().iterator().next());

        return session;
    }

    /**
     * Remembers what the session looked like when it was read, so that a store can tell our own changes
     * from those a concurrent request made while this one was running.
     */
    private static Session snapshotted(Session session) {
        session.setBaseSnapshot(session.getContent());
        return session;
    }

    /**
     * Whether the value under this key is a {@link #SESSION_VALUE_SEPARATOR}-joined list of independent
     * tokens rather than a single value. Concurrent requests append to such a list instead of replacing
     * it, so when two of them collide both additions have to survive.
     * <p>
     * Only needed for the very first collision, when there is no previous value to recognise an append
     * against; after that {@link SessionContentMerger} detects the shape on its own. Inferring it from
     * the value alone is not safe: {@code oauth2Answer} holds JSON that legitimately contains the
     * separator.
     */
    protected boolean isAdditiveKey(String key) {
        return ADDITIVE_KEYS.contains(key);
    }

    /**
     * A Session holding exactly this content, for serializing it into a store. The regular constructor
     * would add a default authorization level, which would put a key into the store that the content
     * being written does not have.
     */
    protected Session rawSession(Map<String, Object> content) {
        Session session = new Session();
        session.setUsernameKeyName(usernameKeyName);
        session.setContent(content);
        return session;
    }

    private Map<String, Object> mergeCookies(List<Map<String,Object>> validCookiesAsListOfMaps) {
        return validCookiesAsListOfMaps
                .stream()
                .flatMap(map -> map.entrySet().stream())
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue, (e1, e2) -> e1.equals(e2) ? e1 : e1 + SESSION_VALUE_SEPARATOR + e2));
    }

    private Map<String,Map<String, Object>> convertValidCookiesToAttributes(Exchange exc) {
        return getCookies(exc)
                .filter(this::isValidCookieForThisSessionManager)
                .collect(toMap(cookie -> cookie, this::cookieValueToAttributes, (c1, c2) -> c1));
    }

    @NotNull
    public Session getSession(Exchange exc) {
        return getSessionFromExchange(exc).orElseGet(() -> getSessionFromManager(exc));
    }

    // TODO Side effect!
    private Session getSessionFromManager(Exchange exc) {
        exc.setProperty(SESSION, getSessionInternal(exc));
        return getSessionFromExchange(exc).get();
    }


    private Optional<Session> getSessionFromExchange(Exchange exc) {
        return Optional.ofNullable(exc.getProperty(SESSION, Session.class));
    }

    public List<String> createCookieAttributes(Exchange exc) {
        return Stream.of(
                sessionCookie ? null : "Max-Age=" + expiresAfterSeconds,
                sessionCookie ? null : "Expires=" + DateTimeFormatter.RFC_1123_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.UTC).plus(Duration.ofSeconds(expiresAfterSeconds))),
                "Path=/",

                needsSecureAttribute(exc) ? "Secure" : null,
                domain != null ? "Domain=" + domain : null,
                httpOnly ? "HttpOnly" : null,
                sameSite != null ? "SameSite="+sameSite : null
        )
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }

    private boolean needsSecureAttribute(Exchange exc) {
        if (!(exc.getProxy() instanceof SSLableProxy sp)) {
            return secure;
        }
        return sp.isInboundSSL() || secure;
    }

    public List<String> createInvalidationAttributes(Exchange exc) {
        return Stream.of(
                VALUE_TO_EXPIRE_SESSION_IN_BROWSER,
                "Path=/",
                needsSecureAttribute(exc) ? "Secure" : null,
                domain != null ? "Domain=" + domain + "; " : null,
                httpOnly ? "HttpOnly" : null,
                sameSite != null ? "SameSite="+sameSite : null
        )
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }


    /**
     * The cookies the client sent, including those {@link #removeCookiesFromRequest} took out of the request.
     */
    protected Stream<String> getCookies(Exchange exc) {
        return Stream.concat(
                getCookieHeaderFields(exc).stream().flatMap(SessionManager::splitCookies),
                getRemovedCookies(exc).stream());
    }

    private static Stream<String> splitCookies(HeaderField field) {
        return Arrays.stream(field.getValue().split(";")).map(String::trim);
    }

    @SuppressWarnings("unchecked")
    private static List<String> getRemovedCookies(Exchange exc) {
        final var removed = (List<String>) exc.getProperty(REMOVED_SESSION_COOKIES);
        return removed == null ? List.of() : removed;
    }

    /**
     * Removes the cookies of this session manager from the request, so that the backend cannot use them to act as the
     * client. Other cookies are kept. The removed ones are remembered on the exchange: the session can still be read
     * afterwards, and old cookies are still expired in the browser.
     */
    public void removeCookiesFromRequest(Exchange exc) {
        final var cookies = getCookies(exc).toList();
        final var names = getInvalidCookies(exc, UUID.randomUUID().toString()).stream()
                .map(SessionManager::getCookieName)
                .collect(Collectors.toSet());
        if (names.isEmpty())
            return;

        exc.setProperty(REMOVED_SESSION_COOKIES, cookies.stream()
                .filter(cookie -> names.contains(getCookieName(cookie)))
                .distinct()
                .toList());

        exc.getRequest().getHeader().removeCookies(names);
    }

    /**
     * To be called on logout: the exchange has no session any more, also not one to be read from a removed cookie.
     */
    public void forgetRemovedCookies(Exchange exc) {
        exc.getProperties().remove(REMOVED_SESSION_COOKIES);
    }

    private static String getCookieName(String cookie) {
        return cookie.split("=", 2)[0].trim();
    }

    public void removeSession(Exchange exc) {
        expireCookies(exc, getInvalidCookies(exc, UUID.randomUUID().toString()))
                .forEach(cookie -> exc.getResponse().getHeader().add(Header.SET_COOKIE, cookie));
    }


    public long getExpiresAfterSeconds() {
        return expiresAfterSeconds;
    }

    @MCAttribute
    public void setExpiresAfterSeconds(long expiresAfterSeconds) {
        this.expiresAfterSeconds = expiresAfterSeconds;
    }

    public String getDomain() {
        return domain;
    }

    @MCAttribute
    public void setDomain(String domain) {
        this.domain = domain;
    }


    protected String getCookieHeader(Exchange exc) {
        return getCookies(exc).collect(Collectors.joining(";"));
    }

    public boolean isHttpOnly() {
        return httpOnly;
    }

    @MCAttribute
    public void setHttpOnly(boolean httpOnly) {
        this.httpOnly = httpOnly;
    }

    public String getSameSite() {
        return sameSite;
    }

    @MCAttribute
    public void setSameSite(String sameSite) {
        this.sameSite = sameSite;
    }

    protected String[] getAllCookieKeys(Exchange exc) {
        return getCookieHeader(exc).split(Pattern.quote(";"));
    }

    public String getIssuer() {
        return issuer;
    }

    @MCAttribute
    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public boolean isTtlExpiryRefreshOnAccess() {
        return ttlExpiryRefreshOnAccess;
    }

    /**
     * @description controls if the expiry refreshes to expiresAfterSeconds on access (true) or if it should not refresh (false).
     * With <i>memcachedSessionManager</i>, a request that changes the session refreshes its expiry even if set to false.
     * @default true
     */
    @MCAttribute
    public void setTtlExpiryRefreshOnAccess(boolean ttlExpiryRefreshOnAccess) {
        this.ttlExpiryRefreshOnAccess = ttlExpiryRefreshOnAccess;
    }

    public boolean isSecure() {
        return secure;
    }

    /**
     * @description forces secure cookie attribute even when no ssl context is present (e.g. TLS termination in front of membrane)
     * @default false
     */
    @MCAttribute
    public void setSecure(boolean secure) {
        this.secure = secure;
    }

    public boolean isSessionCookie() {
        return sessionCookie;
    }

    /**
     * @description if true removes the expire part of a set cookie header and thus makes it a session cookie
     * @default false
     */
    @MCAttribute
    public void setSessionCookie(boolean sessionCookie) {
        this.sessionCookie = sessionCookie;
    }

    protected String getKeyOfCookie(String validCookie) {
        return validCookie.split("=true")[0];
    }

}
