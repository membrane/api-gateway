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

package com.predic8.membrane.core.transport.http.client;

import com.predic8.membrane.core.config.security.KeyStore;
import com.predic8.membrane.core.config.security.SSLParser;
import com.predic8.membrane.core.interceptor.HTTPClientInterceptor;
import com.predic8.membrane.core.interceptor.Interceptor;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.router.Router;
import com.predic8.membrane.core.router.RouterXmlBootstrap;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static java.lang.reflect.Modifier.isStatic;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.condition.OS.WINDOWS;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Base for refactorings of the HttpClientConfiguration and Router.
 * <p>
 * <p>
 * Also tests Router.initFromXMLString
 */
class HttpClientConfigurationTest {

    Router router;

    HttpClientConfiguration configuration;

    String empty = """
            <spring:beans xmlns="http://membrane-soa.org/proxies/1/"
            xmlns:spring="http://www.springframework.org/schema/beans"
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
            xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans-4.2.xsd
                                http://membrane-soa.org/proxies/1/ http://membrane-soa.org/schemas/proxies-1.xsd">
                <router/>
            </spring:beans>
            """;

    String globalHcc = """
            <spring:beans xmlns="http://membrane-soa.org/proxies/1/"
            	xmlns:spring="http://www.springframework.org/schema/beans"
            	xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
            	xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans-4.2.xsd
            					    http://membrane-soa.org/proxies/1/ http://membrane-soa.org/schemas/proxies-1.xsd">
            
            	<router>
            
                    <httpClientConfig useExperimentalHttp2="true">
                        <proxy id="myhost" host="proxy.example.com" port="3128">
            
                        </proxy>
                    </httpClientConfig>
            
                    <api port="2000" name="API1">
                        <httpClient/>
                    </api>
            
                </router>
            
            </spring:beans>
            """;

    String hccOutsideOfRouter = """
            <spring:beans xmlns="http://membrane-soa.org/proxies/1/"
                          xmlns:spring="http://www.springframework.org/schema/beans"
                          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                          xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans-4.2.xsd
            					    http://membrane-soa.org/proxies/1/ http://membrane-soa.org/schemas/proxies-1.xsd">
            
                <httpClientConfig useExperimentalHttp2="true">
                    <proxy id="myhost" host="proxy.example.com" port="3128"/>
                </httpClientConfig>
            
                <httpClient>
                    <httpClientConfig/>
                </httpClient>
            
                <router>
            
                    <api port="2000" name="API1">
                        <httpClient/>
                    </api>
            
                </router>
            
            </spring:beans>
            """;

    @BeforeEach
    void setUp() {
        configuration = new HttpClientConfiguration();
    }

    @AfterEach
    void tearDown() {
        if (router == null) return;
        router.stop();
    }

    @Test
    void maxRetries() {
        assertEquals(2, configuration.getRetryHandler().getRetries());

        RetryHandler rh = new RetryHandler();
        configuration.setRetryHandler(rh);
        assertEquals(2, configuration.getRetryHandler().getRetries());

        rh.setRetries(10);
        assertEquals(10, configuration.getRetryHandler().getRetries());
    }

    @Test
    void startWithSimpleConfig() {
        setupRouter(empty);
    }

    @Test
    void proxyResolvesKeystoreRelativeToXmlConfiguration(@TempDir Path directory) throws Exception {
        Files.copy(Path.of("src/test/resources/alias-keystore.p12"), directory.resolve("client.p12"));

        startWithProxyKeystore(directory, "client.p12");
    }

    @Test
    void proxyInXmlFallsBackToKeystoreRelativeToWorkingDirectory(@TempDir Path directory) throws Exception {
        startWithProxyKeystore(directory, "src/test/resources/alias-keystore.p12");
    }

    /**
     * The invalid keystore is where the absolute location would point to, if it was appended to the directory of the
     * configuration.
     */
    @Test
    @DisabledOnOs(value = WINDOWS, disabledReason = "The temporary directory can be on another drive")
    void proxyInRelativeXmlConfigurationResolvesAbsoluteKeystore(@TempDir Path directory) throws Exception {
        final var keystore = directory.resolve("client.p12").toAbsolutePath();
        Files.copy(Path.of("src/test/resources/alias-keystore.p12"), keystore);
        final var appended = Path.of(directory.toString(), keystore.toString());
        Files.createDirectories(appended.getParent());
        Files.writeString(appended, "not a keystore");

        startWithProxyKeystore(Path.of("").toAbsolutePath().relativize(directory), keystore.toString());
    }

