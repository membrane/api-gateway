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
package com.predic8.membrane.core.interceptor.discovery;

import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.nio.file.*;
import java.util.*;

import static com.predic8.membrane.core.http.Header.*;
import static com.predic8.membrane.core.http.MimeType.*;
import static com.predic8.membrane.core.interceptor.Outcome.*;
import static com.predic8.membrane.core.interceptor.discovery.DiscoveryTestSupport.*;
import static com.predic8.membrane.core.router.YamlRouterBootstrap.*;
import static org.junit.jupiter.api.Assertions.*;

class ApisJsonInterceptorTest {

    private DummyTestRouter router;

    @BeforeEach
    void setUp() throws Exception {
        router = routerWithShop();
    }

    private static ProxyContact contact(String name, String email) {
        final var contact = new ProxyContact();
        contact.setName(name);
        contact.setEmail(email);
        return contact;
    }

    private ApisJsonInterceptor interceptor() {
        final var interceptor = new ApisJsonInterceptor();
        interceptor.setCollectionId("gateway");
        interceptor.setCollectionName("Gateway APIs");
        interceptor.setDescription("Every API of this gateway");
        interceptor.setCreated("2026-01-15");
        interceptor.setModified("2026-02-20");
        interceptor.setType(ApisJsonInterceptor.CollectionType.COLLECTION);
        interceptor.setKind("company");
        interceptor.setMaintainers(List.of(contact("API Team", "api@example.com")));
        return initialized(interceptor, router);
    }

    @Test
    void servesAnApisJsonCollectionOfTheGateway() throws Exception {
        final var exc = request("GET");
        assertEquals(RETURN, interceptor().handleRequest(exc));

        assertEquals(APPLICATION_JSON, exc.getResponse().getHeader().getContentType());
        final var document = body(exc);
        assertEquals("0.24", document.path("specificationVersion").asText());
        assertEquals("gateway.example.com:gateway", document.path("aid").asText());
        assertEquals("Gateway APIs", document.path("name").asText());
        assertEquals("Every API of this gateway", document.path("description").asText());
        assertEquals("2026-01-15", document.path("created").asText());
        assertEquals("2026-02-20", document.path("modified").asText());
        assertEquals("Collection", document.path("type").asText());
        assertEquals("company", document.path("kind").asText());
        assertEquals("Shop", document.path("apis").get(0).path("name").asText());
        assertEquals("API Team", document.path("maintainers").get(0).path("FN").asText());
        assertEquals("api@example.com", document.path("maintainers").get(0).path("email").asText());
    }

    @Test
    void theCollectionHasDefaultsForEverythingOptional() {
        final var interceptor = new ApisJsonInterceptor();

        assertEquals("apis", interceptor.getCollectionId());
        assertEquals("APIs", interceptor.getCollectionName());
        assertEquals("APIs served by this gateway", interceptor.getDescription());
        assertNotNull(interceptor.getCreated());
        assertNotNull(interceptor.getModified());
        assertTrue(interceptor.getMaintainers().isEmpty());
        assertNull(interceptor.getType());
        assertNull(interceptor.getKind());
    }

    @Test
    void aClientWithoutAcceptGetsTheJson() throws Exception {
        final var exc = request("GET");
        interceptor().handleRequest(exc);

        assertEquals(APPLICATION_JSON, exc.getResponse().getHeader().getContentType());
        assertEquals(ACCEPT, header(exc, VARY));
    }

    @Test
    void aBrowserGetsTheOverview() throws Exception {
        final var exc = browserRequest();
        interceptor().handleRequest(exc);

        assertEquals(TEXT_HTML_UTF8, exc.getResponse().getHeader().getContentType());
        assertEquals(ACCEPT, header(exc, VARY));
        assertEquals(ApisJsonHtmlRenderer.CONTENT_SECURITY_POLICY, header(exc, CONTENT_SECURITY_POLICY));
        assertTrue(exc.getResponse().getBodyAsStringDecoded().contains("<h1>Gateway APIs</h1>"));
    }

    @Test
    void everyOtherClientStillGetsTheJson() throws Exception {
        final var exc = request("GET");
        exc.getRequest().getHeader().setValue(ACCEPT, "*/*");
        interceptor().handleRequest(exc);

        assertEquals(APPLICATION_JSON, exc.getResponse().getHeader().getContentType());
        assertEquals(ACCEPT, header(exc, VARY));
        assertNull(header(exc, CONTENT_SECURITY_POLICY));
    }

    @Test
    void aBrowserGetsTheJsonWhenItAsksForIt() throws Exception {
        final var exc = browserRequest();
        exc.getRequest().setUri("/apis.json?format=json");
        interceptor().handleRequest(exc);

        assertEquals(APPLICATION_JSON, exc.getResponse().getHeader().getContentType());
        assertEquals("Gateway APIs", body(exc).path("name").asText());
    }

    // Spring validates only a lowercase q while parsing, an uppercase Q fails later when it is read.
    @Test
    void aMalformedQualityValueGetsTheJson() throws Exception {
        final var exc = request("GET");
        exc.getRequest().getHeader().setValue(ACCEPT, "text/html;Q=bogus");

        assertEquals(RETURN, interceptor().handleRequest(exc));
        assertEquals(APPLICATION_JSON, exc.getResponse().getHeader().getContentType());
    }

