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

package com.predic8.membrane.tutorials.ssl_tls;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.security.cert.X509Certificate;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class DebuggingTutorialTest extends AbstractSslTlsTutorialTest {

    @Override
    protected String getTutorialYaml() {
        return "50-Debugging.yaml";
    }

    @Test
    void respondsOverTls() {
        // @formatter:off
        given()
            .relaxedHTTPSValidation()
        .when()
            .get("https://localhost:8443")
        .then()
            .statusCode(200)
            .body(equalTo("TLS works!"));
        // @formatter:on
    }

    @Test
    void acceptsTls13Client() throws Exception {
        assertEquals("TLSv1.3", handshake("TLSv1.3"));
    }

    @Test
    void rejectsTls12Client() {
        assertThrows(SSLHandshakeException.class, () -> handshake("TLSv1.2"));
    }

    @Test
    void reportsUntrustedBackendCertificate() {
        // @formatter:off
        given()
        .when()
            .get("http://localhost:2000/untrusted")
        .then()
            .statusCode(500)
            .body("message", containsString("unable to find valid certification path"));
        // @formatter:on
    }

    /**
     * @return the negotiated protocol version
     */
    private static String handshake(String protocol) throws Exception {
        final var context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{new TrustAll()}, null);
        try (var socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", 8443)) {
            socket.setEnabledProtocols(new String[]{protocol});
            socket.startHandshake();
            return socket.getSession().getProtocol();
        }
    }

    private static class TrustAll implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
