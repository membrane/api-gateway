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

package com.predic8.membrane.tutorials.security;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static org.hamcrest.Matchers.containsString;

/**
 * Runs the NTLM tutorial without Docker: a stub on the port of the container answers the handshake. It accepts only
 * the user of the tutorial with the right password.
 */
public class NtlmBackendAuthenticationTutorialTest extends AbstractSecurityTutorialTest {

    private static final int BACKEND_PORT = 8111;
    private static final String CHALLENGE = Base64.getEncoder().encodeToString(ByteBuffer.allocate(32).order(LITTLE_ENDIAN)
            .put("NTLMSSP\0".getBytes(US_ASCII))
            .putInt(2) // message type
            .putShort((short) 0).putShort((short) 0).putInt(32) // empty target name
            .putInt(0x201) // flags: NEGOTIATE_UNICODE, NEGOTIATE_NTLM
            .put(new byte[8]) // server challenge
            .array());
    /**
     * NTLMv1 response to the challenge for the password "secret". The challenge is fixed, so it depends on the password only.
     */
    private static final byte[] RESPONSE_FOR_SECRET = HexFormat.of().parseHex("aabeb91d8475c63af8b845fe2a4c4af949931c4cf8a92578");

    private final Set<InetSocketAddress> challengedConnections = ConcurrentHashMap.newKeySet();
    private HttpServer backend;

    @Override
    protected String getTutorialYaml() {
        return "80-NTLM-Backend-Authentication.yaml";
    }

    @BeforeEach
    void startBackend() throws IOException {
        backend = HttpServer.create(new InetSocketAddress(BACKEND_PORT), 0);
        backend.createContext("/", this::answer);
        backend.start();
    }

    @AfterEach
    void stopBackend() {
        backend.stop(0);
    }

    @Test
    void authenticatesAtTheBackend() {
        // @formatter:off
        when()
            .get("http://localhost:%d".formatted(BACKEND_PORT))
        .then()
            .statusCode(401)
            .header("WWW-Authenticate", "NTLM");

        given()
            .header("X-Username", "alice")
            .header("X-Password", "secret")
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(200)
            .body(containsString("You're in!"));
        // @formatter:on
    }

    @Test
    void rejectsWrongPassword() {
        // @formatter:off
        given()
            .header("X-Username", "alice")
            .header("X-Password", "wrong")
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(401);
        // @formatter:on
    }

    @Test
    void rejectsUnknownUserAndMissingCredentials() {
        // @formatter:off
        given()
            .header("X-Username", "bob")
            .header("X-Password", "secret")
        .when()
            .get("http://localhost:2000")
        .then()
            .statusCode(401);

        when()
            .get("http://localhost:2000")
        .then()
            .statusCode(401);
        // @formatter:on
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final var authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null) {
            respond(exchange, 401, "NTLM");
            return;
        }
        final var message = ByteBuffer.wrap(Base64.getDecoder().decode(authorization.substring("NTLM ".length()))).order(LITTLE_ENDIAN);
        if (message.getInt(8) == 1) {
            challengedConnections.add(exchange.getRemoteAddress());
            respond(exchange, 401, "NTLM " + CHALLENGE);
            return;
        }
        // NTLM authenticates a connection: the answer counts only on the one that was challenged.
        if (challengedConnections.remove(exchange.getRemoteAddress()) && isAliceWithSecret(message))
            respond(exchange, 200, null);
        else
            respond(exchange, 401, "NTLM");
    }

    private static boolean isAliceWithSecret(final ByteBuffer message) {
        return "alice".equals(new String(getField(message, 36), UTF_16LE))
                && Arrays.equals(RESPONSE_FOR_SECRET, getField(message, 20));
    }

    /**
     * Reads a field of an authenticate message, e.g. the NTLM response at offset 20 or the user name at offset 36: its
     * length is at the offset, its position 4 bytes later.
     */
    private static byte[] getField(final ByteBuffer message, final int offset) {
        final var field = new byte[message.getShort(offset)];
        message.get(message.getInt(offset + 4), field);
        return field;
    }

    private static void respond(final HttpExchange exchange, final int status, final String challenge) throws IOException {
        if (challenge != null)
            exchange.getResponseHeaders().set("WWW-Authenticate", challenge);
        final var body = (status == 200 ? "You're in!" : "Unauthorized").getBytes(US_ASCII);
        exchange.sendResponseHeaders(status, body.length);
        try (final var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
