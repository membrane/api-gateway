/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.cors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Response;
import com.predic8.membrane.core.interceptor.headerfilter.HeaderFilterInterceptor;
import com.predic8.membrane.core.interceptor.headerfilter.HeaderFilterRule;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.util.CollectionsUtil;
import com.predic8.membrane.core.util.ConfigurationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.URISyntaxException;
import java.util.List;
import java.util.Set;

import static com.predic8.membrane.core.http.Header.COOKIE;
import static com.predic8.membrane.core.http.Header.ORIGIN;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_PROBLEM_JSON;
import static com.predic8.membrane.core.http.Request.*;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static com.predic8.membrane.core.interceptor.Outcome.RETURN;
import static com.predic8.membrane.core.interceptor.cors.AbstractCORSHandler.NULL_STRING;
import static com.predic8.membrane.core.interceptor.cors.CorsInterceptor.WILDCARD;
import static com.predic8.membrane.core.interceptor.cors.CorsTestUtil.getAccessControlAllowHeaderNames;
import static java.util.Collections.emptySet;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.HttpHeaders.*;

class CorsInterceptorTest {

    ObjectMapper om = new ObjectMapper();

    CorsInterceptor i;

    @BeforeEach
    void setup() {
        i = new CorsInterceptor();
    }

    @Nested
    class HelperMethods {

        @Test
        void parseOriginSpaces() {
            i.setOrigins("http://foo.example.com http://bar.example.com http://baz.example.com");
            assertEquals(Set.of("http://foo.example.com", "http://bar.example.com", "http://baz.example.com"), i.getAllowedOrigins());
        }

        @Test
        void parseMethodSpaces() {
            i.setMethods("GET, POST");
            assertEquals(Set.of("GET", "POST"), i.getMethods());
        }

        @Test
        void parseHeaderSpaces() {
            i.setHeaders("foo bar baz");
            assertEquals(Set.of("foo", "bar", "baz"), i.getAllowedHeaders());
        }

        @Test
        void credentialsWithOriginWildcard() {
            i.setCredentials(true);
            i.setOrigins(WILDCARD);
            assertThrows(ConfigurationException.class, () -> i.init());

            i.setOrigins("null http://membrane-api.io *");
            assertThrows(ConfigurationException.class, () -> i.init());
        }

        @Test
        void credentialsWithAllowAll() {
            i.setAllowAll(true);
            i.setCredentials(true);
            i.setOrigins("https://trusted.example.com");
            assertThrows(ConfigurationException.class, () -> i.init());
        }

        @Test
        void invalidOriginIsRejected() {
            assertThrows(ConfigurationException.class, () -> i.setOrigins("https://trusted.example.com ftp:/invalid"));
        }

        @Test
        void invalidOriginKeepsPreviousOrigins() {
            i.setOrigins("https://trusted.example.com");
            assertThrows(ConfigurationException.class, () -> i.setOrigins("not-an-origin"));
            assertEquals(Set.of("https://trusted.example.com"), i.getAllowedOrigins());
        }
    }

    @Nested
    class NonPreflight {

        /**
         * Nothing should be added to the response header
         */
        @Test
        void withoutOrigin() throws URISyntaxException {
            Exchange exc = callInterceptors(get("/public").buildExchange());

            assertNull(getAllowOrigin(exc));
            assertEquals(emptySet(), getAccessControlAllowHeaderNames(exc.getResponse().getHeader()));
        }

        @Test
        void allowedOrigin() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com");

            Exchange exc = callInterceptors(get("/foo")
                    .header(ORIGIN, "https://trusted.example.com")
                    .buildExchange());