    private void startWithProxyKeystore(Path directory, String location) throws Exception {
        final var config = directory.resolve("proxies.xml");
        Files.writeString(config, empty.replace("<router/>", """
                <router>
                    <httpClientConfig>
                        <proxy host="proxy.example.com" port="3128">
                            <ssl>
                                <keystore location="%s" password="secret" keyPassword="secret"/>
                            </ssl>
                        </proxy>
                    </httpClientConfig>
                </router>
                """.formatted(location)));
        router = RouterXmlBootstrap.initByXML(config.toString());
        assertTrue(router.isRunning());
    }

    @Test
    void inGlobal() {
        setupRouter(globalHcc);
        Proxy api = getApi1();
        Interceptor i = api.getFlow().getFirst();
        if (i instanceof HTTPClientInterceptor hci) {
            var hcc = hci.getHttpClientConfig();
            assertNotNull(hcc);
        }
    }

    @Test
    void outsideRouter() {
        setupRouter(hccOutsideOfRouter);
        Proxy api = getApi1();
        Interceptor i = api.getFlow().getFirst();
        if (i instanceof HTTPClientInterceptor hci) {
            var hcc = hci.getHttpClientConfig();
            assertNotNull(hcc);
        }
    }

    private @NotNull Proxy getApi1() {
        Proxy api1 = router.getRuleManager().getRuleByIdOrName("API1", Proxy.class);
        assertNotNull(api1);
        return api1;
    }

    private void setupRouter(String globalHcc) {
        router = RouterXmlBootstrap.initFromXMLString(globalHcc);
        assertNotNull(router.getHttpClientConfig());
    }

    @Test
    void withoutCredentialsKeepsAllOtherSettings() throws Exception {
        final var config = new HttpClientConfiguration();
        fillFields(config);
        assertTrue(config.hasCredentials());

        final var copy = config.withoutCredentials();

        assertFalse(copy.hasCredentials());
        assertFieldsEqualExcept(config, copy, Set.of("authentication", "sslParser"));
        assertNull(copy.getAuthentication());
        assertNotNull(copy.getSslParser());
    }

    @Test
    void withReadTimeoutKeepsAllOtherSettings() throws Exception {
        final var config = new HttpClientConfiguration();
        fillFields(config);

        final var copy = config.withReadTimeout(1234);

        assertEquals(1234, copy.getConnection().getSoTimeout());
        assertFieldsEqualExcept(config, copy, Set.of("connection"));
        assertFieldsEqualExcept(config.getConnection(), copy.getConnection(), Set.of("soTimeout"));
    }

    @Test
    void withoutIdentityKeepsAllOtherSettings() throws Exception {
        final var tls = new SSLParser();
        fillFields(tls);
        assertTrue(tls.hasIdentity());

        final var copy = tls.withoutIdentity();

        assertFalse(copy.hasIdentity());
        assertFieldsEqualExcept(tls, copy, Set.of("keyStore", "key"));
    }

    @Test
    void aClientCertificateIsACredential() {
        final var config = new HttpClientConfiguration();
        config.setSslParser(new SSLParser());
        assertFalse(config.hasCredentials());
        config.getSslParser().setKeyStore(new KeyStore());
        assertTrue(config.hasCredentials());
    }

    /**
     * Gives every field a value other than its default, so that a field added later is covered, too.
     */
    private static void fillFields(Object bean) throws Exception {
        for (final var field : instanceFields(bean)) {
            if (field.getType() == boolean.class)
                field.setBoolean(bean, !field.getBoolean(bean));
            else if (field.getType() == String.class)
                field.set(bean, "value of " + field.getName());
            else
                field.set(bean, field.getType().getDeclaredConstructor().newInstance());
        }
        if (bean instanceof HttpClientConfiguration config)
            config.getSslParser().setKeyStore(new KeyStore());
    }

    private static void assertFieldsEqualExcept(Object expected, Object actual, Set<String> except) throws Exception {
        for (final var field : instanceFields(expected)) {
            if (!except.contains(field.getName()))
                assertEquals(field.get(expected), field.get(actual), field.getName());
        }
    }

    private static List<Field> instanceFields(Object bean) {
        return Arrays.stream(bean.getClass().getDeclaredFields())
                .filter(field -> !isStatic(field.getModifiers()))
                .peek(field -> field.setAccessible(true))
                .toList();
    }
}
