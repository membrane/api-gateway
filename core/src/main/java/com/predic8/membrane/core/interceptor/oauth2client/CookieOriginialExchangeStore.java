/* Copyright 2020 predic8 GmbH, www.predic8.com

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

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.google.common.collect.*;
import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.exchange.snapshots.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.oauth2client.rf.StateManager;
import com.predic8.membrane.core.interceptor.session.*;
import com.predic8.membrane.core.proxies.*;
import org.jetbrains.annotations.*;
import org.slf4j.*;

import java.io.*;
import java.net.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.stream.*;

import static com.predic8.membrane.core.http.Header.*;
import static java.nio.charset.StandardCharsets.*;
import static java.time.ZoneOffset.UTC;
import static org.apache.commons.codec.digest.DigestUtils.sha256;

@MCElement(name = "cookieOriginalExchangeStore")
public class CookieOriginialExchangeStore extends OriginalExchangeStore {
    public static final String ORIGINAL_REQUEST_PREFIX = "_original_request_for_state_";
    /**
     * Kept short, as the session may be a cookie itself.
     */
    private static final String DIGEST_PREFIX = "_original_digest_";
    /**
     * Exchange property with the cookies {@link #removeCookiesFromRequest} took out of the request, a list of strings.
     */
    private static final String REMOVED_COOKIES = "REMOVED_ORIGINAL_REQUEST_COOKIES";
    private static final Logger log = LoggerFactory.getLogger(CookieOriginialExchangeStore.class);

    final long expiresAfterSeconds = 15 * 60;
    String domain;
    final boolean httpOnly = true;
    final String sameSite = null;

    private String originalRequestKeyNameInSession(StateManager state) {
        return ORIGINAL_REQUEST_PREFIX + state.getSecurityToken();
    }

    private static String digestKeyNameInSession(StateManager state) {
        return DIGEST_PREFIX + state.getSecurityToken();
    }

    private static String digest(String cookieValue) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(cookieValue));
    }

    public List<String> createCookieAttributes(Exchange exc) {

        return Stream.of(
                "Max-Age=" + expiresAfterSeconds,
                "Expires=" + DateTimeFormatter.RFC_1123_DATE_TIME.format(OffsetDateTime.now(UTC).plus(Duration.ofSeconds(expiresAfterSeconds))),
                "Path=/", getSecureAttribute(exc),
                domain != null ? "Domain=" + domain + "; " : null,
                httpOnly ? "HttpOnly" : null,
                sameSite != null ? "SameSite="+sameSite : null
        )
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }

    private static @Nullable String getSecureAttribute(Exchange exc) {
        if (!(exc.getProxy() instanceof SSLableProxy sp))
            return null;
        return sp.isInboundSSL() ? "Secure" : null;
    }

    public List<String> createInvalidationAttributes() {
        return Stream.of(
                "Expires=Thu, 01 Jan 1970 00:00:00 GMT",
                "Path=/",
                domain != null ? "Domain=" + domain + "; " : null
        )
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }

    private List<String> expireCookies(List<String> invalidCookies) {
        return invalidCookies
                .stream()
                .map(cookie -> cookie + ";" + String.join(";", createInvalidationAttributes()))
                .collect(Collectors.toList());
    }

    @Override
    public void store(Exchange exchange, Session session, StateManager state, Exchange exchangeToStore) throws IOException {
        try {
            AbstractExchangeSnapshot trimmedAbstractExchangeSnapshot = getTrimmedAbstractExchangeSnapshot(exchangeToStore, 3000);

            var r = trimmedAbstractExchangeSnapshot.getRule();

            final var value = escapeForCookie(new ObjectMapper().writeValueAsString(trimmedAbstractExchangeSnapshot));
            session.put(digestKeyNameInSession(state), digest(value));

            String currentSessionCookieValue = originalRequestKeyNameInSession(state) + "=" + value;

            if (currentSessionCookieValue.length() > 4093)
                log.warn("Cookie is larger than 4093 bytes, this will not work some browsers.");
            exchange.getResponse().getHeader()
                    .add(SET_COOKIE, currentSessionCookieValue
                                     + ";" + String.join(";", createCookieAttributes(exchange)));

        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }

    }

    private String escapeForCookie(String value) {
        return URLEncoder.encode(value, UTF_8);
    }

    private String unescapeForCookie(String value) {
        return URLDecoder.decode(value, UTF_8);
    }

    protected Stream<String> getCookies(Exchange exc) {
        return Stream.concat(
                exc.getRequest().getHeader().getValues(new HeaderName(COOKIE)).stream().map(s -> s.getValue().split(";")).flatMap(Arrays::stream),
                getRemovedCookies(exc).stream());
    }

    @SuppressWarnings("unchecked")
    private static List<String> getRemovedCookies(Exchange exc) {
        final var removed = (List<String>) exc.getProperty(REMOVED_COOKIES);
        return removed == null ? List.of() : removed;
    }

    /**
     * Removes the cookies with original requests, also those of other sessions. They are remembered on the exchange for
     * a second OAuth2 client in the same flow.
     */
    @Override
    public void removeCookiesFromRequest(Exchange exc) {
        final var cookies = getCookies(exc).map(String::trim).filter(cookie -> cookie.startsWith(ORIGINAL_REQUEST_PREFIX)).distinct().toList();
        if (cookies.isEmpty())
            return;

        exc.setProperty(REMOVED_COOKIES, cookies);
        exc.getRequest().getHeader().removeCookies(cookies.stream().map(CookieOriginialExchangeStore::getCookieName).collect(Collectors.toSet()));
    }

    private static String getCookieName(String cookie) {
        return cookie.split("=", 2)[0].trim();
    }

    @Override
    public AbstractExchangeSnapshot reconstruct(Exchange exchange, Session session, StateManager state) {
        try {
            String value = getCookies(exchange)
                    .filter(cookie -> cookie.indexOf("=") > 0)
                    .filter(cookie -> cookie.split("=")[0].trim().equals(originalRequestKeyNameInSession(state)))
                    .map(cookie -> cookie.split("=")[1])
                    .map(cookie -> {
                        int p = cookie.indexOf(';');
                        if (p == -1)
                            return cookie;
                        return cookie.substring(0, p);
                    })
                    .findFirst().get();
            verifyUnchanged(value, session, state);
            return new ObjectMapper().readValue(unescapeForCookie(value),AbstractExchangeSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The browser can edit the cookie, but not the session. So the original request is only accepted exactly as
     * it was when it passed the interceptors in front of the OAuth2 client.
     */
    private static void verifyUnchanged(String cookieValue, Session session, StateManager state) {
        final String expected = session.get(digestKeyNameInSession(state));
        if (!digest(cookieValue).equals(expected))
            throw new IllegalArgumentException("The cookie with the original request does not match the digest in the session.");
    }

    private List<StateManager> getStatesToRemove(Exchange exchange) {
        ArrayList<StateManager> l = (ArrayList<StateManager>) exchange.getProperty("statesToRemove");
        if (l != null)
            return l;
        l = new ArrayList<>();
        exchange.setProperty("statesToRemove", l);
        return l;
    }

    @Override
    public void remove(Exchange exchange, Session session, StateManager state) {
        session.remove(digestKeyNameInSession(state));
        getStatesToRemove(exchange).add(state);
    }

    @Override
    public void postProcess(Exchange exchange) {
        getStatesToRemove(exchange).forEach(state -> {
            String currentSessionCookieValue = originalRequestKeyNameInSession(state) + "=";
            expireCookies(ImmutableList.of(currentSessionCookieValue))
                .forEach(cookie -> exchange.getResponse().getHeader().add(SET_COOKIE, cookie));
        });
    }
}
