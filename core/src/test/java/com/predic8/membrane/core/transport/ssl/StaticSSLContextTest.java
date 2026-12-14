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
package com.predic8.membrane.core.transport.ssl;

import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.config.security.TrustStore;
import com.predic8.membrane.core.router.DummyTestRouter;
import com.predic8.membrane.core.router.Router;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.InvalidParameterException;
import java.security.KeyStore;
import java.util.List;

import static com.predic8.membrane.core.transport.ssl.StaticSSLContext.openKeyStore;
import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code alias-cert.pem}/{@code alias-cert.der} (exported from {@code alias-keystore.p12}) are
 * valid 2024-08-23 through 2034-08-21 - re-export from that keystore once expired.
 */
class StaticSSLContextTest {

    private static Router router;

    @BeforeAll
    static void setUp() {
        router = new DummyTestRouter();
    }

    @AfterAll
    static void tearDown() {
        router.stop();
    }

    @Test
    void openKeyStoreLoadsPemCertificateAsTruststore() throws Exception {
        TrustStore store = new TrustStore();
        store.setType("PEM");
        store.setLocation("classpath:/alias-cert.pem");

        KeyStore ks = openKeyStore(store, null, router.getResolverMap(), router.getConfiguration().getBaseLocation());

        assertEquals(1, ks.size());
        assertNotNull(ks.getCertificate(ks.aliases().nextElement()));
    }

    @Test
    void openKeyStoreLoadsDerCertificateAsTruststore() throws Exception {
        TrustStore store = new TrustStore();
        store.setType("PEM");
        store.setLocation("classpath:/alias-cert.der");

        KeyStore ks = openKeyStore(store, null, router.getResolverMap(), router.getConfiguration().getBaseLocation());

        assertEquals(1, ks.size());
        assertNotNull(ks.getCertificate(ks.aliases().nextElement()));
    }

    @Test
    void openKeyStorePemTypeIgnoresPassword() throws Exception {
        TrustStore store = new TrustStore();
        store.setType("PEM");
        store.setLocation("classpath:/alias-cert.pem");
        store.setPassword("irrelevant");

        assertDoesNotThrow(() -> openKeyStore(store, null, router.getResolverMap(), router.getConfiguration().getBaseLocation()));
    }

    @Test
    void openKeyStoreLoadsMultiCertificatePemAsTruststore() throws Exception {
        TrustStore store = new TrustStore();
        store.setType("PEM");
        store.setLocation("classpath:/multi-cert-chain.pem");

        KeyStore ks = openKeyStore(store, null, router.getResolverMap(), router.getConfiguration().getBaseLocation());

        assertEquals(2, ks.size());
    }

    @Test
    void openKeyStoreRejectsEmptyPemTruststore() {
        TrustStore store = new TrustStore();
        store.setType("PEM");
        store.setLocation("classpath:/empty.pem");

        RuntimeException e = assertThrows(RuntimeException.class, () ->
                openKeyStore(store, null, router.getResolverMap(), router.getConfiguration().getBaseLocation()));
        assertEquals("PEM store at " + store.getLocation() + " contains no certificates.", e.getMessage());
    }

    @Test
    void openKeyStoreRejectsPemTypeForSigningKeystore() {
        com.predic8.membrane.core.config.security.KeyStore store = new com.predic8.membrane.core.config.security.KeyStore();
        store.setType("PEM");
        store.setLocation("classpath:/alias-cert.pem");

        assertThrows(InvalidParameterException.class, () ->
                openKeyStore(store, "irrelevant".toCharArray(), router.getResolverMap(), router.getConfiguration().getBaseLocation()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "[::1]", "::1"})
    void ipLiteralHostGetsNoAutomaticSni(String host) throws Exception {
        assertEquals(List.of(), serverNames(host, null));
    }

    @Test
    void dnsHostGetsAutomaticSni() throws Exception {
        assertEquals(List.of(new SNIHostName("localhost")), serverNames("localhost", null));
    }

    @Test
    void configuredSniIsKeptForIpLiteralHost() throws Exception {
        assertEquals(List.of(new SNIHostName("api.example.com")), serverNames("127.0.0.1", "api.example.com"));
    }

    /**
     * {@code setNeedClientAuth(false)} after {@code setWantClientAuth(true)} would clear the request for a certificate.
     */
    @ParameterizedTest
    @CsvSource({"want, true, false", "need, false, true"})
    void serverSocketAsksForClientCertificate(String clientAuth, boolean want, boolean need) throws Exception {
        try (var server = (SSLServerSocket) context(clientAuth).createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertEquals(want, server.getWantClientAuth());
            assertEquals(need, server.getNeedClientAuth());
        }
    }

    /**
     * {@link SSLContext#wrap} does the handshake on ports with several certificates.
     */
    @ParameterizedTest
    @CsvSource({"want, true, false", "need, false, true"})
    void wrappedSocketAsksForClientCertificate(String clientAuth, boolean want, boolean need) throws Exception {
        try (var wrapped = wrap(context(clientAuth))) {
            assertEquals(want, wrapped.getWantClientAuth());
            assertEquals(need, wrapped.getNeedClientAuth());
        }
    }

    /**
     * Endpoint identification checks the host name of the peer. On the server side it would reject every client
     * certificate, so the default {@code HTTPS} must not apply to an accepted connection.
     */
    @Test
    void wrappedSocketDoesNotCheckHostNameOfClientCertificate() throws Exception {
        try (var wrapped = wrap(context("need"))) {
            assertNull(wrapped.getSSLParameters().getEndpointIdentificationAlgorithm());
        }
    }

    private static StaticSSLContext context(String clientAuth) throws Exception {
        final var parser = new SSLParser();
        parser.setClientAuth(clientAuth);
        return new StaticSSLContext(parser, javax.net.ssl.SSLContext.getDefault());
    }

    private static SSLSocket wrap(SSLContext context) throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final var plain = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            return (SSLSocket) context.wrap(plain, new byte[0], 0);
        }
    }

    private static List<SNIServerName> serverNames(String host, String sniServerName) throws Exception {
        // Connect via IPv4 so IPv6 hosts are tested without requiring an IPv6 loopback.
        try (var server = new ServerSocket(0);
             var plain = new Socket("127.0.0.1", server.getLocalPort());
             var socket = (SSLSocket) new StaticSSLContext(new SSLParser(), javax.net.ssl.SSLContext.getDefault())
                     .createSocket(plain, host, server.getLocalPort(), 1000, sniServerName, null)) {
            final var names = socket.getSSLParameters().getServerNames();
            return names == null ? List.of() : names;
        }
    }
}