            Header h = exc.getResponse().getHeader();

            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN));
            checkAllowOrigin(h, "https://trusted.example.com");
            assertEquals(ORIGIN, h.getFirstValue(VARY));
            assertNull(h.getFirstValue(ACCESS_CONTROL_MAX_AGE));
        }

        @Test
        void disallowedOrigin() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com"); // Overwrite default *

            Exchange exc = callInterceptors(get("/foo")
                    .header(ORIGIN, "https://untrusted.example.com")
                    .buildExchange());

            Header header = exc.getResponse().getHeader();

            checkAllowHeaders(header, emptySet());
        }

        /**
         * Browser will send a preflight. Next call is the post as tested here
         */
        @Test
        void postAfterPreflight() throws Exception {
            Exchange exc = callInterceptors(post("/foo")
                    .contentType(APPLICATION_JSON)
                    .header(ORIGIN, "http://trusted.example.com")
                    .buildExchange());

            assertEquals(200, exc.getResponse().getStatusCode());

            Header h = exc.getResponse().getHeader();

            checkAllowOrigin(h, WILDCARD);
            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN));
        }

        @Test
        void allowAll() throws URISyntaxException {
            i.setAllowAll(true);

            Exchange exc = callInterceptors(post("/test")
                    .header(ORIGIN, "https://evil.example.com")
                    .buildExchange());

            // Returning WILDCARD is on purpose!
            assertEquals(WILDCARD, getAllowOrigin(exc));
        }

        @Test
        void exposeHeaders() throws URISyntaxException {
            i.setAllowAll(true);
            i.setExposeHeaders("X-Request-ID, ETag");

            Exchange exc = callInterceptors(get("/foo")
                    .header(ORIGIN, "https://untrusted.example.com")
                    .buildExchange());

            assertEquals(CONTINUE, i.handleRequest(exc));
            exc.setResponse(ok("OK")
                    .header("X-Request-ID", "99")
                    .header("ETag", "32443")
                    .build());
            assertEquals(CONTINUE, i.handleResponse(exc));

            Header h = exc.getResponse().getHeader();
            assertEquals("x-request-id, etag", h.getFirstValue(ACCESS_CONTROL_EXPOSE_HEADERS));

            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN));
        }

    }

    /**
     * Whether a response carries Access-Control-Allow-Origin depends on the request's Origin, so a shared cache
     * must keep the responses apart by Origin. The Vary values of the backend stay.
     */
    @Nested
    class Vary {

        @Test
        void withoutOrigin() throws URISyntaxException {
            assertEquals(List.of(ORIGIN), varyOf(callInterceptors(get("/foo").buildExchange())));
        }

        @Test
        void allowedOrigin() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com");
            final var exc = callInterceptors(get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange());
            assertEquals(List.of(ORIGIN), varyOf(exc));
        }

        @Test
        void disallowedOrigin() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com");
            final var exc = callInterceptors(get("/foo").header(ORIGIN, "https://untrusted.example.com").buildExchange());
            assertEquals(List.of(ORIGIN), varyOf(exc));
        }

        @Test
        void backendValuesKept() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com");
            final var exc = callInterceptors(get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange(),
                    ok("OK").header(VARY, "Accept-Encoding, Authorization").header(VARY, "Cookie").build());
            assertEquals(List.of("Accept-Encoding", "Authorization", "Cookie", ORIGIN), varyOf(exc));
        }

        @Test
        void originFromBackendNotRepeated() throws URISyntaxException {
            final var exc = callInterceptors(get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange(),
                    ok("OK").header(VARY, "Accept, origin").build());
            assertEquals(List.of("Accept", "origin"), varyOf(exc));
        }

        @Test
        void starFromBackendKept() throws URISyntaxException {
            final var exc = callInterceptors(get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange(),
                    ok("OK").header(VARY, "*").build());
            assertEquals(List.of("*"), varyOf(exc));
        }

        @Test
        void allowedPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            assertEquals(List.of(ORIGIN), varyOf(makePreflight(createPreflight("https://trusted.example.com", METHOD_POST))));
        }

        @Test
        void rejectedPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            assertEquals(List.of(ORIGIN), varyOf(makePreflight(createPreflight("https://untrusted.example.com", METHOD_POST), 403)));
        }

        private static List<String> varyOf(Exchange exc) {
            return exc.getResponse().getHeader().getSingleValues(VARY).toList();
        }
    }

    /**
     * The backend or the cors of an internal API has already set CORS headers. For an origin this cors does not
     * allow, they must not reach the browser.
     */
    @Nested
    class GrantsSetFurtherIn {

        @BeforeEach
        void restrictOrigins() {
            i.setOrigins("https://trusted.example.com");
        }

        @Test
        void removedForDisallowedOrigin() throws URISyntaxException {
            checkNoGrants(callInterceptors(get("/foo").header(ORIGIN, "https://untrusted.example.com").buildExchange(),
                    responseWithGrants()));
        }

        @Test
        void removedForNullOrigin() throws URISyntaxException {
            checkNoGrants(callInterceptors(get("/foo").header(ORIGIN, NULL_STRING).buildExchange(), responseWithGrants()));
        }

        /**
         * The wildcard, which is the default, does not include null. A preflight is rejected, too.
         */
        @Test
        void removedForNullOriginWithWildcard() throws URISyntaxException {
            i.setOrigins(WILDCARD);
            checkNoGrants(callInterceptors(get("/foo").header(ORIGIN, NULL_STRING).buildExchange(), responseWithGrants()));
        }

        @Test
        void nullOriginAllowedInAdditionToWildcard() throws URISyntaxException {
            i.setOrigins("* null");
            assertEquals(WILDCARD, getAllowOrigin(callInterceptors(
                    get("/foo").header(ORIGIN, NULL_STRING).buildExchange(), responseWithGrants())));
        }

        @Test
        void removedFromAbortedResponse() throws URISyntaxException {
            i.init();
            final var exc = get("/foo").header(ORIGIN, "https://untrusted.example.com").buildExchange();
            assertEquals(CONTINUE, i.handleRequest(exc));
            exc.setResponse(responseWithGrants());
            i.handleAbort(exc);
            checkNoGrants(exc);
        }

        @Test
        void replacedForAllowedOrigin() throws URISyntaxException {
            final var exc = callInterceptors(get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange(),
                    responseWithGrants());
            assertEquals(List.of("https://trusted.example.com"),
                    exc.getResponse().getHeader().getSingleValues(ACCESS_CONTROL_ALLOW_ORIGIN).toList());
        }

        @Test
        void keptWithoutOrigin() throws URISyntaxException {
            assertEquals(WILDCARD, getAllowOrigin(callInterceptors(get("/foo").buildExchange(), responseWithGrants())));
        }

        /**
         * The request may have had credentials that a plugin removed before it went to the backend.
         */
        @Test
        void credentialsRemovedIfNotConfigured() throws URISyntaxException {
            assertNull(allowCredentialsOf(callInterceptors(
                    get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange(), responseWithGrants())));
        }

        @Test
        void credentialsKeptIfConfigured() throws URISyntaxException {
            i.setCredentials(true);
            assertEquals("true", allowCredentialsOf(callInterceptors(
                    get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange(), responseWithGrants())));
        }

        private static String allowCredentialsOf(Exchange exc) {
            return exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS);
        }

        private static Response responseWithGrants() {
            return ok("OK")
                    .header(ACCESS_CONTROL_ALLOW_ORIGIN, WILDCARD)
                    .header(ACCESS_CONTROL_ALLOW_CREDENTIALS, "true")
                    .header(ACCESS_CONTROL_EXPOSE_HEADERS, "X-Request-ID")
                    .header("X-Request-ID", "99")
                    .build();
        }

        private static void checkNoGrants(Exchange exc) {
            final var h = exc.getResponse().getHeader();
            checkAllowHeaders(h, emptySet());
            assertNull(h.getFirstValue(ACCESS_CONTROL_EXPOSE_HEADERS));
            assertEquals("99", h.getFirstValue("X-Request-ID"));
            assertEquals(List.of(ORIGIN), h.getSingleValues(VARY).toList());
        }
    }

    /**
     * A plugin after cors changes the Origin of the request, e.g. to hide it from the backend. The browser still
     * checks the response against the origin it has sent.
     */
    @Nested
    class OriginChangedAfterCors {

        private static final String TRUSTED = "https://trusted.example.com";
        private static final String UNTRUSTED = "https://untrusted.example.com";

        @BeforeEach
        void restrictOrigins() {
            i.setOrigins(TRUSTED);
            i.init();
        }

        @Test
        void removedDisallowedOrigin() throws URISyntaxException {
            final var exc = requestFrom(UNTRUSTED);
            removeOrigin(exc);
            GrantsSetFurtherIn.checkNoGrants(respond(exc));
        }

        @Test
        void removedAllowedOrigin() throws URISyntaxException {
            final var exc = requestFrom(TRUSTED);
            removeOrigin(exc);
            assertEquals(TRUSTED, getAllowOrigin(respond(exc)));
        }

        @Test
        void removedDisallowedOriginAborted() throws URISyntaxException {
            final var exc = requestFrom(UNTRUSTED);
            removeOrigin(exc);
            exc.setResponse(GrantsSetFurtherIn.responseWithGrants());
            i.handleAbort(exc);
            GrantsSetFurtherIn.checkNoGrants(exc);
        }

        @Test
        void disallowedOriginReplacedWithAllowed() throws URISyntaxException {
            final var exc = requestFrom(UNTRUSTED);
            exc.getRequest().getHeader().setValue(ORIGIN, TRUSTED);
            GrantsSetFurtherIn.checkNoGrants(respond(exc));
        }

        @Test
        void addedOriginIsNotTheClients() throws URISyntaxException {
            final var exc = get("/foo").buildExchange();
            assertEquals(CONTINUE, i.handleRequest(exc));
            exc.getRequest().getHeader().setValue(ORIGIN, UNTRUSTED);
            assertEquals(WILDCARD, getAllowOrigin(respond(exc)));
        }

        /**
         * With internal routing, several cors run on the same exchange. Each one decides on the origin it has seen.
         */
        @Test
        void nestedCorsSeesReplacedOrigin() throws URISyntaxException {
            final var replaced = "https://gateway.example.com";
            final var inner = new CorsInterceptor();
            inner.setOrigins(replaced);
            inner.init();

            final var exc = requestFrom(TRUSTED);
            exc.getRequest().getHeader().setValue(ORIGIN, replaced);
            assertEquals(CONTINUE, inner.handleRequest(exc));
            removeOrigin(exc);

            exc.setResponse(ok("OK").build());
            assertEquals(CONTINUE, inner.handleResponse(exc));
            assertEquals(replaced, getAllowOrigin(exc));
            assertEquals(CONTINUE, i.handleResponse(exc));
            assertEquals(TRUSTED, getAllowOrigin(exc));
        }

        @Test
        void firstPassCountsIfSameCorsRunsTwice() throws URISyntaxException {
            final var exc = requestFrom(UNTRUSTED);
            removeOrigin(exc);
            assertEquals(CONTINUE, i.handleRequest(exc));
            GrantsSetFurtherIn.checkNoGrants(respond(exc));
        }

        /**
         * E.g. a cors inside of a response element
         */
        @Test
        void corsOnlyInResponseFlow() throws URISyntaxException {
            GrantsSetFurtherIn.checkNoGrants(respond(get("/foo").header(ORIGIN, UNTRUSTED).buildExchange()));
        }

        private Exchange requestFrom(String origin) throws URISyntaxException {
            final var exc = get("/foo").header(ORIGIN, origin).buildExchange();
            assertEquals(CONTINUE, i.handleRequest(exc));
            return exc;
        }

        private static void removeOrigin(Exchange exc) {
            final var filter = new HeaderFilterInterceptor();
            filter.setFilterRules(List.of(HeaderFilterRule.remove(ORIGIN)));
            assertEquals(CONTINUE, filter.handleRequest(exc));
            assertNull(exc.getRequest().getHeader().getFirstValue(ORIGIN));
        }

        private Exchange respond(Exchange exc) {
            exc.setResponse(GrantsSetFurtherIn.responseWithGrants());
            assertEquals(CONTINUE, i.handleResponse(exc));
            return exc;
        }
    }

    /**
     * The flow is aborted after cors, e.g. with a 502 when the backend is unreachable. The browser can only read
     * the error if it carries the CORS headers.
     */
    @Nested
    class Abort {

        @Test
        void allowedOrigin() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com");
            final var exc = abortAfterCors(get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange());
            final var h = exc.getResponse().getHeader();
            checkAllowOrigin(h, "https://trusted.example.com");
            assertEquals(List.of(ORIGIN), h.getSingleValues(VARY).toList());
        }

        @Test
        void disallowedOrigin() throws URISyntaxException {
            i.setOrigins("https://trusted.example.com");
            final var exc = abortAfterCors(get("/foo").header(ORIGIN, "https://untrusted.example.com").buildExchange());
            final var h = exc.getResponse().getHeader();
            checkAllowHeaders(h, emptySet());
            assertEquals(List.of(ORIGIN), h.getSingleValues(VARY).toList());
        }

        @Test
        void withoutOrigin() throws URISyntaxException {
            final var exc = abortAfterCors(get("/foo").buildExchange());
            final var h = exc.getResponse().getHeader();
            assertNull(getAllowOrigin(exc));
            assertEquals(List.of(ORIGIN), h.getSingleValues(VARY).toList());
        }

        @Test
        void noResponse() throws URISyntaxException {
            i.init();
            final var exc = get("/foo").header(ORIGIN, "https://trusted.example.com").buildExchange();
            assertEquals(CONTINUE, i.handleRequest(exc));
            assertDoesNotThrow(() -> i.handleAbort(exc));
            assertNull(exc.getResponse());
        }

        private Exchange abortAfterCors(Exchange exc) {
            i.init();
            assertEquals(CONTINUE, i.handleRequest(exc));
            exc.setResponse(Response.badGateway("Backend unreachable").build());
            i.handleAbort(exc);
            return exc;
        }
    }

    @Nested
    class NonPreflightCredentials {

        @Test
        void credentialsCookie() throws URISyntaxException {
            i.setOrigins("http://trusted.example.com");
            i.setCredentials(true);

            Exchange exc = callInterceptors(get("/foo")
                    .header(ORIGIN, "http://trusted.example.com")
                    .header(COOKIE, "sessionid=123")
                    .buildExchange());

            Header h = exc.getResponse().getHeader();

            // Important: The server must not respond with Access-Control-Allow-Origin: * when credentials are used.
            assertEquals("http://trusted.example.com", h.getFirstValue(ACCESS_CONTROL_ALLOW_ORIGIN));
            assertEquals("true", h.getFirstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS));

            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_CREDENTIALS));

        }

        @Test
        void credentialsAuthorization() throws URISyntaxException {
            i.setOrigins("http://trusted.example.com");
            i.setCredentials(true);

            Exchange exc = callInterceptors(get("/foo")
                    .header(ORIGIN, "http://trusted.example.com")
                    .header(AUTHORIZATION, "Bearer 123")
                    .buildExchange());

            Header h = exc.getResponse().getHeader();

            // Important: The server must not respond with Access-Control-Allow-Origin: * when credentials are used.
            assertEquals("http://trusted.example.com", h.getFirstValue(ACCESS_CONTROL_ALLOW_ORIGIN));
            assertEquals("true", h.getFirstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS));

            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_CREDENTIALS));

        }

        /**
         * E.g. a login: the browser has no cookie yet, but only accepts the one from the response with the grant.
         */
        @Test
        void credentialsAllowedWithoutCredentialsInRequest() throws URISyntaxException {
            i.setOrigins("http://trusted.example.com");
            i.setCredentials(true);

            final var exc = callInterceptors(get("/foo").header(ORIGIN, "http://trusted.example.com").buildExchange());

            assertEquals("true", exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS));
        }

        @Test
        void noCredentialsHeaderIfNotConfigured() throws URISyntaxException {
            i.setOrigins("http://trusted.example.com");

            final var exc = callInterceptors(get("/foo")
                    .header(ORIGIN, "http://trusted.example.com")
                    .header(COOKIE, "sessionid=123")
                    .buildExchange());

            checkAllowHeaders(exc.getResponse().getHeader(), Set.of(ACCESS_CONTROL_ALLOW_ORIGIN));
        }
    }

    @Nested
    class Preflight {

        /**
         * Browsers never send credentials with a preflight, but need the grant to send them with the actual request.
         */
        @Test
        void credentialsAllowedPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.setCredentials(true);

            final var exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST));

            assertEquals("true", exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS));
        }

        @Test
        void allowAllWithHeaderPreflight() throws Exception {
            i.setAllowAll(true);
            i.init();

            Exchange exc = makePreflight(createPreflight("https://evil.example.com", METHOD_POST)
                    .header(ACCESS_CONTROL_REQUEST_HEADERS, "X-Foo"));

            Header h = exc.getResponse().getHeader();

            assertEquals(METHOD_POST, getAllowMethods(exc));
            assertTrue(getAllowHeaders(exc).contains("X-Foo"));
            assertEquals(WILDCARD, getAllowOrigin(exc));

            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_METHODS, ACCESS_CONTROL_ALLOW_HEADERS));

            assertNotNull(h.getFirstValue(ACCESS_CONTROL_MAX_AGE));
        }

        @Test
        void allowHeadersKeepConfiguredOrder() throws Exception {
            i.setOrigins("https://example.com");
            i.setMethods("GET, POST");
            i.setHeaders("Content-Type, X-Foo, X-Bar, Authorization, Accept");
            i.init();

            final var exc = makePreflight(createPreflight("https://example.com", METHOD_POST)
                    .header(ACCESS_CONTROL_REQUEST_HEADERS, "X-Foo"));

            assertEquals("content-type, x-foo, x-bar, authorization, accept", getAllowHeaders(exc));
        }

        @Test
        void explicitlyAllowedNullOriginPreflight() throws Exception {
            i.init();
            i.setOrigins("http://foo.example.com https://bar.example.com null");

            Exchange exc = makePreflight(createPreflight("null", METHOD_POST));

            Header h = exc.getResponse().getHeader();
            System.out.println("h = " + h);

            assertEquals(METHOD_POST, getAllowMethods(exc));
            assertEquals(NULL_STRING, getAllowOrigin(exc));
            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_METHODS));
        }

        @Test
        void originNullNotAllowedPreflight() throws Exception {
            i.init();
            Exchange exc = makePreflight(createPreflight("null", METHOD_POST), 403);

            assertEquals(APPLICATION_PROBLEM_JSON, exc.getResponse().getHeader().getContentType());

            JsonNode jn = om.readTree(exc.getResponse().getBodyAsStringDecoded());
            assertEquals("https://membrane-api.io/problems/security/origin-not-allowed", jn.get("type").asText());

            Header h = exc.getResponse().getHeader();
            checkAllowHeaders(h, emptySet());
        }

        @Test
        void returnOnlyRequestedMethodPreflight() throws Exception {
            i.init();

            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST));

            Header h = exc.getResponse().getHeader();

            checkAllowOrigin(h, WILDCARD);
            assertEquals("POST", getAllowMethods(exc));
            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_METHODS));
        }


        @Test
        void requestAllowedOriginPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.init();

            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST));

            Header h = exc.getResponse().getHeader();

            checkAllowOrigin(h, "https://trusted.example.com");
            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_METHODS));
        }

        /**
         * Normal OPTIONS request
         *
         * @throws URISyntaxException
         */
        @Test
        void withoutOriginPreflight() throws Exception {
            i.init();

            // Request without origin on purpose!
            Exchange exc = options("/test").header(ACCESS_CONTROL_REQUEST_METHOD, METHOD_POST).buildExchange();

            // Call handleRequest in test on purpose!
            assertEquals(CONTINUE, i.handleRequest(exc));

            assertNull(exc.getResponse());
        }

        @Test
        void wildcardOriginWithCredentialsShouldBeRejectedPreflight() {
            i.setOrigins(WILDCARD);
            i.setCredentials(true);
            assertThrows(ConfigurationException.class, () -> i.init());
        }


        @Test
        void disallowedHeaderPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.init();

            Exchange exc = makePreflight(createPreflight("https://any.example.com", METHOD_POST).header("X-Not-Allowed", "Bar"), 403);

            JsonNode jn = om.readTree(exc.getResponse().getBodyAsStringDecoded());
            assertEquals("https://membrane-api.io/problems/security/origin-not-allowed", jn.get("type").asText());

            Header h = exc.getResponse().getHeader();
            checkAllowHeaders(h, emptySet());
        }

        @Test
        void disallowedHeaderPreflightDetailNamesRejectedHeader() throws Exception {
            i.setOrigins("https://app.example.com");
            i.setMethods(METHOD_POST);
            i.setHeaders("X-Allowed");
            i.init();

            Exchange exc = makePreflight(createPreflight("https://app.example.com", METHOD_POST, "X-Not-Allowed"), 403);

            assertEquals(APPLICATION_PROBLEM_JSON, exc.getResponse().getHeader().getContentType());
            JsonNode jn = om.readTree(exc.getResponse().getBodyAsStringDecoded());
            assertEquals("https://membrane-api.io/problems/security/headers-not-allowed", jn.get("type").asText());
            assertEquals("Not allowed by CORS policy: headers: X-Not-Allowed", jn.get("detail").asText());
        }

        @Test
        void productionShowsDetail() throws Exception {
            i.setOrigins("https://app.example.com");
            i.init(DummyTestRouter.productionRouter());

            final var exc = createPreflight("https://other.example.com", METHOD_POST).buildExchange();
            assertEquals(RETURN, i.handleRequest(exc));

            assertEquals(403, exc.getResponse().getStatusCode());
            final var jn = om.readTree(exc.getResponse().getBodyAsStringDecoded());
            assertEquals("Not allowed by CORS policy: origin: https://other.example.com", jn.get("detail").asText());
        }

        @Test
        void allowedHeaderPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.setHeaders("X-Bar X-Foo X-Zoo");
            i.init();

            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST, "X-Foo"));

            Header h = exc.getResponse().getHeader();

            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_METHODS, ACCESS_CONTROL_ALLOW_HEADERS));
        }

        @Test
        void multipleMethodPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.setMethods("PUT, POST, DELETE, PATCH");
            i.init();

            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST));

            Header h = exc.getResponse().getHeader();
            assertEquals(METHOD_POST, getAllowMethods(exc));
            checkAllowHeaders(h, Set.of(ACCESS_CONTROL_ALLOW_ORIGIN, ACCESS_CONTROL_ALLOW_METHODS));

        }


        @Test
        void disallowedMethodPreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.setMethods(METHOD_PUT);
            i.init();

            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST), 403);

            JsonNode jn = om.readTree(exc.getResponse().getBodyAsStringDecoded());
            assertEquals("https://membrane-api.io/problems/security/method-not-allowed", jn.get("type").asText());

            Header h = exc.getResponse().getHeader();
            checkAllowHeaders(h, emptySet());
        }

        @Test
        void preflightContainsMaxAgePreflight() throws Exception {
            i.setOrigins("https://trusted.example.com");
            i.setMethods("POST, GET");
            i.setMaxAge(600);
            i.init();

            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST));
            assertEquals("600", getMaxAge(exc));
        }

        @Test
        void doNotExposeHeadersInPreflight() throws Exception {
            i.setExposeHeaders("X-Custom");
            Exchange exc = makePreflight(createPreflight("https://trusted.example.com", METHOD_POST));
            Header h = exc.getResponse().getHeader();
            assertNull(h.getFirstValue(ACCESS_CONTROL_EXPOSE_HEADERS));
        }

        @ParameterizedTest
        @CsvSource({
                "http://example.com,              http://example.com",
                "http://example.com/,             http://example.com",
                "http://example.com:80,           http://example.com",
                "https://example.com,             https://example.com",
                "https://sub.example.com,         https://sub.example.com",
                "https://example.com:443/,        https://example.com",
                "http://example.com:8080,         http://example.com:8080",
                "https://EXAMPLE.COM:443,         https://example.com"
        })
        void shouldNormalizeOrigins(String origin, String expected) {
            i.setOrigins(origin);
            assertEquals(expected, i.getOrigins());
        }
    }

    private Exchange makePreflight(Builder builder) {
        return makePreflight(builder, 204);
    }

    private Exchange makePreflight(Builder builder, int expectedStatus) {
        i.init(new DummyTestRouter());
        Exchange exc = builder.buildExchange();
        assertEquals(RETURN, i.handleRequest(exc));
        assertEquals(expectedStatus, exc.getResponse().getStatusCode());
        return exc;
    }

    Builder createPreflight(String origin, String method) throws Exception {
        return createPreflight(origin, method, null);
    }

    Builder createPreflight(String origin, String method, String headers) throws Exception {
        Builder exc = options("/test")
                .header(ORIGIN, origin)
                .header(ACCESS_CONTROL_REQUEST_METHOD, method);

        if (headers != null)
            exc.header(ACCESS_CONTROL_REQUEST_HEADERS, headers);
        return exc;
    }

    private static String getAllowOrigin(Exchange exc) {
        return exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    private static String getAllowMethods(Exchange exc) {
        return exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_ALLOW_METHODS);
    }

    private static String getMaxAge(Exchange exc) {
        return exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_MAX_AGE);
    }

    private static String getAllowHeaders(Exchange exc) {
        return exc.getResponse().getHeader().getFirstValue(ACCESS_CONTROL_ALLOW_HEADERS);
    }

    private Exchange callInterceptors(Exchange exc) {
        return callInterceptors(exc, ok("OK").build());
    }

    private Exchange callInterceptors(Exchange exc, Response response) {
        i.init();
        assertEquals(CONTINUE, i.handleRequest(exc));
        exc.setResponse(response);
        assertEquals(CONTINUE, i.handleResponse(exc));
        return exc;
    }

    private static void checkAllowOrigin(Header header, String origin) {
        assertEquals(origin, header.getFirstValue(ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    private static void checkAllowHeaders(Header h, Set<String> allowedHeaders) {
        assertEquals(CollectionsUtil.toLowerCaseSet(allowedHeaders), getAccessControlAllowHeaderNames(h));
    }
}