    @Test
    void aQualityValueOutOfRangeGetsTheJson() throws Exception {
        final var exc = request("GET");
        exc.getRequest().getHeader().setValue(ACCEPT, "text/html;Q=1.5, application/json");
        interceptor().handleRequest(exc);

        assertEquals(APPLICATION_JSON, exc.getResponse().getHeader().getContentType());
    }

    @Test
    void aValidUppercaseQualityValueStillCounts() throws Exception {
        final var exc = request("GET");
        exc.getRequest().getHeader().setValue(ACCEPT, "text/html;Q=0.9, application/json;q=0.5");
        interceptor().handleRequest(exc);

        assertEquals(TEXT_HTML_UTF8, exc.getResponse().getHeader().getContentType());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "image/webp, text/html;q=0.9, application/json;q=0.5",
            "text/*",
            "*/*, application/json;q=0.1, text/html;q=0.5",
    })
    void theRepresentationWithTheHigherEffectiveQualityWins(String accept) throws Exception {
        assertEquals(TEXT_HTML_UTF8, contentTypeFor(accept));
    }

    // On a tie JSON wins, as it is the canonical representation.
    @ParameterizedTest
    @ValueSource(strings = {
            "text/html, application/json",
            "text/html;q=0.5, */*;q=0.5",
            "text/html;q=0.5, application/*;q=0.9",
    })
    void jsonWinsWhenItIsAtLeastAsAcceptable(String accept) throws Exception {
        assertEquals(APPLICATION_JSON, contentTypeFor(accept));
    }

    // The page is always UTF-8, so a range asking for another charset does not match it.
    @ParameterizedTest
    @ValueSource(strings = {
            "text/html;charset=iso-8859-1, application/json;q=0.5",
            "text/html;level=1, application/json;q=0.5",
            "text/html;charset=iso-8859-1, */*;q=0.5",
    })
    void aRangeWithParametersTheHtmlLacksDoesNotSelectIt(String accept) throws Exception {
        assertEquals(APPLICATION_JSON, contentTypeFor(accept));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "text/html;charset=UTF-8, application/json;q=0.5",
            "text/html;charset=\"utf-8\", application/json;q=0.5",
            "text/html;q=0.9, application/json;charset=iso-8859-1",
    })
    void aRangeWithMatchingParametersStillCounts(String accept) throws Exception {
        assertEquals(TEXT_HTML_UTF8, contentTypeFor(accept));
    }

    // RFC 9110 §5.3: several Accept field lines count as one, joined with commas.
    @Test
    void allAcceptFieldLinesCount() throws Exception {
        final var exc = request("GET");
        exc.getRequest().getHeader().add(ACCEPT, "application/json;q=0.1");
        exc.getRequest().getHeader().add(ACCEPT, "text/html");
        interceptor().handleRequest(exc);

        assertEquals(TEXT_HTML_UTF8, exc.getResponse().getHeader().getContentType());
    }

    private String contentTypeFor(String accept) throws Exception {
        final var exc = request("GET");
        exc.getRequest().getHeader().setValue(ACCEPT, accept);
        interceptor().handleRequest(exc);
        return exc.getResponse().getHeader().getContentType();
    }

    @ParameterizedTest
    @ValueSource(strings = {"logo.svg", "/logo.svg", "ftp://example.com/logo.svg", "javascript:alert(1)", "https:///logo.svg"})
    void theImageMustBeAnAbsoluteHttpUrl(String image) {
        assertThrows(ConfigurationException.class, () -> new ApisJsonInterceptor().setImage(image));
    }

    @Test
    void typeKindDatesAndContactLoadFromYamlIntoTheDocument(@TempDir Path dir) throws Exception {
        final var file = dir.resolve("apis.yaml");
        Files.writeString(file, """
                api:
                  name: Orders
                  port: 2001
                  info:
                    created: 2025-03-01
                    modified: 2026-02-01
                    contact:
                      name: Orders Team
                      email: orders@example.com
                ---
                api:
                  port: 2000
                  flow:
                    - apisJson:
                        type: collection
                        kind: company
                        image: https://example.com/logo.svg
                """);
        final var yamlRouter = new DefaultRouter();
        try {
            loadIntoRouter(yamlRouter, file.toString());
            yamlRouter.init();
            final var apisJson = (ApisJsonInterceptor) yamlRouter.getRuleManager().getRules().get(1).getFlow().getFirst();
            final var exc = request("GET");
            apisJson.handleRequest(exc);
            final var document = body(exc);

            assertEquals("Collection", document.path("type").asText());
            assertEquals("company", document.path("kind").asText());
            assertEquals("https://example.com/logo.svg", document.path("image").asText());
            final var orders = document.path("apis").get(0);
            assertEquals("Orders", orders.path("name").asText());
            assertEquals("2025-03-01", orders.path("created").asText());
            assertEquals("2026-02-01", orders.path("modified").asText());
            assertEquals("Orders Team", orders.path("contact").get(0).path("FN").asText());
            assertEquals("orders@example.com", orders.path("contact").get(0).path("email").asText());
        } finally {
            yamlRouter.stop();
        }
    }
}
