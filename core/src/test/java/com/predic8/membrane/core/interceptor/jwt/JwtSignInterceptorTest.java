/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.interceptor.jwt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.predic8.membrane.core.exchange.Exchange;
import com.predic8.membrane.core.http.ReadingBodyException;
import com.predic8.membrane.core.interceptor.session.JwtSessionManager;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.JsonLimits;
import com.predic8.membrane.core.util.json.JsonReadLimits;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.predic8.membrane.core.http.Header.CONTENT_ENCODING;
import static com.predic8.membrane.core.http.MimeType.APPLICATION_JSON;
import static com.predic8.membrane.core.http.Request.post;
import static com.predic8.membrane.core.http.Response.ok;
import static com.predic8.membrane.core.interceptor.Outcome.ABORT;
import static com.predic8.membrane.core.interceptor.Outcome.CONTINUE;
import static org.jose4j.jwk.JsonWebKey.OutputControlLevel.INCLUDE_PRIVATE;
import static org.junit.jupiter.api.Assertions.*;

class JwtSignInterceptorTest {

    private static final ObjectMapper om = new ObjectMapper();

    private static RsaJsonWebKey key;

    private DummyTestRouter router;
    private JwtSignInterceptor interceptor;

    @BeforeAll
    static void createKey() throws Exception {
        key = RsaJwkGenerator.generateJwk(2048);
        key.setKeyId("membrane");
    }

    @BeforeEach
    void setUp() {
        final var jwk = new JwtSessionManager.Jwk();
        jwk.setContent(key.toJson(INCLUDE_PRIVATE));
        router = new DummyTestRouter();
        interceptor = new JwtSignInterceptor();
        interceptor.setJwk(jwk);
        interceptor.init(router);
    }

    @AfterEach
    void resetLimits() {
        JsonReadLimits.reset();
    }

    @Test
    void signsRequest() throws Exception {
        final var exc = request("{\"sub\":\"alice\"}");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSignedForAlice(verifiedPayload(exc.getRequest().getBodyAsStringDecoded()));
    }

    @Test
    void signsResponse() throws Exception {
        final var exc = response("{\"sub\":\"alice\"}");

        assertEquals(CONTINUE, interceptor.handleResponse(exc));

        assertSignedForAlice(verifiedPayload(exc.getResponse().getBodyAsStringDecoded()));
    }

    @Test
    void storesTokenInProperty() throws Exception {
        interceptor.setProperty("token");
        final var exc = request("{\"sub\":\"alice\"}");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        assertSignedForAlice(verifiedPayload(exc.getProperty("token", String.class)));
        assertEquals("{\"sub\":\"alice\"}", exc.getRequest().getBodyAsStringDecoded());
    }

    @Test
    void signsDecimalsAsSent() throws Exception {
        final var exc = request("{\"amount\":0.1234567890123456789,\"price\":2.50}");

        assertEquals(CONTINUE, interceptor.handleRequest(exc));

        final var payload = verifiedPayload(exc.getRequest().getBodyAsStringDecoded());
        assertTrue(payload.startsWith("{\"amount\":0.1234567890123456789,\"price\":2.50,"), payload);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "[1, 2]  | an array",
            "42      | a number",
            "'\"a\"' | a string",
            "true    | a boolean",
            "null    | null",
            "''      | empty",
            "'  '    | empty"
    })
    void rejectsRequestThatIsNotAnObject(String body, String found) throws Exception {
        final var exc = request(body);

        assertEquals(ABORT, interceptor.handleRequest(exc));

        final var problem = assertProblem(exc, 400, "user");
        assertEquals("The body of the request must be a JSON object to be signed, but it is %s."
                .formatted(found), problem.get("detail").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\":", "{\"a\":1} {\"b\":2}", "{\"a\":1}]", "hello"})
    void rejectsRequestThatIsNotOneJsonValue(String body) throws Exception {
        final var exc = request(body);

        assertEquals(ABORT, interceptor.handleRequest(exc));

        final var problem = assertProblem(exc, 400, "user");
        assertEquals("The body of the request must be a JSON object to be signed, but it is not valid JSON.", problem.get("detail").asText());
        assertTrue(problem.get("reason").asText().contains("line 1, column"), problem.toString());
    }

    @Test
    void rejectsRequestBeyondJsonLimits() throws Exception {
        final var limits = new JsonLimits();
        limits.setMaxDepth(2);
        JsonReadLimits.apply(limits);

        assertEquals(CONTINUE, interceptor.handleRequest(request("{\"a\":{}}")));

        final var exc = request("{\"a\":{\"b\":{}}}");
        assertEquals(ABORT, interceptor.handleRequest(exc));
        assertProblem(exc, 400, "user");
    }

    @Test
    void requestProblemIsExplainedInProduction() throws Exception {
        router.getConfiguration().setProduction(true);
        final var exc = request("[1]");

        assertEquals(ABORT, interceptor.handleRequest(exc));

        assertTrue(assertProblem(exc, 400, "user").get("detail").asText().contains("must be a JSON object"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[1, 2]", "", "{\"a\":", "{\"a\":1} {\"b\":2}"})
    void rejectsInvalidResponse(String body) throws Exception {
        final var exc = response(body);

        assertEquals(ABORT, interceptor.handleResponse(exc));

        assertTrue(assertProblem(exc, 500, "internal").get("detail").asText()
                .startsWith("The body of the response must be a JSON object to be signed, but it is "));
    }

    @Test
    void responseProblemIsHiddenInProduction() throws Exception {
        router.getConfiguration().setProduction(true);
        final var exc = response("[1]");

        assertEquals(ABORT, interceptor.handleResponse(exc));

        assertFalse(assertProblem(exc, 500, "internal").toString().contains("JSON object"));
    }

    /**
     * The FlowController answers these, with 400 for a request and 502 for a response.
     */
    @Test
    void undecodableBodyIsLeftToTheFlowController() throws Exception {
        final var exc = request("not gzip");
        exc.getRequest().getHeader().setValue(CONTENT_ENCODING, "gzip");

        assertThrows(ReadingBodyException.class, () -> interceptor.handleRequest(exc));
    }

    private static Exchange request(String body) throws Exception {
        return post("/token").contentType(APPLICATION_JSON).body(body).buildExchange();
    }

    private static Exchange response(String body) throws Exception {
        final var exc = post("/token").buildExchange();
        exc.setResponse(ok(body).contentType(APPLICATION_JSON).build());
        return exc;
    }

    private static JsonNode assertProblem(Exchange exc, int status, String type) throws Exception {
        assertEquals(status, exc.getResponse().getStatusCode());
        final var problem = om.readTree(exc.getResponse().getBodyAsStringDecoded());
        assertEquals("https://membrane-api.io/problems/" + type, problem.get("type").asText());
        return problem;
    }

    private static void assertSignedForAlice(String payload) throws Exception {
        final var claims = om.readTree(payload);
        assertEquals("alice", claims.get("sub").asText());
        final var issuedAt = claims.get("iat").asLong();
        assertEquals(issuedAt + 300, claims.get("exp").asLong());
        assertEquals(issuedAt - 120, claims.get("nbf").asLong());
    }

    private static String verifiedPayload(String token) throws Exception {
        final var jws = new JsonWebSignature();
        jws.setCompactSerialization(token);
        jws.setKey(key.getRsaPublicKey());
        assertTrue(jws.verifySignature());
        return jws.getPayload();
    }
}
